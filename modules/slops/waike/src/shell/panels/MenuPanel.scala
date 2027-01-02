package waike.shell.panels

import waike.shell.*
import waike.shell.Message.*
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*
import waike.desktop.bus.{MenuEntry, MenuKind, TrayItem}

private final class MenuPanel(ctx: PanelView) {
  import ctx.*

  private def glyph(power: Power) = power match {
    case Power.Lock => Icons.lock
    case Power.Suspend => Icons.moon
    case Power.Hibernate => Icons.hibernate
    case Power.Logout => Icons.logout
    case Power.Restart => Icons.reset
    case Power.Shutdown => Icons.power
  }

  private def shortcuts(actions: Vector[Power]): View[Message] = {
    val gap = if (compact) 8f else 10f
    val cell = (width - 2 * pad - gap * (actions.size - 1)) / actions.size
    val font = if (cell < 86) Font(12, 600) else body
    val buttons = actions.map { power =>
      val name = if (power == Power.Lock && cell < 94) words("Lock", "锁屏") else words.power(power)
      widgets
        .button(power.toString, Perform(power), palette.surface)(
          column(if (shortSession) 4 else 7)(
            icon(glyph(power), if (shortSession) 23 else 26, palette.accent),
            label(name, font, palette.text, Align.Center),
          ).wrapHeight
        )
        .grow()
    }
    row(gap)(buttons*).height(if (shortSession) 68 else 84).enabled(popup.confirm.isEmpty)
  }

  private def warning(inset: Float) =
    paragraph(
      words("Unsaved work may be lost.", "未保存的工作可能会丢失。"),
      Font(13, 500),
      palette.muted,
      measureAt = Some(width - 2 * pad - 32 - inset - scrollbarWidth),
    )

  private def confirmation(power: Power): View[Message] = {
    val name = words.power(power)
    val cancel = widgets
      .button("cancel", Confirm(None), palette.text.opacity(.08f), 10)(
        label(words.cancel, body, palette.text, Align.Center)
      )
      .grow()
    val accept = widgets
      .button("confirm", Perform(power), palette.danger, 10)(
        label(name, body, palette.danger.foreground, Align.Center)
      )
      .grow()
      .enabled(power.available(state))
    val title = row(10)(
      icon(glyph(power), 20, palette.danger),
      label(words(s"$name?", s"确定要${name}吗？"), Font(16, 650), palette.text).grow(),
    ).height(24)
    card(
      column()(
        column(5)(title, warning(0)),
        space,
        row(10)(cancel, accept).height(40),
      ).pad(16)
    )
  }

  private def sessionActions(actions: Vector[Power]): View[Message] = {
    val content = popup.confirm match {
      case Some(power) => confirmation(power)
      case None =>
        val buttons = actions.map { power =>
          val tint = if (power == Power.Shutdown) palette.danger else palette.muted
          val title = label(words.power(power), strong, palette.text)
          val text =
            if (actions.size == 1) column(5)(title, warning(19 + 15 + 2 * 12)).wrapHeight else title
          widgets
            .button(power.toString, Confirm(Some(power)), fillRow = true)(
              row(12)(
                icon(glyph(power), 19, tint),
                text.grow(),
                icon(Icons.right, 15, palette.muted),
              ).pad(16, 0)
            )
            .grow()
        }
        widgets.group(16, clipRows = true)(buttons*)
    }
    // Reserve the same space for the question even if only one command is configured.
    stack(content)
      .height((actions.size * 48f).max(128))
      .grow()
      .page(0, if (popup.confirm.isDefined) 1 else 0, vertical = true)
  }

  def session: View[Message] = {
    val (actions, quick) = Power.values.toVector.filter(_.available(state)).partition(_.confirm)
    val sections = Vector(
      Some(heading(words.session, Icons.power)),
      Option.when(quick.nonEmpty)(shortcuts(quick)),
      Option.when(actions.nonEmpty || popup.confirm.nonEmpty)(sessionActions(actions)),
      Option.when(actions.isEmpty && quick.isEmpty && popup.confirm.isEmpty)(
        label(words("No actions available", "暂无可用操作"), body, palette.muted, Align.Center).height(64)
      ),
    )
    column(if (shortSession) 10 else 12)(sections.flatten*)
  }

