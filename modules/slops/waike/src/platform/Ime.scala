package waike.platform

import cats.effect.IO
import cats.syntax.all.*
import waike.shell.Panel
import waike.ui.{Key, Preedit, TextInput}
import wayland4s.core.client.ObjectRef
import wayland4s.protocols.cats.client.wp.text_input.v3.*

/** Wayland text-input-v3 batches composition changes until done. Text offsets in this protocol are
 *  UTF-8 byte counts, not Scala string indices.
 */
private final class Ime(device: Option[W[ZwpTextInputV3]], outputs: Outputs) {
  private var focus = Option.empty[(Monitor, Layer)]
  private var owner = Option.empty[(Panel, String)]
  private var enabledAt = 0
  private def editor(m: Monitor) = for {
    popup <- m.active
    id <- m.screen.sheet.focused if m.screen.sheet.editing
  } yield (popup.panel, id)
  private var serial = 0
  private var synced = true
  private var pending = Preedit.empty
  private var commit = ""
  private var delete = Option.empty[Key]
  private var sent = Option.empty[TextInput]

  private def clear(): Unit = {
    pending = Preedit.empty
    commit = ""
    delete = None
  }

  private def leave(): Unit = {
    focus.foreach(_._1.screen.sheet.compose(""))
    focus = None
    owner = None
    sent = None
    synced = true
    clear()
  }

  val events = ZwpTextInputV3.events[IO].collect {
    case (_, ZwpTextInputV3.Event.Enter(target)) =>
      IO {
        leave()
        focus = outputs.monitors
          .flatMap(m => m.layers.map(m -> _))
          .find((_, l) => l.role == Role.Overlay && target == ObjectRef.Known(l.surface))
      }
    case (_, ZwpTextInputV3.Event.Leave(_)) => IO(leave())
    case (_, ZwpTextInputV3.Event.PreeditString(s, begin, end)) =>
      IO { pending = s.fold(Preedit.empty)(Preedit.fromUtf8(_, begin, end)) }
    case (_, ZwpTextInputV3.Event.CommitString(s)) => IO { commit = s.getOrElse("") }
    case (_, ZwpTextInputV3.Event.DeleteSurroundingText(before, after)) =>
      IO {
        delete = Some(Key.DeleteAround(before, after))
      }
    case (_, ZwpTextInputV3.Event.Done(value)) =>
      // Batches may lag within a field. Never carry one across disable/enable into another field.
      focus
        .filter { (m, _) =>
          owner.isDefined && owner == editor(m) && value - enabledAt >= 0
        }
        .traverse_ { (m, _) =>
          delete
            .traverse_(m.key) *> Option.when(commit.nonEmpty)(Key.Text(commit)).traverse_(m.key) *>
            IO(m.screen.sheet.compose(pending))
        } *> IO {
        // Apply even stale batches, but wait for a matching serial before
        // publishing a new surrounding-text snapshot.
        if (owner.isDefined && value - enabledAt >= 0) synced = value == serial
        clear()
      }
  }

  def sync: IO[Unit] = IO.defer {
    if (focus.exists((_, l) => !outputs.layers.contains(l))) leave()
    (device, focus).tupled.traverse_ { (d, target) =>
      val m = target._1
      val field = editor(m).filter(_ => m.screen.sheet.editor.isDefined)
      val publish = d.commit *> IO { serial += 1 }
      val stop = if (owner.isDefined && field != owner) {
        m.screen.sheet.compose("")
        owner = None
        sent = None
        synced = true
        clear()
        d.disable *> publish
      } else IO.unit
      stop *> IO.defer {
        val origin = m.screen.contentOrigin
        val current = field.flatMap(_ => m.screen.sheet.editor).map { e =>
          e.copy(cursor = e.cursor.offset(origin.x, origin.y))
        }
        if (current == sent || !synced) IO.unit
        else
          current.traverse_ { case TextInput(text, cursor, anchor, r) =>
            val start =
              if (owner.isDefined) IO.unit
              else {
                enabledAt = serial + 1
                owner = field
                d.enable *>
                  d.setContentType(
                    ZwpTextInputV3.ContentHint.None,
                    ZwpTextInputV3.ContentPurpose.Normal,
                  )
              }
            sent = current
            // text-input-v3 limits surrounding text to 4000 UTF-8 bytes.
            val surrounding =
              if (text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 4000)
                d.setSurroundingText(text, cursor, anchor)
              else d.setSurroundingText("", 0, 0)
            start *> surrounding *>
              d.setCursorRectangle(r.x.round, r.y.round, r.w.round, r.h.round) *> publish
          }
      }
    }
  }
}
