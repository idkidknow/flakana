package waike.shell

import scala.collection.mutable
import waike.graphics.*
import waike.ui.{Spring, SpringRect}
import WorkspaceLayout.*

/** All geometry lives in output coordinates, so a window can change workspace without losing its
 *  position or velocity. Only the current layout contributes windows to input and capture.
 */
private[shell] final class WorkspaceReflow {
  import WorkspaceReflow.*

  private val panel = new SpringRect(Rect(0, 0, 0, 0))
  private val strip = new SpringRect(Rect(0, 0, 0, 0))
  private val rows = mutable.Map.empty[Long, RowTrack]
  private val tiles = mutable.Map.empty[Long, Tile]
  private var fresh = true

  def resizing: Boolean = panel.moving || strip.moving
  def moving: Boolean = resizing || rows.valuesIterator.exists(_.moving) ||
    tiles.valuesIterator.exists(_.moving)

  def rowOpacity(id: Long): Float = rows(id).opacity.value
  def empty(id: Long): Float = rows(id).empty.value
  def active(id: Long): Float = rows(id).selected.value
  def focusedSpace(id: Long): Float = rows(id).focused.value
  def tileOpacity(id: Long): Float = tiles(id).opacity.value
  def live(id: Long): Boolean = tiles.get(id).exists(_.live)
  def focus(id: Long): Float = tiles(id).selected.value

  // Retain no title, icon, image or hit target for a departed window.
  def departingTiles: Iterator[(Rect, Float)] =
    tiles.valuesIterator.filterNot(_.live).map(t => (t.rect, t.opacity.value))
  def departingRows: Iterator[(Int, Rect, Float)] =
    rows.valuesIterator.filterNot(_.live).map(r => (r.index, r.rect, r.opacity.value))

  def advance(frame: Frame, now: Long, enabled: Boolean): Frame = {
    val animate = enabled && !fresh
    fresh = false
    val area = place(panel, frame.panel, now, animate)
    val band = place(strip, frame.strip, now, animate)
    rows.valuesIterator.foreach(_.live = false)
    tiles.valuesIterator.foreach(_.live = false)
    var transfers = Set.empty[Long]
    val placed = frame.rows.map { row =>
      val id = row.space.id
      val track = rows.getOrElseUpdate(id, new RowTrack(row, animate))
      track.index = row.space.index
      track.show(row.rect, row.space.active, now, animate)
      follow(track.empty, row.tiles.isEmpty, now, animate)
      follow(track.focused, row.space.focused, now, animate)
      val rect = track.rect
      val cards = row.tiles.map { (w, target) =>
        val tile = tiles.getOrElseUpdate(
          w.id, {
            // A new card starts inside the current row, even if the row is still opening.
            val initial =
              if (rect == row.rect) target
              else {
                val sx = rect.w / row.rect.w
                val sy = rect.h / row.rect.h
                Rect(
                  rect.x + (target.x - row.rect.x) * sx,
                  rect.y + (target.y - row.rect.y) * sy,
                  target.w * sx,
                  target.h * sy,
                )
              }
            new Tile(initial, id, animate)
          },
        )
        if (tile.owner != id) {
          tile.owner = id
          tile.crossing = true
        }
        tile.show(target, w.focused, now, animate)
        if (!tile.position.moving) tile.crossing = false
        if (tile.crossing) transfers += w.id
        w -> tile.rect
      }
      val label =
        if (rect == row.rect) row.label
        else row.label.copy(y = rect.y, h = rect.h)
      val arrows =
        if (rect == row.rect) row.arrows
        else
          row.arrows.map { (key, r) =>
            val x = if (r.cx < row.rect.cx) rect.x else rect.right - r.w
            key -> Rect(x, rect.y, r.w, rect.h)
          }
      row.copy(
        rect = rect,
        label = label,
        tiles = cards,
        arrows = arrows,
        viewport = track.line(row.viewport, now, animate),
      )
    }
    rows.filterInPlace((_, r) => r.live || r.depart(now, animate))
    tiles.filterInPlace((_, t) => t.live || t.depart(now, animate))
    val target = frame.panel
    if (area == target) return frame.copy(strip = band, rows = placed, transfers = transfers)
    val body = frame.body.copy(
      x = area.x + (frame.body.x - target.x),
      y = area.y + (frame.body.y - target.y),
      w = (area.w - (target.w - frame.body.w)).max(1),
      h = (area.h - (target.h - frame.body.h)).max(1),
    )
    frame.copy(
      panel = area,
      body = body,
      strip = band,
      toggle = frame.toggle.offset(area.right - target.right, area.y - target.y),
      rows = placed,
      transfers = transfers,
    )
  }
}

