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
      index: Int,
      file: Option[String],
  ): View[Nothing] =
    paint(32, 32) { (c, r, _) =>
      val tint = Vector(palette.accent, palette.secondary, palette.warm)(index.abs % 3)
      if (!file.exists(c.image(_, r.inset(1)))) {
        c.rect(r, tint.opacity(.15f), 10)
        Icons.symbol(c, name, program, r.center(19, 19), tint)
      }
    }.size(32, 32)

  def search: View[Message] = {
    val apps = popup.panel != Panel.Windows
    val placeholder =
      if (stackSearch) words("Search", "搜索")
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

  def launcher: View[Message] = {
    val apps = popup.panel == Panel.Launcher
    val rows =
      lazyColumn(results.indices, PanelView.resultStride - 3, 3)(i => "result-" + results(i).id) {
        index =>
          val result = results(index)
          val selected = popup.selected == index
          val leading = avatar(result.name, result.symbol, index, result.icon)
          val name = label(result.name, body, palette.text)
          val title =
            if (result.detail.isBlank || result.detail.equalsIgnoreCase(result.name)) name.grow()
            else column(2)(name, label(result.detail, small, palette.muted)).wrapHeight.grow()
          val hint = if (selected) icon(Icons.enter, 17, palette.accent) else box(0, 0)
          widgets
            .button(
              "result-" + result.id,
              result.action,
              if (selected) palette.accent.opacity(.12f) else Color.Transparent,
              12,
            )(
              row(12)(leading, title, hint).pad(11, 6)
            )
            .height(55)
      }
    val list =
      if (results.nonEmpty) rows.keyed("results").grow()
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
    if (stackSearch) column(14)(search, list, row()(space, tools).height(30))
    else column(14)(row(9)(search.grow(), tools).height(50), list)
  }
}
