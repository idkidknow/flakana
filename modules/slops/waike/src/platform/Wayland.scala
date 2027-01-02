package waike.platform

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import scala.collection.mutable
import wayland4s.cats.client.*
import wayland4s.cats.client.ClientConnection.TryFlushResult
import wayland4s.cats.client.protocol.*
import wayland4s.protocols.cats.client.wp.fractional_scale.v1.*
import wayland4s.protocols.cats.client.wp.viewporter.*
import wayland4s.protocols.cats.client.wp.single_pixel_buffer.v1.*
import wayland4s.protocols.cats.client.wlr.layer_shell.v1.*
import waike.graphics.{Device, Graphics, WallpaperImages}
import waike.shell.{Screen, Session}

private type W[I] = Proxy[IO, I]

private final class Globals(registry: W[WlRegistry]) {
  private val globals = mutable.LinkedHashMap.empty[Int, WlRegistry.Event.Global]
  private var revision = 0L
  def outputRevision: Long = revision
  def interfaces: Set[String] = globals.valuesIterator.map(_.interface).toSet
  val events = registry.events.handle {
    case g: WlRegistry.Event.Global =>
      IO {
        globals(g.name) = g
        if (g.interface == WlOutput.name) revision += 1
      }
    case WlRegistry.Event.GlobalRemove(id) =>
      IO {
        if (globals.remove(id).exists(_.interface == WlOutput.name)) revision += 1
      }
  }

  def outputs: Vector[(Int, Creation[IO, WlOutput])] =
    globals.valuesIterator
      .filter(_.interface == WlOutput.name)
      .map { g =>
        g.name -> registry.bind(g.name, WlOutput, g.version.min(4))
      }
      .toVector

  def optional[I](api: Interface[I], version: Int = 1): Option[Creation[IO, I]] =
    globals.valuesIterator
      .find(_.interface == api.name)
      .map(g => registry.bind(g.name, api, g.version.min(version)))

  def bind[I](api: Interface[I], version: Int): Creation[IO, I] =
    optional(api, version).getOrElse(sys.error(s"compositor does not advertise ${api.name}"))
}

private final class Output(val id: Int, val proxy: W[WlOutput], val slot: Slot[Monitor]) {
  var name = s"output-$id"
  var scale = 1
  var ready = false
  var closed = false
}

/** Each global has its own lifetime. An unplug only releases the corresponding output and its child
 *  surfaces, in reverse order of acquisition.
 */
private final class Outputs(globals: Globals, platform: Platform, session: Session) {
  private var seen = -1L
  private var settings = session.model.settings
  private var changed = false
  private val attached = mutable.LinkedHashMap.empty[Int, (Output, IO[Unit])]
  private def outputs = attached.valuesIterator.map(_._1)
  def monitors = outputs.flatMap(_.slot.current)
  def layers = monitors.flatMap(_.layers)
  private def remove(id: Int): IO[Unit] =
    IO(attached.remove(id)).flatMap(_.traverse_(_._2))

  private def add(id: Int, factory: Creation[IO, WlOutput]): IO[Unit] = {
    val mount = for {
      proxy <- factory.managed
      slot <- Slot.empty[Monitor]
      version <- Resource.eval(proxy.version)
      output = new Output(id, proxy, slot)
      _ <- Resource.eval(IO { output.ready = version < 2 })
    } yield output
    // Publish each finalizer to the output map before cancellation can interrupt acquisition.
    IO.uncancelable(_ => mount.allocated.flatMap(entry => IO { attached(id) = entry }))
  }

  private def close: IO[Unit] = IO.defer {
    attached.keysIterator.toList.foldLeft(IO.unit)((rest, id) => remove(id).guarantee(rest))
  }

  def sync: IO[Unit] = IO.defer {
    if (seen == globals.outputRevision && !changed && (settings eq session.model.settings)) IO.unit
    else reconcile
  }

