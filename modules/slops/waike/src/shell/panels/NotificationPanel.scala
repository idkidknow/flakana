package waike.shell.panels

import waike.shell.*
import waike.shell.Message.*
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*

private final class NotificationPanel(ctx: PanelView) {
  import ctx.*

  def notifications: View[Message] = {
    val inbox = state.inbox
    val dismiss =
      if (inbox.entries.isEmpty) box(0, 0)
      else
        widgets
          .button("clear-all", Clear, palette.surface, 12)(
            label(words("Clear all", "全部清除"), small, palette.text, Align.Center)
          )
          .size(78, 32)
    val row1 = row(10)(
      icon(Icons.moon, 18, palette.secondary),
      label(words.quiet, body, palette.text).grow(),
      widgets.switch("quiet", inbox.quiet)(_ => DoNotDisturb),
      dismiss,
    ).height(38)
    def identity(n: waike.desktop.bus.Notice): View[Nothing] = {
      val muted = state.settings.services.muted(n.source)
      val tint = if (muted) palette.muted else if (n.critical) palette.warm else palette.accent
      val mark = Option.when(muted)(icon(Icons.mute, 14, palette.muted))
      val name = if (n.sourceLabel.isBlank) words("Unknown app", "未知应用") else n.sourceLabel
      row(7)(
        (Vector(Banner.iconFor(n, state, 16)) ++ mark :+ label(name, Font(13, 600), tint).grow())*
      )
    }

    def cardFor(entry: Entry, grouped: Boolean): View[Message] = {
      val n = entry.notice
      val tint = if (n.critical) palette.warm else palette.accent
      val expanded = popup.expanded.contains(n.id)
      val budget = if (expanded) 1024 else 3
      val lines = metrics.wrap(
        n.body,
        body,
        width - 2 * pad - 26 - scrollbarWidth - (if (Banner.hasImage(n) && !expanded) 62 else 0),
        budget,
      )
      val available = width - 2 * pad - 26 - scrollbarWidth
      val inline = grouped && !expanded
      val titleInset =
        if (inline) metrics.width(entry.time, small) + 40
        else if (Banner.hasImage(n) && !expanded) 62f
        else 0f
      val long = metrics.width(n.summary, strong) > available - titleInset
      val expand = Option.when(
        long || Banner.hasImage(n) || expanded || (lines.size == budget && lines.last.endsWith("…"))
      )(
        widgets.iconButton(
          "expand",
          if (expanded) Icons.up else Icons.down,
          Expand(n.id),
          if (expanded) words("Collapse", "收起") else words("Expand", "展开"),
          palette.muted,
          Color.Transparent,
          24,
          14,
        )
      )
      val dismiss = widgets.iconButton(
        "dismiss",
        Icons.close,
        Dismiss(n.id),
        words.dismiss,
        palette.muted,
        Color.Transparent,
        24,
        14,
      )
      val leading =
        if (inline) label(n.summary, strong, if (n.critical) palette.warm else palette.text)
        else if (grouped) box(0, 0)
        else identity(n)
      val top = row(8)(
        (Vector(leading.grow(), label(entry.time, small, palette.muted)) ++ expand :+ dismiss)*
      ).height(24)
      val menu = Option.when(popup.noticeMenu.contains(n.id))(Banner.menu(n, state, palette.base))
      val buttons = Option
        .when(entry.active)(
          Banner.actions(n, state, metrics, width - 2 * pad - 26 - scrollbarWidth, palette.base)
        )
        .flatten
      val text =
        Option.when(lines.nonEmpty)(column(2)(lines.map(l => label(l, body, palette.muted))*))
      val meter = n.progress.map(amount => widgets.meter(amount / 100f, tint, 4).height(12))
      val title =
        if (expanded) metrics.wrap(n.summary, strong, available, 256)
        else if (inline) Vector.empty
        else Vector(n.summary)
      val caption = column(4)((title.map(s => label(s, strong, palette.text).height(22)) ++ text)*)
      val picture =
        Option.when(Banner.hasImage(n) && !expanded)(Banner.picture(n, true).size(52, 52))
      val contents = Vector(
        Some(top),
        menu,
        Option.when(title.nonEmpty || text.nonEmpty || picture.nonEmpty)(
          row(10)((Vector(caption.grow()) ++ picture)*)
        ),
        Option.when(expanded && Banner.hasImage(n))(Banner.picture(n, false).height(170)),
        meter,
        buttons,
      ).flatten
      val base = column(4)(contents*)
        .pad(13, 10)
        .keyed("notice-" + n.id)
        .onSecondary(NoticeMenu(n.id))
      if (menu.nonEmpty) base.onClick(NoticeMenu(n.id))
      else if (entry.active && n.actions.exists(_._1 == "default"))
        base.onClick(Invoke(n.id, "default"))
      else base
    }

    def group(id: String, entries: Vector[Entry]): View[Message] = {
      if (entries.size == 1) card(cardFor(entries.head, grouped = false))
      else {
        val latest = entries.head.notice
        val open = popup.expandedGroups(id)
        val count = stack(label(entries.size.toString, Font(12, 650), palette.accent, Align.Center))
          .size(30, 21)
          .surface(palette.accent.opacity(.12f), 10)
        val toggle = widgets
          .button("toggle-group-" + id, ToggleGroup(id))(
            row(7)(
              identity(latest).grow(),
              count,
              icon(if (open) Icons.up else Icons.down, 15, palette.muted),
            )
              .pad(9, 0)
          )
          .grow()
          .tip(if (open) words("Collapse group", "收起分组") else words("Expand group", "展开分组"))
        val clear = widgets.iconButton(
          "clear-group-" + id,
          Icons.clear,
          ClearGroup(id),
          words("Clear group", "清除整组"),
          palette.muted,
          Color.Transparent,
          30,
          15,
        )
        val header = row(4)(toggle, clear)
          .pad(Insets(4, 4, 10, 4))
          .height(42)
          .onSecondary(NoticeMenu(latest.id))
        val items = (if (open) entries else entries.take(1)).map { e =>
          cardFor(e, grouped = true).behind { (c, r, _) =>
            c.line(r.x + 13, r.y, r.right - 13, r.y, palette.line, 1)
          }
        }
        card(column()((header +: items)*)).keyed("group-" + id)
      }
    }

    val list =
      if (inbox.entries.nonEmpty)
        column(10)(inbox.groups.map(group)*).scroll("inbox").fadeEdges(palette.base).grow()
      else if (state.notificationServer)
        empty(Icons.bell, words("No notifications", "暂无通知"))
      else if (!state.settings.services.notifications)
        empty(Icons.bell, words("Notifications off", "通知接管已关闭"))
      else
        empty(
          Icons.bell,
          words("Notifications unavailable", "通知服务不可用"),
          words("Check for another notification service", "检查是否有其他通知服务运行中"),
        )
    val rows = Vector(
      Some(heading(words.notifications, Icons.bell)),
      Option.when(state.notificationServer)(row1),
      Some(list),
      Some(
        keyButton(
          "calendar",
          words("Calendar & focus", "日历与专注"),
          Icons.calendar,
          Toggle(Panel.Calendar),
        )
      ),
    )
    column(14)(rows.flatten*)
  }
}
