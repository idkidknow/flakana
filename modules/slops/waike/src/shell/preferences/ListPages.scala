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
  def rowKey(module: Module): String = "module-" + module
  val moduleRows = Module.values.iterator.map(m => rowKey(m) -> m).toMap
  def positions(form: Form): Vector[(Option[Group], String, Color)] = {
    import form.*
    Vector(
      (Some(Group.Start), words("Top", "顶部"), p.accent),
      (Some(Group.Center), words("Center", "中部"), p.secondary),
      (Some(Group.End), words("Bottom", "底部"), p.warm),
      (None, words("Hidden", "隐藏"), p.muted),
    )
  }

  def pin(id: String, editor: Editor): Edit =
    Change(Fields.favorites, editor.values.settings.toggledFavorite(id))
}

private[preferences] final class ListPages(form: Form) {
  import form.*

  private def grip: View[Nothing] = paint(11, 22) { (c, r, _) =>
    for (x <- Vector(-2.4f, 2.4f); y <- -1 to 1)
      c.circle(r.cx + x, r.cy + y * 5, 1.1f, p.muted.opacity(.68f))
  }.size(11, 22)

  private val dragHint = words("Drag to reorder", "拖动排序")
  private def order(id: String, index: Int, count: Int, side: Float = 30)(
      shift: Int => Edit
  ): View[Edit] =
    row(2)(
      symbol("up-" + id, Icons.up, shift(-1), words("Move up", "上移"), side).enabled(index > 0),
      symbol("down-" + id, Icons.down, shift(1), words("Move down", "下移"), side).enabled(
        index >= 0 && index < count - 1
      ),
    ).size(2 * side + 2, side)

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
    val locked = field.locked(prefs)
    val groups = field.get(prefs)
    val positions = ListPages.positions(form)
    val hidden = Module.values.toVector.filterNot(groups.all.contains)
    val sections = positions.map { (zone, caption, tint) =>
      (zone, caption, tint, zone.fold(hidden)(groups.apply))
    }
    val count = sections.map(_._4.size.max(1)).sum
    val cell = ((height - 100) / count).min(44).max(37)
    val gutter = if (tiny) 0f else if (narrow) 59f else 76f
    val dense = width < 380
    val control = if (tiny) 26f else 30f
    val moveLabel = words("Move to", "移至")

    def line(module: Module, zone: Option[Group], tint: Color): View[Edit] = {
      val meta = Catalog.name(module)
      val name = meta(words)
      val key = ListPages.rowKey(module)
      val tone = if (zone.isDefined) p.text else p.muted
      val face = row(if (dense) 5 else 9)(
        if (locked) box(0, 0) else grip,
        if (width < 284) box(0, 0) else icon(meta.icon, 17, tone),
        label(name, if (width < 250) Font(12, 550) else if (dense) Font(13, 550) else body, tone)
          .grow(),
      ).pad(if (dense) 3 else 7, 0)
      val heading = widgets
        .button("drag-" + key, Customize(module), curve = 9)(face)
        .height(32)
        .grow()
      val handle =
        if (locked) heading.tip(name + " · " + words("Settings", "设置"))
        else
          heading
            .tip(if (tiny) name else words("Click to configure", "点击设置"), dragHint)
            .dragHandle(name, tint) { (target, side) =>
              if (target == "zone-off")
                Option.when(groups.remove(module) != groups)(MoveModule(module, None))
              else
                Group.values
                  .find(g => target == "zone-" + g && !zone.contains(g))
                  .map(g => MoveModule(module, Some(g)))
                  .orElse {
                    for {
                      anchor <- groups.all.find(m => m != module && m.toString == target)
                      group <- groups.section(anchor)
                      index = side.at(groups(group).filterNot(_ == module).indexOf(anchor))
                      if groups.place(module, group, index) != groups
                    } yield MoveModule(module, Some(group), index)
                  }
            }
      val move = widgets
        .menuButton(
          "move-" + key,
          anchor => OpenField(FieldMenu(field, anchor, Some(module))),
          curve = 9,
        )(
          if (dense) icon(Icons.swap, 16, p.muted)
          else row(4)(label(moveLabel, small, p.muted), icon(Icons.down, 13, p.muted)).wrapWidth
        )
        .size(if (dense) control else if (narrow) 72 else 84, 30)
        .tip(name + " · " + moveLabel)
      val arrows = zone.fold[View[Edit]](box(2 * control + 2, control)) { g =>
        val list = groups(g)
        val index = list.indexOf(module)
        order(key, index, list.size, control)(delta => MoveModule(module, zone, index + delta))
      }
      val gear = symbol(
        "customize-" + module,
        Icons.gear,
        Customize(module),
        name + " · " + words("Settings", "设置"),
        control,
        if (Page.moduleFields(display, module).exists(_.changed(prefs))) p.accent else p.muted,
      )
      val actions = if (locked) Vector.empty else Vector(move, arrows)
      val item = row(if (dense) 1 else 5)((handle +: actions :+ gear)*)
        .pad(if (dense) 4 else 9, 0)
        .height(cell)
        .keyed(key)
      val rowView = editor.moved.filter(_.module == module).fold(item) { moved =>
        item.behind { (c, r, _) =>
          val strength = moved.strength(System.nanoTime(), state.theme.motion)
          if (strength > 0) c.rect(r.inset(2), p.accent.opacity(.2f * strength), 10)
        }
      }
      if (zone.isDefined && !locked) rowView.dropTarget(module.toString) else rowView
    }

    val cards = sections.map { (zone, caption, tint, contents) =>
      val key = "zone-" + zone.fold("off")(_.toString)
      val title = label(caption, Font(13, 600), tint, if (tiny) Align.Start else Align.Center)
      val empty =
        if (locked) words("Empty", "空")
        else if (zone.isEmpty) words("Drop here to hide", "拖到这里隐藏")
        else words("Drop a module here", "拖到这里放置")
      val rows =
        if (contents.isEmpty) row()(label(empty, small, p.muted).grow()).pad(11, 0).height(cell)
        else
          column()(contents.zipWithIndex.map { (m, i) =>
            val entry = line(m, zone, tint)
            if (i == 0) entry
            else
              entry.behind { (c, r, _) =>
                c.line(r.x + 11, r.y, r.right - 11, r.y, p.line, 1)
              }
          }*)
      val card =
        if (tiny) column()(row()(title.grow()).height(26).pad(Insets(11, 5, 0, 0)), rows)
        else row(0, Align.Start)(title.size(gutter, cell), rows.grow())
      val block = card.surface(p.surface, widgets.radius).keyed(key)
      if (locked) block
      else block.dropTarget(key, whole = true)
    }
    val heading = row(6)(label(title(field), body, p.text).grow(), mark(field))
      .height(28)
      .pad(Insets(0, 0, 9, 0))
    column(7)(
      displays(words("Display", "屏幕")),
      context(field, heading),
      scroll(context(field, column(8)(cards*).keyed(field.key))),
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
