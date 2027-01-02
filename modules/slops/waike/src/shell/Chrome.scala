package waike.shell

import waike.config.{Bar, Side, Theme}
import waike.graphics.*
import waike.ui.Tooltip

private[waike] object Chrome {
  // Only the rail, shadow and concave corners need full-height buffers.
  def railSize(bar: Bar): Int =
    bar.width + bar.margin + (if (bar.margin == 0) Contour.tipPadding else Contour.railPadding)
  val hintWidth = 252
  val hintHeight = 58
  val osdHeight = 82

  final class FloatingCard(sigma: Float, drop: Float, alpha: Float) {
    // Allow three standard deviations and an antialiased pixel beyond the shifted shadow.
    val bleed: Float = (3 * sigma + drop).ceil + 1

    def paint(c: Canvas, r: Rect, radius: Float, theme: Theme): Unit = {
      c.saved {
        c.roundClip(r, radius, outside = true)
        c.shadow(sigma)(c.rect(r.offset(0, drop), Color.Black.opacity(alpha), radius))
      }
      c.rect(r, theme.colors.base.opacity(theme.opacity), radius)
      c.rect(r.inset(.5f), theme.colors.line, (radius - .5f).max(0), 1)
    }
  }

  val toast = new FloatingCard(sigma = 7, drop = 3, alpha = .28f)
  val osd = new FloatingCard(sigma = 5, drop = 2, alpha = .25f)

  def rail(size: Size, bar: Bar): Rect = {
    val x = if (bar.side == Side.Left) bar.margin.toFloat else size.w - bar.margin - bar.width
    Rect(x, bar.margin.toFloat, bar.width.toFloat, (size.h - 2 * bar.margin).max(1))
  }

  // Use the narrow gutter between the controls and the attached panel, outside hit targets.
  def railMarker(rail: Rect, centerY: Float, left: Boolean): Rect =
    Rect(if (left) rail.right - 5 else rail.x + 2, centerY - 8, 3, 16)

  private def shell(
      c: Canvas,
      edge: Float,
      profile: Attachment,
      shape: Option[Attachment.Shape],
      theme: Theme,
      rail: Boolean,
  ): Unit = c.saved {
    c.translate(edge, 0)
    if (profile.bar.side == Side.Right) c.scale(-1, 1)
    val contour = new Contour(profile, shape)
    // Only the exterior is antialiased. Alpha-blending two half-covered pixels at a shared edge
    // would let the wallpaper show through.
    shape.foreach(s => c.clipPath(outside = rail, aa = false)(contour.partition(s)))
    // Keep the idle edge identical when a panel opens. A flush rail has no stroke along the
    // screen boundary, and its desktop return needs the same soft shadow as the panel.
    c.saved {
      c.clipPath(outside = true, aa = true)(contour.outline)
      c.translate(0, Contour.shadowDrop)
      c.shadow(Contour.shadowSigma) { c.path(Color.Black.opacity(.25f))(contour.outline) }
    }
    c.path(theme.colors.base.opacity(theme.opacity))(contour.outline)
    if (!profile.flush) c.path(theme.colors.line, 1)(contour.outline)
  }

  def background(
      c: Canvas,
      size: Size,
      bar: Bar,
      theme: Theme,
      shape: Option[Attachment.Shape],
  ): Unit = {
    val edge = if (bar.side == Side.Left) rail(size, bar).right else rail(size, bar).x
    val profile = shape.fold(Attachment(bar, size.h, theme.radius.toFloat))(_.profile)
    shell(c, edge, profile, shape, theme, rail = true)
  }

  def attached(c: Canvas, s: Attachment.Shape, theme: Theme)(content: => Unit): Unit =
    if (s.width > 0) c.saved {
      shell(c, s.edge, s.profile, Some(s), theme, rail = false)
      c.clip(s.visible)
      c.translate(s.slide, 0)
      content
    }

  final case class Hint(shape: Attachment.Shape, title: Rect, line: Rect)
  private val titleFont = Font(13, 550)
  private val detailFont = Font(11.5f, 500)

  def hint(
      metrics: Metrics,
      area: Size,
      bar: Bar,
      theme: Theme,
      tip: Tooltip,
      anchor: Float,
      detail: Float,
  ): Hint = {
    val profile = Attachment(bar, area.h, theme.radius.toFloat, small = true)
    val edge = profile.inset + profile.railWidth
    val limit = (area.w - edge - 10).min(hintWidth.toFloat).max(1)
    val base = (metrics.width(tip.title, titleFont) + 36).min(limit)
    val full =
      if (detail > 0) (metrics.width(tip.gestures, detailFont).ceil + 36).min(limit).max(base)
      else base
    def x(w: Float) = if (bar.side == Side.Left) edge else area.w - edge - w
    val w = base + (full - base) * detail
    val h = 40 + 18 * detail
    // Reserve both shoulders for the two-line state so a delayed gesture hint never changes ends.
    val clearance = (profile.inset + profile.cap + profile.join + hintHeight / 2f).min(area.h / 2)
    val center = anchor.max(clearance).min(area.h - clearance)
    val rect = Rect(x(w), center - h / 2, w, h)
    Hint(
      profile.shape(area.w, rect, 1),
      Rect(x(base), rect.y, base, 40),
      Rect(x(full) + 18, rect.y + 28, full - 36, 20),
    )
  }

  def paintHint(
      c: Canvas,
      h: Hint,
      theme: Theme,
      tip: Tooltip,
      detail: Float,
      amount: Float,
  ): Unit =
    attached(c, h.shape, theme) {
      c.translate((if (h.shape.right) 5 else -5) * (1 - amount), 0)
      c.text(tip.title, h.title.inset(10), titleFont, theme.colors.text, Align.Center)
      if (detail > .5f) {
        val align = if (h.shape.right) Align.End else Align.Start
        c.text(tip.gestures, h.line, detailFont, theme.colors.muted.fade(2 * detail - 1), align)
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
