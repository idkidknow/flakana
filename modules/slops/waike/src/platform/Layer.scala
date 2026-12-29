package waike.platform

import cats.effect.{IO, Resource}
import cats.effect.std.NonEmptyHotswap
import cats.syntax.all.*
import waike.config.{Bar, OsdPosition, OsdSettings, Side, ToastPosition}
import waike.graphics.*
import waike.shell.{Chrome, Model}
import wayland4s.cats.client.protocol.*
import wayland4s.egl.cats.EglWindow
import wayland4s.protocols.cats.client.wp.fractional_scale.v1.*
import wayland4s.protocols.cats.client.wp.viewporter.*
import wayland4s.protocols.cats.client.wp.single_pixel_buffer.v1.*
import wayland4s.protocols.cats.client.wlr.layer_shell.v1.*

private enum Role(val namespace: String) {
  case Rail extends Role("waike-bar")
  case WorkspaceMap extends Role("waike-workspace-map")
  case Sheet extends Role("waike-panel")
  case Hint extends Role("waike-hint")
  case Toast extends Role("waike-notification")
  case Indicator extends Role("waike-osd")
  case Wallpaper extends Role("waike-wallpaper")
}

/** One wake-up per burst of transient drawing. A quick reopen moves the deadline forward. */
private[waike] final class IdleCleanup {
  private var next = Long.MaxValue
  def schedule(now: Long): Unit = next = now + 3000000000L
  def poll(now: Long)(clean: => Unit): Long = {
    if (next != Long.MaxValue && now >= next) {
      next = Long.MaxValue
      clean
    }
    next
  }
}

private final case class Platform(
    compositor: W[WlCompositor],
    layers: W[ZwlrLayerShellV1],
    scales: Option[(W[WpViewporter], W[WpFractionalScaleManagerV1])],
    overlay: Option[Overlay.Support],
    device: Device,
    graphics: Graphics,
) {
  private val cleanup = new IdleCleanup
  def deferCleanup(): Unit = cleanup.schedule(System.nanoTime())
  def maintain(now: Long, model: Model): Long = cleanup.poll(now) {
    graphics.retainBitmaps(
      model.inbox.entries.iterator.flatMap(_.notice.image),
      model.items.iterator.flatMap(_.pixels),
    )
    device.cleanup()
  }
}

/** A transparent one-pixel parent catches outside clicks. Only the panel subsurface needs a
 *  full-resolution buffer.
 */
private final class Overlay(
    parent: W[WlSurface],
    val canvas: W[WlSurface],
    sub: W[WlSubsurface],
    viewport: W[WpViewport],
    pixel: W[WlBuffer],
) {
  private var origin = Option.empty[Point]
  def configure(area: Size): IO[Unit] =
    viewport.setDestination(area.w.toInt, area.h.toInt) *>
      parent.attach(Some(pixel), 0, 0) *> parent.damage(0, 0, area.w.toInt, area.h.toInt)

  def position(at: Point): IO[Unit] =
    if (origin.contains(at)) IO.unit
    else sub.setPosition(at.x.round, at.y.round) *> IO { origin = Some(at) }
}

private object Overlay {
  final case class Support(
      sub: W[WlSubcompositor],
      pixels: W[WpSinglePixelBufferManagerV1],
      viewporter: W[WpViewporter],
  )

  def open(comp: W[WlCompositor], support: Support, parent: W[WlSurface]): Resource[IO, Overlay] =
    for {
      viewport <- support.viewporter.getViewport(parent).managed
      pixel <- support.pixels.createU32RgbaBuffer(0, 0, 0, 0).managed
      child <- comp.createSurface.managed
      sub <- support.sub.getSubsurface(child, parent).managed
      _ <- Resource.eval(comp.createRegion.managed.use(r => child.setInputRegion(Some(r))))
    } yield new Overlay(parent, child, sub, viewport, pixel)

