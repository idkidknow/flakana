package waike.shell.panels

import waike.config.{Background, Fields}
import waike.shell.preferences.{Catalog, LookPreview}
import waike.graphics.*
import waike.shell.*
import waike.shell.Message.*
import waike.ui.View
import waike.ui.View.*

private final class AppearancePanel(ctx: PanelView) {
  import ctx.*

  private val source = state.wallpaper(output)
  private val choices = bar.wallpaperPlaylist.items
  private val gap = if (available < 420) 8f else 14f
  private val preview = new LookPreview(words, widgets, state.preferences)
  private val fixedBackground = state.settings.gui.locked("wallpaper.source", Some(output))
  private val fixedScheme = state.settings.gui.locked("theme.preset")
  private val fixedHint = words("Locked", "已锁定")
  private val swatchGap = if (compact) 5f else 8f
  private val columns = if (width - 2 * pad < 313) 3 else 4
  private val room = available - (40 + 48 + 42 + 29 + 3 * gap)
  private val inlineArrows = room < 80 + 43 + 3 * 65 + 2 * swatchGap
  private val swatchHeight = if (inlineArrows) 54f else 65f
  private val photoWidth = width - 2 * pad - (if (inlineArrows) 84 else 0)
  private val height = (photoWidth * 9 / 16)
    .min(185)
    .min(room - 3 * swatchHeight - 2 * swatchGap - (if (inlineArrows) 0 else 43))
    .max(58)
  private val gridHeight = (room - height - (if (inlineArrows) 0 else 43))
    .min(4 * swatchHeight + 3 * swatchGap)
    .max(swatchHeight)
  private val current = choices.indexOf(source)

  private def name: String =
    if (inlineArrows && source == Background.External) words("System", "保留原壁纸")
    else Catalog.background(source, words)

  private def picture: View[Message] =
    paint(0, height) { (c, r, animation) =>
      c.saved {
        c.roundClip(r, widgets.radius)
        val entering = (animation.value - current).abs.min(1)
        preview.photo(c, r.inset(-8 * entering), source, bar.side, if (inlineArrows) -11 else 0)
        c.rect(r, palette.surface.opacity(entering * .43f))
        val position =
          if (current < 0) choices.size.toString else s"${current + 1} / ${choices.size}"
        val caption =
          if (inlineArrows) Rect(r.x + 6, r.bottom - 26, (r.w - 12).max(0), 20)
          else Rect(r.right - 68, r.y + 10, 58, 22)
        c.rect(caption, Color.Black.opacity(if (inlineArrows) .65f else .49f), 11)
        val text = if (inlineArrows) s"$position  ·  $name" else position
        c.text(text, caption.inset(2), small, Color.White, Align.Center)
      }
    }.value(current.toFloat).height(height)

  private val canStep = state.canStepWallpaper(output)

  private def arrow(direction: Int, fill: Color): View[Message] = {
    val back = direction < 0
    widgets
      .iconButton(
        if (back) "wallpaper-prev" else "wallpaper-next",
        if (back) Icons.left else Icons.right,
        ChangeWallpaper(direction),
        if (back) words("Previous wallpaper", "上一张壁纸") else words("Next wallpaper", "下一张壁纸"),
        palette.text,
        fill,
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
      .button("appearance", Show(Panel.Appearance), curve = 9)(
        row(if (tight) 5 else 10)((Vector(thumbnail, caption) ++ chevron)*).pad(4, 0)
      )
      .tip(words("Appearance", "外观"), description)
      .grow()
    val actions =
      if (fixedBackground) Some(lock)
      else Option.when(canStep)(row(4)(arrow(-1, palette.base), arrow(1, palette.base)).width(72))
    val content = row(6)((Vector(open) ++ actions)*).height(44)
    if (canStep) content.onStep(ChangeWallpaper.apply) else content
  }

  private def gallery: View[Message] = {
    val previous =
      if (fixedBackground) lock else arrow(-1, palette.surface)
    val next =
      if (fixedBackground) box(34, 34).size(34, 34)
      else arrow(1, palette.surface)
    val content =
      if (inlineArrows) row(8)(previous, picture.grow(), next).height(height)
      else
        column(9)(
          picture,
          row(12)(previous, label(name, strong, palette.text, Align.Center).grow(), next).height(34),
        )
    if (canStep) content.onStep(ChangeWallpaper.apply) else content
  }

  def view: View[Message] = {
    val reset = widgets
      .iconButton(
        "reset",
        Icons.reset,
        ResetLook,
        words("Restore palette and this background", "还原配色与本屏壁纸"),
        palette.muted,
        palette.surface,
        32,
        16,
      )
      .enabled(
        Fields.scheme
          .changed(state.preferences) || Fields.output(output).wallpaper.changed(state.preferences)
      )
    // Keep the preview in view unless even one row of swatches would be clipped.
    val scrollTogether = room < height + swatchHeight
    val grid = preview
      .grid(columns, swatchGap, swatchHeight)(ChangePalette.apply)
      .readOnly(fixedScheme)
    val options = column(9)(
      label(
        if (fixedScheme) words("Colors  ·  Locked", "配色  ·  已锁定")
        else words("Colors  ·  All displays", "配色  ·  所有屏幕"),
        body,
        palette.text,
      ),
      if (scrollTogether) grid
      else grid.scroll("palette-grid").maxHeight(gridHeight).fadeEdges.grow(),
    )
    val picker = column(gap)(gallery, options.grow())
    val content = if (scrollTogether) picker.scroll("appearance").fadeEdges else picker
    column(gap)(
      heading(words("Appearance", "外观"), Icons.picture, output, Some(reset)),
      content.grow(),
      controlsFooter(
        keyButton("settings", words("All settings", "全部设置"), Icons.gear, Show(Panel.Settings))
      ),
    )
  }
}
