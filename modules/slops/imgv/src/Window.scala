package imgv

import cats.effect.{IO, Resource}
import cats.effect.std.{NonEmptyHotswap, Supervisor}
import cats.syntax.all.*
import fs2.Stream
import scala.concurrent.duration.*
import wayland4s.cats.client.*
import wayland4s.cats.client.protocol.*
import wayland4s.core.client.ObjectRef
import wayland4s.egl.cats.EglWindow
import wayland4s.protocols.cats.client.wp.cursor_shape.v1.*
import wayland4s.protocols.cats.client.wp.fractional_scale.v1.*
import wayland4s.protocols.cats.client.wp.viewporter.*
import wayland4s.protocols.cats.client.wlr.layer_shell.v1.*
import wayland4s.protocols.cats.client.xdg.decoration.v1.*
import wayland4s.protocols.cats.client.xdg.shell.*
import wayland4s.protocols.cats.client.xdg.output.v1.*

private type W[I] = Proxy[IO, I]

private final class Globals(registry: W[WlRegistry]) {
  private var globals = List.empty[WlRegistry.Event.Global]
  val events = registry.events.handle {
    case g: WlRegistry.Event.Global => IO { globals = g :: globals }
    case WlRegistry.Event.GlobalRemove(id) =>
      IO { globals = globals.filterNot(_.name == id) }
  }

