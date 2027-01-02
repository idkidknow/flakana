package waike.ui

import waike.graphics.*

/** A destination is described relative to a stable row, never a stale pixel index. */
enum Insertion {
  case Before, After
  def at(index: Int): Int = if (this == Before) index else index + 1
}

private[ui] final case class DragSource[+A](
    caption: String,
    tint: Color,
    onDrop: (String, Insertion) => Option[A],
)
private[ui] final case class DropTarget(id: String, whole: Boolean)

/** A list drag emits one action on release and never claims the Wayland selection. */
private[ui] final class Reorder[A](val handle: Node[A], origin: Point) {
  private var pointer = origin
  private var lifted = false

  def active: Boolean = lifted
  def move(point: Point): Boolean = {
    pointer = point
    if (!lifted && (math.abs(point.x - origin.x) >= 5 || math.abs(point.y - origin.y) >= 5))
      lifted = true
    lifted
  }

  def scroll(root: Node[A], elapsed: Float): Boolean =
    lifted && root.hit(pointer, _.scrollable).exists { region =>
      val b = region.shown
      val edge = (b.h * .18f).min(32)
      val speed = (pointer.y - b.bottom + edge).max(0) - (b.y + edge - pointer.y).max(0)
      speed != 0 && region.scrollBy(speed * elapsed * .014f)
    }

  private def target(root: Node[A]) = for {
    source <- handle.events.source
    slot <- root.hit(pointer, _.events.destination.isDefined)
    dest <- slot.events.destination
    side = if (pointer.y < slot.shown.cy) Insertion.Before else Insertion.After
    result <- source.onDrop(dest.id, side)
  } yield (result, slot.shown, side, dest.whole)

  def drop(root: Node[A]): Option[A] = target(root).map(_._1)

  def paint(c: Canvas, root: Node[A]): Unit = if (lifted) handle.events.source.foreach { source =>
    val target = this.target(root)
    val tint = source.tint
    target.foreach { (_, b, side, whole) =>
      c.saved {
        // A section can extend well beyond the viewport when most modules are hidden.
        root.hit(pointer, _.scrollable).foreach(n => c.clip(n.shown))
        if (whole) {
          c.rect(b.inset(2), tint.opacity(.12f), 11)
          c.rect(b.inset(2), tint, 11, 1.5f)
        } else {
          val y = if (side == Insertion.Before) b.y else b.bottom
          c.line(b.x + 6, y, b.right - 6, y, tint, 2.4f)
          c.circle(b.x + 6, y, 3, tint)
          c.circle(b.right - 6, y, 3, tint)
        }
      }
    }
    val area = root.bounds.inset(5)
    val font = Font(13, 650)
    val width = (c.width(source.caption, font) + 28).min(area.w).min(248)
    val x = (pointer.x + 12).min(area.right - width).max(area.x)
    val y = (if (pointer.y > area.y + 44) pointer.y - 42 else pointer.y + 12)
      .min(area.bottom - 33)
      .max(area.y)
    val badge = Rect(x, y, width, 33)
    c.shadow(5) { c.rect(badge.offset(0, 2), Color.Black.opacity(.36f), 11) }
    c.rect(badge, tint.opacity(if (target.isDefined) .98f else .72f), 11)
    c.text(source.caption, badge.inset(4), font, tint.foreground, Align.Center)
  }
}
