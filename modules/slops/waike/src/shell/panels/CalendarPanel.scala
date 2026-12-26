package waike.shell.panels

import waike.shell.*
import waike.shell.Message.*
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*

private final class CalendarPanel(ctx: PanelView) {
  import ctx.*

  def calendar: View[Message] = {
    val dense = available < 492
    val now = state.clock
    val date = now.date
    val month = date.withDayOfMonth(1).plusMonths(popup.month.toLong)
    val first = month.minusDays(month.getDayOfWeek.getValue - 1)
    val title = words.month(month)
    val monthRow = row(4)(
      widgets
        .button("today", Month(0))(label(title, Font(17, 650), palette.text).pad(4, 0))
        .tip(words("Today", "今天"))
        .grow(),
      widgets.iconButton(
        "prev",
        Icons.left,
        Month(-1),
        words("Previous month", "上个月"),
        palette.muted,
        palette.base,
        28,
        15,
      ),
      widgets.iconButton(
        "next",
        Icons.right,
        Month(1),
        words("Next month", "下个月"),
        palette.muted,
        palette.base,
        28,
        15,
      ),
    ).height(if (dense) 30 else 35)
    val week = row()(words.weekdays.map(d => label(d, small, palette.muted, Align.Center).grow())*)
      .height(if (dense) 18 else 24)
    val rows = (0 until 6).map { w =>
      row()((0 until 7).map { column =>
        val day = first.plusDays(7 * w + column)
        val active = day == date
        val fg =
          if (active) palette.ink
          else if (day.getMonthValue != month.getMonthValue) palette.muted.fade(.42f)
          else if (column >= 5) palette.secondary
          else palette.text
        paint(35, 32) { (c, r, _) =>
          if (active) c.circle(r.cx, r.cy, 15f.min(r.w / 2).min(r.h / 2), palette.accent)
          c.text(
            day.getDayOfMonth.toString,
            r,
            Font(13, if (active) 700 else 500),
            fg,
            Align.Center,
          )
        }.grow()
      }*).grow()
    }
    val grid =
      card(
        column(if (dense) 2 else 4)((List(monthRow, week) ++ rows)*)
          .pad(if (compact) 9 else 14, if (dense) 8 else 12)
      ).onStep(Month.apply).grow()
    val timer = state.timer
    val dial = stack(
      widgets.ring(timer.remaining.toFloat / state.duration, 48, palette.warm, 3.5f),
      icon(Icons.timer, 20, palette.warm),
    ).size(48, 48)
    val focus = row(13)(
      dial,
      column(1)(
        label(if (timer.running) words("Focusing", "专注中") else words.focus, small, palette.muted),
        label(timer.show, Font(20, 650, mono = true), palette.text),
      ).wrapHeight.grow(),
      widgets.iconButton(
        "reset",
        Icons.reset,
        ResetTimer,
        words("Reset timer", "重置计时"),
        palette.muted,
        palette.surface,
        34,
        17,
      ),
      widgets
        .button("timer", Message.Timer, palette.warm, 20)(
          icon(if (timer.running) Icons.pause else Icons.play, 18, palette.warm.foreground, 0)
        )
        .size(40, 40),
    ).height(if (dense) 50 else 66)
    val footer = Option.when(available >= 436) {
      if (state.notificationServer)
        keyButton(
          "notices",
          words.notifications + "  ·  " + words.unread(state.inbox.unread),
          Icons.bell,
          Toggle(Panel.Notifications),
        )
      else keyButton("settings", words.settings, Icons.sliders, Toggle(Panel.Controls))
    }
    val header = heading(now.clock, Icons.calendar, words.date(now))
    column(if (dense) 9 else 14)((Vector(header, grid, focus) ++ footer)*)
  }
}
