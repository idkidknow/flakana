package waike.shell.preferences

import waike.config.{Background, Preferences, Scheme, Side}
import waike.graphics.*
import waike.shell.{Icons, Labels, Wallpaper}
import waike.ui.{View, Widgets}
import waike.ui.View.*

private[waike] final class LookPreview(words: Labels, widgets: Widgets, prefs: Preferences) {
  private val palette = widgets.colors
  private val theme = prefs.settings.theme
  private val configured = prefs.base.theme.preset

  def grid[A](columns: Int, gap: Float, height: Float)(select: String => A): View[A] = {
    val choices = theme.schemes
    val rows = choices
      .grouped(columns)
      .map { line =>
        val buttons = line.map(choice => swatch(choice, height)(select))
        row(gap)((buttons ++ Vector.fill(columns - buttons.size)(space))*).height(height)
      }
      .toVector
    column(gap)(rows*)
  }

  def photo(c: Canvas, r: Rect, source: Background, side: Side, offset: Float = 0): Unit =
    source match {
      case Background.External =>
        c.gradient(
          r.origin,
          Point(r.right, r.bottom),
          palette.surface,
          palette.accent.mix(palette.surface, .8f),
        ) {
          c.rect(r, Color.White)
        }
        val size = r.h.min(88) * .48f
        c.icon(Icons.monitor, r.center(size, size).offset(0, offset), palette.accent)
      case Background.Solid(rgb) => c.rect(r, Color.rgb(rgb))
      case Background.Image(file) =>
        c.photo(file.toString, r) match {
          case PhotoStatus.Ready => ()
          case PhotoStatus.Loading => c.rect(r, palette.surface)
          case PhotoStatus.Missing =>
            c.rect(r, palette.surface)
            if (r.w < 80) c.icon(Icons.picture, r.center(16, 16), palette.muted)
            else
              c.text(
                words("Image unavailable", "图片不可用"),
                r.offset(0, offset),
                Font(14, 550),
                palette.muted,
                Align.Center,
              )
        }
      case _ =>
        val key = s"wallpaper/$source/$side/$palette"
        c.cached(key, 704, 396, r) { canvas =>
          Wallpaper.paint(canvas, Size(704, 396), source, palette, side)
        }
    }

  private def swatch[A](choice: Scheme, height: Float)(
      select: String => A
  ): View[A] = {
    val selected = theme.preset == choice.id
    val colors = choice.colors
    val key = choice.id
    val title = Catalog.palette(choice, words)
    val sampleHeight = (height - 35).max(24)
    val sample = paint(0, sampleHeight) { (c, r, s) =>
      val radius = (r.w * .19f).min(r.h * .33f)
      c.rect(r, colors.base, 9)
      c.rect(r.inset(.5f), palette.text.opacity(.16f), 9, 1)
      c.circle(r.cx - radius * 1.12f, r.cy, radius, colors.warm)
      c.circle(r.cx + radius * 1.12f, r.cy, radius, colors.secondary)
      c.circle(r.cx, r.cy, radius + 1.5f, colors.base)
      c.circle(r.cx, r.cy, radius, colors.accent)
      if (s.value > 0) {
        val size = radius * (1 + .48f * s.value)
        c.icon(Icons.check, r.center(size, size), colors.ink.opacity(s.value), 2.5f)
      }
    }.value(if (selected) 1 else 0).height(sampleHeight)
    widgets
      .button(
        "color-" + key,
        select(choice.id),
        if (selected) palette.accent.opacity(.16f) else palette.surface,
        12,
      )(
        column(4)(
          sample,
          label(title, Font(12, 500), if (selected) palette.accent else palette.text, Align.Center),
        )
          .pad(if (height < 60) 4 else 6, if (height < 60) 4 else 7)
      )
      .height(height)
      .tip(
        if (choice.id == configured) title + words(" · From configuration", " · 跟随配置") else title
      )
      .grow()
  }
}
