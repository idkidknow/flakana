package waike.ui

/** Slide only the replaced pane. Edits within the current page leave it still. */
private[ui] final class PageMotion(initial: Page) {
  private var current = initial
  private val reveal = new Spring(if (initial.enterY == 0) 1 else 0)
  private var x = 0f
  private var y = initial.enterY
  def dx = x * (1 - reveal.value)
  def dy = y * (1 - reveal.value)
  def opacity = reveal.value
  def moving = reveal.moving

  def advance(next: Page, now: Long, enabled: Boolean): Unit = {
    if (next != current) {
      val nested = current.depth != next.depth
      val direction =
        if (nested) next.depth.compare(current.depth) else next.order.compare(current.order)
      val vertical = !nested && next.vertical
      x = if (vertical) 0 else direction * (if (nested) 18f else 13f)
      y = if (vertical) direction * 10f else 0
      current = next
      reveal.snap(0)
    }
    reveal.to(1, now, Spring.Panel, enabled)
    reveal.advance(now)
  }
}

/** Coordinates are relative to the content, so scrolling never has to catch up with an animation.
 *  Only mounted rows retain springs, independent of the number of results.
 */
private[ui] final class ListMotion {
  private final class Row(y: Float, entering: Boolean) {
    val top = new Spring(if (entering) y - 10 else y)
    val alpha = new Spring(if (entering) 0 else 1)
    def moving = top.moving || alpha.moving
  }
  private var rows = Map.empty[String, Row]
  private var keys = Vector.empty[String]
  private val marker = new Spring()
  private var selected = false
  def moving = marker.moving || rows.valuesIterator.exists(_.moving)
  def markerY = marker.value
  def advance[A](
      layout: Layout.Rows[A],
      cursor: Cursor,
      children: Vector[Node[A]],
      origin: Float,
      now: Long,
      enabled: Boolean,
  ): Unit = {
    val changed = keys.nonEmpty && keys != layout.keys
    keys = layout.keys
    rows = children.iterator.map { child =>
      val y = child.bounds.y - origin
      val row = rows.getOrElse(child.id, new Row(y, changed && enabled))
      row.top.to(y, now, Spring.Resize, enabled)
      row.alpha.to(1, now, Spring.Control, enabled)
      child.rowOffset = row.top.advance(now) - y
      val alpha = row.alpha.advance(now)
      child.rowAlpha = alpha * alpha
      child.id -> row
    }.toMap
    val hasSelection = cursor.index >= 0 && cursor.index < keys.size
    val y = if (hasSelection) cursor.index * layout.stride else 0f
    marker.to(y, now, Spring.Resize, enabled && hasSelection && selected)
    marker.advance(now)
    selected = hasSelection
  }
}
