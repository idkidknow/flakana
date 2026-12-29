package waike.shell

import waike.config.Bar
import waike.desktop.Window
import waike.graphics.*
import WorkspaceLayout.*

private[shell] object WorkspaceMapView {
  val small = Font(12, 550)
  private val title = Font(14, 630)
  private val expand = "M3 9V3H9 M15 3H21V9 M21 15V21H15 M9 21H3V15"
  private val collapse = "M9 3V9H3 M21 9H15V3 M15 21V15H21 M3 15H9V21"

  def toggle(words: Labels, full: Boolean): String =
    if (full) words("Collapse", "收起") else words("All workspaces", "全部工作区")

  def paint(
      c: Canvas,
      f: Frame,
      state: Model,
      bar: Bar,
      motion: WorkspaceMotion,
  ): Unit = {
    val theme = state.theme
    val p = theme.colors
    val words = state.labels
    val r = f.panel

    if (f.spread > 0) c.saved {
      c.clip(f.strip)
      c.opacity(f.strip, f.spread * motion.amount) {
        c.rect(f.strip, p.base)
        val width = (f.rail.w - 12).min(38)
        val pill = Rect(f.rail.cx - width / 2, f.body.y, width, f.body.h)
        c.rect(pill, p.surface, 19)
        c.clip(pill)
        f.rows.foreach { row =>
          val s = row.space
          val active = if (s.focused) p.accent else p.secondary
          val label = row.label
          val hover = motion.strength(Hit.Space(s.id))
          c.circle(label.cx, label.cy, 15, if (s.active) active else active.opacity(.18f * hover))
          c.text(
            s.index.toString,
            label,
            Font(13, 650),
            if (s.active) active.foreground else p.text,
            Align.Center,
          )
          if (s.urgent) c.circle(label.cx + 12, label.cy - 10, 2.5f, p.warm)
        }
      }
    }
    val edge = if (r.x > f.rail.x) r.x - 5 else r.right + 2
    val marker = Rect(edge, f.marker - 8, 3, 16)
    val visible = if (f.spread == 0) marker else marker.intersection(f.strip)
    c.rect(visible, p.accent.opacity(motion.amount), 2)

    Chrome.attached(c, r, bar.side, theme, motion.amount) {
      val button = f.toggle
      val header = Rect(r.x + 16, button.y, (button.x - r.x - 24).max(1), button.h)
      def heading(caption: String, count: String, opacity: Float): Unit = if (opacity > 0) {
        c.text(caption, header, title, p.text.fade(opacity))
        val end = header.x + c.width(caption, title) + 10
        if (end + c.width(count, small) < header.right)
          c.text(
            count,
            Rect(end, header.y, header.right - end, header.h),
            small,
            p.muted.fade(opacity),
          )
      }
      motion.captions.foreach { (h, amount) =>
        val name = if (h.name.isEmpty) "" else " · " + h.name
        val count =
          words(if (h.windows == 1) "1 window" else s"${h.windows} windows", s"${h.windows} 个窗口")
        heading(
          words(s"Workspace ${h.index}", s"工作区 ${h.index}") + name,
          count,
          amount * (1 - f.spread),
        )
      }
      heading(toggle(words, false), words(s"${f.total} total", s"${f.total} 个工作区"), f.spread)
      c.rect(button, p.surface.mix(p.accent, .18f * motion.strength(Hit.Toggle)), 10)
      def action(full: Boolean, opacity: Float): Unit = if (opacity > 0) {
        val ink = p.muted.fade(opacity)
        c.icon(if (full) collapse else expand, Rect(button.x + 10, button.cy - 7, 14, 14), ink)
        c.text(
          toggle(words, full),
          Rect(button.x + 31, button.y, (button.w - 36).max(0), button.h),
          small,
          ink,
        )
      }
      action(false, 1 - f.spread)
      action(true, f.spread)
      c.saved {
        c.clip(f.body)
        f.rows.foreach { row =>
          val rect = row.rect
          val hover = motion.strength(Hit.Expand(row.space.id))
          c.opacity(rect, 1 - row.dim * (.51f - .18f * hover), row.dim * .85f) {
            if (row.tiles.isEmpty) {
              val active = motion.strength(Hit.Space(row.space.id))
              c.rect(rect, p.accent.opacity(.09f * active), 12)
              c.rect(rect.inset(.5f), p.line.mix(p.accent, active), 12, 1)
              c.text(words("Empty workspace", "空工作区"), rect, small, p.muted, Align.Center)
            }
            row.tiles.foreach { (w, tile) =>
              window(
                c,
                state,
                w,
                tile,
                row,
                motion,
              )
            }
            row.arrows.foreach { (hit, area) =>
              c.icon(
                if (area.cx < rect.cx) Icons.left else Icons.right,
                area.center(16, 16),
                p.muted.mix(p.accent, motion.strength(hit)),
              )
            }
          }
        }
      }
      if (f.spread > 0 && f.overflow > 0) {
        val height = f.body.h
        val scale = height / (height + f.overflow)
        c.rect(
          Rect(f.body.right + 5, f.body.y + f.scroll * scale, 3, height * scale),
          p.muted.opacity(.5f * f.spread),
          2,
        )
      }
    }
  }

  private def window(
      c: Canvas,
      state: Model,
      w: Window,
      rect: Rect,
      row: Row,
      motion: WorkspaceMotion,
  ): Unit = {
    val p = state.theme.colors
    val app = state.appFor(w.app)
    val file = app.flatMap(_.icon)
    val tint = file.flatMap(c.iconTint)
    val color = tint.fold(p.surface)(p.surface.mix(_, .14f))
    val fill = if (w.focused) color.mix(p.accent, .14f) else color
    val hover = motion.strength(Hit.Tile(w.id))
    val radius = (rect.h / 4).min(11 + row.emphasis * 3)
    val edge =
      if (w.focused) p.accent
      else if (w.urgent) p.warm
      else p.line.mix(p.accent.opacity(.6f), hover)
    val stroke = if (w.focused) 2f else 1f
    c.rect(rect, fill.mix(p.text, .065f * hover), radius)
    c.rect(rect.inset(stroke / 2), edge, radius, stroke)
    val caption = if (w.title.nonEmpty) w.title else app.fold(w.app)(_.name)
    val stacked = rect.h < row.rect.h - .5f
    val size = (28 + (if (stacked) 0f else row.emphasis * 12) - row.dim * 8)
      .min(rect.w - 14)
      .min(rect.h - 10)
    if (size >= 8) {
      val room = ((rect.w - 68) / 10).min((rect.h - 32) / 10).max(0).min(1)
      val emphasis = row.emphasis
      val shift = (emphasis + (1 - emphasis) * motion.lift(w.id)) * room * (1 - row.dim)
      val alpha = (emphasis + (1 - emphasis) * hover) * room * (1 - row.dim)
      val vertical = if (stacked) 0f else ((rect.h - 78) / 18).max(0).min(1)
      val textWidth =
        if ((shift > 0 || alpha > 0) && vertical < 1)
          c.width(caption, small).min(rect.w - size - 24)
        else 0f
      val icon = rect
        .center(size, size)
        .offset(
          -(textWidth + 7) / 2 * shift * (1 - vertical),
          -14 * shift * vertical,
        )
      if (!file.exists(c.image(_, icon)))
        Icons.symbol(c, app.fold(w.app)(_.name), w.app, icon, p.text, app.fold("")(_.command))
      // Even in a compressed overview a tile has just one caption, beside or below the icon.
      if (alpha > 0) c.saved {
        c.clip(rect.inset(3))
        val inline = 1 - vertical
        val width = (textWidth + 1) * inline + (rect.w - 16) * vertical
        val x = (icon.right + 7 + (textWidth + 1) / 2) * inline + rect.cx * vertical
        val y = rect.cy * inline + (icon.bottom + 16.5f) * vertical
        c.text(
          caption,
          Rect(x - width / 2, y - 10.5f, width, 21),
          if (vertical > .5f) Font(13, 550) else small,
          p.text.fade(alpha * alpha),
          Align.Center,
        )
      }
    }
    if ((w.focused || w.urgent) && rect.h > 20) c.circle(rect.right - 11, rect.y + 11, 2.7f, edge)
    if (w.floating && rect.h > 30) c.icon(Icons.copy, Rect(rect.x + 7, rect.y + 7, 12, 12), p.muted)
  }
}
