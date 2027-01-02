package waike.shell.preferences

import waike.config.{Limits, Fields, Side}
import waike.graphics.*
import waike.shell.Icons
import waike.ui.View
import waike.ui.View.*
import waike.shell.preferences.Edit.*

private[preferences] final class DisplayPages(form: Form) {
  import form.*

  private val bar = prefs.bar(output)

  private def colors: View[Edit] = {
    val field = Fields.scheme
    val columns = if (width >= 489) 6 else if (width >= 312) 4 else 3
    val spacing = if (narrow) 6f else 9f
    val h = if (narrow || short) 60f else 68f
    val customize = widgets
      .button("customize-palette", EditPalette, p.accent.opacity(.12f), 10)(
        row(6)(
          icon(Icons.edit, 15, p.accent),
          label(words("Customize", "自定义"), small, p.accent),
        ).pad(9, 0)
      )
      .height(28)
    column(6)(
      row(8)(
        label(words("Colors", "配色方案"), strong, p.text),
        label(
          if (narrow && !prefs.settings.gui.remember) words("Session only", "仅本次会话")
          else words("All displays", "所有屏幕"),
          small,
          p.muted,
        ).grow(),
        if (field.locked(prefs) || Fields.palettes.locked(prefs))
          mark(if (field.locked(prefs)) field else Fields.palettes)
        else row(6)(mark(Fields.palettes, false), mark(field, false), customize),
      ).height(28),
      preview.grid(columns, spacing, h)(Change(field, _)).readOnly(field.locked(prefs)),
    ).keyed(field.key)
  }

  def appearance: View[Edit] = scroll(
    column(gap)(
      colors,
      group(
        number(Fields.radius, Limits.radius),
        number(Fields.opacity, Limits.opacity),
        toggle(Fields.motion),
      ),
      column(8)(section(words("Fonts & icons", "字体与图标")), group(Fields.typography.map(editText)*)),
    )
  )

  private def diagram: View[Nothing] = paint(0, 131) { (c, r, _) =>
    c.saved {
      c.roundClip(r, widgets.radius)
      preview.photo(c, r, state.wallpaper(output), bar.side)
      val factor = r.h / 460
      val margin = bar.margin * factor
      val w = bar.width * factor
      val radius = prefs.settings.theme.radius * factor
      val left = bar.side == Side.Left
      val reserved = if (bar.enabled && bar.reserve) bar.zone * factor else 0f
      val x = if (left) r.x + reserved else r.x
      val window = Rect(x + 9, r.y + 12, r.w - reserved - 18, r.h - 24)
      val first = window.copy(w = (window.w * .56f).max(0))
      val second =
        Rect(first.right + 6, window.y, (window.right - first.right - 6).max(0), window.h)
      c.rect(first, p.base.opacity(.88f), radius)
      c.rect(first.inset(.6f), p.accent, radius, 1.2f)
      c.rect(second, p.surface.opacity(.88f), radius)
      for (i <- 0 until 3)
        c.circle(first.x + 9 + i * 6, first.y + 9, 1.65f, Vector(p.warm, p.secondary, p.accent)(i))
      for (i <- 0 until 6) {
        val a = first.x + 10 + (if (i % 3 == 1) 7 else 0)
        val b = a + first.w * Vector(.41f, .54f, .62f, .35f, .48f, .29f)(i)
        c.line(
          a,
          first.y + 23 + i * 8,
          b,
          first.y + 23 + i * 8,
          if (i % 3 == 0) p.accent else p.muted.opacity(.6f),
          2,
        )
      }
      c.icon(Icons.picture, second.center(26, 26), p.muted)
      if (bar.enabled) {
        val rail =
          Rect(if (left) r.x + margin else r.right - margin - w, r.y + margin, w, r.h - margin * 2)
        val rad = if (margin == 0) 0f else radius
        c.rect(rail, p.base.opacity(prefs.settings.theme.opacity), rad)
        c.rect(rail.inset(.5f), p.text.opacity(.22f), rad, 1)
        c.circle(rail.cx, rail.y + w * .61f, w * .29f, p.accent)
        for (i <- 0 to 2)
          c.circle(rail.cx, rail.y + w * 1.35f + 7 * i, 1.7f, if (i == 1) p.accent else p.muted)
        c.rect(rail.center(w * .4f, 14), p.secondary, w * .2f)
        c.circle(rail.cx, rail.bottom - 10, 2.6f, p.warm, 1.5f)
      }
    }
  }.height(131)

  def layout: View[Edit] = {
    val last = bar.enabled && !state.connected.exists(n =>
      n != output && prefs
        .bar(n)
        .enabled && (output.nonEmpty || !Fields.output(n).enabled.inherited(prefs))
    )
    val message = if (last || !bar.enabled) "waike --toggle settings" else ""
    val position = choices(display.side, Side.values.toVector)
    val controls = group(
      toggle(display.enabled, message).height(65),
      if (width < 525) position else position.height(66),
    )
    val placement =
      if (width < 525) column(gap)(diagram, controls)
      else row(12)(diagram.width(197), controls.grow()).height(131)
    scopedPage(
      words("Display", "屏幕"),
      column(gap)(
        placement,
        group(
          number(display.width, Limits.width),
          number(display.margin, Limits.margin),
          toggle(display.reserve),
        ),
        form.link(
          "layout-modules",
          Icons.overview,
          words("Arrange modules", "排列与配置模块"),
          Navigate(Page.Modules),
        ),
      ),
    )
  }
}
