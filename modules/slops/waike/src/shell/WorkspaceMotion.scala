package waike.shell

import scala.collection.mutable
import waike.ui.Spring
import WorkspaceLayout.*

/** Keep outgoing highlights alive only until they fade. IDs outlive layout changes, and reversing
 *  over a tile reuses its velocity.
 */
private[shell] final class WorkspaceMotion {
  private val hover = mutable.Map.empty[Hit, Spring]
  private val icons = mutable.Map.empty[Long, Spring]
  private val headings = mutable.Map.empty[WorkspaceMotion.Heading, Spring]
  val geometry = new WorkspaceReflow
  private var following = false
  private val photos = mutable.Map.empty[Long, Spring]
  private var hovered = Option.empty[Long]
  private val aim = new Spring()
  private val expansion = new Spring()
  private val reveal = new Spring()
  private var fresh = true

  def pointed: Option[Long] = hovered
  def photo(id: Long): Float = photos.get(id).fold(0f)(_.value)
  def fading(id: Long): Boolean = photos.get(id).exists(_.target == 0)
  def hasFadingPhotos: Boolean = photos.valuesIterator.exists(_.target == 0)

  def images(
      ready: Set[Long],
      now: Long,
      enabled: Boolean,
      retain: Long => Boolean = _ => false,
  ): Boolean = {
    val changed = photos.keySet != ready
    photos.filterInPlace { (id, value) =>
      if (ready(id)) true
      else if (enabled && retain(id)) {
        value.to(0, now, Spring.Feedback)
        value.advance(now) > 0
      } else false
    }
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
      headings.valuesIterator.exists(_.moving) || geometry.moving ||
      photos.valuesIterator.exists(_.moving)

  def layout(index: Int, full: Boolean, now: Long, enabled: Boolean): Unit = {
    // While fully expanded the compact anchor is invisible. Collapse directly onto the chosen row.
    aim.to(index.toFloat, now, Spring.Layout, enabled && !fresh && spread < 1)
    expansion.to(if (full) 1 else 0, now, Spring.Layout, enabled && !fresh)
    if (!enabled) reveal.snap(reveal.target)
    following = aim.moving || expansion.moving
    aim.advance(now)
    expansion.advance(now)
    reveal.advance(now)
    fresh = false
  }

  // The layout already interpolates the preview anchor and expansion, including their last
  // frame. Tracking those coordinates with another spring would make the contents lag behind.
  def reflow(frame: Frame, now: Long, enabled: Boolean): Frame =
    geometry.advance(frame, now, enabled && !following)

  def resizing: Boolean = changingMode || geometry.resizing
  def changingMode: Boolean = aim.moving || expansion.moving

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
}
