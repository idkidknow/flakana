package waike.shell.panels

import waike.shell.*
import waike.shell.Message.*
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*

private final class SearchPanel(ctx: PanelView) {
  import ctx.*

  private def avatar(
      name: String,
      program: String,
      colorIndex: Int,
      file: Option[String],
  ): View[Nothing] =
    paint(32, 32) { (c, r, _) =>
      val tint =
        Vector(palette.accent, palette.secondary, palette.warm)(Math.floorMod(colorIndex, 3))
      if (!file.exists(c.image(_, r.inset(1)))) {
        c.rect(r, tint.opacity(.15f), 10)
        Icons.symbol(c, name, program, r.center(19, 19), tint)
      }
    }.size(32, 32)

  def search: View[Message] = {
    val apps = popup.panel != Panel.Windows
    val placeholder =
      if (stackSearch) words("Search", "搜索")
      else if (popup.panel == Panel.Home) words("Search apps and windows", "搜索应用和窗口")
      else if (!apps) words("Search windows", "搜索窗口")
      else if (state.shortcuts.nonEmpty && !compact) words("Apps and shortcuts", "应用和快捷方式")
      else words("Search apps", "搜索应用")
    val field = widgets.textField("query", popup.query, placeholder)(Query.apply)
    row(6)(
      icon(Icons.search, 19, palette.accent),
      field.grow(),
      if (popup.query.nonEmpty)
        widgets.iconButton(
          "clear",
          Icons.close,
          Query(""),
          words("Clear", "清空"),
          palette.muted,
          palette.base,
          26,
          14,
        )
      else if (stackSearch) box(0, 0)
      else if (popup.panel == Panel.Home) icon(Icons.enter, 16, palette.muted)
      else label(results.length.toString, small, palette.muted, Align.End).width(38),
    ).pad(14, 0).surface(palette.surface, widgets.radius, palette.accent.opacity(.34f)).height(50)
  }

  private def resultRow(index: Int): View[Message] = {
    val result = results(index)
    val selected = popup.selected == index
    val colorIndex =
      if (popup.panel == Panel.Home) result.launch.fold(result.symbol)(_.id).hashCode
      else index
    val leading = avatar(result.name, result.symbol, colorIndex, result.icon)
    val name = label(result.name, body, palette.text)
    val title =
      if (result.detail.isBlank || result.detail.equalsIgnoreCase(result.name)) name.grow()
      else column(2)(name, label(result.detail, small, palette.muted)).wrapHeight.grow()
    val hint =
      if (result.expandable) {
        val open = popup.openGroup.contains(result.id)
        val help =
          if (open) words("Collapse", "收起") + "  ·  Alt+↑"
          else words("Show windows", "展开窗口") + "  ·  Alt+↓"
        widgets
          .button(result.disclosure, ToggleWindows(result.id), palette.surface, 12)(
            row(3)(
              label(result.count.toString, small, palette.text),
              icon(if (open) Icons.up else Icons.down, 15, palette.accent),
            ).pad(9, 0)
          )
          .wrapWidth
          .height(28)
          .tip(help)
      } else if (selected) icon(Icons.enter, 17, palette.accent)
      else box(0, 0)
    val inset = if (result.child) 31f else 11f
    val button = widgets
      .button(
        result.key,
        result.action,
        if (selected) palette.accent.opacity(.12f) else Color.Transparent,
        12,
      )(row(10)(leading, title, hint).pad(Insets(inset, 6, 11, 6)))
      .height(55)
    result.launch.fold(button) { launch =>
      val middle = button.onMiddle(launch)
      if (result.action == launch) middle
      else middle.tip(result.detail + "  ·  " + words("New instance", "新开应用") + "  Shift+Enter")
    }
  }

  def launcher: View[Message] = {
    val apps = popup.panel == Panel.Launcher
    val rows = lazyColumn(results.indices, PanelView.resultStride - 3, 3)(i => results(i).key)(
      resultRow
    ).keyed("results").grow()
    val list =
      if (results.nonEmpty && popup.selected < 0)
        column(4)(
          label(
            words("Result changed. Use ↑ or ↓ to select again.", "目标已变更，请用 ↑ ↓ 重新选择"),
            small,
            palette.warm,
          ).height(20),
          rows,
        ).grow()
      else if (results.nonEmpty) rows
      else if (popup.query.nonEmpty) empty(Icons.search, words("No matches", "没有匹配项"))
      else if (apps) empty(Icons.apps, words("No applications", "暂无应用"))
      else empty(Icons.windows, words("No open windows", "没有打开的窗口"))
    val shortcuts =
      if (apps)
        List(
          ("terminal", Icons.terminal, state.settings.commands.terminal),
          ("files", Icons.files, state.settings.commands.files),
        ).collect {
          case (id, path, args) if args.nonEmpty =>
            widgets.iconButton(
              id,
              path,
              Run(args),
              words(id.capitalize, if (id == "terminal") "终端" else "文件管理器"),
              palette.muted,
              palette.surface,
              30,
              16,
            )
        }
      else Nil
    val settings = widgets.iconButton(
      "settings",
      Icons.gear,
      Show(Panel.Settings),
      words("Waike settings", "Waike 设置"),
      palette.muted,
      palette.surface,
      30,
      17,
    )
    val tools = row(5)((shortcuts :+ settings)*).height(30)
    if (popup.panel == Panel.Home) column(14)(search, list)
    else if (stackSearch) column(14)(search, list, row()(space, tools).height(30))
    else column(14)(row(9)(search.grow(), tools).height(50), list)
  }
}
