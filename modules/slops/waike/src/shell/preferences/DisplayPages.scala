package waike.shell.preferences

import waike.config.{Background, Limits, Fields, Side}
import waike.graphics.*
import waike.shell.Icons
import waike.ui.{Insets, View}
import waike.ui.View.*
import waike.shell.preferences.Edit.*

private[preferences] final class DisplayPages(form: Form) {
  import form.*

  private val bar = prefs.bar(output)
  private val wallpaper = state.wallpaper(output)
  private val temporary = !prefs.settings.gui.remember

  private def gallery: View[Edit] = {
    val choices = bar.wallpaperPlaylist.items
    val current = choices.indexOf(wallpaper)
    val locked = display.wallpaper.locked(prefs)
    val h = (height - 425f).min(192).min(width * .5f).max(98)
    val name = Catalog.background(wallpaper, words)
    val caption = if (current < 0) choices.size.toString else s"${current + 1} / ${choices.size}"
    val plate = Color.Black.opacity(.46f)
    def arrow(id: String, path: String, title: String, delta: Int) =
      symbol("wallpaper-" + id, path, Step(delta), title, 34, Color.White, plate).enabled(
        !locked && choices.nonEmpty && (current < 0 || choices.size > 1)
      )

    val image = paint(0, h) { (c, r, s) =>
      c.saved {
        c.roundClip(r, widgets.radius)
        val move = (s.value - current).abs.min(1)
        preview.photo(c, r.inset(-move * 8), wallpaper, bar.side, -12)
        c.rect(r, p.surface.opacity(move * .35f))
        c.gradient(
          Point(r.x, r.bottom - 82),
          Point(r.x, r.bottom),
          Color.Transparent,
          Color.Black.opacity(.8f),
        ) {
          c.rect(r, Color.White)
        }
        val badge = Rect(r.right - 94, r.y + 12, 82, 26)
        c.rect(badge, plate, 13)
        c.icon(
          if (locked) Icons.lock else Icons.apps,
          Rect(badge.x + 10, badge.cy - 7, 14, 14),
          Color.White,
        )
        c.text(caption, badge.copy(x = badge.x + 25, w = 51), small, Color.White, Align.Center)
        c.rect(r.inset(1), Color.White.opacity(s.hover * .5f), widgets.radius, 1.7f)
        if (s.focusVisible) c.rect(r.inset(2), p.accent, widgets.radius, 2)
      }
    }.value(current.toFloat)
      .keyed("browse-wallpapers")
      .onClick(BrowseWallpapers)
      .tip(words("Browse wallpapers", "浏览壁纸"))
      .readOnly(locked)
    val controls = column()(
      space,
      row(8)(
        label(name, Font(if (tiny) 14 else 17, 650), Color.White).grow(),
        arrow("prev", Icons.left, words("Previous wallpaper", "上一张壁纸"), -1),
        arrow("next", Icons.right, words("Next wallpaper", "下一张壁纸"), 1),
      ).height(34),
    ).pad(Insets(17, 0, 12, 12))
    context(display.wallpaper, stack(image, controls).height(h).keyed(display.wallpaper.key))
  }

  def wallpapers: View[Edit] = {
    val choices = prefs.settings.backgrounds(output)
    val columns = if (tiny) 1 else if (width > 530 && choices.size > 6) 3 else 2
    val cell = (width - (columns - 1) * 12) / columns
    val h = (cell * .55f).min(165).max(88)
    def tile(image: Background, index: Int): View[Edit] = {
      val current = image == wallpaper
      val text = Catalog.background(image, words)
      val photo = paint(0, h) { (c, r, _) =>
        c.saved {
          c.roundClip(r, widgets.radius)
          preview.photo(c, r, image, bar.side)
          if (current) {
            val x = r.right - 20
            val y = r.y + 20
            c.circle(x, y, 13, p.accent)
            c.icon(Icons.check, Rect(x - 8, y - 8, 16, 16), p.ink, 2.3f)
          }
        }
      }.height(h)
      val caption = row(6)(
        label(text, body, if (current) p.accent else p.text, keepEnd = true).grow(),
        if (image == prefs.base.display(output).wallpaper) icon(Icons.reset, 14, p.muted)
        else box(0, 0),
      ).height(29).pad(6, 0)
      val hint = image match {
        case Background.Image(file) => file.toString
        case _ if image == prefs.base.display(output).wallpaper =>
          words("From configuration", "跟随配置")
        case _ => text
      }
      widgets
        .button(
          "background-" + index,
          PickWallpaper(image),
          if (current) p.accent.opacity(.14f) else p.surface,
          widgets.radius + 4,
        )(
          column(3)(photo, caption).pad(5)
        )
        .grow()
        .tip(hint)
    }
    val rows = choices.zipWithIndex
      .grouped(columns)
      .map { line =>
        val tiles =
          line.map((image, index) => tile(image, index)) ++ Vector.fill(columns - line.size)(space)
        row(12)(tiles*).height(h + 42)
      }
      .toVector
    scopedPage(
      words("Display", "屏幕"),
      column(12)(
        (rows :+ link(
          "custom-source",
          Icons.edit,
          words("Enter a path or color", "输入路径或颜色"),
          Input(InputTarget.Source),
        ).enabled(!display.wallpaper.locked(prefs)))*
      ),
      wallpaper = true,
    )
  }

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
        label(words("Colors", "配色方案"), body, p.text),
        label(
          if (temporary) words("All displays · Session only", "所有屏幕 · 仅本次")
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

  def appearance: View[Edit] = scopedPage(
    if (temporary) words("Wallpaper · Session only", "壁纸 · 仅本次") else words("Wallpaper", "壁纸"),
    column(gap)(
      gallery,
      colors,
      group(
        number(Fields.radius, Limits.radius),
        number(Fields.opacity, Limits.opacity),
        toggle(Fields.motion),
      ),
      column(8)(section(words("Fonts & icons", "字体与图标")), group(Fields.typography.map(editText)*)),
    ),
    wallpaper = true,
  )

  private def diagram: View[Nothing] = paint(0, 131) { (c, r, _) =>
    c.saved {
      c.roundClip(r, widgets.radius)
      preview.photo(c, r, wallpaper, bar.side)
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