  def outputs = globals.reverse.filter(_.interface == WlOutput.name).map { g =>
    (g.name, registry.bind(g.name, WlOutput, g.version.min(4)))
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

private final class Output(
    val id: Int,
    val proxy: W[WlOutput],
    val logical: Option[W[ZxdgOutputV1]],
) {
  var name = s"Display $id"
  var origin = Option.empty[Point]
  var size = Option.empty[Size]
  var mode = Option.empty[Size]
  var scale = 1
  var rotated = false
  private def pixels =
    mode.map(m => if (rotated) Size(m.height, m.width) else m)
  def dimensions: Option[Size] = size.orElse(
    pixels.map(m => Size(m.width / scale, m.height / scale))
  )
  def pixelRatio: Double = (pixels, size) match {
    case (Some(p), Some(s)) if s.width > 0 =>
      (120.0 * p.width / s.width).round / 120.0
    case _ => scale.toDouble
  }
  def monitor = Monitor(
    id,
    name,
    (origin, size).mapN { (p, s) =>
      Box(p.x, p.y, s.width, s.height)
    },
  )
}

private final case class Role(
    normal: Option[(W[XdgSurface], W[XdgToplevel])] = None,
    layer: Option[W[ZwlrLayerSurfaceV1]] = None,
)

// A layer surface is bound to one output for its lifetime.
private final class Target(
    val surface: W[WlSurface],
    val role: Role,
    val viewport: Option[W[WpViewport]],
    val fractional: Option[W[WpFractionalScaleV1]],
    var output: Option[Int],
    var width: Int,
    var height: Int,
) {
  var configured = false
  var resized = true
  var ratio = 1.0
  var scaleKnown = false
  var pendingWidth = 0
  var pendingHeight = 0
  private var lastRegion = Option.empty[Seq[Box]]
  def px(n: Int) = (n * ratio).round.toInt.max(1)

  def bind(context: Context) = for {
    egl <- EglWindow.create(surface, px(width), px(height))
    win <- Resource.eval(egl.unsafeAddress)
    renderer <- context.bind(win)
  } yield (egl, renderer)

  def resize(egl: EglWindow[IO], pad: Int): IO[Unit] = {
    val sw = width + 2 * pad
    val sh = height + 2 * pad
    val destination = viewport match {
      case Some(v) => v.setDestination(sw, sh)
      case None =>
        surface.version.flatMap(v =>
          if (v >= 3) surface.setBufferScale(ratio.toInt)
          else IO.unit
        )
    }
    val geometry = role.normal.traverse_ { (xdg, _) =>
      xdg.setWindowGeometry(pad, pad, width, height)
    }
    geometry *> destination *> egl.resize(px(sw), px(sh)) *> IO {
      resized = false
    }
  }

  def region(compositor: W[WlCompositor], areas: Box*): IO[Unit] =
    if (lastRegion.contains(areas)) IO.unit
    else
      compositor.createRegion.managed.use { region =>
        val add = areas.traverse_ { area =>
          region.add(
            area.x.round.toInt,
            area.y.round.toInt,
            area.w.round.toInt,
            area.h.round.toInt,
          )
        }
        add *> surface.setInputRegion(Some(region)) *> IO {
          lastRegion = Some(areas)
        }
      }

  def hide(
      compositor: W[WlCompositor],
      egl: EglWindow[IO],
      renderer: Renderer,
  ): IO[Unit] = {
    val shrink = if (viewport.nonEmpty) egl.resize(1, 1) else IO.unit
    region(compositor) *> shrink *> IO(renderer.clear())
  }

  // Before layer-shell v4 a hidden layer can retain an exclusive keyboard grab.
  def legacyFocus(visible: Boolean): IO[Unit] = role.layer.traverse_ { layer =>
    import ZwlrLayerSurfaceV1.KeyboardInteractivity
    layer.version.flatMap { version =>
      if (version >= 4) IO.unit
      else
        layer.setKeyboardInteractivity(
          if (visible) KeyboardInteractivity.Exclusive
          else KeyboardInteractivity.None
        )
    }
  }
}

private final class Window(
    c: ClientConnection[IO],
    g: Globals,
    compositor: W[WlCompositor],
    outputs: List[Output],
    viewer: Viewer,
    input: Input,
    frames: NonEmptyHotswap[IO, Option[W[WlCallback]]],
    context: Context,
    clipboard: Clipboard,
    private var active: Target,
    private var sizeToImage: Boolean,
) {
  private val view = viewer.view
  private val inertia = input.controls.inertia
  private var framePending = false
  private var layers = List(active)
  private var child = Option.empty[Target]
  private var bounds = Option.empty[Size]
  private var fitted = Option.empty[(Size, Option[Int], Double)]
  private def targets = child.toList ::: layers

  private def configure(t: Target, w: Int, h: Int): Unit = {
    if (w > 0) t.width = w
    if (h > 0) t.height = h
    t.configured = true
    t.resized = true
    if (t == active) {
      inertia.stop()
      val floating = t.role.layer.isDefined
      view.configure(
        t.width,
        t.height,
        floating,
        viewer.settings.style(floating),
      )
      if (floating)
        viewer.transfer
          .filter(move => t.output.contains(move.monitor.id))
          .foreach { move =>
            val origin = move.origin.getOrElse(
              Point(
                (t.width - view.window.w) / 2,
                (t.height - view.window.h) / 2,
              )
            )
            view.move(origin - view.window.origin)
            viewer.transfer = None
          }
    }
    viewer.dirty = true
  }

  private def scale(t: Target, factor: Double): IO[Unit] = IO {
    t.ratio = clamp(factor, 0.5, 8)
    t.scaleKnown = true
    if (t == active) view.pixelRatio = t.ratio
    t.resized = true
    viewer.dirty = true
  }

  private val shell = XdgWmBase
    .events[IO]
    .collect { case (wm, XdgWmBase.Event.Ping(serial)) =>
      wm.pong(serial)
    }
    .orElse(XdgToplevel.events[IO].collect {
      case (top, XdgToplevel.Event.ConfigureBounds(w, h))
          if active.role.normal.exists(_._2 == top) =>
        IO { bounds = Option.when(w > 0 && h > 0)(Size(w, h)) }
      case (top, XdgToplevel.Event.Close()) =>
        IO {
          if (child.exists(_.role.normal.exists(_._2 == top)))
            input.dialog.foreach(_.close())
          else if (active.role.normal.exists(_._2 == top)) viewer.exit = true
        }
      case (top, XdgToplevel.Event.Configure(w, h, _)) =>
        IO {
          targets.find(_.role.normal.exists(_._2 == top)).foreach { t =>
            if (
              t == active && (w > 0 || h > 0) &&
              (!t.configured || w != t.width || h != t.height)
            )
              sizeToImage = false
            t.pendingWidth = w
            t.pendingHeight = h
          }
        }
    })
    .orElse(XdgSurface.events[IO].collect {
      case (xdg, XdgSurface.Event.Configure(serial)) =>
        targets.find(_.role.normal.exists(_._1 == xdg)).traverse_ { t =>
          xdg.ackConfigure(serial) *> IO(
            configure(t, t.pendingWidth, t.pendingHeight)
          )
        }
    })
    .orElse(ZwlrLayerSurfaceV1.events[IO].collect {
      case (_, ZwlrLayerSurfaceV1.Event.Closed()) =>
        IO { viewer.reconnect = true }
      case (layer, ZwlrLayerSurfaceV1.Event.Configure(serial, w, h)) =>
        layers.find(_.role.layer.contains(layer)).traverse_ { t =>
          layer.ackConfigure(serial) *> IO(configure(t, w, h))
        }
    })

  private val scaling = WpFractionalScaleV1
    .events[IO]
    .collect { case (proxy, WpFractionalScaleV1.Event.PreferredScale(value)) =>
      targets
        .find(_.fractional.contains(proxy))
        .traverse_(scale(_, value / 120.0))
    }
    .orElse(WlSurface.events[IO].collect {
      case (s, WlSurface.Event.PreferredBufferScale(factor)) =>
        targets
          .find(t => t.surface == s && t.viewport.isEmpty)
          .traverse_(scale(_, factor))
    })
  private val frameEvents =
    WlCallback.events[IO].collect { case (_, WlCallback.Event.Done(_)) =>
      IO {
        framePending = false
        if (inertia.tick(System.nanoTime())) viewer.dirty = true
      } *> frames.clear
    }
  private def updateOutput(change: => Unit): IO[Unit] = IO {
    change
    viewer.monitors = outputs.map(_.monitor)
    viewer.dirty = true
  }

  private val displays = WlOutput
    .events[IO]
    .collect { case (proxy, event) =>
      outputs.find(_.proxy == proxy).traverse_ { o =>
        updateOutput {
          event match {
            case WlOutput.Event.Name(name) => o.name = name
            case WlOutput.Event.Mode(flags, w, h, _)
                if flags.contains(WlOutput.Mode.Current) =>
              o.mode = Some(Size(w, h))
            case WlOutput.Event.Scale(factor) => o.scale = factor.max(1)
            case WlOutput.Event.Geometry(_, _, _, _, _, _, _, transform) =>
              import WlOutput.Transform.*
              o.rotated = transform == _90 || transform == _270 ||
                transform == Flipped90 || transform == Flipped270
            case _ => ()
          }
        }
      }
    }
    .orElse(ZxdgOutputV1.events[IO].collect { case (proxy, event) =>
      outputs.find(_.logical.contains(proxy)).traverse_ { o =>
        updateOutput {
          event match {
            case ZxdgOutputV1.Event.Name(name) => o.name = name
            case ZxdgOutputV1.Event.LogicalPosition(x, y) =>
              o.origin = Some(Point(x, y))
            case ZxdgOutputV1.Event.LogicalSize(w, h) =>
              o.size = Some(Size(w, h))
            case _ => ()
          }
        }
      }
    })
    .orElse(WlSurface.events[IO].collect {
      case (s, WlSurface.Event.Enter(ObjectRef.Known(proxy)))
          if s == active.surface =>
        IO {
          active.output = outputs.find(_.proxy == proxy).map(_.id)
          if (view.layer) viewer.output = active.output
          if (sizeToImage) viewer.dirty = true
        }
    })
    .orElse(WlRegistry.events[IO].collect {
      case (_, g: WlRegistry.Event.Global)
          if active.role.layer.isDefined && g.interface == WlOutput.name =>
        IO { viewer.reconnect = true }
      case (_, WlRegistry.Event.GlobalRemove(id))
          if active.role.layer.isDefined && outputs.exists(_.id == id) =>
        IO { viewer.reconnect = true }
    })

  private val handler =
    shell
      .orElse(scaling)
      .orElse(displays)
      .orElse(frameEvents)
      .orElse(input.events)
  private def initialize(t: Target): IO[Unit] =
    if (t.configured) IO(configure(t, t.width, t.height))
    else
      t.surface.commit *> c.defaultQueue
        .dispatch(handler)
        .untilM_(IO(t.configured || viewer.exit || viewer.reconnect))

  private def applyInitialSize(): Unit = {
    val t = active
    val style = viewer.style
    val output = outputs.find(o => t.output.contains(o.id))
    if (!t.scaleKnown) {
      val ratios = output
        .fold(outputs)(List(_))
        .map { o =>
          if (t.viewport.isDefined) o.pixelRatio else o.scale.toDouble
        }
        .distinct
      if (ratios.size == 1) {
        t.ratio = clamp(ratios.head, 0.5, 8)
        view.pixelRatio = t.ratio
      }
    }
    if (view.layer) {
      view.centerLayer(view.initialSize(Size(t.width, t.height), style))
    } else {
      val limit = bounds
        .orElse(output.orElse(outputs.headOption).flatMap(_.dimensions))
        .getOrElse(View.default)
      val size = view.initialSize(limit, style)
      val w = size.width + 2 * style.border
      val h = size.height + 2 * style.border
      if (w != t.width || h != t.height) configure(t, w, h)
    }
  }

  private def draw(egl: EglWindow[IO], renderer: Renderer): IO[Unit] =
    viewer.pollLoading *> IO.defer {
      val t = active
      if (view.layer && input.controls.dragging) sizeToImage = false
      if (sizeToImage) viewer.imageSize.foreach { size =>
        if (!fitted.contains((size, t.output, t.ratio))) {
          applyInitialSize()
          fitted = Some((size, t.output, t.ratio))
        }
        // The first wl_surface.enter can arrive after the first frame and scale event.
        sizeToImage = viewer.loading || (t.output.isEmpty && outputs.nonEmpty)
      }
      val pad = if (view.layer) 0 else viewer.style.padding
      val resize = if (t.resized) t.resize(egl, pad) else IO.unit
      val title =
        if (!viewer.titleChanged) IO.unit
        else {
          viewer.titleChanged = false
          t.role.normal.traverse_(_._2.setTitle(viewer.title))
        }
      val requestFrame =
        if (framePending || !inertia.active) IO.unit
        else
          frames.swap(t.surface.frame.managed.map(Some(_))) *> IO {
            framePending = true
          }
      val overlay = input.dialog.filter(_ => view.layer)
      val image = view.window.expand(viewer.style.border)
      val regions =
        image :: overlay.toList.map(_.place(t.width, t.height, true))
      resize *> title *> t.region(compositor, regions*) *>
        requestFrame *> IO {
          renderer.draw(
            viewer,
            input.controls,
            t.px(t.width + 2 * pad),
            t.px(t.height + 2 * pad),
            overlay,
          )
          viewer.dirty = false
        } *> viewer.presented
    }

  private def waitForInput: IO[Unit] = IO.defer {
    val deadline = viewer.deadline
    if (deadline == Long.MaxValue) c.readOnce
    else {
      val remaining = deadline - System.nanoTime()
      if (remaining <= 0) IO.unit
      else c.readOnce.timeoutTo(remaining.nanos, IO.unit)
    }
  }

  private def openDialog(
      panel: DialogPanel,
      parent: EglWindow[IO],
      renderer: Renderer,
  ): IO[Unit] = {
    def show(t: Target, egl: EglWindow[IO], r: Renderer): IO[Unit] = {
      val step = c.defaultQueue.dispatchPending(handler) *> IO.defer {
        if (panel.closed || viewer.exit || viewer.reconnect) IO.pure(false)
        else {
          val paint =
            if (!viewer.dirty) IO.unit
            else {
              val area = panel.place(t.width, t.height, false)
              val resize = if (t.resized) t.resize(egl, 0) else IO.unit
              resize *> t.region(compositor, area) *> IO {
                r.dialog(panel, t.ratio, t.px(t.width), t.px(t.height))
                viewer.dirty = false
              }
            }
          (paint *> c.readOnce).as(true)
        }
      }
      Stream.repeatEval(step).takeWhile(identity).compile.drain
    }

    input.controls.dismiss()
    inertia.stop()
    input.dialog = Some(panel)
    viewer.dirty = true
    if (view.layer) {
      panel.place(active.width, active.height, true)
      panel.motion(input.controls.mouse)
      IO.unit
    } else {
      val run = draw(parent, renderer) *> Window
        .target(
          g,
          compositor,
          None,
          false,
          panel.title + " — imgv",
          panel.preferredWidth,
          panel.preferredHeight,
          dialog = true,
        )
        .use { t =>
          val top = t.role.normal.get._2
          child = Some(t)
          viewer.dirty = true
          input.child = Some((t.surface, top))
          top.setParent(active.role.normal.map(_._2)) *> initialize(t) *> IO
            .defer {
              if (viewer.exit || viewer.reconnect) IO.unit
              else t.bind(context).use((egl, r) => show(t, egl, r))
            }
        }
      run.guarantee(IO(finishDialog()))
    }
  }

  private def finishDialog(): Unit = {
    child = None
    input.dialog = None
    input.child = None
    viewer.dialog = None
    configure(active, active.width, active.height)
  }

  private def play(egl: EglWindow[IO], renderer: Renderer): IO[Unit] = {
    val step = c.defaultQueue.dispatchPending(handler) *> IO.defer {
      if (
        viewer.exit || viewer.switch || viewer.reconnect || viewer.transfer.nonEmpty
      )
        IO.pure(false)
      else
        viewer.dialog match {
          case Some(d) if input.dialog.isEmpty =>
            IO.blocking(DialogPanel.create(viewer, d))
              .flatMap(openDialog(_, egl, renderer))
              .as(true)
          case _ =>
            if (input.dialog.exists(_.closed)) finishDialog()
            viewer.tick(System.nanoTime())
            val paint = if (viewer.dirty) draw(egl, renderer) else IO.unit
            (paint *> clipboard.waitForInput(viewer, waitForInput)).as(true)
        }
    }
    Stream.repeatEval(step).takeWhile(identity).compile.drain *> IO.defer {
      if (viewer.transfer.isEmpty || viewer.exit || viewer.reconnect) IO.unit
      else {
        input.controls.dismiss()
        input.controls.leave()
        framePending = false
        frames.clear *> active.legacyFocus(false) *>
          active.hide(compositor, egl, renderer)
      }
    }
  }

  // Mapping during a drag can steal focus. Map at startup before enabling OnDemand.
  private def prepare(t: Target): IO[Unit] = {
    import ZwlrLayerSurfaceV1.KeyboardInteractivity
    val layer = t.role.layer.get
    layer.setKeyboardInteractivity(KeyboardInteractivity.None) *>
      initialize(t) *> IO.defer {
        if (viewer.exit || viewer.reconnect) IO.unit
        else
          t.bind(context).use { (egl, renderer) =>
            t.resize(egl, 0) *> t.hide(compositor, egl, renderer)
          } *> layer.version.flatMap { v =>
            if (v < 4) IO.unit
            else
              layer.setKeyboardInteractivity(
                KeyboardInteractivity.OnDemand
              ) *> t.surface.commit
          }
      }
  }

  private def display: IO[Unit] = IO.defer {
    if (viewer.exit || viewer.reconnect) IO.unit
    else {
      if (active.role.layer.nonEmpty) viewer.output = active.output
      view.pixelRatio = active.ratio
      configure(active, active.width, active.height)
      active.legacyFocus(true) *> active.bind(context).use(play) *> IO.defer {
        viewer.transfer.traverse_ { request =>
          layers.find(_.output.contains(request.monitor.id)) match {
            case Some(target) =>
              active = target
              display
            case None => IO { viewer.reconnect = true }
          }
        }
      }
    }
  }

  def run: IO[Unit] = initialize(active) *> IO.defer {
    if (viewer.exit || viewer.reconnect) IO.unit
    else if (!view.layer || outputs.size < 2) display
    else {
      // wl_surface.enter identifies the initial output only after the first buffer.
      val discover =
        if (active.output.nonEmpty) IO.unit
        else
          active.bind(context).use { (egl, renderer) =>
            draw(egl, renderer) *> c.defaultQueue.roundtrip(handler)
          }
      discover *> IO.defer {
        val others = outputs.filterNot(o => active.output.contains(o.id))
        others
          .traverse(o =>
            Window.target(g, compositor, Some(o), true, viewer.title)
          )
          .use { targets =>
            layers = active :: targets
            targets.traverse_(prepare) *> display
          }
      }
    }
  }
}
private object Window {
  private def normal(
      g: Globals,
      surface: W[WlSurface],
      title: String,
      dialog: Boolean,
  ) = for {
    wm <- g.bind(XdgWmBase, 4).managed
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
      top.setAppId("imgv") *> top.setTitle(title) *> top.setMinSize(
        if (dialog) 460 else View.minimum.width,
        if (dialog) 320 else View.minimum.height,
      )
    )
  } yield Role(normal = Some((xdg, top)))

  private def floating(
      g: Globals,
      surface: W[WlSurface],
      output: Option[W[WlOutput]],
  ) = {
    import ZwlrLayerSurfaceV1.{Anchor, KeyboardInteractivity}
    for {
      manager <- g.bind(ZwlrLayerShellV1, 4).managed
      layer <- manager
        .getLayerSurface(
          surface,
          output,
          ZwlrLayerShellV1.Layer.Overlay,
          "imgv",
        )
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
    } yield Role(layer = Some(layer))
  }

  private def target(
      g: Globals,
      comp: W[WlCompositor],
      chosen: Option[Output],
      floatingMode: Boolean,
      title: String,
      width: Int = View.default.width,
      height: Int = View.default.height,
      dialog: Boolean = false,
  ) = for {
    surface <- comp.createSurface.managed
    role <-
      if (floatingMode) floating(g, surface, chosen.map(_.proxy))
      else normal(g, surface, title, dialog)
    viewport <- (
      g.optional(WpViewporter),
      g.optional(WpFractionalScaleManagerV1),
    ).tupled.traverse { (vp, scale) =>
      for {
        manager <- vp.managed
        fractions <- scale.managed
        dest <- manager.getViewport(surface).managed
        frac <- fractions.getFractionalScale(surface).managed
      } yield (dest, frac)
    }
  } yield new Target(
    surface,
    role,
    viewport.map(_._1),
    viewport.map(_._2),
    chosen.map(_.id),
    width,
    height,
  )

  def open(
      viewer: Viewer,
      layer: Boolean,
      sizeToImage: Boolean,
  ): Resource[IO, Window] = for {
    c <- ClientConnection.connect[IO]()
    registry <- c.display.getRegistry.managed
    g = new Globals(registry)
    _ <- Resource.eval(c.defaultQueue.roundtrip(g.events))
    comp <- g.bind(WlCompositor, 6).managed
    _ <- Resource.eval(IO {
      viewer.canLayer = g.optional(ZwlrLayerShellV1).isDefined
      viewer.switch = false
      viewer.reconnect = false
      viewer.view.pixelRatio = 1
    })
    floatingMode = layer && viewer.canLayer
    needOutputs = floatingMode || sizeToImage
    manager <- g
      .optional(ZxdgOutputManagerV1, 3)
      .filter(_ => needOutputs)
      .traverse(_.managed)
    outputs <- g.outputs.filter(_ => needOutputs).traverse { (id, factory) =>
      for {
        proxy <- factory.managed
        logical <- manager.traverse(_.getXdgOutput(proxy).managed)
      } yield new Output(id, proxy, logical)
    }
    requestedOutput = viewer.transfer.map(_.monitor.id).orElse(viewer.output)
    chosen = outputs.find(o => requestedOutput.contains(o.id))
    _ <- Resource.eval(IO {
      viewer.monitors = outputs.map(_.monitor)
      if (floatingMode) viewer.output = chosen.map(_.id)
      if (chosen.isEmpty) viewer.transfer = None
    })
    first <- target(g, comp, chosen, floatingMode, viewer.title)
    input <- Input.open(g, viewer)
    frames <- NonEmptyHotswap.empty[IO, W[WlCallback]]
    d <- Resource.eval(c.display.unsafeAddress)
    context <- Context.open(d)
    supervisor <- Supervisor[IO](await = true)
  } yield new Window(
    c,
    g,
    comp,
    outputs,
    viewer,
    input,
    frames,
    context,
    new Clipboard(supervisor),
    first,
    sizeToImage,
  )
}

private final class Input(
    seat: W[WlSeat],
    xkb: Keyboard,
    viewer: Viewer,
    cursor: Option[W[WpCursorShapeManagerV1]],
    keyboard: NonEmptyHotswap[IO, Option[W[WlKeyboard]]],
    pointer: NonEmptyHotswap[IO, Option[Option[W[WpCursorShapeDeviceV1]]]],
) {
  val controls = new Controls(viewer)
  var dialog = Option.empty[DialogPanel]
  var child = Option.empty[(W[WlSurface], W[XdgToplevel])]
  private var overChild = false
  // The view that started a drag owns it until release.
  private def overPanel(panel: DialogPanel): Boolean =
    if (child.isDefined) overChild
    else !controls.dragging && panel.captures(controls.mouse)

  private def imageInput =
    viewer.dialog.isEmpty || (viewer.view.layer && dialog.nonEmpty)

  private def motion(p: Point, ms: Int = 0): IO[Unit] = IO {
    if (dialog.isEmpty || viewer.view.layer) controls.motion(p, ms)
    dialog.foreach { panel =>
      if (overPanel(panel)) panel.motion(p)
      else if (panel.hovered) panel.leave()
    }
  }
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
      dialog match {
        case Some(panel) => panel.key(xkb.symbol(key), xkb.character(key))
        case None if viewer.dialog.isEmpty =>
          val code = xkb.symbol(key)
          if (code == 'c' && xkb.control) IO(controls.copyImage())
          else IO(controls.inertia.stop()) *> viewer.key(code)
        case _ => IO.unit
      }
    case (_, WlKeyboard.Event.Modifiers(_, down, latched, locked, group)) =>
      IO { controls.superDown = xkb.modifiers(down, latched, locked, group) }
    case (_, WlKeyboard.Event.Leave(_, _)) => IO { controls.superDown = false }
  }

