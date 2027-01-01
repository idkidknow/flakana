package waike.platform

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import waike.config.{Bar, OsdPosition, OsdSettings, Side, ToastPosition}
import waike.graphics.*
import waike.shell.{Chrome, Contour}
import wayland4s.cats.client.protocol.*
import wayland4s.protocols.cats.client.wp.viewporter.*

/** Within each root the order is independent of creation order. Use logical output pixels. */
private enum Plane(val role: Role) {
  case WorkspaceMap extends Plane(Role.WorkspaceMap)
  case Hint extends Plane(Role.Hint)
  case Sheet extends Plane(Role.Overlay)
  case Toast extends Plane(Role.Overlay)
  case Indicator extends Plane(Role.Overlay)
}

private final case class Placement(
    plane: Plane,
    bounds: Rect,
    input: Vector[Rect] = Vector.empty,
    occupied: Option[Rect] = None,
    private val expanded: Option[Rect] = None,
) {
  // Shadows need extra pixels, but must not move the local input origin or affect avoidance.
  def withShadow(area: Size, bleed: Float): Placement =
    copy(expanded = Some(bounds.inset(-bleed).intersection(area.bounds)))
  def buffer: Rect = expanded.getOrElse(bounds)
  def offset: Point = bounds.origin - buffer.origin
}
private final case class Part(at: Placement, dirty: Boolean, paint: Canvas => Unit)

private object Part {
  def attached(at: Placement, dirty: Boolean)(paint: Canvas => Unit): Part =
    Part(
      at,
      dirty,
      c => {
        c.translate(-at.bounds.x, -at.bounds.y)
        paint(c)
      },
    )
}

private object Placement {

  /** Reserve room for attached corners and tooltips across panel transitions. */
  def attached(area: Size, panel: Rect, side: Side, reserve: Size = Size(0, 0)): Rect = {
    // Align the two buffers to the same output edge, including the rail end cap that the
    // panel completes. Leave room for the desktop return and shadow at the far edge.
    val gap = if (side == Side.Left) panel.x else area.w - panel.right
    val w = area.w.min((panel.w.max(reserve.w) + gap + Contour.tipPadding).max(600).ceil)
    val h = area.h.min((panel.h.max(reserve.h) + 2 * Contour.endPadding).max(740).ceil)
    val x = if (side == Side.Left) 0f else area.w - w
    val y = (panel.cy - h / 2).max(0).min(area.h - h).floor
    Rect(x, y, w, h)
  }

  def indicator(area: Size, osd: OsdSettings): Rect = {
    val h = Chrome.osdHeight
    val y = osd.position match {
      case OsdPosition.Top => osd.margin.toFloat
      case OsdPosition.Center => ((area.h - h) / 2).floor
      case OsdPosition.Bottom => area.h - h - osd.margin
    }
    Rect(((area.w - osd.width) / 2).floor, y, osd.width.toFloat, h.toFloat)
  }

  /** Prefer the upper corner opposite the rail, then the first free space down that edge. Move the
   *  whole stack so card layout, animation and input stay in the same coordinates.
   */
  def toast(
      area: Size,
      bar: Bar,
      position: ToastPosition,
      height: Int,
      avoid: Vector[Rect] = Vector.empty,
      held: Option[Point] = None,
  ): Rect = {
    val railLeft = bar.side == Side.Left
    val left = position match {
      case ToastPosition.Auto => !railLeft
      case ToastPosition.TopLeft | ToastPosition.BottomLeft => true
      case _ => false
    }
    val bottom = position == ToastPosition.BottomLeft || position == ToastPosition.BottomRight
    val w = area.w.min(376)
    val maxX = area.w - w
    val maxY = (area.h - height).max(0)
    def edge(onLeft: Boolean): Float = {
      val gap = if (onLeft == railLeft && bar.enabled) bar.zone.toFloat else 6f
      if (onLeft) gap.min(maxX) else (maxX - gap).max(0)
    }
    val y = if (bottom) (maxY - 6).max(0) else 6f.min(maxY)
    val preferred = Rect(edge(left), y, w, height.toFloat)
    if (position != ToastPosition.Auto) preferred
    else
      held match {
        case Some(p) => preferred.copy(x = p.x.min(maxX), y = p.y.min(maxY))
        case None if !avoid.exists(_.intersects(preferred)) => preferred
        case None =>
          val starts = y +: avoid.map(r => r.bottom.ceil + 6).sorted
          val candidates = Iterator(edge(left), edge(!left)).flatMap { x =>
            starts.iterator.map(top => preferred.copy(x = x, y = top))
          }
          candidates
            .find(r => r.bottom <= area.h - 6 && !avoid.exists(_.intersects(r)))
            .getOrElse(preferred)
      }
  }