  private def reconcile: IO[Unit] = {
    changed = false
    seen = globals.outputRevision
    settings = session.model.settings
    platform.graphics.selectFonts(settings.theme.font, settings.theme.mono)
    val desired = globals.outputs
    val gone = attached.keysIterator.filterNot(id => desired.exists(_._1 == id)).toList
    val added = desired.filterNot((id, _) => attached.contains(id))
    for {
      _ <- gone.traverse_(id => IO.uncancelable(_ => remove(id)))
      _ <- added.traverse_((id, factory) => add(id, factory))
      ready = outputs.filter(o => o.ready && !o.closed).map(_.name).toVector
      // A hidden rail can still own a wallpaper. With no visible rails the
      // settings command attaches to a connected output at the screen edge.
      visible = ready.filter(n => settings.display(n).enabled)
      _ <- outputs.toList.traverse_ { o =>
        val bar = session.model.bar(o.name)
        val enabled = o.ready && !o.closed
        o.slot.show(enabled, replace = o.slot.current.exists(_.name != o.name))(
          Monitor.open(platform, session, o, bar)
        )
      }
      _ <- IO(
        session.attach(if (visible.nonEmpty) visible else ready, ready, () => globals.interfaces)
      )
    } yield ()
  }

  private val displays = WlOutput.events[IO].handle { (proxy, event) =>
    IO {
      outputs.find(_.proxy == proxy).foreach { o =>
        event match {
          case WlOutput.Event.Name(name) =>
            o.name = name
            changed = true
          case WlOutput.Event.Done() =>
            o.ready = true
            changed = true
          case WlOutput.Event.Scale(value) =>
            o.scale = value.max(1)
            o.slot.current.foreach(
              _.layers.filter(_.fractional.isEmpty).foreach(_.scale(o.scale.toFloat))
            )
          case _ => ()
        }
      }
    }
  }

  private val surfaces = ZwlrLayerSurfaceV1
    .events[IO]
    .collect {
      case (proxy, ZwlrLayerSurfaceV1.Event.Configure(serial, w, h)) =>
        layers.find(_.layer == proxy).traverse_(_.configure(serial, w, h))
      case (proxy, ZwlrLayerSurfaceV1.Event.Closed()) =>
        IO {
          monitors.find(_.layers.exists(_.layer == proxy)).foreach(_.output.closed = true)
          changed = true
        }
    }
    .orElse(WpFractionalScaleV1.events[IO].collect {
      case (proxy, WpFractionalScaleV1.Event.PreferredScale(value)) =>
        IO(layers.find(_.fractional.contains(proxy)).foreach(_.scale(value / 120f)))
    })
    .orElse(WlSurface.events[IO].collect {
      case (surface, WlSurface.Event.PreferredBufferScale(value)) =>
        IO(
          layers
            .find(t => t.surface == surface && t.fractional.isEmpty)
            .foreach(_.scale(value.toFloat))
        )
    })
    .orElse(WlCallback.events[IO].collect { case (proxy, WlCallback.Event.Done(_)) =>
      monitors.flatMap(_.buffers).find(_.awaiting(proxy)).traverse_(_.done)
    })

  val events = displays.orElse(surfaces)
}

private object Outputs {
  def open(globals: Globals, platform: Platform, session: Session): Resource[IO, Outputs] =
    Resource.make(IO(new Outputs(globals, platform, session)))(_.close)
}