  /** Leave room at the outside edge for tooltips. Keep the buffer dimensions stable when changing
   *  tabs or filtering the results list.
   */
  def bounds(area: Size, panel: Rect, side: Side): Rect = {
    val w = area.w.min((panel.w + 156).max(600).ceil)
    val h = area.h.min((panel.h + 132).max(740).ceil)
    val offset = if (side == Side.Left) panel.x - 2 else panel.right + 2 - w
    val x = offset.max(0).min(area.w - w).floor
    val y = (panel.cy - h / 2).max(0).min(area.h - h).floor
    Rect(x, y, w, h)
  }
}

/** Wait for the first configure acknowledgement before EGL attaches a buffer. */
private final class Layer(
    platform: Platform,
    val role: Role,
    val surface: W[WlSurface],
    val layer: W[ZwlrLayerSurfaceV1],
    val fractional: Option[W[WpFractionalScaleV1]],
    viewport: Option[W[WpViewport]],
    overlay: Option[Overlay],
    egl: EglWindow[IO],
    window: Device#Window,
    targets: NonEmptyHotswap[IO, Option[Target]],
    frames: NonEmptyHotswap[IO, Option[W[WlCallback]]],
    private var bar: Bar,
    private var osd: OsdSettings,
    initialScale: Int,
) {
  import ZwlrLayerSurfaceV1.{Anchor, KeyboardInteractivity}

  private var area = Size(0, 0)
  private var buffer = Rect(0, 0, 0, 0)
  private val canvas = overlay.fold(surface)(_.canvas)
  private var factor = initialScale.toFloat
  private var resize = true
  private var pending = Option.empty[W[WlCallback]]
  private var dirty = true
  private var hint = Option.empty[(String, Int)]
  private var toastHeight = 100
  private var toastPosition = ToastPosition.Auto
  private var interactive = true
  private var configured = false
  private def left = bar.side == Side.Left

  def size: Size = area
  def pixels: Size = Size((area.w * factor).round.toFloat, (area.h * factor).round.toFloat)
  def awaiting(callback: W[WlCallback]): Boolean = pending.contains(callback)
  def invalidate(): Unit = dirty = true

  def done: IO[Unit] = IO { pending = None } *> frames.clear

  def scale(value: Float): Unit = if (factor != value && value > 0) {
    factor = value
    resize = true
  }

  private def input(bounds: Option[Rect]): IO[Unit] = regions(bounds.toVector)
  private def regions(bounds: Vector[Rect]): IO[Unit] =
    platform.compositor.createRegion.managed.use { region =>
      bounds.traverse_(r => region.add(r.x.round, r.y.round, r.w.round, r.h.round)) *>
        surface.setInputRegion(Some(region))
    }

  private var mapRegions = Vector.empty[Rect]
  def mapInput(rects: Vector[Rect]): IO[Unit] = IO.defer {
    if (rects == mapRegions) IO.unit
    else {
      mapRegions = rects
      regions(rects)
    }
  }

  def accept(value: Boolean): IO[Unit] = IO.defer {
    if (value == interactive || role != Role.Sheet) IO.unit
    else {
      interactive = value
      val change = if (value) surface.setInputRegion(None) else input(None)
      val mode = if (value) KeyboardInteractivity.Exclusive else KeyboardInteractivity.None
      layer.setKeyboardInteractivity(mode) *> change *> surface.commit
    }
  }

  def showHint(text: String, y: Int): IO[Unit] = IO.defer {
    val gap = bar.width + bar.margin - 1
    val key = (text, y)
    if (hint.contains(key)) IO.unit
    else {
      hint = Some(key)
      dirty = true
      layer.setMargin(y, if (left) 0 else gap, 0, if (left) gap else 0)
    }
  }

  private var toastRegions = Vector.empty[Rect]
  def placeToast(height: Int, position: ToastPosition, rects: Vector[Rect]): IO[Unit] = IO.defer {
    val resized = toastHeight != height || toastPosition != position
    if (!resized && rects == toastRegions) IO.unit
    else {
      toastHeight = height
      toastPosition = position
      toastRegions = rects
      dirty = true
      regions(rects) *> (if (resized) init else IO.unit)
    }
  }

  private def init: IO[Unit] = {
    val edge = if (left) Anchor.Left else Anchor.Right
    val toastLeft = toastPosition match {
      case ToastPosition.Auto => !left
      case ToastPosition.TopLeft | ToastPosition.BottomLeft => true
      case _ => false
    }
    val bottom =
      toastPosition == ToastPosition.BottomLeft || toastPosition == ToastPosition.BottomRight
    val all = Anchor.Top | Anchor.Bottom | Anchor.Left | Anchor.Right
    val anchor = role match {
      case Role.Rail => (Anchor.Top | Anchor.Bottom | edge)
      case Role.Hint => Anchor.Top | edge
      case Role.Toast =>
        (if (bottom) Anchor.Bottom else Anchor.Top) | (if (toastLeft) Anchor.Left else Anchor.Right)
      case Role.Indicator =>
        osd.position match {
          case OsdPosition.Top => Anchor.Top
          case OsdPosition.Center => Anchor.fromBits(0)
          case OsdPosition.Bottom => Anchor.Bottom
        }
      case _ => all
    }
    val requested = role match {
      case Role.Rail => layer.setSize(Chrome.railSize(bar), 0)
      case Role.Hint => layer.setSize(Chrome.hintWidth, Chrome.hintHeight)
      case Role.Indicator =>
        val top = if (osd.position == OsdPosition.Top) osd.margin else 0
        val bottom = if (osd.position == OsdPosition.Bottom) osd.margin else 0
        layer.setSize(osd.width, 82) *> layer.setMargin(top, 0, bottom, 0)
      case Role.Toast =>
        val gap = if (toastLeft == left && bar.enabled) bar.zone else 6
        layer.setSize(376, toastHeight) *> layer.setMargin(
          6,
          if (toastLeft) 6 else gap,
          6,
          if (toastLeft) gap else 6,
        )
      case _ => layer.setSize(0, 0)
    }
    val keys =
      if (role == Role.Sheet) KeyboardInteractivity.Exclusive else KeyboardInteractivity.None
    val zone = if (role == Role.Rail && bar.enabled && bar.reserve) bar.zone else -1
    layer.setAnchor(anchor) *> requested *> layer.setExclusiveZone(zone) *>
      layer.setKeyboardInteractivity(keys) *> surface.commit
  }

  /** Keep the existing layer and its keyboard grab when moving a live settings panel. The
   *  compositor sends a new configure if the requested rail width changes.
   */
  def updateLayout(profile: Bar, indicators: OsdSettings): IO[Unit] = IO.defer {
    val old = bar
    bar = profile
    val moved = old.side != bar.side
    val resized = old.enabled != bar.enabled || old.width != bar.width || old.margin != bar.margin
    if (role == Role.Indicator && osd != indicators) {
      val changed = osd.position != indicators.position || osd.margin != indicators.margin ||
        osd.width != indicators.width
      osd = indicators
      if (changed) init else IO.unit
    } else if (role == Role.Rail && (moved || resized || old.reserve != bar.reserve)) {
      dirty = true
      input(Option.when(bar.enabled)(Chrome.rail(area, bar))).whenA(configured) *> init
    } else if ((moved && role == Role.Hint) || ((moved || resized) && role == Role.Toast)) {
      hint = None
      dirty = true
      init
    } else {
      if (moved || resized) dirty = true
      IO.unit
    }
  }

  def configure(serial: Int, width: Int, height: Int): IO[Unit] =
    layer.ackConfigure(serial) *> IO.defer {
      val w =
        if (width > 0) width
        else
          role match {
            case Role.Rail => Chrome.railSize(bar)
            case Role.Indicator => osd.width
            case _ => 376
          }
      val h =
        if (height > 0) height
        else
          role match {
            case Role.Toast => toastHeight
            case Role.Indicator => 82
            case _ => 720
          }
      val next = Size(w.toFloat, h.toFloat)
      if (configured && area == next) IO.unit
      else {
        configured = true
        area = next
        resize = true
        role match {
          case Role.Rail => input(Option.when(bar.enabled)(Chrome.rail(area, bar)))
          case Role.Wallpaper | Role.Indicator | Role.Hint => input(None)
          case Role.Toast => regions(toastRegions)
          case Role.WorkspaceMap => regions(mapRegions) *> overlay.traverse_(_.configure(area))
          case Role.Sheet => overlay.traverse_(_.configure(area))
        }
      }
    }

  private def allocate: IO[Unit] = {
    val width = (buffer.w * factor).round.max(1)
    val height = (buffer.h * factor).round.max(1)
    val destination = viewport match {
      case Some(v) => v.setDestination(buffer.w.toInt, buffer.h.toInt)
      case None =>
        surface.version.flatMap(v => if (v >= 3) surface.setBufferScale(factor.toInt) else IO.unit)
    }
    destination *> egl.resize(width, height) *>
      targets.swap(window.target(width, height).map(Some(_))) *> IO { resize = false }
  }

  def draw(changed: Boolean, panel: Option[Rect] = None)(paint: Canvas => Unit): IO[Unit] =
    IO.defer {
      if (changed) dirty = true
      if (!configured || pending.isDefined || (!dirty && !resize)) IO.unit
      else {
        val next =
          panel.filter(_ => overlay.isDefined).fold(area.bounds)(Overlay.bounds(area, _, bar.side))
        if (buffer.size != next.size) resize = true
        buffer = next
        val prepare = if (resize) allocate else IO.unit
        prepare *> overlay.traverse_(_.position(buffer.origin)) *>
          frames.swap(canvas.frame.managed.map(Some(_))) *>
          frames.get.use(callback => IO { pending = callback }) *>
          targets.get.use(_.traverse_(_.draw(platform.graphics, buffer.size) { c =>
            c.translate(-buffer.x, -buffer.y)
            paint(c)
          })) *> overlay.traverse_(_ => surface.commit) *> IO {
            dirty = false
            // Periodic rail updates must not keep the whole desktop cache hot.
            if (role != Role.Rail) platform.deferCleanup()
          }
      }
    }
}