  def hint(area: Size, side: Side, panel: Rect): Rect = {
    val gap = if (side == Side.Left) panel.x else area.w - panel.right
    val w = area.w.min(Chrome.hintWidth + gap + Contour.railPadding)
    val h = area.h.min(Chrome.hintHeight.toFloat + 2 * Contour.endPadding)
    Rect(
      if (side == Side.Left) 0f else area.w - w,
      (panel.cy - h / 2).max(0).min(area.h - h).floor,
      w,
      h,
    )
  }
}

/** Only the root receives seat events. Use exactly the rectangles sent to wl_region. */
private final case class OverlayInput(modal: Boolean, parts: Vector[Placement]) {
  private val interactive = parts.reverseIterator
    .filter(_.input.nonEmpty)
    .map { at =>
      at.plane -> at.input
        .map(r => Rect(r.x.round.toFloat, r.y.round.toFloat, r.w.round.toFloat, r.h.round.toFloat))
    }
    .toVector
  def regions: Vector[Rect] = interactive.flatMap(_._2)
  def hit(point: Point): Option[Plane] =
    interactive.collectFirst { case (role, rects) if rects.exists(_.contains(point)) => role }
  def bounds(plane: Plane): Option[Rect] = parts.find(_.plane == plane).map(_.bounds)
  def occupied(plane: Plane): Option[Rect] = parts.find(_.plane == plane).flatMap(_.occupied)
  def origin(plane: Plane): Point = bounds(plane).fold(Point(0, 0))(_.origin)
}

/** One layer-shell surface per group. All synchronized children latch together at root.commit.
 *  Child frame callbacks are independent, so a delayed callback only stalls its own content.
 */
private final class LayerRoot private (val layer: Layer, tree: Option[LayerRoot.Tree]) {
  private var input = OverlayInput(false, Vector.empty)
  private var initialized = false
  def routing: OverlayInput = input
  def children: Iterator[SurfaceCanvas] = tree.iterator.flatMap(_.buffers)

  private def publish(next: OverlayInput): IO[Boolean] = {
    val keyboard = input.modal != next.modal
    val region = !initialized || keyboard || (!next.modal && next.regions != input.regions)
    val mask = if (next.modal) layer.surface.setInputRegion(None) else layer.regions(next.regions)
    layer.keyboard(next.modal).whenA(keyboard) *> mask.whenA(region) *> IO {
      initialized = true
      input = next
      keyboard || region
    }
  }

  def draw(parts: Vector[Part], modal: Boolean): IO[Unit] = {
    // Preserve the map's namespace even when painting into a single fallback buffer.
    require(parts.forall(_.at.plane.role == layer.role))
    require(!modal || layer.role == Role.Overlay)
    val ordered = parts.sortBy(_.at.plane.ordinal)
    tree match {
      case Some(t) => t.draw(ordered, placements => publish(OverlayInput(modal, placements)))
      case None =>
        // Compositors without subsurfaces, a viewporter or a transparent pixel get the
        // same ordering and input semantics on one full-sized EGL target.
        val next = OverlayInput(modal, ordered.map(_.at))
        val changed = next != input || ordered.exists(_.dirty)
        val canvas = layer.canvas.get
        val applied = if (canvas.busy) input.copy(modal = modal) else next
        publish(applied).flatMap { updated =>
          canvas
            .draw(layer.size, layer.bufferScale, changed) { c =>
              ordered.foreach { part =>
                val r = part.at.bounds
                c.saved {
                  c.clip(part.at.buffer)
                  c.translate(r.x, r.y)
                  part.paint(c)
                }
              }
            }
            .flatMap(swapped => layer.surface.commit.whenA(updated && !swapped))
        }
    }
  }
}

