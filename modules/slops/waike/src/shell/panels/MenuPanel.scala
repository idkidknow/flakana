package waike.shell.panels

import waike.shell.*
import waike.shell.Message.*
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*
import waike.desktop.bus.TrayItem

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

  def tray: View[Message] = {
    def itemButton(item: TrayItem) = {
      val title = TrayIcon.title(item, state)
      val menu = TrayMenu(item, 0)
      val main = widgets
        .button("item-" + item.id, if (item.menuOnly) menu else TrayClick(item, false))(
          row(12)(TrayIcon.view(item, state, 24), label(title, body, palette.text).grow())
            .pad(10, 0)
        )
        .onSecondary(menu)
        .onMiddle(TrayClick(item, true))
        .tip(title)
        .grow()
      val more =
        if (item.menu.nonEmpty)
          widgets
            .button("menu-" + item.id, menu)(
              paint(22, 22) { (c, r, _) =>
                for (i <- -1 to 1) c.circle(r.cx + i * 5, r.cy, 1.6f, palette.muted)
              }
            )
            .size(32, 32)
            .tip(words("Menu", "菜单"))
        else box(0, 0)
      row(4)(main, more).height(44)
    }
    val list = popup.tray match {
      case None => state.items.map(itemButton)
      case Some(item) =>
        popup.entries.map { entry =>
          val title =
            label(entry.label, body, if (entry.enabled) palette.text else palette.muted).grow()
          val mark =
            if (entry.submenu) icon(Icons.right, 14, palette.muted)
            else if (entry.checked) icon(Icons.check, 17, palette.accent)
            else box(0, 0)
          val contents = row(8)(title, mark).pad(12, 0).height(36)
          val action = if (entry.submenu) TrayMenu(item, entry.id) else TrayChoose(item, entry.id)
          if (entry.enabled) widgets.button(entry.id.toString, action)(contents).height(36)
          else contents
        }
    }
    val entries =
      if (list.isEmpty) empty(Icons.apps, words("No items", "暂无项目"))
      else column(4)(list*).scroll("tray-list").grow()
    val top = popup.tray match {
      case None => heading(words("System tray", "系统托盘"), Icons.apps)
      case Some(item) =>
        row(9)(
          widgets.iconButton(
            "back",
            Icons.left,
            if (popup.parent == 0) TrayList else TrayMenu(item, 0),
            words("Back", "返回"),
            palette.muted,
            palette.surface,
            32,
            16,
          ),
          TrayIcon.view(item, state, 20),
          label(TrayIcon.title(item, state), strong, palette.text).grow(),
          close,
        ).height(44)
    }
    column(7)(top, paint(0, 1)((c, r, _) => c.rect(r, palette.line)).height(1), entries)
  }
}
