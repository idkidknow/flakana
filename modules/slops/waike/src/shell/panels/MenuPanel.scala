package waike.shell.panels

import waike.shell.*
import waike.shell.Message.*
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*
import waike.desktop.bus.TrayItem

private final class MenuPanel(ctx: PanelView) {
  import ctx.*

  def session: View[Message] = popup.confirm match {
    case Some(power) =>
      val back = widgets
        .button("cancel", Confirm(None), palette.surface)(
          label(words.cancel, body, palette.text, Align.Center)
        )
        .grow()
      val yes = widgets
        .button("confirm", Perform(power), palette.danger)(
          label(words.power(power), body, palette.danger.foreground, Align.Center)
        )
        .grow()
      column(16)(
        heading(words.power(power) + words("?", "？"), Icons.power),
        label(words("Unsaved work may be lost.", "未保存的工作可能会丢失。"), body, palette.muted),
        space,
        row(12)(back, yes).height(46),
      )
    case None =>
      val buttons = Power.values.toVector
        .filter(p =>
          p.command(state.settings).nonEmpty && !(p.viaLogind(state.settings) && state
            .unavailable(p))
        )
        .map { power =>
          val (path, tint) = power match {
            case Power.Lock => (Icons.lock, palette.accent)
            case Power.Suspend => (Icons.moon, palette.secondary)
            case Power.Hibernate => (Icons.moon, palette.muted)
            case Power.Logout => (Icons.logout, palette.warm)
            case Power.Restart => (Icons.reset, palette.text)
            case Power.Shutdown => (Icons.power, palette.danger)
          }
          val effect = if (power.confirm) Confirm(Some(power)) else Perform(power)
          widgets
            .button(power.toString, effect, palette.surface, 14)(
              row(14)(
                icon(path, 19, tint),
                label(words.power(power), strong, palette.text).grow(),
                icon(Icons.right, 14, palette.muted),
              ).pad(16, 0)
            )
            .height(46)
        }
      column(15)(
        heading(words.session, Icons.power),
        column(8)(buttons*).grow(),
        if (state.bar(popup.output).sessionOverview)
          keyButton("overview", words.overview, Icons.overview, Overview)
        else box(0, 0),
      )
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