  private val mouse = WlPointer.events[IO].collect {
    case (_, WlPointer.Event.Enter(serial, target, x, y)) =>
      IO { overChild = child.exists(p => target == ObjectRef.Known(p._1)) } *>
        motion(Point(x.toDouble, y.toDouble)) *>
        pointer.get.use(
          _.flatten
            .traverse_(_.setShape(serial, WpCursorShapeDeviceV1.Shape.Default))
        )
    case (_, WlPointer.Event.Leave(_, _)) =>
      IO {
        overChild = false
        dialog.foreach(_.leave())
        controls.leave()
      }
    case (_, WlPointer.Event.Motion(ms, x, y)) =>
      motion(Point(x.toDouble, y.toDouble), ms)
    case (_, WlPointer.Event.Button(serial, time, code, state)) =>
      val down = state == WlPointer.ButtonState.Pressed
      dialog match {
        case Some(panel) if overPanel(panel) =>
          if (code != 0x110) IO.unit
          else
            child match {
              case Some((_, top)) if down && panel.onHeader =>
                top.move(seat, serial)
              case _ => panel.button(down, time)
            }
        case _ if imageInput =>
          IO {
            controls.button(code, down, time)
            if (!down)
              dialog.filter(overPanel).foreach(_.motion(controls.mouse))
          }
        case _ => IO.unit
      }
    case (_, WlPointer.Event.Axis(_, WlPointer.Axis.VerticalScroll, delta)) =>
      IO {
        dialog match {
          case Some(panel) if overPanel(panel) => panel.wheel(delta.toDouble)
          case _ if imageInput => controls.wheel(delta.toDouble)
          case _ => ()
        }
      }
  }
  val events = devices.orElse(keys).orElse(mouse)
}

private object Input {
  def open(g: Globals, viewer: Viewer) = for {
    seat <- g.bind(WlSeat, 7).managed
    cursor <- g.optional(WpCursorShapeManagerV1).traverse(_.managed)
    xkb <- Keyboard.open
    keyboard <- NonEmptyHotswap.empty[IO, W[WlKeyboard]]
    pointer <- NonEmptyHotswap.empty[IO, Option[W[WpCursorShapeDeviceV1]]]
  } yield new Input(seat, xkb, viewer, cursor, keyboard, pointer)
}
