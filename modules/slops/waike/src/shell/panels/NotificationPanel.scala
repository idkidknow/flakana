package waike.shell.panels

import waike.desktop.bus.Notice
import waike.shell.*
import waike.shell.Message.*
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*

private final class NotificationPanel(ctx: PanelView) {
  import ctx.*

  private def actions(n: Notice, available: Float, tint: Color): View[Message] = {
    val font = Font(13, 600)
    val inset = 12f
    val gap = 6f
    val rows = Vector.newBuilder[View[Message]]
    var buttons = Vector.empty[View[Message]]
    var x = 0f
    for ((key, name) <- Banner.actionLabels(n, words)) {
      val w = (metrics.width(name, font).ceil + 2 * inset).max(48).min(available)
      if (buttons.nonEmpty && x + w > available) {
        rows += row(gap)(buttons*).height(30)
        buttons = Vector.empty
        x = 0
      }
      val primary = key == "default"
      val fill = if (primary) tint.opacity(.15f) else palette.text.opacity(.07f)
      buttons :+= widgets
        .button("action-" + key, Invoke(n.id, key), fill, 10)(
          label(name, font, if (primary) tint else palette.text, Align.Center)
        )
        .pad(inset, 0)
        .width(w)
        .tip(name)
      x += w + gap
    }
    rows += row(gap)(buttons*).height(30)
    column(gap)(rows.result()*).pad(Insets(0, 2, 0, 0))
  }

  def notifications(arrivals: Int): View[Message] = {
    val inbox = state.inbox
    val gutter = Insets(0, 0, scrollbarWidth, 0)
    val narrow = width - 2 * pad < 260
    val latest = Option.when(arrivals > 0) {
      val text = words(s"$arrivals new", s"$arrivals 条新通知")
      widgets
        .button("inbox-latest", LatestNotifications, palette.accent.opacity(.12f), 12)(
          row(4)(icon(Icons.up, 15, palette.accent), label(text, small, palette.accent))
            .pad(9, 0)
        )
        .wrapWidth
        .height(28)
    }
    val dismiss =
      if (inbox.entries.isEmpty) box(0, 0)
      else
        widgets
          .button("clear-all", Clear, palette.surface, 12)(
            label(words("Clear all", "全部清除"), small, palette.text, Align.Center)
          )
          .size(if (narrow) 70 else 78, 32)
    val row1 = row(if (narrow) 6 else 10)(
      icon(Icons.moon, 18, palette.secondary),
      label(if (narrow) words("DND", "勿扰模式") else words.quiet, body, palette.text).grow(),
      widgets.switch("quiet", inbox.quiet)(_ => DoNotDisturb),
      dismiss,
    ).height(38)
    def identity(n: Notice): View[Nothing] = {
      val muted = state.settings.services.muted(n.source)
      val tint = if (n.critical && !muted) palette.warm else palette.muted
      val mark = Option.when(muted)(icon(Icons.mute, 14, palette.muted))
      val name = if (n.sourceLabel.isBlank) words("Unknown app", "未知应用") else n.sourceLabel
      row(7)(
        (Vector(Banner.iconFor(n, state, 16)) ++ mark :+ label(name, Font(13, 600), tint).grow())*
      )
    }

    def cardFor(
        entry: Entry,
        older: Boolean,
        toggle: Option[View[Message]] = None,
    ): View[Message] = {
      val n = entry.notice
      val tint = if (n.critical) palette.warm else palette.accent
      val expanded = popup.expanded.contains(n.id)
      val budget = if (expanded) 1024 else 3
      val available = width - 2 * pad - 26
      val lines = metrics.wrap(
        n.body,
        body,
        available - (if (Banner.hasImage(n) && !expanded) 62 else 0),
        budget,
      )
      val inline = older && !expanded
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
        else if (older) box(0, 0)
        else
          toggle.fold(identity(n): View[Message]) { button =>
            row()(row(6)(identity(n).grow(), button), space)
          }
      val top = row(8)(
        (Vector(leading.grow(), label(entry.time, small, palette.muted)) ++ expand :+ dismiss)*
      ).height(24)
      val menu = Option.when(popup.noticeMenu.contains(n.id))(Banner.menu(n, state, palette.base))
      val buttons = Option.when(entry.active && n.actions.nonEmpty)(actions(n, available, tint))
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
      val count = entries.size
      val open = count > 1 && popup.expandedGroups(id)
      val toggle = Option.when(count > 1) {
        widgets
          .button("toggle-group-" + id, ToggleGroup(id), palette.accent.opacity(.12f), 11)(
            row(3)(
              label(count.toString, Font(12, 650), palette.accent),
              icon(if (open) Icons.up else Icons.down, 14, palette.accent),
            ).pad(6, 0)
          )
          .wrapWidth
          .height(23)
          .tip(if (open) words("Collapse group", "收起分组") else words("Expand group", "展开分组"))
      }
      val first = cardFor(entries.head, older = false, toggle)
      val children =
        if (!open) Vector(first)
        else {
          val older = entries.tail.map { e =>
            cardFor(e, older = true).behind { (c, r, _) =>
              c.line(r.x + 13, r.y, r.right - 13, r.y, palette.line, 1)
            }
          }
          val clear = widgets
            .button("clear-group-" + id, ClearGroup(id))(
              label(
                words(s"Clear group ($count)", s"清除整组（$count）"),
                small,
                palette.muted,
                Align.Center,
              )
                .pad(9, 0)
            )
            .wrapWidth
            .height(32)
          first +: older :+ row()(clear, space).pad(Insets(4, 0, 4, 6))
        }
      card(column()(children*)).keyed("group-" + id)
    }

    val list = (
      if (inbox.entries.nonEmpty)
        column(10)(inbox.groups.map(group)*)
          .scroll("inbox")
          .fadeEdges
          .grow()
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
    ).pad(gutter)
    val title =
      heading(words.notifications, Icons.bell, action = latest, gap = if (narrow) 6 else 12)
    val settings = widgets.button("notification-settings", NotificationSettings, curve = 12)(
      row(9)(
        icon(Icons.gear, 17, palette.muted),
        label(words("Notification settings", "通知设置"), body, palette.text).grow(),
        icon(Icons.right, 15, palette.muted),
      ).pad(13, 0)
    )
    val footer = row()(settings.grow()).height(42).pad(gutter).behind { (c, r, _) =>
      val area = gutter.inside(r)
      c.line(area.x, area.y - 3, area.right, area.y - 3, palette.text.opacity(.15f), 1)
    }
    val rows = Vector(
      Some(title.pad(gutter)),
      Option.when(state.notificationServer)(row1.pad(gutter)),
      Some(list),
      Some(footer),
    )
    column(14)(rows.flatten*)
  }
}