private object LayerRoot {
  final case class Support(
      sub: W[WlSubcompositor],
      pixel: Resource[IO, W[WlBuffer]],
      viewporter: W[WpViewporter],
  )

  private final class Child(val sub: W[WlSubsurface], val canvas: SurfaceCanvas) {
    private var applied = Option.empty[Placement]
    def hide: IO[Unit] = canvas.surface.attach(None, 0, 0) *> canvas.surface.commit

    def draw(part: Part, scale: Float): IO[(Placement, Boolean)] = {
      val target = part.at
      // Moving against an output edge can change the inset even at the same buffer size.
      val offset = target.offset
      val dirty = part.dirty || applied.exists(_.offset != offset)
      canvas
        .draw(target.buffer.size, scale, dirty) { c =>
          c.translate(offset.x, offset.y)
          part.paint(c)
        }
        .flatMap { swapped =>
          // Never move a hit box ahead of a throttled buffer.
          val next = if (swapped || !canvas.busy) target else applied.getOrElse(target)
          val p = next.buffer.origin
          val moved = applied.forall(_.buffer.origin != p)
          sub.setPosition(p.x.round, p.y.round).whenA(moved) *> IO {
            applied = Some(next)
            (next, swapped || moved)
          }
        }
    }
  }

  private final class Tree(
      platform: Platform,
      layer: Layer,
      support: Support,
      viewport: W[WpViewport],
      pixel: W[WlBuffer],
      slots: Map[Plane, Slot[Child]],
  ) {
    private var configured = Size(0, 0)
    def buffers = slots.valuesIterator.flatMap(_.current.map(_.canvas))

    private def child(above: W[WlSurface]): Resource[IO, Child] = for {
      surface <- platform.compositor.createSurface.managed
      sub <- support.sub.getSubsurface(surface, layer.surface).managed
      _ <- Resource.eval(sub.setSync *> sub.placeAbove(above))
      _ <- Resource.eval(
        platform.compositor.createRegion.managed.use(r => surface.setInputRegion(Some(r)))
      )
      canvas <- SurfaceCanvas.open(platform, surface, transient = true)
    } yield new Child(sub, canvas)

    private def configure(size: Size): IO[Unit] =
      viewport.setDestination(size.w.toInt, size.h.toInt) *>
        layer.surface.attach(Some(pixel), 0, 0) *>
        layer.surface.damage(0, 0, size.w.toInt, size.h.toInt) *> IO { configured = size }

    def draw(parts: Vector[Part], publish: Vector[Placement] => IO[Boolean]): IO[Unit] = IO.defer {
      val removed = slots.iterator.collect {
        case (role, slot) if slot.current.nonEmpty && !parts.exists(_.at.plane == role) => slot
      }.toList
      val resized = layer.size != configured
      var below = layer.surface
      for {
        _ <- configure(layer.size).whenA(resized)
        _ <- removed.traverse_(_.current.traverse_(_.hide))
        drawn <- parts.traverse { part =>
          val slot = slots(part.at.plane)
          slot.show(true)(child(below)) *> IO.defer {
            val item = slot.current.get
            below = item.canvas.surface
            item.draw(part, layer.bufferScale)
          }
        }
        updated <- publish(drawn.map(_._1))
        _ <- layer.surface.commit.whenA(
          resized || removed.nonEmpty || updated || drawn.exists(_._2)
        )
        // wl_subsurface.destroy takes effect immediately. Detach in the transaction first.
        _ <- removed.traverse_(_.clear)
      } yield ()
    }
  }

  def open(platform: Platform, output: Output, bar: Bar, role: Role): Resource[IO, LayerRoot] =
    for {
      layer <- Layer.open(platform, output, bar, role)
      tree <- platform.tree.traverse { support =>
        for {
          viewport <- support.viewporter.getViewport(layer.surface).managed
          pixel <- support.pixel
          slots <- Plane.values.toList
            .filter(_.role == role)
            .traverse(p => Slot.empty[Child].map(p -> _))
        } yield new Tree(platform, layer, support, viewport, pixel, slots.toMap)
      }
    } yield new LayerRoot(layer, tree)
}
