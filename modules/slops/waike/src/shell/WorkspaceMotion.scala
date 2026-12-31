package waike.shell

import scala.collection.mutable
import waike.graphics.*
import waike.ui.{Spring, SpringRect}
import WorkspaceLayout.*

/** Keep outgoing highlights alive only until they fade. IDs outlive layout changes, and reversing
 *  over a tile reuses its velocity.
 */
private[shell] final class WorkspaceMotion {
  private val hover = mutable.Map.empty[Hit, Spring]
  private val icons = mutable.Map.empty[Long, Spring]
  private val headings = mutable.Map.empty[WorkspaceMotion.Heading, Spring]
  private val tiles = mutable.Map.empty[(Long, Long), SpringRect]
  private val indicators = mutable.Map.empty[Long, WorkspaceMotion.Indicator]
  private val photos = mutable.Map.empty[Long, Spring]
  private var hovered = Option.empty[Long]
  private var rowSizes = Map.empty[Long, Size]
  private val aim = new Spring()
  private val expansion = new Spring()
  private val reveal = new Spring()
  private var fresh = true

  def pointed: Option[Long] = hovered
  def photo(id: Long): Float = photos.get(id).fold(0f)(_.value)

  def images(ready: Set[Long], now: Long, enabled: Boolean): Boolean = {
    val changed = photos.keySet != ready
    photos.filterInPlace((id, _) => ready(id))
    ready.foreach { id =>
      val value = photos.getOrElseUpdate(id, new Spring)
      value.to(1, now, Spring.Feedback, enabled)
      value.advance(now)
    }
    changed
  }

  def opening(now: Long, full: Boolean): Unit = {
    if (fresh) expansion.snap(if (full) 1 else 0)
    reveal.to(1, now, Spring.Panel)
  }
  def dismiss(now: Long): Unit = reveal.to(0, now, Spring.Exit)
  def closing: Boolean = !fresh && reveal.target == 0
  def amount: Float = reveal.value
  def spread: Float = expansion.value
  def offset(index: Int): Float = aim.value - index
  def strength(key: Hit): Float = hover.get(key).fold(0f)(_.value)
  def lift(id: Long): Float = icons.get(id).fold(0f)(_.value)
  def captions = headings.iterator.map((label, spring) => label -> spring.value)

  def moving: Boolean =
    aim.moving || expansion.moving || reveal.moving ||
      hover.valuesIterator.exists(_.moving) || icons.valuesIterator.exists(_.moving) ||
      headings.valuesIterator.exists(_.moving) || tiles.valuesIterator.exists(_.moving) ||
      photos.valuesIterator.exists(_.moving) || indicators.valuesIterator.exists(_.moving)

  def layout(index: Int, full: Boolean, now: Long, enabled: Boolean): Unit = {
    // While fully expanded the compact anchor is invisible. Collapse directly onto the chosen row.
    aim.to(index.toFloat, now, Spring.Layout, enabled && !fresh && spread < 1)
    expansion.to(if (full) 1 else 0, now, Spring.Layout, enabled && !fresh)
    if (!enabled) reveal.snap(reveal.target)
    aim.advance(now)
    expansion.advance(now)
    reveal.advance(now)
    fresh = false
  }

  /** A row carries its windows with it. Only changes inside a stable row (column moves, splits,
   *  resizes) need a second spring. Removed windows lose input immediately.
   */
  def reflow(frame: Frame, now: Long, enabled: Boolean): Frame = {
    val live = mutable.Set.empty[(Long, Long)]
    val rows = frame.rows.map { row =>
      val area = row.rect
      val stable = enabled && rowSizes.get(row.space.id).contains(area.size)
      val placed = row.tiles.map { (w, rect) =>
        val key = (row.space.id, w.id)
        live += key
        val local = rect.offset(-area.x, -area.y)
        val position = tiles.getOrElseUpdate(key, new SpringRect(local))
        if (stable) position.to(local, now, Spring.Resize)
        else position.snap(local)
        w -> position.advance(now).offset(area.x, area.y)
      }
      val line = row.viewport.map { target =>
        val track = indicators.getOrElseUpdate(row.space.id, new WorkspaceMotion.Indicator(target))
        track.advance(target, now, stable)
      }
      row.copy(tiles = placed, viewport = line)
    }
    tiles.filterInPlace((key, _) => live.contains(key))
    indicators.filterInPlace((id, _) => rows.exists(r => r.space.id == id && r.viewport.isDefined))
    rowSizes = rows.map(row => row.space.id -> row.rect.size).toMap
    frame.copy(rows = rows)
  }

  private def follow[K](
      tracks: mutable.Map[K, Spring],
      next: Option[K],
      style: Spring.Curve,
      now: Long,
      enabled: Boolean,
  ): Unit = {
    next.foreach(key => tracks.getOrElseUpdate(key, new Spring()))
    tracks.filterInPlace { (key, spring) =>
      spring.to(if (next.contains(key)) 1 else 0, now, style, enabled)
      spring.advance(now)
      spring.moving || spring.target != 0
    }
  }

  def feedback(f: Frame, hot: Option[Hit], now: Long, enabled: Boolean): Unit = {
    hovered = hot.collect { case Hit.Tile(id) => id }
    follow(hover, hot, Spring.Feedback, now, enabled)
    follow(icons, hovered, Spring.Accent, now, enabled)
    val heading = WorkspaceMotion.Heading(f.main.index, f.main.name, f.count)
    val animateHeading = enabled && headings.nonEmpty && f.spread < 1
    follow(headings, Some(heading), Spring.Feedback, now, animateHeading)
  }
}

private[shell] object WorkspaceMotion {
  final case class Heading(index: Int, name: String, windows: Int)

  private final class Indicator(initial: Viewport) {
    private val left = new Spring(initial.left)
    private val right = new Spring(initial.right)
    private val leftRise = new Spring(initial.leftRise)
    private val rightRise = new Spring(initial.rightRise)

    def moving: Boolean = left.moving || right.moving || leftRise.moving || rightRise.moving

    def advance(target: Viewport, now: Long, animate: Boolean): Viewport = {
      def follow(spring: Spring, value: Float): Float = {
        spring.to(value, now, Spring.Resize, animate)
        spring.advance(now)
      }
      Viewport(
        follow(left, target.left),
        follow(right, target.right),
        follow(leftRise, target.leftRise),
        follow(rightRise, target.rightRise),
      )
    }
  }
}
