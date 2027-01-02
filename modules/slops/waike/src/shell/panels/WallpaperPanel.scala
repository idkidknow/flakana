package waike.shell.panels

import waike.config.Fields
import waike.shell.preferences.{Catalog, LookPreview}
import waike.shell.*
import waike.shell.Message.*
import waike.ui.View
import waike.ui.View.*

private final class WallpaperPanel(ctx: PanelView) {
  import ctx.*

  private val source = state.wallpaper(output)
  private val choices = bar.wallpaperPlaylist.items
  private val gap = if (available < 420) 8f else 14f
  private val preview = new LookPreview(words, widgets, state.preferences)
  private val field = Fields.output(output).wallpaper
  private val fixedBackground = field.locked(state.preferences)
  private val fixedHint = words("Locked", "已锁定")
  private val canStep = state.canStepWallpaper(output)

  private def arrow(direction: Int): View[Message] = {
    val back = direction < 0
    widgets
      .iconButton(
        if (back) "wallpaper-prev" else "wallpaper-next",
        if (back) Icons.left else Icons.right,
        ChangeWallpaper(direction),
        if (back) words("Previous wallpaper", "上一张壁纸") else words("Next wallpaper", "下一张壁纸"),
        palette.text,
        palette.base,
        34,
        17,
      )
      .enabled(canStep)
  }

  private def lock = stack(icon(Icons.lock, 16, palette.muted)).size(34, 34).tip(fixedHint)

  def wallpaperRow: View[Message] = {
    val tight = width - 2 * pad < 270
    val title = words("Wallpaper", "壁纸")
    val description = Catalog.background(source, words)
    val thumbnail = paint(0, 0) { (c, r, _) =>
      c.saved {
        c.roundClip(r, 7)
        preview.photo(c, r, source, bar.side)
      }
    }.size(if (tight) 34 else 52, if (tight) 26 else 32)
    val caption =
      if (tight && metrics.width(title, body) > 60) label(title, small, palette.text).grow()
      else
        column(1)(
          label(title, body, palette.text),
          label(description, small, palette.muted),
        ).wrapHeight.grow()
    val chevron = Option.when(!fixedBackground && !canStep)(icon(Icons.right, 15, palette.muted))
    val open = widgets
      .button("wallpaper", Show(Panel.Wallpaper), curve = 9)(
        row(if (tight) 5 else 10)((Vector(thumbnail, caption) ++ chevron)*).pad(4, 0)
      )
      .tip(words("Browse wallpapers", "浏览壁纸"), description)
      .grow()
    val actions =
      if (fixedBackground) Some(lock)
      else Option.when(canStep)(row(4)(arrow(-1), arrow(1)).width(72))
    val content = row(6)((Vector(open) ++ actions)*).height(44)
    if (canStep) content.onStep(ChangeWallpaper.apply) else content
  }

  private def gallery: View[Message] = {
    if (choices.isEmpty)
      empty(
        Icons.picture,
        words("Empty playlist", "播放列表为空"),
        words("Add wallpapers in Wallpaper settings", "可在壁纸设置中添加壁纸"),
      ).height(116)
    else {
      val inner = width - 2 * pad
      val columns = if (inner < 206) 1 else 2
      val cell = (inner - (columns - 1) * 12) / columns
      // Keep at least one complete tile between the fixed header and footer.
      val room = available - 40 - 48 - 42 - 2 * gap
      val h = ((cell - 10) * 9 / 16).min(room - 42).max(46)
      val rows = preview.wallpaperRows(output, choices, source, columns, h)(SelectWallpaper.apply)
      column(12)(rows*).scroll("wallpapers").fadeEdges.grow()
    }
  }

  def view: View[Message] = {
    val reset =
      if (fixedBackground) lock
      else
        widgets
          .iconButton(
            "reset",
            Icons.reset,
            ResetWallpaper,
            words("Restore this display’s wallpaper", "还原本屏壁纸"),
            palette.muted,
            palette.surface,
            32,
            16,
          )
          .enabled(field.changed(state.preferences))
    val index = choices.indexOf(source)
    val caption =
      if (index < 0) Catalog.background(source, words) else s"${index + 1} / ${choices.size}"
    column(gap)(
      heading(words("Wallpaper", "壁纸"), Icons.picture, s"$output  ·  $caption", Some(reset)),
      gallery,
      controlsFooter(
        keyButton("settings", words("Wallpaper settings", "壁纸设置"), Icons.gear, WallpaperSettings)
      ),
    )
  }
}