private object WorkspaceReflow {
  private def place(box: SpringRect, target: Rect, now: Long, animate: Boolean): Rect = {
    if (animate) box.to(target, now, Spring.Resize) else box.snap(target)
    box.advance(now)
  }

  private def follow(value: Spring, on: Boolean, now: Long, animate: Boolean): Float = {
    value.to(if (on) 1 else 0, now, Spring.Feedback, animate)
    value.advance(now)
  }

  private class Item(initial: Rect, entering: Boolean) {
    val position = new SpringRect(initial)
    val opacity = new Spring(if (entering) 0 else 1)
    val selected = new Spring()
    var live = true
    var rect = initial

    def moving: Boolean = position.moving || opacity.moving || selected.moving
    def show(target: Rect, active: Boolean, now: Long, animate: Boolean): Unit = {
      live = true
      rect = place(position, target, now, animate)
      follow(opacity, true, now, animate)
      follow(selected, active, now, animate)
    }
    def depart(now: Long, animate: Boolean): Boolean =
      follow(opacity, false, now, animate) > 0
  }

  private final class Tile(initial: Rect, var owner: Long, entering: Boolean)
      extends Item(initial, entering) {
    var crossing = false
    override def show(target: Rect, active: Boolean, now: Long, animate: Boolean): Unit = {
      super.show(target, active, now, animate)
      val alpha = opacity.value
      if (alpha < 1) {
        val scale = if (alpha == 0) 0f else .94f + .06f * alpha
        rect = rect.center(rect.w * scale, rect.h * scale)
      }
    }
  }

  private final class RowTrack(initial: Row, entering: Boolean)
      extends Item(
        if (entering) initial.rect.center(initial.rect.w, 0) else initial.rect,
        entering,
      ) {
    var index = initial.space.index
    val empty = new Spring(if (initial.tiles.isEmpty) 1 else 0)
    val focused = new Spring()
    private var indicator = Option.empty[Indicator]
    override def moving: Boolean =
      super.moving || empty.moving || focused.moving || indicator.exists(_.moving)
    def line(target: Option[Viewport], now: Long, animate: Boolean): Option[Viewport] = {
      if (indicator.isEmpty) indicator = target.map(new Indicator(_))
      val result = indicator.map(_.advance(target, now, animate))
      if (target.isEmpty && result.forall(_.opacity == 0)) {
        indicator = None
        None
      } else result
    }
  }

  private final class Indicator(initial: Viewport) {
    private val left = new Spring(initial.left)
    private val right = new Spring(initial.right)
    private val leftRise = new Spring(initial.leftRise)
    private val rightRise = new Spring(initial.rightRise)
    private val opacity = new Spring()

    def moving: Boolean = left.moving || right.moving || leftRise.moving ||
      rightRise.moving || opacity.moving

    def advance(target: Option[Viewport], now: Long, animate: Boolean): Viewport = {
      target.foreach { line =>
        left.to(line.left, now, Spring.Resize, animate)
        right.to(line.right, now, Spring.Resize, animate)
        leftRise.to(line.leftRise, now, Spring.Resize, animate)
        rightRise.to(line.rightRise, now, Spring.Resize, animate)
      }
      Viewport(
        left.advance(now),
        right.advance(now),
        leftRise.advance(now),
        rightRise.advance(now),
        follow(opacity, target.nonEmpty, now, animate),
      )
    }
  }
}
