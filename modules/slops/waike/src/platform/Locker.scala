package waike.platform

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import scala.collection.mutable
import scala.concurrent.duration.*
import wayland4s.cats.client.*
import wayland4s.cats.client.ClientConnection.TryFlushResult
import wayland4s.cats.client.protocol.*
import wayland4s.egl.cats.EglWindow
import wayland4s.protocols.cats.client.ext.session_lock.v1.*
import wayland4s.protocols.cats.client.wp.fractional_scale.v1.*
import wayland4s.protocols.cats.client.wp.viewporter.*
import waike.config.Settings
import waike.desktop.LocalClock
import waike.graphics.*
import waike.shell.LockScreen

private final class LockOutput(
    val output: W[WlOutput],
    val role: W[ExtSessionLockSurfaceV1],
    val fractional: Option[W[WpFractionalScaleV1]],
    viewport: Option[W[WpViewport]],
    surface: W[WlSurface],
    egl: EglWindow[IO],
    window: Device#Window,
) {
  private var size = Size(0, 0)
  private var factor = 1f
  private var dirty = true
  def scale(value: Float): Unit = if (value > 0 && factor != value) {
    factor = value
    dirty = true
  }
  def configure(serial: Int, w: Int, h: Int): IO[Unit] =
    role.ackConfigure(serial) *> IO {
      size = Size(w.toFloat, h.toFloat)
      dirty = true
    }

  def draw(changed: Boolean, graphics: Graphics)(paint: (Canvas, Size) => Unit): IO[Unit] =
    if (size.w <= 0 || size.h <= 0 || !(dirty || changed)) IO.unit
    else {
      val w = (size.w * factor).round.max(1)
      val h = (size.h * factor).round.max(1)
      val scale = viewport match {
        case Some(v) => v.setDestination(size.w.toInt, size.h.toInt)
        case None => surface.setBufferScale(factor.toInt)
      }
      scale *> egl
        .resize(w, h) *> window.target(w, h).use(_.draw(graphics, size)(paint(_, size))) *>
        IO { dirty = false }
    }
}

/** A lock is independent of all shell surfaces and their reload lifecycle. Never put
 *  unlockAndDestroy in a Resource finalizer. Cancellation or a crash must leave niri locked.
 */
