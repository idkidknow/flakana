package imgv

import cats.effect.{IO, Resource}
import cats.effect.std.NonEmptyHotswap
import cats.syntax.all.*
import fs2.Stream
import scala.concurrent.ExecutionContext
import scala.concurrent.duration.*
import wayland4s.cats.client.*
import wayland4s.cats.client.protocol.*
import wayland4s.egl.cats.EglWindow
import wayland4s.protocols.cats.client.wp.cursor_shape.v1.*
import wayland4s.protocols.cats.client.wp.fractional_scale.v1.*
import wayland4s.protocols.cats.client.wp.viewporter.*
import wayland4s.protocols.cats.client.wlr.layer_shell.v1.*
import wayland4s.protocols.cats.client.xdg.decoration.v1.*
import wayland4s.protocols.cats.client.xdg.shell.*

private type W[I] = Proxy[IO, I]

private final class Globals(registry: W[WlRegistry]) {
  private var globals = List.empty[WlRegistry.Event.Global]
  val events = registry.events.handle {
    case g: WlRegistry.Event.Global => IO { globals = g :: globals }
    case WlRegistry.Event.GlobalRemove(id) =>
      IO { globals = globals.filterNot(_.name == id) }
  }

  def optional[I](
      api: Interface[I],
      version: Int = 1,
  ): Option[Creation[IO, I]] =
    globals
      .find(_.interface == api.name)
      .map(g => registry.bind(g.name, api, g.version.min(version)))

  def bind[I](api: Interface[I], version: Int = 1): Creation[IO, I] =
    optional(api, version).getOrElse(
      sys.error(s"compositor does not advertise ${api.name}")
    )
}

private final class Window(
    c: ClientConnection[IO],
    compositor: W[WlCompositor],
    surface: W[WlSurface],
    top: Option[W[XdgToplevel]],
    viewport: Option[W[WpViewport]],
    viewer: Viewer,
    input: Input,
    frames: NonEmptyHotswap[IO, Option[W[WlCallback]]],
) {
  private val view = viewer.view
  private val inertia = input.controls.inertia
  private var framePending = false
  private var width = 900
  private var height = 600
  private var pendingWidth = 0
  private var pendingHeight = 0
  private var configured = false
  private var resized = true
  private var lastRegion = Option.empty[Box]

  private def size(w: Int, h: Int): Unit = {
    inertia.stop()
    if (w > 0) width = w
    if (h > 0) height = h
    view.configure(width, height, top.isEmpty)
    configured = true
    resized = true
    viewer.dirty = true
  }

  private def scale(factor: Double): Unit = {
    view.pixelRatio = clamp(factor, 0.5, 8)
    resized = true
    viewer.dirty = true
  }

  private val shell = XdgWmBase
    .events[IO]
    .collect { case (wm, XdgWmBase.Event.Ping(serial)) =>
      wm.pong(serial)
    }
    .orElse(XdgToplevel.events[IO].collect {
      case (_, XdgToplevel.Event.Close()) => IO { viewer.exit = true }
      case (_, XdgToplevel.Event.Configure(w, h, _)) =>
        IO {
          pendingWidth = w
          pendingHeight = h
        }
    })
    .orElse(XdgSurface.events[IO].collect {
      case (xdg, XdgSurface.Event.Configure(serial)) =>
        xdg.ackConfigure(serial) *> IO(size(pendingWidth, pendingHeight))
    })
    .orElse(ZwlrLayerSurfaceV1.events[IO].collect {
      case (_, ZwlrLayerSurfaceV1.Event.Closed()) => IO { viewer.exit = true }
      case (layer, ZwlrLayerSurfaceV1.Event.Configure(serial, w, h)) =>
        layer.ackConfigure(serial) *> IO(size(w, h))
    })

  private val scaling = WpFractionalScaleV1
    .events[IO]
    .collect { case (_, WpFractionalScaleV1.Event.PreferredScale(value)) =>
      IO(scale(value / 120.0))
    }
    .orElse(surface.events.collect {
      case WlSurface.Event.PreferredBufferScale(factor) if viewport.isEmpty =>
        IO(scale(factor))
    })
  private val frameEvents =
    WlCallback.events[IO].collect { case (_, WlCallback.Event.Done(_)) =>
      IO {
        framePending = false
        if (inertia.tick(System.nanoTime())) viewer.dirty = true
      } *> frames.clear
    }
  private val handler =
    shell.orElse(scaling).orElse(frameEvents).orElse(input.events)
  private def px(n: Int) = (n * view.pixelRatio).round.toInt.max(1)

  def initialize: IO[Unit] =
    surface.commit *> c.defaultQueue
      .dispatch(handler)
      .untilM_(IO(configured || viewer.exit))

  // The layer covers one output. A clipped input region keeps the transparent
  // area click-through and gives drags stable output-local coordinates.
  private def region: IO[Unit] = {
    val box = view.window
    if (!view.layer || lastRegion.contains(box)) IO.unit
    else
      compositor.createRegion.managed.use { region =>
        region.add(
          box.x.round.toInt,
          box.y.round.toInt,
          box.w.round.toInt,
          box.h.round.toInt,
        ) *>
          surface.setInputRegion(Some(region)) *> IO { lastRegion = Some(box) }
      }
  }

  private def draw(egl: EglWindow[IO], renderer: Renderer): IO[Unit] =
    IO.defer {
      val w = px(width)
      val h = px(height)
      val resize =
        if (!resized) IO.unit
        else {
          resized = false
          val destination = viewport match {
            case Some(v) => v.setDestination(width, height)
            case None =>
              surface.version.flatMap(v =>
                if (v >= 3) surface.setBufferScale(view.pixelRatio.toInt)
                else IO.unit
              )
          }
          destination *> egl.resize(w, h)
        }
      val title =
        if (!viewer.titleChanged) IO.unit
        else {
          viewer.titleChanged = false
          top.traverse_(_.setTitle(viewer.title))
        }
      val requestFrame =
        if (framePending || !inertia.active) IO.unit
        else
          frames.swap(surface.frame.managed.map(Some(_))) *> IO {
            framePending = true
          }
      resize *> title *> region *> requestFrame *> IO {
        renderer.draw(viewer, input.controls, w, h)
        viewer.dirty = false
      }
    }

  private def waitForInput: IO[Unit] = IO.defer {
    val clock = viewer.playback
    if (!clock.playing) c.readOnce
    else {
      val remaining = clock.deadline - System.nanoTime()
      if (remaining <= 0) IO.unit
      else c.readOnce.timeoutTo(remaining.nanos, IO.unit)
    }
  }

  def run(graphics: ExecutionContext): IO[Unit] = {
    val display = for {
      egl <- EglWindow.create(surface, px(width), px(height))
      d <- Resource.eval(c.display.unsafeAddress)
      win <- Resource.eval(egl.unsafeAddress)
      renderer <- Context.open(d, win)
    } yield (egl, renderer)

    display
      .use { (egl, renderer) =>
        val step = c.defaultQueue.dispatchPending(handler) *> IO.defer {
          if (viewer.exit || viewer.switch) IO.pure(false)
          else {
            if (viewer.playback.tick(System.nanoTime())) viewer.dirty = true
            val paint = if (viewer.dirty) draw(egl, renderer) else IO.unit
            (paint *> waitForInput).as(true)
          }
        }
        Stream.repeatEval(step).takeWhile(identity).compile.drain
      }
      .evalOn(graphics)
  }
}

