package waike.platform

import cats.effect.IO
import cats.syntax.all.*
import waike.ui.{Key, Preedit, TextInput}
import wayland4s.core.client.ObjectRef
import wayland4s.protocols.cats.client.wp.text_input.v3.*

/** Wayland text-input-v3 batches composition changes until done. Text offsets in this protocol are
 *  UTF-8 byte counts, not Scala string indices.
 */
private final class Ime(device: Option[W[ZwpTextInputV3]], outputs: Outputs) {
  private var focus = Option.empty[(Monitor, Layer)]
  private var enabled = false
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
    enabled = false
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
          .find((_, l) => l.role == Role.Sheet && target == ObjectRef.Known(l.surface))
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
      focus.filter(_ => enabled).traverse_ { (m, _) =>
        delete
          .traverse_(m.key) *> Option.when(commit.nonEmpty)(Key.Text(commit)).traverse_(m.key) *>
          IO(m.screen.sheet.compose(pending))
      } *> IO {
        // Apply even stale batches, but wait for a matching serial before
        // publishing a new surrounding-text snapshot.
        synced = value == serial
        clear()
      }
  }

  def sync: IO[Unit] = IO.defer {
    if (focus.exists((_, l) => !outputs.layers.contains(l))) leave()
    (device, focus).tupled.traverse_ { (d, target) =>
      val m = target._1
      val origin = m.screen.panelBounds.origin
      val current = m.screen.sheet.editor.filter(_ => m.active.isDefined).map { field =>
        field.copy(cursor = field.cursor.offset(origin.x, origin.y))
      }
      if (current == sent || (enabled && current.isDefined && !synced)) IO.unit
      else {
        val publish = d.commit *> IO { serial += 1 }
        sent = current
        current match {
          case Some(TextInput(text, cursor, anchor, r)) =>
            val start =
              if (enabled) IO.unit
              else
                d.enable *>
                  d.setContentType(
                    ZwpTextInputV3.ContentHint.None,
                    ZwpTextInputV3.ContentPurpose.Normal,
                  )
            enabled = true
            // text-input-v3 limits surrounding text to 4000 UTF-8 bytes.
            val surrounding =
              if (text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 4000)
                d.setSurroundingText(text, cursor, anchor)
              else d.setSurroundingText("", 0, 0)
            start *> surrounding *>
              d.setCursorRectangle(r.x.round, r.y.round, r.w.round, r.h.round) *> publish
          case None =>
            enabled = false
            clear()
            m.screen.sheet.compose("")
            d.disable *> publish
        }
      }
    }
  }
}
