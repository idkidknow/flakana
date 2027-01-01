package waike.shell

import waike.desktop.Window
import waike.graphics.*
import waike.ui.Palette
import WorkspaceLayout.*
import WorkspacePreview.Caption

private[shell] object WorkspaceMapView {
  val small = Font(12, 550)
  private val title = Font(14, 630)
  private val expand = "M3 9V3H9 M15 3H21V9 M21 15V21H15 M9 21H3V15"
  private val collapse = "M9 3V9H3 M21 9H15V3 M15 21V15H21 M3 15H9V21"

  def toggle(words: Labels, full: Boolean): String =
    if (full) words("Collapse", "收起") else words("All workspaces", "全部工作区")

  // Adjacent windows keep their positions but share one expansion target, including the gaps.
  // Fade that target with the row as it gives way to individual windows.
  private final class RowStyle(val row: Row, motion: WorkspaceMotion) {
    val highlight = row.dim * motion.strength(Hit.Expand(row.space.id))
    val fillAlpha = (1 - .53f * row.dim) * (1 - .75f * highlight)
    val edgeAlpha = (1 - .58f * row.dim) * (1 - highlight)
    val iconAlpha = 1 - .11f * (row.dim - highlight)
    val labelAlpha = 1 - .08f * (row.dim - highlight)
  }

  /** Only the bar draws the marker and numbered strip. Never copy window pixels or titles here. */
  def paintRail(c: Canvas, f: Frame, p: Palette, motion: WorkspaceMotion): Unit = {
    val r = f.panel
    val geometry = motion.geometry
    if (f.spread > 0) c.saved {
      c.clip(f.strip)
      c.opacity(f.strip, f.spread * motion.amount) {
        val width = (f.rail.w - 12).min(38)
        val pill = Rect(f.rail.cx - width / 2, f.body.y, width, f.body.h)
        c.rect(pill, p.surface, 19)
        c.clip(pill)
        val number = Font(13, 650)
        geometry.departingRows.foreach { (index, rect, alpha) =>
          c.text(
            index.toString,
            Rect(f.rail.x, rect.y, f.rail.w, rect.h),
            number,
            p.text.fade(alpha),
            Align.Center,
          )
        }
        f.rows.foreach { row =>
          val s = row.space
          val active = p.secondary.mix(p.accent, geometry.focusedSpace(s.id))
          val selected = geometry.active(s.id)
          val alpha = geometry.rowOpacity(s.id)
          val label = row.label
          val hover = motion.strength(Hit.Space(s.id))
          val fill = active.opacity(.18f * hover).mix(active, selected)
          c.circle(label.cx, label.cy, 15, fill.fade(alpha))
          c.text(
            s.index.toString,
            label,
            number,
            p.text.mix(active.foreground, selected).fade(alpha),
            Align.Center,
          )
          if (s.urgent) c.circle(label.cx + 12, label.cy - 10, 2.5f, p.warm.fade(alpha))
        }
      }
    }
    val edge = if (r.x > f.rail.x) r.x - 5 else r.right + 2
    val marker = Rect(edge, f.marker - 8, 3, 16)
    val visible = if (f.spread == 0) marker else marker.intersection(f.strip)
    c.rect(visible, p.accent.opacity(motion.amount * (1 - f.spread)), 2)
  }

  def paint(
      c: Canvas,
      f: Frame,
      state: Model,
      shape: Attachment.Shape,
      motion: WorkspaceMotion,
      images: Map[Long, WindowImage],
  ): Unit = {
    val theme = state.theme
    val p = theme.colors
    val words = state.labels
    val r = f.panel
    val geometry = motion.geometry

    Chrome.attached(c, shape, theme) {
      val button = f.toggle
      val header = Rect(r.x + 16, button.y, (button.x - r.x - 24).max(1), button.h)
      val pointed = motion.pointed
        .flatMap(id => state.desktop.windows.find(_.id == id))
        .filter(_.title.nonEmpty)
      def heading(caption: String, count: String, opacity: Float): Unit = if (opacity > 0) {
        c.text(caption, header, title, p.text.fade(opacity))
        val end = header.x + c.width(caption, title) + 10
        if (end + pointed.fold(c.width(count, small))(_ => 48f) < header.right)
          c.text(
            pointed.fold(count)(_.title),
            Rect(end, header.y, header.right - end, header.h),
            small,
            (if (pointed.isDefined) p.accent else p.muted).fade(opacity),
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
        geometry.departingRows.foreach { (_, rect, alpha) =>
          c.rect(rect.inset(.5f), p.line.fade(alpha), 12, 1)
        }
        geometry.departingTiles.foreach { (rect, alpha) =>
          c.rect(rect, p.surface.fade(alpha), 11)
          c.rect(rect.inset(.5f), p.line.fade(alpha), 11, 1)
        }
        def card(style: RowStyle, w: Window, tile: Rect): Unit =
          c.opacity(tile, geometry.tileOpacity(w.id)) {
            window(c, state, w, tile, style, motion, images.get(w.id))
          }
        f.rows.foreach { row =>
          val rect = row.rect
          val id = row.space.id
          val style = new RowStyle(row, motion)
          val highlight = style.highlight
          val radius = 12 - row.dim
          c.opacity(rect, geometry.rowOpacity(id)) {
            c.rect(rect, p.accent.opacity(.13f * highlight), radius)
            val empty = geometry.empty(id)
            if (empty > 0) {
              val active = motion.strength(Hit.Space(id))
              val rest = empty * (1 - highlight)
              val line = p.line.mix(p.accent, active).fade(rest * (1 - .1f * row.dim))
              c.rect(rect, p.surface.fade(.14f * row.dim * rest), radius)
              c.rect(rect, p.accent.opacity(.09f * active * rest), radius)
              c.rect(rect.inset(.5f), line, radius - .5f * row.dim, 1)
              c.text(
                words("Empty workspace", "空工作区"),
                rect,
                small,
                p.muted.mix(p.accent, highlight).fade(empty * style.labelAlpha),
                Align.Center,
              )
            }
            row.tiles.foreach { (w, tile) =>
              if (!f.transfers(w.id)) card(style, w, tile)
            }
            row.arrows.foreach { (hit, area) =>
              c.icon(
                if (area.cx < rect.cx) Icons.left else Icons.right,
                area.center(16, 16),
                p.muted.mix(p.accent, motion.strength(hit)).fade(style.iconAlpha),
              )
            }
            if (highlight > 0)
              c.rect(rect.inset(.6f), p.accent.opacity(.55f * highlight), radius - .6f, 1.2f)
          }
        }
        f.crossing.foreach { (row, w, tile) =>
          card(new RowStyle(row, motion), w, tile)
        }
      }
      // The last row's line lives in the panel padding, just beyond the body clip.
      f.rows.foreach { row =>
        if (row.dim < 1 && row.rect.bottom <= f.body.bottom + .5f) {
          val strength = .6f + .4f * geometry.active(row.space.id)
          row.viewport.foreach { line =>
            indicator(
              c,
              line,
              row.rect.bottom + 5,
              p.accent.fade(strength * (1 - row.dim) * line.opacity),
            )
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

  private def indicator(c: Canvas, line: Viewport, y: Float, color: Color): Unit = {
    val a = line.left + 1
    val b = line.right - 1
    if (b <= a) return
    if (line.leftRise == 0 && line.rightRise == 0) c.line(a, y, b, y, color, 2)
    else {
      // Fade only the raised tips. Short intersections must leave room for both curves.
      val run = ((b - a) / 2).min(7)
      c.gradient(Point(a, y - 5), Point(a, y - .5f), color.fade(0), color.fade(.55f), color) {
        c.path(Color.White, 2) { path =>
          path.move(a, y - line.leftRise)
          path.cubic(a + run * .22f, y - line.leftRise / 3, a + run * .55f, y, a + run, y)
          path.line(b - run, y)
          path.cubic(
            b - run * .55f,
            y,
            b - run * .22f,
            y - line.rightRise / 3,
            b,
            y - line.rightRise,
          )
        }
      }
    }
  }

  private def window(
      c: Canvas,
      state: Model,
      w: Window,
      rect: Rect,
      style: RowStyle,
      motion: WorkspaceMotion,
      image: Option[WindowImage],
  ): Unit = {
    val p = state.theme.colors
    val row = style.row
    val app = state.appFor(w.app)
    val file = app.flatMap(_.icon)
    val tint = file.flatMap(c.iconTint)
    val color = tint.fold(p.surface)(p.surface.mix(_, .14f))
    val focus = motion.geometry.focus(w.id)
    val fill = color.mix(p.accent, .14f * focus)
    val hover = motion.strength(Hit.Tile(w.id))
    // A workspace number previews its destination without simulating a pointer over the tile.
    val destination =
      if (row.space.window.contains(w.id)) motion.strength(Hit.Space(row.space.id)) else 0f
    val radius = (rect.h / 4).min(11 + row.emphasis * 3)
    val idle = if (w.urgent) p.warm else p.line.mix(p.secondary, hover.max(destination))
    val edge = idle.mix(p.accent, focus)
    val stroke = 1f + focus.max(destination)
    c.rect(rect, fill.mix(p.text, .065f * hover).fade(style.fillAlpha), radius)
    val name = app.fold(w.app)(_.name)
    val caption = if (w.title.nonEmpty) w.title else name
    def icon(area: Rect, ink: Color): Unit =
      if (!file.exists(c.image(_, area, alpha = style.iconAlpha)))
        Icons.symbol(c, name, w.app, area, ink.fade(style.iconAlpha), app.fold("")(_.command))

    val preview = for {
      img <- image
      plan <- WorkspacePreview.fit(rect, img.aspect, motion.fading(w.id))
    } yield (img, plan)
    val alpha = if (preview.isDefined) motion.photo(w.id) else 0f
    c.opacity(rect, 1 - alpha) {
      placeholder(c, state, w, rect, row, motion, caption, icon)
    }
    preview.foreach { (img, plan) =>
      c.opacity(rect, alpha) {
        c.saved {
          c.roundClip(rect, radius)
          c.saved {
            c.roundClip(plan.image, 7)
            c.thumbnail(img, plan.image)
            if (hover > 0) c.rect(plan.image, Color.White.opacity(.08f * hover))
          }
          if (plan.caption == Caption.Overlay) {
            val bottom = Rect(rect.x, rect.bottom - 42, rect.w, 42)
            c.gradient(
              bottom.origin,
              Point(bottom.x, bottom.bottom),
              Color.Transparent,
              Color.Black.opacity(.63f),
              Color.Black.opacity(.85f),
            )(c.rect(bottom, Color.White))
          }
        }
        if (plan.caption != Caption.Hidden) previewLabel(c, p, plan, caption, name, icon)
      }
    }
    c.rect(rect.inset(stroke / 2), edge.fade(style.edgeAlpha), radius, stroke)
    if ((focus > 0 || w.urgent) && rect.h > 20)
      c.circle(
        rect.right - 11,
        rect.y + 11,
        2.7f,
        edge.fade(style.iconAlpha * (if (w.urgent) 1 else focus * (1 - alpha))),
      )
    if (w.floating && rect.h > 30)
      c.icon(Icons.copy, Rect(rect.x + 7, rect.y + 7, 12, 12), p.muted.fade(style.iconAlpha))
  }

  private def previewLabel(
      c: Canvas,
      p: Palette,
      plan: WorkspacePreview.Fit,
      caption: String,
      name: String,
      drawIcon: (Rect, Color) => Unit,
  ): Unit = {
    val label = plan.label
    val ink = if (plan.caption == Caption.Overlay) Color.White else p.text
    val detail = plan.caption == Caption.Beside && label.w >= 105 && label.h >= 56 &&
      name.nonEmpty && name != caption
    val large = detail && label.w >= 160
    val size = if (large) 30f else if (detail) 22f else 18f
    val gap = if (large) 12 else 6
    val font = if (large) Font(13, 550) else small
    val space = label.w - size - gap
    val shift =
      if (plan.caption == Caption.Below) (space - c.width(caption, font)).max(0) / 2 else 0f
    drawIcon(Rect(label.x + shift, label.cy - size / 2, size, size), ink)
    val text = Rect(label.x + shift + size + gap, label.cy - 9, space - shift, 18)
    c.text(caption, text.offset(0, if (detail) -10 else 0), font, ink)
    if (detail) c.text(name, text.offset(0, 10), small, p.muted)
  }

  private def placeholder(
      c: Canvas,
      state: Model,
      w: Window,
      rect: Rect,
      row: Row,
      motion: WorkspaceMotion,
      caption: String,
      drawIcon: (Rect, Color) => Unit,
  ): Unit = {
    val p = state.theme.colors
    val hover = motion.strength(Hit.Tile(w.id))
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
      drawIcon(icon, p.text)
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
  }
}
