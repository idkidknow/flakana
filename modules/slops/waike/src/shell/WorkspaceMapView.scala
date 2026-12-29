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
      full: Boolean,
      hot: Option[Hit],
      reveal: Float,
  ): Unit = {
    val theme = state.theme
    val p = theme.colors
    val words = state.labels
    val r = f.panel

    if (f.spread > 0) c.saved {
      c.clip(f.strip)
      c.opacity(f.strip, f.spread) {
        c.rect(f.strip, p.base)
        val width = (f.rail.w - 12).min(38)
        val pill = Rect(f.rail.cx - width / 2, f.body.y, width, f.body.h)
        c.rect(pill, p.surface, 19)
        c.clip(pill)
        f.rows.foreach { row =>
          val s = row.space
          val active = if (s.focused) p.accent else p.secondary
          val label = row.label
          if (s.active || hot.contains(Hit.Space(s.id)))
            c.circle(label.cx, label.cy, 15, if (s.active) active else active.opacity(.18f))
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
    val anchor = f.rows.find(_.space == f.main)
    anchor
      .filter(row => f.spread == 0 || f.strip.contains(Point(f.rail.cx, row.label.cy)))
      .foreach { row =>
        val edge = if (r.x > f.rail.x) r.x - 5 else r.right + 2
        c.rect(Rect(edge, row.label.cy - 8, 3, 16), p.accent, 2)
      }

    Chrome.attached(c, r, bar.side, theme, reveal) {
      val s = f.main
      val caption =
        if (full) toggle(words, false)
        else
          words(s"Workspace ${s.index}", s"工作区 ${s.index}") + (if (s.name.isEmpty) ""
                                                               else " · " + s.name)
      val count =
        if (full) words(s"${f.total} total", s"${f.total} 个工作区")
        else words(if (f.count == 1) "1 window" else s"${f.count} windows", s"${f.count} 个窗口")
      val button = f.toggle
      val header = Rect(r.x + 16, button.y, (button.x - r.x - 24).max(1), button.h)
      c.text(caption, header, title, p.text)
      val end = header.x + c.width(caption, title) + 10
      if (end + c.width(count, small) < header.right)
        c.text(count, Rect(end, header.y, header.right - end, header.h), small, p.muted)
      c.rect(button, if (hot.contains(Hit.Toggle)) p.surface.mix(p.accent, .18f) else p.surface, 10)
      c.icon(if (full) collapse else expand, Rect(button.x + 10, button.cy - 7, 14, 14), p.muted)
      c.text(
        toggle(words, full),
        Rect(button.x + 31, button.y, (button.w - 36).max(0), button.h),
        small,
        p.muted,
      )
      c.saved {
        c.clip(f.body)
        f.rows.foreach { row =>
          val rect = row.rect
          val faded = row.dim > 0
          val hover = hot.contains(Hit.Expand(row.space.id)) && faded
          c.opacity(rect, 1 - row.dim * (if (hover) .33f else .51f), row.dim > .72f) {
            if (row.tiles.isEmpty) {
              val active = hot.contains(Hit.Space(row.space.id))
              if (active) c.rect(rect, p.accent.opacity(.09f), 12)
              c.rect(rect.inset(.5f), if (active) p.accent else p.line, 12, 1)
              c.text(words("Empty workspace", "空工作区"), rect, small, p.muted, Align.Center)
            }
            row.tiles.foreach { (w, tile) =>
              window(
                c,
                state,
                w,
                tile,
                !faded && hot.contains(Hit.Tile(w.id)),
                row.dim,
                row.space.id == s.id,
              )
            }
            row.arrows.foreach { (hit, area) =>
              c.icon(
                if (area.cx < rect.cx) Icons.left else Icons.right,
                area.center(16, 16),
                if (hot.contains(hit)) p.accent else p.muted,
              )
            }
          }
        }
      }
      if (f.spread == 1 && f.overflow > 0) {
        val height = f.body.h
        val scale = height / (height + f.overflow)
        c.rect(
          Rect(f.body.right + 5, f.body.y + f.scroll * scale, 3, height * scale),
          p.muted.opacity(.5f),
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
      hovered: Boolean,
      dim: Float,
      primary: Boolean,
  ): Unit = {
    val p = state.theme.colors
    val app = state.appFor(w.app)
    val file = app.flatMap(_.icon)
    val tint = file.flatMap(c.iconTint)
    val color = tint.fold(p.surface)(p.surface.mix(_, .14f))
    val fill = if (w.focused) color.mix(p.accent, .14f) else color
    val radius = (rect.h / 4).min(if (primary) 14 else 11)
    val edge =
      if (w.focused) p.accent
      else if (w.urgent) p.warm
      else if (hovered) p.accent.opacity(.6f)
      else p.line
    val stroke = if (w.focused) 2f else 1f
    c.rect(rect, if (hovered) fill.mix(p.text, .065f) else fill, radius)
    c.rect(rect.inset(stroke / 2), edge, radius, stroke)
    val caption = if (w.title.nonEmpty) w.title else app.fold(w.app)(_.name)
    val label = (primary || hovered) && dim == 0 && rect.w >= 78 && rect.h >= 42
    val stacked = rect.h < 88
    val size = (if (stacked) 28f else 40f).min(rect.w - 14).min(rect.h - 10).min(40 - dim * 20)
    if (size >= 8) {
      val inline = label && stacked
      val textWidth = if (inline) c.width(caption, small).min(rect.w - size - 24) else 0f
      val icon = rect
        .center(size, size)
        .offset(if (inline) -(textWidth + 7) / 2 else 0, if (label && !inline) -14 else 0)
      if (!file.exists(c.image(_, icon)))
        Icons.symbol(c, app.fold(w.app)(_.name), w.app, icon, p.text, app.fold("")(_.command))
      if (inline)
        c.text(caption, Rect(icon.right + 7, rect.y, textWidth + 1, rect.h), small, p.text)
      else if (label)
        c.text(
          caption,
          Rect(rect.x + 8, icon.bottom + 6, rect.w - 16, 21),
          Font(13, 550),
          p.text,
          Align.Center,
        )
    }
    if ((w.focused || w.urgent) && rect.h > 20) c.circle(rect.right - 11, rect.y + 11, 2.7f, edge)
    if (w.floating && rect.h > 30) c.icon(Icons.copy, Rect(rect.x + 7, rect.y + 7, 12, 12), p.muted)
  }
}