private[waike] final class Wayland private (
    c: ClientConnection[IO],
    socket: Readiness,
    globals: Globals,
    outputs: Outputs,
    input: Option[Input],
    idle: Idle,
    session: Session,
    pictures: WallpaperImages,
    capture: Option[WindowCapture],
    platform: Platform,
) {
  private val handler =
    globals.events
      .orElse(idle.events)
      .orElse(outputs.events)
      .orElse(capture.fold(Handler.empty[IO])(_.events))
      .orElse(input.fold(Handler.empty[IO])(_.events))

  private def waitForEvents(deadline: Long): IO[Unit] = c.defaultQueue.prepareRead.use {
    case None => IO.unit
    case Some(reservation) =>
      c.tryFlush.flatMap {
        case TryFlushResult.Err(error) => IO.raiseError(error)
        case result =>
          val other =
            if (result == TryFlushResult.WouldBlock)
              IO.race(socket.writable, session.await(deadline)).void
            else session.await(deadline)
          IO.race(socket.readable, input.fold(other)(_.waitOrPaste(other))).flatMap {
            case Left(_) => reservation.read
            case _ => IO.unit
          }
      }
  }

  def run: IO[Unit] = {
    val step = for {
      _ <- c.defaultQueue.dispatchPending(handler)
      _ <- outputs.sync
      _ <- session.drain
      _ <- idle.sync
      _ <- input.traverse_(_.tick)
      now <- IO(System.nanoTime())
      visible = outputs.monitors.toList
      loaded <- pictures.begin
      _ <- loaded.traverse_(path => IO(session.imageReady(path, now)))
      images = capture.fold(Map.empty[Long, waike.graphics.WindowImage])(_.images)
      _ <- IO(Screen.previewModules(session.model, visible.map(_.screen), now))
      _ <- visible.traverse_(_.draw(now, pictures, loaded, images))
      _ <- capture.traverse_(_.submit(visible.iterator.flatMap(_.previews).toVector, now))
      captureDeadline = capture.fold(Long.MaxValue)(_.deadline)
      imageDeadline <- pictures.submit(now)
      cleanupDeadline <- IO(platform.maintain(now, session.model))
      _ <- input.traverse_(_.sync)
      deadline = visible.foldLeft(input.fold(Long.MaxValue)(_.deadline))((d, m) =>
        d.min(m.deadline)
      )
      done = session.reloaded.isDefined
      _ <-
        if (done) IO.unit
        else waitForEvents(deadline.min(imageDeadline).min(cleanupDeadline).min(captureDeadline))
    } yield done
    step.iterateUntil(identity).void
  }
}

private[waike] object Wayland {
  def probe: IO[Set[String]] = {
    val registry = for {
      c <- ClientConnection.connect[IO]()
      reg <- c.display.getRegistry.managed
      g = new Globals(reg)
      _ <- Resource.eval(c.defaultQueue.roundtrip(g.events))
    } yield g.interfaces
    registry.use(IO.pure)
  }

  def open(session: Session, worker: scala.concurrent.ExecutionContext): Resource[IO, Wayland] =
    for {
      c <- ClientConnection.connect[IO]()
      fd <- Resource.eval(c.fd)
      socket <- Readiness.watch(fd)
      registry <- c.display.getRegistry.managed
      g = new Globals(registry)
      _ <- Resource.eval(c.defaultQueue.roundtrip(g.events))
      comp <- g.bind(WlCompositor, 6).managed
      layers <- g.bind(ZwlrLayerShellV1, 4).managed
      viewporter <- g.optional(WpViewporter).traverse(_.managed)
      scales <- (viewporter, g.optional(WpFractionalScaleManagerV1)).tupled.traverse { (vp, fs) =>
        fs.managed.map(vp -> _)
      }
      shm <- g.optional(WlShm, 2).traverse(_.managed)
      pixels <- g.optional(WpSinglePixelBufferManagerV1).traverse(_.managed)
      // A transparent shm pixel keeps the EGL surface panel-sized without single-pixel support.
      pixel = pixels
        .map(_.createU32RgbaBuffer(0, 0, 0, 0).managed)
        .orElse(shm.map(SharedBuffer.transparent))
      tree <- (g.optional(WlSubcompositor), pixel, viewporter).tupled.traverse {
        (sub, buffer, vp) => sub.managed.map(LayerRoot.Support(_, buffer, vp))
      }
      address <- Resource.eval(c.display.unsafeAddress)
      device <- Device.open(address)
      theme = session.model.settings.theme
      pictures <- WallpaperImages.open(session.wake, worker)
      graphics <- Graphics.create(theme.font, theme.mono, Some(pictures))
      platform = Platform(comp, layers, scales, tree, device, graphics)
      outputs <- Outputs.open(g, platform, session)
      input <- g.optional(WlSeat, 7).traverse(factory => Input.open(factory, g, outputs, session))
      idle <- Idle.open(g, input.map(_.seat), session)
      capture <- WindowCapture.open(g, shm) { id =>
        outputs.monitors.foreach(_.workspaceMap.imageChanged(id))
      }
    } yield new Wayland(c, socket, g, outputs, input, idle, session, pictures, capture, platform)
}