private object Window {
  private def normal(g: Globals, surface: W[WlSurface], viewer: Viewer) = for {
    wm <- g.bind(XdgWmBase).managed
    xdg <- wm.getXdgSurface(surface).managed
    top <- xdg.getToplevel.managed
    _ <- g.optional(ZxdgDecorationManagerV1).traverse_ { factory =>
      for {
        manager <- factory.managed
        decoration <- manager.getToplevelDecoration(top).managed
        _ <- Resource.eval(
          decoration.setMode(ZxdgToplevelDecorationV1.Mode.ClientSide)
        )
      } yield ()
    }
    _ <- Resource.eval(
      top.setAppId("imgv") *> top.setTitle(viewer.title) *> top.setMinSize(
        220,
        160,
      )
    )
  } yield Option(top)

  private def floating(g: Globals, surface: W[WlSurface]) = {
    import ZwlrLayerSurfaceV1.{Anchor, KeyboardInteractivity}
    for {
      manager <- g.bind(ZwlrLayerShellV1, 4).managed
      layer <- manager
        .getLayerSurface(surface, None, ZwlrLayerShellV1.Layer.Overlay, "imgv")
        .managed
      version <- Resource.eval(layer.version)
      focus =
        if (version >= 4) KeyboardInteractivity.OnDemand
        else KeyboardInteractivity.Exclusive
      _ <- Resource.eval(
        layer.setAnchor(
          Anchor.Top | Anchor.Left | Anchor.Right | Anchor.Bottom
        ) *>
          layer.setSize(0, 0) *> layer.setExclusiveZone(-1) *> layer
            .setKeyboardInteractivity(focus)
      )
    } yield Option.empty[W[XdgToplevel]]
  }

