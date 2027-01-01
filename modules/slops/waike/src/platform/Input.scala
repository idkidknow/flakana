package waike.platform

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import waike.graphics.Point
import waike.shell.Session
import waike.ui.{Key, PointerButton}
import wayland4s.cats.client.Creation
import wayland4s.cats.client.protocol.*
import wayland4s.core.client.ObjectRef
import wayland4s.protocols.cats.client.wp.cursor_shape.v1.*
import wayland4s.protocols.cats.client.wp.text_input.v3.*

private final class Input private (
    val seat: W[WlSeat],
    xkb: Keyboard,
    cursor: Option[W[WpCursorShapeManagerV1]],
    keys: Slot[W[WlKeyboard]],
    pointer: Slot[Option[W[WpCursorShapeDeviceV1]]],
    outputs: Outputs,
    session: Session,
    ime: Ime,
    clipboard: Clipboard,
    activation: Activation,
) {
  private var focus = Option.empty[Layer]
  private var over = Option.empty[(Monitor, Layer)]
  private var enterSerial = 0
  private var pressed = Map.empty[Int, Int]
  private var shape = Option.empty[WpCursorShapeDeviceV1.Shape]
  private var rate = 25
  private var delay = 500
  private var repeating = Option.empty[(Int, Long)]

  private def active =
    outputs.monitors.find(m => m.active.isDefined && m.layers.exists(focus.contains))
  private def leave(): Unit = {
    over.foreach(_._1.leave())
    session.leave()
    over = None
    pressed = Map.empty
    shape = None
  }

  private val devices = WlSeat.events[IO].collect { case (_, WlSeat.Event.Capabilities(caps)) =>
    val k = caps.contains(WlSeat.Capability.Keyboard)
    val p = caps.contains(WlSeat.Capability.Pointer)
    keys.show(k)(seat.getKeyboard.managed) *>
      pointer.show(p)(
        seat.getPointer.managed.flatMap(ptr => cursor.traverse(_.getPointer(ptr).managed))
      ) *>
      IO {
        if (!p) leave()
        if (!k) {
          repeating = None
          focus = None
        }
      }
  }

  private def press(code: Int, repeat: Boolean, serial: Int = 0): IO[Unit] = IO.defer {
    (active, xkb.decode(code)).tupled.traverse_ { (m, key) =>
      val canRepeat = key match {
        case Key.Up | Key.Down | Key.Left | Key.Right | Key.Backspace | Key.Delete |
            Key.DeleteWord =>
          true
        case Key.Text(_) | Key.Move(_, _) => m.screen.sheet.editing
        case _ => false
      }
      if (!repeat && rate > 0 && canRepeat)
        repeating = Some(code -> (System.nanoTime() + delay * 1000000L))
      key match {
        case Key.Paste => clipboard.paste(m)
        case Key.Copy | Key.Cut if m.screen.sheet.editing =>
          clipboard.copy(m, serial, key == Key.Cut)
        case _ if repeat => m.key(key)
        case _ =>
          m.keyEvent(
            key,
            clipboard.select(serial),
            focus.fold(Session.noToken)(l => activation.request(serial, l.surface)),
          )
      }
    }
  }

  private val keyboard = WlKeyboard.events[IO].collect {
    case (_, WlKeyboard.Event.Keymap(WlKeyboard.KeymapFormat.XkbV1, fd, len)) =>
      fd.use(xkb.keymap(_, len))
    case (_, WlKeyboard.Event.Modifiers(_, down, latched, locked, group)) =>
      IO(xkb.modifiers(down, latched, locked, group))
    case (_, WlKeyboard.Event.Enter(_, surface, _)) =>
      IO { focus = outputs.layers.find(l => surface == ObjectRef.Known(l.surface)) }
    case (_, WlKeyboard.Event.Leave(_, _)) =>
      IO {
        focus = None
        repeating = None
      }
    case (_, WlKeyboard.Event.RepeatInfo(r, d)) =>
      IO {
        rate = r.min(100)
        delay = d.max(50)
        repeating = None
      }
    case (_, WlKeyboard.Event.Key(serial, _, code, WlKeyboard.KeyState.Pressed)) =>
      press(code, false, serial)
    case (_, WlKeyboard.Event.Key(_, _, code, WlKeyboard.KeyState.Released)) =>
      IO {
        repeating = repeating.filterNot(_._1 == code)
      }
  }

  private def motion(p: Point): IO[Unit] = IO.defer(over.traverse_((m, l) => m.move(l, p)))

  private val mouse = WlPointer.events[IO].collect {
    case (_, WlPointer.Event.Enter(serial, target, x, y)) =>
      IO {
        leave()
        over = outputs.monitors
          .flatMap(m => m.layers.map(m -> _))
          .find((_, l) => target == ObjectRef.Known(l.surface))
        over.foreach((m, _) => session.enter(m.name))
        enterSerial = serial
      } *> motion(Point(x.toDouble.toFloat, y.toDouble.toFloat))
    case (_, WlPointer.Event.Leave(_, _)) => IO(leave())
    case (_, WlPointer.Event.Motion(_, x, y)) =>
      motion(Point(x.toDouble.toFloat, y.toDouble.toFloat))
    case (_, WlPointer.Event.Button(serial, _, code, state)) =>
      val down = state == WlPointer.ButtonState.Pressed
      if (down) pressed = pressed.updated(code, serial)
      val gesture = pressed.getOrElse(code, serial)
      if (!down) pressed -= code
      val button = code match {
        case 0x110 => Some(PointerButton.Primary)
        case 0x111 => Some(PointerButton.Secondary)
        case 0x112 => Some(PointerButton.Middle)
        case _ => None
      }
      over.traverse_((m, l) =>
        button.traverse_(
          m.button(l, _, down, clipboard.select(serial), activation.request(gesture, l.surface))
        )
      )
    case (_, WlPointer.Event.Axis(_, WlPointer.Axis.VerticalScroll, amount)) =>
      over.traverse_((m, _) => m.wheel(amount.toDouble.toFloat))
  }

  val events = devices
    .orElse(keyboard)
    .orElse(mouse)
    .orElse(ime.events)
    .orElse(clipboard.events)
    .orElse(activation.events)

  def waitOrPaste(wait: IO[Unit]): IO[Unit] = clipboard.interrupt(wait)
  def deadline: Long =
    activation.deadline.min(repeating.fold(clipboard.deadline)(_._2.min(clipboard.deadline)))
  def tick: IO[Unit] = IO.defer {
    val now = System.nanoTime()
    activation.tick(now) *> clipboard.tick(active) *> repeating.filter(_._2 <= now).traverse_ {
      (code, _) =>
        if (active.isEmpty || rate <= 0) IO { repeating = None }
        else {
          repeating = Some(code -> (now + 1000000000L / rate))
          press(code, true)
        }
    }
  }

  def sync: IO[Unit] = IO.defer {
    if (over.exists((_, l) => !outputs.layers.contains(l))) leave()
    if (focus.exists(l => !outputs.layers.contains(l))) {
      focus = None
      repeating = None
    }
    if (active.isEmpty) repeating = None
    def update = over.traverse_ { (m, _) =>
      import WpCursorShapeDeviceV1.Shape
      val next =
        if (m.screen.sheet.reordering || m.screen.sheet.draggingWheel) Shape.Grabbing
        else if (m.screen.sheet.overHandle || m.screen.sheet.overWheel) Shape.Grab
        else if (m.screen.overEditor) Shape.Text
        else if (m.screen.hovering || m.workspaceMap.hovering) Shape.Pointer
        else Shape.Default
      if (shape.contains(next)) IO.unit
      else {
        shape = Some(next)
        pointer.current.flatten.traverse_(_.setShape(enterSerial, next))
      }
    }
    over.traverse_((m, l) => m.refreshPointer(l)) *> IO.defer(update) *> ime.sync
  }
}

private object Input {
  def open(
      factory: Creation[IO, WlSeat],
      g: Globals,
      outputs: Outputs,
      session: Session,
  ): Resource[IO, Input] =
    for {
      seat <- factory.managed
      cursor <- g.optional(WpCursorShapeManagerV1).traverse(_.managed)
      device <- g
        .optional(ZwpTextInputManagerV3)
        .traverse(_.managed.flatMap(_.getTextInput(seat).managed))
      xkb <- Keyboard.open
      clipboard <- Clipboard.open(g, seat)
      activation <- Activation.open(g, seat)
      keys <- Slot.empty[W[WlKeyboard]]
      pointer <- Slot.empty[Option[W[WpCursorShapeDeviceV1]]]
    } yield new Input(
      seat,
      xkb,
      cursor,
      keys,
      pointer,
      outputs,
      session,
      new Ime(device, outputs),
      clipboard,
      activation,
    )
}