private final class Locker(
    settings: Settings,
    c: ClientConnection[IO],
    socket: Readiness,
    globals: Globals,
    comp: W[WlCompositor],
    lock: W[ExtSessionLockV1],
    scales: Option[(W[WpViewporter], W[WpFractionalScaleManagerV1])],
    graphics: Graphics,
    device: Device,
    seat: W[WlSeat],
    keys: Slot[W[WlKeyboard]],
    keyboard: Keyboard,
    auth: Authentication,
    notifyParent: Boolean,
) {
  private var locked = false
  private var finished = false
  private var previous = Option.empty[(LocalClock, LockScreen)]
  private val outputs = mutable.Map.empty[Int, (LockOutput, IO[Unit])]
  private def screens = outputs.valuesIterator.map(_._1)
  private var revision = -1L

  private def open(factory: Creation[IO, WlOutput]): Resource[IO, LockOutput] = for {
    output <- factory.managed
    surface <- comp.createSurface.managed
    role <- lock.getLockSurface(surface, output).managed
    viewport <- scales.traverse(_._1.getViewport(surface).managed)
    fractional <- scales.traverse(_._2.getFractionalScale(surface).managed)
    egl <- EglWindow.create(surface, 1, 1)
    address <- Resource.eval(egl.unsafeAddress)
    window <- device.window(address)
  } yield new LockOutput(output, role, fractional, viewport, surface, egl, window)

  private def remove(id: Int): IO[Unit] = IO(outputs.remove(id)).flatMap(_.traverse_(_._2))
  def close: IO[Unit] = IO.defer {
    outputs.keys.toList.foldLeft(IO.unit)((rest, id) => remove(id).guarantee(rest))
  }

  private def reconcile: IO[Unit] = IO.defer {
    if (revision == globals.outputRevision) IO.unit
    else
      IO.uncancelable { _ =>
        revision = globals.outputRevision
        val desired = globals.outputs
        val gone = outputs.keysIterator.filterNot(id => desired.exists(_._1 == id)).toList
        gone.traverse_(remove) *> desired.filterNot(x => outputs.contains(x._1)).traverse_ {
          (id, factory) => open(factory).allocated.flatMap(entry => IO { outputs(id) = entry })
        }
      }
  }

  private val input = WlSeat
    .events[IO]
    .collect { case (_, WlSeat.Event.Capabilities(caps)) =>
      keys.show(caps.contains(WlSeat.Capability.Keyboard))(seat.getKeyboard.managed)
    }
    .orElse(WlKeyboard.events[IO].collect {
      case (_, WlKeyboard.Event.Keymap(WlKeyboard.KeymapFormat.XkbV1, fd, len)) =>
        fd.use(keyboard.keymap(_, len))
      case (_, WlKeyboard.Event.Modifiers(_, down, latched, mask, group)) =>
        IO { keyboard.modifiers(down, latched, mask, group); auth.caps(keyboard.caps) }
      case (_, WlKeyboard.Event.Key(_, _, code, WlKeyboard.KeyState.Pressed)) =>
        IO { if (locked && !finished) auth.press(keyboard.secret(code)) }
    })

  private val events = globals.events
    .orElse(input)
    .orElse(lock.events.handle {
      case ExtSessionLockV1.Event.Locked() =>
        IO {
          locked = true
          if (notifyParent) waike.desktop.Launcher.notifyReady()
        }
      case ExtSessionLockV1.Event.Finished() => IO { finished = true }
    })
    .orElse(ExtSessionLockSurfaceV1.events[IO].collect {
      case (role, ExtSessionLockSurfaceV1.Event.Configure(serial, w, h)) =>
        screens.find(_.role == role).traverse_(_.configure(serial, w, h))
    })
    .orElse(WlOutput.events[IO].collect { case (output, WlOutput.Event.Scale(n)) =>
      IO(screens.find(s => s.output == output && s.fractional.isEmpty).foreach(_.scale(n.toFloat)))
    })
    .orElse(WpFractionalScaleV1.events[IO].collect {
      case (proxy, WpFractionalScaleV1.Event.PreferredScale(n)) =>
        IO(screens.find(_.fractional.contains(proxy)).foreach(_.scale(n / 120f)))
    })

  private def waitEvents: IO[Unit] = c.defaultQueue.prepareRead.use {
    case None => IO.unit
    case Some(read) =>
      c.tryFlush.flatMap {
        case TryFlushResult.Err(e) => IO.raiseError(e)
        case flush =>
          val wait = IO.realTime.flatMap { now =>
            val tick = (60010 - now.toMillis % 60000).millis
            val delay = tick.min((auth.deadline - System.nanoTime()).max(0L).nanos)
            IO.race(auth.socket.readable, IO.sleep(delay)).void
          }
          val other =
            if (flush == TryFlushResult.WouldBlock) IO.race(socket.writable, wait).void else wait
          IO.race(socket.readable, other).flatMap {
            case Left(_) => read.read
            case _ => IO.unit
          }
      }
  }

  def run: IO[Unit] = {
    def loop: IO[Unit] = c.defaultQueue.dispatchPending(events) *> IO.defer {
      if (finished && !locked)
        lock.destroy *> IO.raiseError(
          new java.io.IOException("session lock refused or already held")
        )
      else if (locked && (finished || auth.poll())) {
        auth.clear()
        // Drop the launcher's pipe before sending the unlock request.
        if (notifyParent) scala.scalanative.posix.unistd.dup2(2, 1)
        lock.unlockAndDestroy *> c.defaultQueue.roundtrip(events)
      } else {
        auth.expire(System.nanoTime())
        reconcile *> LocalClock.read.flatMap { clock =>
          val frame = clock -> auth.screen
          val changed = !previous.contains(frame)
          previous = Some(frame)
          screens.toList.traverse_(_.draw(changed, graphics)(frame._2.draw(_, _, settings, clock)))
        } *> waitEvents *> IO.defer(loop)
      }
    }
    reconcile *> loop
  }
}

private[waike] object Locker {
  def run(settings: Settings, notifyParent: Boolean): IO[Unit] = {
    val resources = for {
      c <- ClientConnection.connect[IO]()
      fd <- Resource.eval(c.fd)
      socket <- Readiness.watch(fd)
      registry <- c.display.getRegistry.managed
      g = new Globals(registry)
      _ <- Resource.eval(c.defaultQueue.roundtrip(g.events))
      comp <- g.bind(WlCompositor, 6).managed
      manager <- g.bind(ExtSessionLockManagerV1, 1).managed
      scales <- (g.optional(WpViewporter), g.optional(WpFractionalScaleManagerV1)).tupled.traverse {
        (v, f) => (v.managed, f.managed).tupled
      }
      seat <- g.bind(WlSeat, 7).managed
      keys <- Slot.empty[W[WlKeyboard]]
      kb <- Keyboard.open
      address <- Resource.eval(c.display.unsafeAddress)
      device <- Device.open(address)
      graphics <- Graphics.open(settings.theme.font, settings.theme.mono)
      auth <- Authentication.open
      lock <- manager.lock.local
      locker = new Locker(
        settings,
        c,
        socket,
        g,
        comp,
        lock,
        scales,
        graphics,
        device,
        seat,
        keys,
        kb,
        auth,
        notifyParent,
      )
      _ <- Resource.onFinalize(locker.close)
    } yield locker
    resources.use(_.run)
  }
}
