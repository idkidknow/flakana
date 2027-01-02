package waike.shell.preferences

import waike.config.{Fields, Group, Module, Limits, TrayApps, WorkspaceStyle, ClockDate, MenuTab}
import waike.desktop.Application
import waike.graphics.*
import waike.shell.{Icons, TrayIcon}
import waike.ui.{Insets, View}
import waike.ui.View.*
import waike.shell.preferences.Edit.*

private[preferences] object ListPages {
  def rowKey(app: Application): String = "favorite-" + app.id

  def pin(id: String, editor: Editor): Edit = {
    val pins = Fields.favorites.get(editor.values)
    Change(Fields.favorites, if (pins.contains(id)) pins.filterNot(_ == id) else pins :+ id)
  }
}

private[preferences] final class ListPages(form: Form) {
  import form.*

  private def grip: View[Nothing] = paint(11, 22) { (c, r, _) =>
    for (x <- Vector(-2.4f, 2.4f); y <- -1 to 1)
      c.circle(r.cx + x, r.cy + y * 5, 1.1f, p.muted.opacity(.68f))
  }.size(11, 22)

  private val dragHint = words("Drag to reorder", "拖动排序")
  private def order(id: String, index: Int, count: Int)(shift: Int => Edit): View[Edit] =
    row(2)(
      symbol("up-" + id, Icons.up, shift(-1), words("Move up", "上移"), 30).enabled(index > 0),
      symbol("down-" + id, Icons.down, shift(1), words("Move down", "下移"), 30).enabled(
        index >= 0 && index < count - 1
      ),
    ).size(62, 30)

  def customize(m: Module): View[Edit] = {
    val options = m match {
      case Module.Launcher => group(choices(display.menuTab, MenuTab.values.toVector))
      case Module.Workspaces =>
        group(
          choices(display.workspace, WorkspaceStyle.values.toVector),
          toggle(display.empty),
          toggle(display.previews, words("Show a still image of each window", "在工作区地图中显示窗口静态画面")),
        )
      case Module.Windows => group(toggle(display.windowIcon))
      case Module.Clock =>
        group(choices(display.date, ClockDate.values.toVector), toggle(display.clock12H))
      case Module.Media => group(toggle(display.mediaCover))
      case Module.Stats => group(toggle(display.statsNumbers))
      case Module.Tray =>
        group(
          number(display.trayLimit, Limits.trayLimit),
          number(display.traySize, Limits.traySize),
        )
      case Module.Notifications => group(toggle(display.unreadCount))
      case Module.Status =>
        group(
          toggle(display.showNetwork),
          toggle(display.networkAddress),
          toggle(display.showVolume),
          toggle(display.battery),
          toggle(display.light),
        )
      case Module.Session => box(0, 0) // The gear opens global session commands directly.
    }
    val destination = m match {
      case Module.Notifications => Some(Page.Notifications)
      case Module.Stats | Module.Clock => Some(Page.General)
      case Module.Tray | Module.Media | Module.Status => Some(Page.Services)
      case _ => None
    }
    val link = destination.map { page =>
      val meta = Catalog.page(page)
      widgets
        .button("more-settings", Navigate(page), p.surface)(
          row(10)(
            icon(meta.icon, 18, p.accent),
            label(meta(words), body, p.text).grow(),
            icon(Icons.right, 16, p.muted),
          ).pad(inset, 0)
        )
        .height(50)
    }
    val apps = Option.when(m == Module.Tray)(trayApps)
    scopedPage(words("Display", "屏幕"), column(gap)((Vector(options) ++ apps ++ link)*))
  }

  private def trayApps: View[Edit] = {
    val field = Fields.trayApps
    val apps = field.get(prefs)
    val live = state.items.flatMap(i => i.appId.map(_ -> i))
    val instances = live.groupMap(_._1)(_._2)
    val saved = (apps.priority ++ apps.hidden).toSet
    val automatic = live.map(_._1).distinct.filterNot(saved)
    val ids = apps.priority ++ automatic ++ apps.hidden
    val stacked = width < 470
    val indent = Insets(if (apps.priority.nonEmpty) 20 else 0, 0, 0, 0)
    def entry(id: String): View[Edit] = {
      val key = "tray-app-" + id
      val items = instances.getOrElse(id, Vector.empty)
      val first = items.headOption
      val index = apps.positions.getOrElse(id, -1)
      val priority = index >= 0
      val hidden = apps.isHidden(id)
      val name = first.fold(state.appFor(id).fold(id)(_.name))(TrayIcon.title(_, state))
      val face = first.fold(icon(Icons.apps, 20, p.muted))(
        TrayIcon.view(_, state, 20)
      )
      val text = label(name, body, if (first.isDefined) p.text else p.muted)
      val detail =
        if (items.isEmpty) Some(words("Inactive", "未运行"))
        else Option.when(items.size > 1)(words(s"${items.size} icons", s"${items.size} 个图标"))
      val caption =
        detail.fold(text.grow())(s => column(1)(text, label(s, small, p.muted)).wrapHeight.grow())
      val handle =
        if (!priority) row(9)(face, caption).pad(indent).grow().tip(name, id)
        else
          row(9)(grip, face, caption)
            .grow()
            .keyed("drag-" + key)
            .tip(dragHint, id)
            .dragHandle(name, p.accent) { (target, side) =>
              val at = apps.priority.filterNot(_ == id).indexOf(target)
              val moved = apps.prefer(id, side.at(at))
              Option.when(at >= 0 && moved != apps)(Change(field, moved))
            }
      val arrows =
        if (priority)
          order(key, index, apps.priority.size)(delta =>
            Change(field, apps.prefer(id, index + delta))
          )
        else box(0, 0)
      val title = row(4)(handle, arrows).height(38)
      def option(
          mode: String,
          text: String,
          active: Boolean,
          next: => TrayApps,
      ): View[Edit] =
        widgets
          .button(
            mode + "-" + key,
            Change(field, if (active) apps else next),
            if (active) p.accent.opacity(.17f) else Color.Transparent,
            9,
          )(
            label(text, Font(13, 550), if (active) p.accent else p.muted, Align.Center)
          )
          .grow()
          .tip(name + " · " + text)
      val modes = row(2)(
        option("prefer", words("Priority", "优先"), priority, apps.prefer(id)),
        option("auto", words("Auto", "自动"), !priority && !hidden, apps.automatic(id)),
        option("hide", words("Hide", "收起"), hidden, apps.hide(id)),
      ).pad(3).height(34).surface(p.base.opacity(.64f), 11)
      val content =
        if (stacked) column(4)(title, modes).pad(inset, 8)
        else row(10)(title.grow(), modes.width(200)).height(50).pad(inset, 0)
      val item = content.keyed(key)
      if (priority) item.dropTarget(id) else item
    }
    val unknown = state.items.filter(_.appId.isEmpty).map { item =>
      val hint = words("No stable app ID", "应用未提供稳定标识")
      row(9)(
        TrayIcon.view(item, state, 20),
        column(1)(
          label(TrayIcon.title(item, state), body, p.text),
          label(hint, small, p.muted),
        ).wrapHeight.grow(),
        label(words("Auto", "自动"), body, p.muted),
      ).pad(Insets(inset + indent.left, 0, inset, 0)).height(50).keyed("tray-unknown-" + item.id)
    }
    val rows = ids.map(entry) ++ unknown
    val header = row(8)(
      section(title(field)).grow(),
      label(words("All displays", "所有屏幕"), small, p.muted),
      mark(field, false),
    ).height(28).keyed(field.key)
    val note = words(
      "Drag Priority apps to reorder. Auto fills gaps. Hide keeps apps in the list only.",
      "「优先」可拖动排序，「自动」补位，「收起」仅在列表显示。",
    )
    val content =
      if (rows.nonEmpty) group(rows*).keyed("tray-entries").readOnly(field.locked(prefs))
      else
        label(words("No tray apps", "暂无托盘应用"), body, p.muted, Align.Center)
          .height(54)
          .surface(p.surface, 12)
    column(7)(header, paragraph(note, small, p.muted), content)
  }

  def modules: View[Edit] = {
    val field = display.groups
    val groups = field.get(prefs)
    val positions = Vector(
      (Some(Group.Start), words("Top", "顶部"), p.accent),
      (Some(Group.Center), words("Center", "中部"), p.secondary),
      (Some(Group.End), words("Bottom", "底部"), p.warm),
      (None, words("Hidden", "隐藏"), p.muted),
    )
    val ordered = groups.all ++ Module.values.toVector.filterNot(groups.all.contains)
    val cell = if (width < 524) 47f else 58f
    val stacked = width < 460
    val steps = positions.size * cell
    def line(module: Module): View[Edit] = {
      val meta = Catalog.name(module)
      val key = "module-" + module.toString
      val current = groups.section(module)
      val tint = positions.find(_._1 == current).fold(p.muted)(_._3)
      val switches = positions.map { (region, caption, color) =>
        val active = current == region
        val next =
          if (active) groups else region.fold(groups.remove(module))(g => groups.place(module, g))
        val selectable = active || next != groups
        val id = key + "-" + region.fold("off")(_.toString)
        val shape = paint(0, 30) { (c, r, s) =>
          val selected = s.value
          c.circle(r.cx, r.cy, 6.3f, p.muted.opacity(.46f), 1.2f)
          c.circle(r.cx, r.cy, 7.5f, color.opacity(selected))
          if (selected > 0)
            c.icon(Icons.check, r.center(11, 11), color.foreground.opacity(selected), 2.4f)
        }.value(if (active) 1 else 0)
        val button =
          if (stacked) label(caption, small, if (active) color else p.muted, Align.Center)
          else shape
        widgets
          .button(
            id,
            Change(field, next),
            if (active) color.opacity(.11f) else Color.Transparent,
            9,
          )(button)
          .height(31)
          .grow()
          .enabled(selectable)
          .tip(meta(words) + " · " + caption)
      }
      val selectors = row(4)(switches*).height(31).readOnly(field.locked(prefs))
      val arrows = current.fold[View[Edit]](box(62, 30)) { g =>
        val list = groups(g)
        order(key, list.indexOf(module), list.size)(delta =>
          Change(field, groups.shift(module, delta))
        )
      }
      val heading = row(8)(
        grip,
        icon(meta.icon, 17, tint),
        label(meta(words), body, if (current.isDefined) p.text else p.muted).grow(),
      ).grow()
        .keyed("drag-" + key)
        .tip(dragHint)
        .dragHandle(meta(words), tint) { (target, side) =>
          for {
            anchor <- groups.all.find(m => m.toString == target && m != module)
            region <- groups.section(anchor)
            index = groups(region).filterNot(_ == module).indexOf(anchor)
            moved = groups.place(module, region, side.at(index))
            if moved != groups
          } yield Change(field, moved)
        }
      val gear = symbol(
        "customize-" + module,
        Icons.gear,
        Customize(module),
        meta(words) + " · " + words("Settings", "设置"),
        30,
        if (Page.moduleFields(display, module).exists(_.changed(prefs))) p.accent else p.muted,
      )
      val name = heading.readOnly(field.locked(prefs))
      val orderButtons = arrows.readOnly(field.locked(prefs))
      val item =
        if (stacked) column(3)(row(4)(name, orderButtons, gear).height(30), selectors).pad(inset, 6)
        else
          row(8)(name, selectors.width(steps), orderButtons, gear)
            .pad(inset, 0)
            .height(((height - 88) / ordered.size).min(43).max(36))
      if (current.isDefined) item.keyed(key).dropTarget(module.toString) else item.keyed(key)
    }
    val heading =
      if (stacked)
        row(4)(
          label(title(field), body, p.text).grow(),
          mark(field),
        ).height(28)
      else
        row(8)(
          row(6)(label(words("Module", "模块"), small, p.muted).grow(), mark(field)).grow(),
          row(4)(positions.map { (_, caption, _) =>
            label(caption, small, p.muted, Align.Center).grow()
          }*).width(steps),
          label(words("Order", "顺序"), small, p.muted, Align.Center).width(62),
          box(30, 30),
        ).height(30).pad(Insets(inset, 0, inset + 9, 0))
    val bodyView = group(ordered.map(line)*).keyed(field.key)
    column(7)(
      displays(words("Display", "屏幕")),
      context(field, heading),
      scroll(column()(context(field, bodyView))),
    ).grow()
  }

  private def favorite(app: Application, installed: Boolean, selected: Boolean): View[Edit] = {
    val field = Fields.favorites
    val ids = field.get(prefs)
    val index = editor.index.positions.getOrElse(app.id, -1)
    val pinned = index >= 0
    val avatar = paint(30, 30) { (c, r, _) =>
      if (!app.icon.exists(file => c.image(file, r))) {
        val tint = if (pinned) p.accent else p.muted
        c.rect(r, tint.opacity(.14f), 9)
        Icons.symbol(c, app.name, app.id, r.inset(6), tint, app.command)
      }
    }.size(30, 30)
    val subtitle = if (installed) app.id.stripSuffix(".desktop") else words("Not installed", "未安装")
    val name = label(app.name, body, p.text)
    val title =
      if (installed && subtitle.equalsIgnoreCase(app.name)) name.grow()
      else column(1)(name, label(subtitle, small, p.muted)).wrapHeight.grow()
    val controls =
      if (!pinned) box(0, 0)
      else
        order(app.id, index, ids.size) { delta =>
          val moved = ids.patch(index, Nil, 1).patch(index + delta, Vector(app.id), 0)
          Change(field, moved)
        }
    val change = ListPages.pin(app.id, editor)
    val caption = if (pinned) words("Unpin", "取消固定") else words("Pin", "固定")
    val star = paint(20, 20) { (c, r, _) =>
      c.icon(Icons.star, r, if (pinned) p.warm else p.muted, if (pinned) 0 else 1.8f)
    }.size(20, 20)
    val handle =
      if (!pinned || editor.appFilter.nonEmpty)
        widgets
          .button("pin-" + app.id, change)(row(11)(avatar, title).pad(5, 0))
          .grow()
          .tip(caption)
      else
        row(10)(grip, avatar, title)
          .grow()
          .keyed("drag-app-" + app.id)
          .tip(dragHint)
          .dragHandle(app.name, p.accent) { (target, side) =>
            val others = ids.filterNot(_ == app.id)
            val at = others.indexOf(target)
            val moved = others.patch(side.at(at), Vector(app.id), 0)
            Option.when(at >= 0 && moved != ids)(Change(field, moved))
          }
    val item = row(if (tiny) 4 else 10)(
      handle,
      controls,
      widgets
        .button(
          "star-" + app.id,
          change,
          if (pinned) p.warm.opacity(.09f) else Color.Transparent,
          16,
        )(star)
        .size(34, 34)
        .tip(caption),
    ).pad(10, 0)
      .surface(
        if (selected) p.accent.opacity(.12f) else if (pinned) p.surface else Color.Transparent,
        12,
      )
      .readOnly(field.locked(prefs))
    if (pinned && editor.appFilter.isEmpty) item.dropTarget(app.id) else item
  }

  def favorites: View[Edit] = {
    val field = Fields.favorites
    val apps = editor.matchingApps
    val selected =
      if (editor.appFilter.isEmpty) None else editor.highlightedItem(apps)(ListPages.rowKey)
    val installed = editor.index.installed
    val count = field.get(prefs).size
    val total =
      if (editor.appFilter.isEmpty) words(s"$count pinned", s"已固定 $count 项")
      else words(s"Results · ${apps.size}", s"搜索结果 · ${apps.size}")
    val listing =
      if (apps.isEmpty)
        empty(Icons.apps, words("No apps found", "未找到应用"))
      else
        lazyColumn(apps, 54, 4)(ListPages.rowKey)(app =>
          favorite(app, installed.contains(app.id), selected.contains(app))
        )
          .keyed("apps-" + editor.appFilter)
          .fadeEdges
          .pad(Insets(0, 0, 9, 0))
          .grow()
    column(8)(
      searchBox("app-filter", editor.appFilter, words("Search apps", "搜索应用"))(
        FilterApps.apply
      ),
      row(8)(
        label(total, body, p.text).grow(),
        mark(field),
        symbol(
          "pin-id",
          Icons.plus,
          Input(InputTarget.Pin),
          words("Pin by desktop ID", "按桌面 ID 固定"),
          28,
          p.accent,
          p.surface,
        ).enabled(!field.locked(prefs)),
      ).height(28),
      listing,
    ).keyed(field.key).grow()
  }
}