  def open(viewer: Viewer, layer: Boolean): Resource[IO, Window] = for {
    c <- ClientConnection.connect[IO]()
    registry <- c.display.getRegistry.managed
    g = new Globals(registry)
    _ <- Resource.eval(c.defaultQueue.roundtrip(g.events))
    comp <- g.bind(WlCompositor, 6).managed
    surface <- comp.createSurface.managed
    _ <- Resource.eval(IO {
      viewer.canLayer = g.optional(ZwlrLayerShellV1).isDefined
      viewer.switch = false
      viewer.view.pixelRatio = 1
    })
    top <-
      if (layer && viewer.canLayer) floating(g, surface)
      else normal(g, surface, viewer)
    viewport <- (
      g.optional(WpViewporter),
      g.optional(WpFractionalScaleManagerV1),
    ).tupled.traverse { (vp, scale) =>
      for {
        manager <- vp.managed
        fractions <- scale.managed
        dest <- manager.getViewport(surface).managed
        _ <- fractions.getFractionalScale(surface).managed
      } yield dest
    }
    input <- Input.open(g, viewer)
    frames <- NonEmptyHotswap.empty[IO, W[WlCallback]]
    window = new Window(c, comp, surface, top, viewport, viewer, input, frames)
    _ <- Resource.eval(window.initialize)
  } yield window
}

private final class Input(
    xkb: Keyboard,
    viewer: Viewer,
    cursor: Option[W[WpCursorShapeManagerV1]],
    keyboard: NonEmptyHotswap[IO, Option[W[WlKeyboard]]],
    pointer: NonEmptyHotswap[IO, Option[Option[W[WpCursorShapeDeviceV1]]]],
) {
  val controls = new Controls(viewer)
  private var hasKeyboard = false
  private var hasPointer = false
  private val devices =
    WlSeat.events[IO].collect { case (seat, WlSeat.Event.Capabilities(caps)) =>
      IO.defer {
        val k = caps.contains(WlSeat.Capability.Keyboard)
        val p = caps.contains(WlSeat.Capability.Pointer)
        val keys =
          if (hasKeyboard == k) IO.unit
          else if (k) keyboard.swap(seat.getKeyboard.managed.map(Some(_))).void
          else keyboard.clear
        val mouse =
          if (hasPointer == p) IO.unit
          else if (p)
            pointer
              .swap(seat.getPointer.managed.flatMap { ptr =>
                cursor.traverse(_.getPointer(ptr).managed).map(Some(_))
              })
              .void
          else pointer.clear *> IO(controls.leave())
        hasKeyboard = k
        hasPointer = p
        keys *> mouse
      }
    }

  private val keys = WlKeyboard.events[IO].collect {
    case (_, WlKeyboard.Event.Keymap(WlKeyboard.KeymapFormat.XkbV1, fd, len)) =>
      fd.use(xkb.keymap(_, len))
    case (_, WlKeyboard.Event.Key(_, _, key, WlKeyboard.KeyState.Pressed)) =>
      IO(controls.inertia.stop()) *> viewer.key(xkb.symbol(key))
    case (_, WlKeyboard.Event.Modifiers(_, down, latched, locked, group)) =>
      IO { controls.superDown = xkb.modifiers(down, latched, locked, group) }
    case (_, WlKeyboard.Event.Leave(_, _)) => IO { controls.superDown = false }
  }

  private val mouse = WlPointer.events[IO].collect {
    case (_, WlPointer.Event.Enter(serial, _, x, y)) =>
      IO(controls.motion(Point(x.toDouble, y.toDouble))) *>
        pointer.get.use(
          _.flatten
            .traverse_(_.setShape(serial, WpCursorShapeDeviceV1.Shape.Default))
        )
    case (_, WlPointer.Event.Leave(_, _)) => IO(controls.leave())
    case (_, WlPointer.Event.Motion(ms, x, y)) =>
      IO(controls.motion(Point(x.toDouble, y.toDouble), ms))
    case (_, WlPointer.Event.Button(_, time, code, state)) =>
      IO(controls.button(code, state == WlPointer.ButtonState.Pressed, time))
    case (_, WlPointer.Event.Axis(_, WlPointer.Axis.VerticalScroll, delta)) =>
      IO(controls.wheel(delta.toDouble))
  }
  val events = devices.orElse(keys).orElse(mouse)
}

private object Input {
  def open(g: Globals, viewer: Viewer) = for {
    _ <- g.bind(WlSeat, 7).managed
    cursor <- g.optional(WpCursorShapeManagerV1).traverse(_.managed)
    xkb <- Keyboard.open
    keyboard <- NonEmptyHotswap.empty[IO, W[WlKeyboard]]
    pointer <- NonEmptyHotswap.empty[IO, Option[W[WpCursorShapeDeviceV1]]]
  } yield new Input(xkb, viewer, cursor, keyboard, pointer)
}