  private def trayList: View[Message] = {
    def itemButton(item: TrayItem) = {
      val title = TrayIcon.title(item, state)
      val menu = TrayMenu(item, fromList = true)
      val main = widgets
        .button(
          "item-" + item.id,
          if (item.menuOnly) menu else TrayClick(item, false),
          fillRow = true,
        )(
          row(12)(TrayIcon.view(item, state, 21), label(title, body, palette.text).grow())
            .pad(12, 0)
        )
        .onSecondary(menu)
        .onMiddle(TrayClick(item, true))
        .tip(title)
        .grow()
      val more = Option.when(item.menu.nonEmpty && !item.menuOnly) {
        widgets
          .button("menu-" + item.id, menu, fillRow = true)(
            paint(22, 22) { (c, r, _) =>
              for (i <- -1 to 1) c.circle(r.cx + i * 5, r.cy, 1.6f, palette.muted)
            }
          )
          .width(41)
          .tip(words("Menu", "菜单"))
      }
      row()((main +: more.toVector)*).height(44).keyed("tray-row-" + item.id)
    }
    val title = if (popup.trayOverflow) words("More apps", "更多应用") else words("System tray", "系统托盘")
    val header = row(10)(
      icon(Icons.apps, 20, palette.accent),
      label(title, Font(16, 650), palette.text).grow(),
      close,
    ).height(44)
    val groups = trayLayout.groups(popup.trayOverflow)
    val sections = groups.zipWithIndex.map { (items, index) =>
      val list = widgets.group(0, clipRows = true)(column()(items.map(itemButton)*))
      if (groups.size == 1) list
      else {
        val name = if (index == 0) words("Other apps", "其他应用") else words("On the bar", "侧栏上")
        val line = paint(0, 1)((c, r, _) => c.rect(r, palette.line)).height(1).grow()
        val caption = row(8)(
          label(s"$name · ${items.size}", small, palette.muted),
          line,
        ).pad(9, 0)
        column(7)(caption, list)
      }
    }
    val entries =
      if (sections.isEmpty)
        label(words("No items", "暂无项目"), body, palette.muted, Align.Center).height(60)
      else column(12)(sections*).scroll("tray-list").fadeEdges
    column(9)(header, entries.grow())
  }

  private def mark(entry: MenuEntry): View[Nothing] = {
    val color = if (entry.enabled && entry.checked.contains(true)) palette.accent else palette.muted
    paint(18, 18) { (c, r, _) =>
      if (entry.kind == MenuKind.Radio) c.circle(r.cx, r.cy, 6.5f, color, 1.4f)
      else c.rect(r.center(13, 13), color, 3, 1.4f)
      entry.checked match {
        case Some(true) if entry.kind == MenuKind.Radio => c.circle(r.cx, r.cy, 3.5f, color)
        case Some(true) => c.icon(Icons.check, r.center(12, 12), color, 2.6f)
        case None => c.line(r.cx - 3, r.cy, r.cx + 3, r.cy, color, 1.5f)
        case _ => ()
      }
    }.size(18, 18)
  }

  private def menuRow(entry: MenuEntry): View[Message] =
    if (entry.kind == MenuKind.Separator)
      paint(0, 11) { (c, r, _) =>
        c.line(r.x + 13, r.cy, r.right - 13, r.cy, palette.text.opacity(.15f), 1)
      }.height(11)
    else {
      val text = label(entry.label, body, if (entry.enabled) palette.text else palette.muted).grow()
      val suffix = entry.kind match {
        case MenuKind.Radio | MenuKind.Checkmark => Some(mark(entry))
        case MenuKind.Submenu => Some(icon(Icons.right, 17, palette.muted))
        case _ => None
      }
      val contents = row(10)((Vector(text) ++ suffix)*).pad(13, 0).height(36)
      if (!entry.enabled) contents
      else widgets.button(entry.key, TrayChoose(entry.id), fillRow = true)(contents).height(36)
    }

  private def trayMenu(menu: TrayNavigation): View[Message] = {
    val back = Option.when(menu.depth > 0)(
      widgets.iconButton(
        "back",
        Icons.left,
        TrayBack,
        words("Back", "返回"),
        palette.muted,
        palette.surface,
        32,
        16,
      )
    )
    val name = TrayIcon.title(menu.item, state)
    val title =
      label(if (menu.parents.isEmpty) name else menu.page.title, Font(16, 650), palette.text)
    val caption =
      if (menu.parents.isEmpty) title
      else column()(label(name, small, palette.muted), title).wrapHeight
    val header = row(9)(
      (back.toVector ++ Vector(
        TrayIcon.view(menu.item, state, 22),
        caption.grow(),
        close,
      ))*
    ).height(44)
    val contents = menu.page.rows match {
      case Some(entries) if entries.nonEmpty =>
        val list = column()(entries.map(menuRow)*).scroll("tray-list").fadeEdges
        widgets.group(0, clipRows = true)(list)
      case rows =>
        val text = if (rows.isEmpty) words("Loading…", "加载中…") else words("No items", "暂无项目")
        label(text, body, palette.muted, Align.Center).height(60)
    }
    column(9)(header, column()(contents, space).grow())
  }

  def tray: View[Message] = popup.tray.fold(trayList)(trayMenu)
}
