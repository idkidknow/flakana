package waike.shell

import waike.config.{Bar, Side, Theme}
import waike.graphics.*
import waike.ui.Tooltip

private[waike] object Chrome {
  // Only the rail, shadow and concave corners need full-height buffers.
  def railSize(bar: Bar): Int = bar.width + bar.margin + 32
  val hintWidth = 282
  val hintHeight = 108
  val osdHeight = 82

  def rail(size: Size, bar: Bar): Rect = {
    val x = if (bar.side == Side.Left) bar.margin.toFloat else size.w - bar.margin - bar.width
    Rect(x, bar.margin.toFloat, bar.width.toFloat, (size.h - 2 * bar.margin).max(1))
  }

  def background(c: Canvas, r: Rect, bar: Bar, theme: Theme): Unit = {
    val radius = if (bar.margin == 0) 0f else theme.radius.toFloat.min(r.w / 2)
    val base = theme.colors.base.opacity(theme.opacity)
    if (bar.margin > 0) c.shadow(6) {
      c.rect(r.offset(0, 3), Color.Black.opacity(.25f), radius)
    }
    c.rect(r, base, radius)
    if (bar.margin > 0) c.rect(r.inset(.5f), theme.colors.line, radius, 1)
    else
      c.saved {
        if (bar.side == Side.Right) {
          c.translate(r.x, r.y)
          c.scale(-1, 1)
        } else c.translate(r.right, r.y)
        val corner = theme.radius.toFloat
        c.path(base) { p =>
          p.move(0, 0)
          p.line(corner, 0)
          p.cubic(corner * .45f, 0, 0, corner * .45f, 0, corner)
          p.close()
          p.move(0, r.h)
          p.line(corner, r.h)
          p.cubic(corner * .45f, r.h, 0, r.h - corner * .45f, 0, r.h - corner)
          p.close()
        }
      }
  }

  /** Join the panel to the inside edge of the rail with two concave quarter circles. Both ends stay
   *  tangent during reveal and dismissal.
   */
  def attached(
      c: Canvas,
      r: Rect,
      side: Side,
      theme: Theme,
      progress: Float,
      small: Boolean = false,
  )(content: => Unit): Unit = if (progress > 0) c.saved {
    val right = side == Side.Right
    val width = r.w * progress
    val radius = theme.radius.toFloat.min(if (small) 15f else 28f).min(r.h / 2).min(width / 2)
    val join = radius * .85f
    def outline(color: Color, stroke: Float = 0): Unit = c.path(color, stroke) { a =>
      val bend = .448f
      a.move(-.5f, -join)
      a.cubic(0, -join * bend, join * bend, 0, join, 0)
      a.line(width - radius, 0)
      a.cubic(width - radius * bend, 0, width, radius * bend, width, radius)
      a.line(width, r.h - radius)
      a.cubic(width, r.h - radius * bend, width - radius * bend, r.h, width - radius, r.h)
      a.line(join, r.h)
      a.cubic(join * bend, r.h, 0, r.h + join * bend, -.5f, r.h + join)
    }
    c.saved {
      c.translate(if (right) r.right else r.x, r.y)
      if (right) c.scale(-1, 1)
      c.clip(Rect(-1, -join - 15, width + 28, r.h + 2 * join + 32))
      if (progress > .1f) c.shadow(if (small) 5 else 10) {
        outline(Color.Black.opacity(.32f * progress))
      }
      outline(theme.colors.base.opacity(theme.opacity))
      outline(theme.colors.line, 1)
    }
    val offset = (r.w - width) * (if (right) 1 else -1)
    c.clip(Rect(if (right) r.right - width else r.x, r.y, width, r.h))
    c.translate(offset, 0)
    content
  }

  def hint(c: Canvas, size: Size, side: Side, theme: Theme, tip: Tooltip, detail: Float): Unit = {
    val font = Font(13, 550)
    val small = Font(11.5f, 500)
    val base = (c.width(tip.title, font) + 36).min(252)
    val full = if (detail > 0) (c.width(tip.gestures, small).ceil + 36).min(252).max(base) else base
    def edge(w: Float) = if (side == Side.Left) 1f else size.w - w - 1
    val w = base + (full - base) * detail
    val h = 40 + 18 * detail
    val rect = Rect(edge(w), (size.h - h) / 2, w, h)
    attached(c, rect, side, theme, 1, small = true) {
      // Keep the title anchored to the rail. Clip the full line as the surface grows, so
      // neither line is re-ellipsized on every frame.
      val title = Rect(edge(base), rect.y, base, 40)
      c.text(tip.title, title.inset(10), font, theme.colors.text, Align.Center)
      if (detail > .5f) {
        val line = Rect(edge(full) + 18, rect.y + 28, full - 36, 20)
        val align = if (side == Side.Left) Align.Start else Align.End
        c.text(tip.gestures, line, small, theme.colors.muted.fade(2 * detail - 1), align)
      }
    }
  }

  def bubble(
      c: Canvas,
      area: Rect,
      theme: Theme,
      tip: Tooltip,
      anchor: Rect,
      detail: Float,
  ): Unit = {
    val font = Font(12, 550)
    val small = Font(11.5f, 500)
    val lines = tip.gestures.linesIterator.toVector
    val limit = (area.w - 20).max(1)
    val base = (c.width(tip.title, font) + 24).min(250).min(limit)
    val full =
      lines.foldLeft(base)((w, line) => w.max(c.width(line, small) + 28)).min(310).min(limit)
    val width = base + (full - base) * detail
    val extra = if (lines.isEmpty) 0 else 12 + lines.size * 18
    val height = 32 + extra * detail
    val x = (anchor.cx - width / 2).max(area.x + 10).min(area.right - width - 10)
    // Choose the side using the expanded size so the bubble never flips during the dwell.
    val above = anchor.y >= area.y + 52 + extra
    val y = if (above) anchor.y - height - 8 else anchor.bottom + 8
    val rect = Rect(x, y.min(area.bottom - height - 8).max(area.y + 8), width, height)
    val p = theme.colors
    c.shadow(5) { c.rect(rect.offset(0, 3), Color.Black.opacity(.3f), 12) }
    c.rect(rect, p.surface, 12)
    c.rect(rect.inset(.5f), p.line, 12, 1)
    c.saved {
      c.roundClip(rect, 12)
      c.text(tip.title, rect.copy(h = 32).inset(6), font, p.text, Align.Center)
      if (detail > 0 && lines.nonEmpty) {
        c.line(x + 12, rect.y + 32, rect.right - 12, rect.y + 32, p.line.fade(detail), 1)
        val alpha = (2 * detail - 1).max(0)
        lines.zipWithIndex.foreach { (line, i) =>
          val r = Rect(x + 13, rect.y + 37 + 18 * i, full - 26, 18)
          c.text(line, r, small, p.muted.fade(alpha))
        }
      }
    }
  }
}
