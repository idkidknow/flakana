package waike.shell.panels

import waike.shell.*
import waike.shell.Message.*
import waike.config.Fields
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*

private final class SearchPanel(ctx: PanelView) {
  import ctx.*

  private def avatar(result: Result, colorIndex: Int, size: Float = 32): View[Nothing] =
    paint(size, size) { (c, r, _) =>
      val tint =
        if (result.glyph.nonEmpty) palette.accent
        else Vector(palette.accent, palette.secondary, palette.warm)(Math.floorMod(colorIndex, 3))
      if (!result.icon.exists(c.image(_, r.inset(1)))) {
        c.rect(r, tint.opacity(.15f), 10)
        val area = r.center(19, 19)
        result.glyph match {
          case Some(path) => c.icon(path, area, tint)
          case None => Icons.symbol(c, result.name, result.symbol, area, tint)
        }
      }
    }.size(size, size)

  def search: View[Message] = {
    val placeholder =
      if (narrowSearch) words("Search", "搜索")
      else if (popup.panel == Panel.Home) words("Search apps, windows and actions", "搜索应用、窗口和操作")
      else if (popup.panel == Panel.Tools) words("Search actions and shortcuts", "搜索操作和快捷方式")
      else if (popup.panel == Panel.Windows) words("Search windows", "搜索窗口")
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
      else if (narrowSearch) box(0, 0)
      else if (popup.panel == Panel.Home) icon(Icons.enter, 16, palette.muted).width(38)
      else label(results.length.toString, small, palette.muted, Align.End).width(38),
    ).pad(14, 0)
      .surface(palette.surface, widgets.radius, palette.accent.opacity(.34f))
      .height(PanelView.queryHeight)
  }

  private def chevron(open: Boolean) =
    paint(15, 15) { (c, r, s) =>
      val angle = math.Pi * s.value
      val cos = math.cos(angle).toFloat
      val sin = math.sin(angle).toFloat
      def point(x: Float, y: Float) = Point(r.cx + x * cos - y * sin, r.cy + x * sin + y * cos)
      val a = point(-4, -2)
      val b = point(0, 2)
      val d = point(4, -2)
      c.path(palette.accent, 1.3f) { p =>
        p.move(a.x, a.y)
        p.line(b.x, b.y)
        p.line(d.x, d.y)
      }
    }.size(15, 15).value(if (open) 1 else 0)

  private val selection = palette.accent.opacity(.12f)

  private def resultRow(index: Int): View[Message] = {
    val result = results(index)
    val selected = popup.selected == index
    val colorIndex = result.action match {
      case Run(_) => result.id.hashCode
      case _ if popup.panel == Panel.Home => result.launch.fold(result.symbol)(_.id).hashCode
      case _ => index
    }
    val leading = avatar(result, colorIndex)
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
              chevron(open),
            ).pad(9, 0)
          )
          .wrapWidth
          .height(28)
          .tip(help)
      } else {
        val tint = if (selected) palette.accent else palette.muted
        result.action match {
          case DoNotDisturb => widgets.switchTrack(state.inbox.quiet)
          case Show(_) => icon(Icons.right, 17, tint)
          case Run(_) | Overview => icon(Icons.enter, 17, tint)
          case _ if selected => icon(Icons.enter, 17, tint)
          case _ => box(0, 0)
        }
      }
    val inset = if (result.child) 31f else 11f
    val button = widgets
      .button(
        result.key,
        result.action,
        if (popup.groupedActions && selected) selection else Color.Transparent,
        12,
      )(row(10)(leading, title, hint).pad(Insets(inset, 6, 11, 6)))
      .height(stride - 3)
    result.launch.fold(button) { launch =>
      val middle = button.onMiddle(launch)
      if (result.action == launch) middle
      else middle.tip(result.detail + "  ·  " + words("New instance", "新开应用") + "  Shift+Enter")
    }
  }

  private def appRow(index: Int): View[Message] = {
    val app = results(index)
    val pinned = state.settings.favorites.contains(app.id)
    val star = Option.when(pinned && !popup.query.isBlank)(icon(Icons.star, 14, palette.warm, 0))
    val enter = Option.when(index == popup.selected)(icon(Icons.enter, 17, palette.accent))
    val content = Vector(
      avatar(app, app.id.hashCode, 28),
      label(app.name, body, palette.text).grow(),
    ) ++ star ++ enter
    val button = widgets
      .button(app.key, app.action, curve = 12)(row(10)(content*).pad(11, 0))
      .onMiddle(app.action)
    if (Fields.favorites.locked(state.preferences))
      button.tip(app.name, words("Favorites are locked", "常用应用已锁定"))
    else {
      val help =
        if (pinned) words("Right-click to unpin", "右键取消固定")
        else words("Right-click to pin", "右键固定到常用应用")
      button.onSecondary(ToggleFavorite(app.id)).tip(app.name, help)
    }
  }

  // Include headings in the virtual list, never in the result indexes used by the keyboard.
  private def applications: View[Message] = {
    val pins = state.pinnedCount
    val items: IndexedSeq[Int | String] =
      if (!popup.query.isBlank || pins == 0) results.indices
      else {
        val (first, rest) = results.indices.splitAt(pins)
        Vector(words("Favorites", "常用应用")) ++ first ++
          Option.when(rest.nonEmpty)(words("All apps", "全部应用")) ++ rest
      }
    lazyColumn(items, stride - 3, 3) {
      case i: Int => results(i).key
      case title: String => "heading-" + title
    } {
      case i: Int => appRow(i)
      case title: String => row()(label(title, small, palette.muted).grow()).pad(11, 0)
    }.keyed("results").selection(items.indexOf(popup.selected), selection).fadeEdges.grow()
  }

  // Keep section headings outside the selectable rows so arrow keys only visit actions.
  private def sections: View[Message] = {
    val items = results.indices.flatMap { i =>
      val heading = results(i).section
      val header = Option.when(heading.nonEmpty) {
        val gap = if (i == 0) 0f else 10f
        row()(label(heading, small, palette.muted).grow())
          .pad(Insets(11, gap, 0, 0))
          .height(24 + gap)
      }
      header.toList :+ resultRow(i)
    }
    column(3)(items*).scroll("results").fadeEdges.grow()
  }

  def matches: View[Message] = {
    val apps = popup.panel != Panel.Windows
    val rows =
      if (popup.appList) applications
      else if (popup.groupedActions) sections
      else
        lazyColumn(results.indices, stride - 3, 3)(i => results(i).key)(
          resultRow
        ).keyed("results").selection(popup.selected, selection).grow()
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
  }
}
