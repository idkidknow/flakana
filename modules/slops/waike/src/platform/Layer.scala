package waike.platform

import cats.effect.{IO, Resource}
import cats.effect.std.NonEmptyHotswap
import cats.syntax.all.*
import waike.config.{Bar, Side}
import waike.graphics.*
import waike.shell.{Chrome, Model}
import wayland4s.cats.client.protocol.*
import wayland4s.egl.cats.EglWindow
import wayland4s.protocols.cats.client.wp.fractional_scale.v1.*
import wayland4s.protocols.cats.client.wp.viewporter.*
import wayland4s.protocols.cats.client.wlr.layer_shell.v1.*

private enum Role(val namespace: String) {
  case Rail extends Role("waike-bar")
  case WorkspaceMap extends Role("waike-workspace-map")
  case Hint extends Role("waike-hint")
  case Overlay extends Role("waike-overlay")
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
    tree: Option[LayerRoot.Support],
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

/** An EGL target and a frame clock for one drawable surface. A blocked surface keeps its own dirty
 *  bit and never holds up its siblings.
 */
private final class SurfaceCanvas(
    platform: Platform,
    val surface: W[WlSurface],
    viewport: Option[W[WpViewport]],
    egl: EglWindow[IO],
    window: Device#Window,
    targets: NonEmptyHotswap[IO, Option[Target]],
    frames: NonEmptyHotswap[IO, Option[W[WlCallback]]],
    transient: Boolean,
) {
  private var logical = Size(0, 0)
  private var factor = 0f
  private var pending = Option.empty[W[WlCallback]]
  private var dirty = true
  def busy: Boolean = pending.isDefined
  def awaiting(callback: W[WlCallback]): Boolean = pending.contains(callback)
  def done: IO[Unit] = IO { pending = None } *> frames.clear
  def invalidate(): Unit = dirty = true

  private def allocate(size: Size, scale: Float): IO[Unit] = {
    val width = (size.w * scale).round.max(1)
    val height = (size.h * scale).round.max(1)
    val destination = viewport match {
      case Some(v) => v.setDestination(size.w.toInt, size.h.toInt)
      case None =>
        surface.version.flatMap(v => if (v >= 3) surface.setBufferScale(scale.toInt) else IO.unit)
    }
    destination *> egl.resize(width, height) *>
      targets.swap(window.target(width, height).map(Some(_))) *> IO {
        logical = size
        factor = scale
      }
  }

  def draw(size: Size, scale: Float, changed: Boolean)(paint: Canvas => Unit): IO[Boolean] =
    IO.defer {
      if (changed) dirty = true
      val resize = logical != size || scale != factor
      if (size.w <= 0 || size.h <= 0 || pending.isDefined || (!dirty && !resize)) IO.pure(false)
      else {
        val prepare = if (resize) allocate(size, scale) else IO.unit
        prepare *> frames.swap(surface.frame.managed.map(Some(_))) *>
          frames.get.use(callback => IO { pending = callback }) *>
          targets.get.use(_.traverse_(_.draw(platform.graphics, size)(paint))) *> IO {
            dirty = false
            if (transient) platform.deferCleanup()
            true
          }
      }
    }
}

private object SurfaceCanvas {
  def open(
      platform: Platform,
      surface: W[WlSurface],
      transient: Boolean,
  ): Resource[IO, SurfaceCanvas] =
    for {
      viewport <- platform.scales.traverse(_._1.getViewport(surface).managed)
      egl <- EglWindow.create(surface, 1, 1)
      address <- Resource.eval(egl.unsafeAddress)
      window <- platform.device.window(address).onFinalize(IO(platform.deferCleanup()))
      targets <- NonEmptyHotswap.empty[IO, Target]
      frames <- NonEmptyHotswap.empty[IO, W[WlCallback]]
    } yield new SurfaceCanvas(platform, surface, viewport, egl, window, targets, frames, transient)
}

/** Only layer-shell surfaces participate in output configuration, seat focus and scaling. */
private final class Layer(
    platform: Platform,
    val role: Role,
    val surface: W[WlSurface],
    val layer: W[ZwlrLayerSurfaceV1],
    val fractional: Option[W[WpFractionalScaleV1]],
    val canvas: Option[SurfaceCanvas],
    private var bar: Bar,
    initialScale: Int,
) {
  import ZwlrLayerSurfaceV1.{Anchor, KeyboardInteractivity}
  private var area = Size(0, 0)
  private var factor = initialScale.toFloat
  private var raised = false
  def size: Size = area
  def bufferScale: Float = factor
  def pixels: Size = Size((area.w * factor).round.toFloat, (area.h * factor).round.toFloat)
  def scale(value: Float): Unit = if (value > 0) factor = value

  def regions(rects: Vector[Rect]): IO[Unit] =
    platform.compositor.createRegion.managed.use { region =>
      rects.traverse_(r => region.add(r.x.round, r.y.round, r.w.round, r.h.round)) *>
        surface.setInputRegion(Some(region))
    }

  def keyboard(active: Boolean): IO[Unit] =
    layer.setKeyboardInteractivity(
      if (active) KeyboardInteractivity.Exclusive else KeyboardInteractivity.None
    )

  /** A fullscreen window can stall the rail's frame callback. Commit the layer change even when
   *  there is no new buffer, keeping the same exclusive zone and keyboard policy.
   */
  def raiseRail(enabled: Boolean): IO[Unit] = IO.defer {
    if (raised == enabled) IO.unit
    else {
      val z = if (enabled) ZwlrLayerShellV1.Layer.Overlay else ZwlrLayerShellV1.Layer.Top
      layer.version.flatMap { version =>
        if (version < 2) IO.unit else layer.setLayer(z) *> surface.commit
      } *> IO { raised = enabled }
    }
  }

  private def init: IO[Unit] = {
    val edge = if (bar.side == Side.Left) Anchor.Left else Anchor.Right
    val anchor =
      if (role == Role.Rail) Anchor.Top | Anchor.Bottom | edge
      else Anchor.Top | Anchor.Bottom | Anchor.Left | Anchor.Right
    val width = if (role == Role.Rail) Chrome.railSize(bar) else 0
    val zone = if (role == Role.Rail && bar.enabled && bar.reserve) bar.zone else -1
    layer.setAnchor(anchor) *> layer.setSize(width, 0) *> layer.setExclusiveZone(zone) *>
      keyboard(false) *> surface.commit
  }

  private def railInput = regions(Option.when(bar.enabled)(Chrome.rail(area, bar)).toVector)

  def updateLayout(profile: Bar): IO[Unit] = IO.defer {
    val old = bar
    bar = profile
    val moved = old.side != bar.side
    val resized = old.enabled != bar.enabled || old.width != bar.width || old.margin != bar.margin
    if (moved || resized) canvas.foreach(_.invalidate())
    if (role == Role.Rail && (moved || resized || old.reserve != bar.reserve))
      railInput.whenA(area.h > 0) *> init
    else IO.unit
  }

  def configure(serial: Int, width: Int, height: Int): IO[Unit] =
    layer.ackConfigure(serial) *> IO.defer {
      val w = if (width > 0) width else if (role == Role.Rail) Chrome.railSize(bar) else 900
      val next = Size(w.toFloat, if (height > 0) height.toFloat else 720f)
      if (next == area) IO.unit
      else {
        area = next
        role match {
          case Role.Rail => railInput
          case Role.Wallpaper => regions(Vector.empty)
          case Role.Overlay | Role.WorkspaceMap | Role.Hint => IO.unit
        }
      }
    }

  def draw(changed: Boolean)(paint: Canvas => Unit): IO[Unit] =
    canvas.traverse_(_.draw(area, factor, changed)(paint))
}

private object Layer {
  def open(platform: Platform, output: Output, bar: Bar, role: Role): Resource[IO, Layer] = {
    val z = role match {
      case Role.Rail | Role.WorkspaceMap | Role.Hint => ZwlrLayerShellV1.Layer.Top
      case Role.Wallpaper => ZwlrLayerShellV1.Layer.Background
      case Role.Overlay => ZwlrLayerShellV1.Layer.Overlay
    }
    for {
      surface <- platform.compositor.createSurface.managed
      layer <- platform.layers
        .getLayerSurface(surface, Some(output.proxy), z, role.namespace)
        .managed
      fractional <- platform.scales.traverse(_._2.getFractionalScale(surface).managed)
      canvas <- Option
        .when(role == Role.Rail || role == Role.Wallpaper || platform.tree.isEmpty)(surface)
        .traverse(SurfaceCanvas.open(platform, _, role != Role.Rail))
      result = new Layer(platform, role, surface, layer, fractional, canvas, bar, output.scale)
      _ <- Resource.eval(result.init)
    } yield result
  }
}