private object Layer {
  def open(
      platform: Platform,
      output: Output,
      bar: Bar,
      role: Role,
      osd: OsdSettings = OsdSettings(),
  ): Resource[IO, Layer] = {
    val z = role match {
      case Role.Rail => ZwlrLayerShellV1.Layer.Top
      case Role.Wallpaper => ZwlrLayerShellV1.Layer.Background
      case _ => ZwlrLayerShellV1.Layer.Overlay
    }
    for {
      surface <- platform.compositor.createSurface.managed
      layer <- platform.layers
        .getLayerSurface(surface, Some(output.proxy), z, role.namespace)
        .managed
      overlay <- platform.overlay
        .filter(_ => role == Role.Sheet || role == Role.WorkspaceMap)
        .traverse(Overlay.open(platform.compositor, _, surface))
      canvas = overlay.fold(surface)(_.canvas)
      viewport <- platform.scales.traverse(_._1.getViewport(canvas).managed)
      fractional <- platform.scales.traverse(_._2.getFractionalScale(surface).managed)
      egl <- EglWindow.create(canvas, 1, 1)
      address <- Resource.eval(egl.unsafeAddress)
      window <- platform.device.window(address).onFinalize(IO(platform.deferCleanup()))
      targets <- NonEmptyHotswap.empty[IO, Target]
      frames <- NonEmptyHotswap.empty[IO, W[WlCallback]]
      result = new Layer(
        platform,
        role,
        surface,
        layer,
        fractional,
        viewport,
        overlay,
        egl,
        window,
        targets,
        frames,
        bar,
        osd,
        output.scale,
      )
      _ <- Resource.eval(result.init)
    } yield result
  }
}
