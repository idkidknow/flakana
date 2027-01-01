package waike.shell.panels

import waike.shell.*
import waike.shell.Message.*
import waike.shell.ClockAction.*
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*

private final class CalendarPanel(ctx: PanelView) {
  import ctx.*

  private val view = popup.clockView
  private val time = state.time
  private val p = palette
  private val dense = available < 400
  private val narrow = width - 2 * pad < 284
  private val gap = if (dense) 9f else 12f
  private val digital = Font(if (narrow) 18 else 20, 650, mono = true)

  private def tabs: View[Message] = {
    val pages = ClockPage.values.toVector
    val names = pages.map(page =>
      if (page == ClockPage.World) words("World", if (narrow) "世界" else "世界时钟")
      else words.clockPage(page)
    )
    val room = (width - 2 * pad - (if (clockHeader) 8 else 48)) / pages.size
    val text = names.forall(s => metrics.width(s, small) + 6 < room)
    val glyphs = Vector(Icons.calendar, Icons.alarm, Icons.globe, Icons.timer, Icons.hourglass)
    val entries = pages.map { page =>
      val color = if (view.page == page) p.accent else p.muted
      val item =
        if (text) label(names(page.ordinal), small, color, Align.Center)
        else icon(glyphs(page.ordinal), 18, color)
      val running =
        (page == ClockPage.Stopwatch && time.watch.start.nonEmpty) ||
          (page == ClockPage.Timer && time.timer.running)
      widgets
        .button("clock-tab-" + page, OpenClock(page), curve = 10)(item)
        .behind { (c, r, _) =>
          if (running && page != view.page) c.circle(r.cx, r.bottom - 4, 2, p.accent)
        }
        .tip(words.clockPage(page) + "  ·  Ctrl+Tab")
        .grow()
    }
    val strip = row(2)(entries*)
      .pad(3)
      .behind { (c, r, s) =>
        c.rect(r, p.surface, 13)
        val inner = r.inset(3)
        val stride = (inner.w + 2) / pages.size
        c.rect(
          inner.copy(x = inner.x + s.value * stride, w = stride - 2),
          p.accent.opacity(.17f),
          10,
        )
      }
      .value(view.page.ordinal.toFloat)
      .height(40)
    if (clockHeader) strip else row(8)(strip.grow(), close).height(40)
  }

  def calendar: View[Message] = {
    val head =
      Option.when(clockHeader)(heading(state.clock.clock, Icons.clock, words.date(state.clock)))
    val page = view.page match {
      case ClockPage.Calendar => calendarGrid
      case ClockPage.Alarm => view.draft.fold(alarms)(alarmEditor)
      case ClockPage.World => view.search.fold(world)(cities)
      case ClockPage.Stopwatch => stopwatch
      case ClockPage.Timer => timer
    }
    val key = "page-" + view.page + (if (view.nested) "-edit" else "")
    val body = stack(page.keyed(key)).page(if (view.nested) 1 else 0, view.page.ordinal).grow()
    column(gap)((head.toVector ++ Vector(tabs, body))*)
  }

  private def calendarGrid: View[Message] = {
    val now = state.clock
    val date = now.date
    val month = date.withDayOfMonth(1).plusMonths(popup.month.toLong)
    val first = month.minusDays(month.getDayOfWeek.getValue - 1)
    val title = words.month(month)
    val monthRow = row(4)(
      label(title, Font(if (narrow) 14 else 17, 650), p.text).grow(),
      if (popup.month == 0) box(0, 0)
      else
        widgets
          .button("today", Month(0), p.accent.opacity(.12f), 10)(
            label(words("Today", "今天"), small, p.accent, Align.Center)
          )
          .size(if (narrow) 44 else 54, 28),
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
    val weekHeight = if (dense) 18f else 24f
    val week = row()(words.weekdays.map(d => label(d, small, palette.muted, Align.Center).grow())*)
      .height(weekHeight)
    val weeks = (month.getDayOfWeek.getValue - 1 + month.lengthOfMonth + 6) / 7
    val rows = (0 until weeks).map { w =>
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
    // Center short months without moving the month navigation buttons.
    val spacing = if (dense) 2f else 4f
    val grid = column(spacing)((week +: rows)*).height(weekHeight + 48 * weeks).grow()
    card(
      column(spacing)(monthRow, row()(grid).grow())
        .pad(if (compact) 9 else 14, if (dense) 8 else 12)
    ).onStep(Month.apply)
  }

  private def button(
      id: String,
      caption: String,
      action: ClockAction,
      primary: Boolean = false,
  ): View[Message] =
    widgets
      .button(id, Time(action), if (primary) p.accent else p.surface, 12)(
        label(caption, body, if (primary) p.ink else p.text, Align.Center)
      )
      .height(42)

  private def add(id: String, caption: String, action: ClockAction): View[Message] =
    widgets
      .button(id, Time(action), p.accent.opacity(.13f), 12)(
        row(6)(space, icon(Icons.plus, 17, p.accent), label(caption, body, p.accent), space)
      )
      .height(42)

  private def repeat(alarm: Alarm): String = {
    val days = alarm.weekdays
    if (days.size == 7) words("Every day", "每天")
    else if (days == (1 to 5).toSet) words("Weekdays", "周一至周五")
    else if (days == Set(6, 7)) words("Weekends", "周末")
    else if (days.nonEmpty) {
      val names = days.toVector.sorted.map(d => words.weekdays(d - 1))
      words(names.mkString(" "), names.mkString("周", "、", ""))
    } else
      alarm.next match {
        case None => words("Once", "单次")
        case Some(at) =>
          val day = words.relativeDay(at / 1440, state.clock)
          val left = at - state.clock.localMinute
          if (left > 0 && left < 60) {
            val span = words.hoursMinutes(left)
            day + "  ·  " + words(s"in $span", s"${span}后")
          } else day
      }
  }

  private def group(id: String, rows: Vector[View[Message]]): View[Message] =
    column()(widgets.group(13, clipRows = true)(rows*), space).scroll(id).fadeEdges.grow()

  private def alarms: View[Message] = {
    val list = time.book.alarms
    val bodyView =
      if (list.isEmpty) empty(Icons.alarm, words("No alarms", "暂无闹钟"))
      else {
        val rows = list.indices.toVector.sortBy(i => list(i).minute).map { i =>
          val a = list(i)
          val on = a.next.isDefined
          val title = if (a.name.isEmpty) words.alarm else a.name
          val sub = repeat(a)
          val tone = if (on) p.text else p.muted
          widgets
            .button("edit-alarm-" + i, Time(EditAlarm(Some(i))), fillRow = true)(
              row(if (narrow) 6 else 12)(
                label(a.show, digital, tone).width(if (narrow) 56 else 75),
                column(2)(label(title, body, tone), label(sub, small, p.muted)).wrapHeight.grow(),
                widgets.switch("alarm-enabled-" + i, on)(v => Time(EnableAlarm(i, v))),
              ).pad(if (narrow) 9 else 13, 0)
            )
            .height(66)
            .tip(title + "  ·  " + sub, words("Edit alarm", "编辑闹钟"))
        }
        group("alarms", rows)
      }
    column(gap)(
      bodyView,
      add("new-alarm", words("Add alarm", "添加闹钟"), EditAlarm(None)).enabled(
        list.size < ClockStore.maxAlarms
      ),
    )
  }

  private def digits(id: String, value: Int, max: Int)(
      update: Int => ClockAction
  ): View[Message] =
    widgets.numberWheel(id, value, max, if (narrow) 25 else 31)(n => Time(update(n))).grow()

  private def wheels(columns: View[Message]*): View[Message] = {
    val inset = if (columns.size == 2) ((width - 2 * pad - 224) / 2).max(8) else 8f
    val items = columns.toVector.flatMap(col => Vector(separator, col)).tail
    card(
      row(6)(items*).pad(inset, 4).height(if (dense) 102 else 110).behind { (c, r, _) =>
        c.rect(r.center(r.w - 16, NumberWheel.band), p.accent.opacity(.16f), 10)
      }
    )
  }

  private def separator = paint(12, 32) { (c, r, _) =>
    c.circle(r.cx, r.cy - 5, 1.8f, p.muted)
    c.circle(r.cx, r.cy + 5, 1.8f, p.muted)
  }.width(12)

  private def field(id: String, value: String, hint: String, limit: Int)(
      update: String => ClockAction
  ): View[Message] =
    widgets
      .textField(id, value, hint, body, maxLength = limit)(s => Time(update(s)))
      .height(40)
      .pad(12, 0)
      .behind { (c, r, s) =>
        c.rect(r, p.surface, 11)
        if (s.focused) c.rect(r.inset(1), p.accent, 11, 1.5f)
      }

  private def alarmEditor(a: Alarm): View[Message] = {
    val hour = a.minute / 60
    val minute = a.minute % 60
    val picker = wheels(
      digits("hour", hour, 24)(h => AlarmTime(h * 60 + minute)),
      digits("minute", minute, 60)(m => AlarmTime(hour * 60 + m)),
    )
    val next = a.schedule(state.clock).next.get
    val day = words.relativeDay(next / 1440, state.clock)
    val remaining = words.hoursMinutes(next - state.clock.localMinute)
    val hint = words(s"$day ${a.show}  ·  in $remaining", s"$day ${a.show}  ·  还有 $remaining")
    val name =
      field("alarm-name", a.name, words("Label (optional)", "闹钟名称（可选）"), 64)(AlarmName.apply)
        .height(if (dense) 36 else 40)
    val days = row(4)(words.weekdays.zipWithIndex.map { (d, i) =>
      val on = a.weekdays(i + 1)
      widgets
        .button("weekday-" + (i + 1), Time(Weekday(i + 1)), if (on) p.accent else p.surface, 12)(
          label(d, small, if (on) p.ink else p.text, Align.Center)
        )
        .grow()
    }*).height(if (dense) 32 else 34)
    val repeatTitle = words("Repeat", "重复")
    val repeatRule = if (a.weekdays.isEmpty) words("Once", "单次") else repeat(a)
    val repeatDays =
      if (dense) row(6)(label(repeatTitle, small, p.muted).tip(repeatRule), days.grow())
      else column(10)(label(repeatTitle + "  ·  " + repeatRule, small, p.muted), days)
    val fields = column(if (dense) 6 else 10)(
      column(4)(picker, label(hint, small, p.muted, Align.Center)),
      name,
      repeatDays,
    )
    val delete = Option.when(view.editing.nonEmpty)(
      widgets.iconButton(
        "delete-alarm",
        Icons.clear,
        Time(DeleteAlarm),
        words("Delete alarm", "删除闹钟"),
        p.danger,
        p.surface,
        40,
        17,
      )
    )
    val actions = row(8)(
      (delete.toVector ++ Vector(
        button("alarm-cancel", words.cancel, Cancel).grow(),
        button("alarm-save", words("Save", "保存"), SaveAlarm, true).grow(),
      ))*
    ).height(42)
    column(gap)(fields.scroll("alarm-fields").fadeEdges.grow(), actions)
  }

  private def world: View[Message] = {
    val zones = time.book.zones
    val list =
      if (zones.isEmpty) empty(Icons.globe, words("No cities", "暂无城市"))
      else
        group(
          "world",
          zones.map { zone =>
            val reading = WorldTime.describe(zone, state.clock, words)
            val name = WorldTime.city(zone, words)
            row(if (narrow) 5 else 10)(
              column(1)(
                label(name, strong, p.text),
                label(reading.detail, small, p.muted),
              ).wrapHeight.grow(),
              label(reading.time, digital, p.text).wrapWidth,
              widgets.iconButton(
                "remove-" + zone,
                Icons.close,
                Time(RemoveCity(zone)),
                words("Remove city", "移除城市"),
                p.muted,
                Color.Transparent,
                28,
                14,
              ),
            ).pad(if (narrow) 9 else 13, 0).height(63).tip(reading.tooltip).keyed("world-" + zone)
          },
        )
    column(gap)(
      list,
      add("pick-city", words("Add city", "添加城市"), PickCity).enabled(
        zones.size < ClockStore.maxCities
      ),
    )
  }

  private def cities(search: String): View[Message] = {
    val query =
      field("city-query", search, words("City or time zone", "搜索城市或时区"), 80)(SearchCity.apply)
    val cancel = widgets.iconButton(
      "cancel-city",
      Icons.close,
      Time(Cancel),
      words.cancel,
      p.muted,
      p.surface,
      34,
      16,
    )
    val matches = WorldTime.results(search, time.book.zones)
    val results =
      if (matches.isEmpty) empty(Icons.globe, words("No matches", "没有匹配的城市"))
      else
        lazyColumn(matches, 54, 4)(zone => "add-" + zone) { zone =>
          widgets.button("add-" + zone, Time(AddCity(zone)), curve = 11)(
            row(7)(
              column(2)(
                label(WorldTime.city(zone, words), body, p.text),
                label(zone, small, p.muted),
              ).wrapHeight.grow(),
              icon(Icons.plus, 16, p.accent),
            ).pad(10, 0)
          )
        }.keyed("city-results").fadeEdges.grow()
    column(10)(row(8)(query.grow(), cancel).height(42), results)
  }

  private def stopwatch: View[Message] = {
    val watch = time.watch
    val running = watch.start.nonEmpty
    val elapsed = watch.elapsed(time.sampled)
    val clock = ClockTools.watchTime(elapsed)
    val font = Font(
      if (narrow && clock.length > 8) 26 else if (narrow || clock.length > 8) 34 else 42,
      650,
      mono = true,
    )
    val dial = label(clock, font, p.text, Align.Center).height(if (dense) 64 else 78)
    val toggle = button(
      "watch-toggle",
      if (running) words("Pause", "暂停")
      else if (elapsed > 0) words("Resume", "继续")
      else words("Start", "开始"),
      ToggleWatch,
      true,
    )
    val other =
      if (running) button("lap", words("Lap", "计次"), Lap).enabled(watch.laps.size < 999)
      else button("watch-reset", words("Reset", "重置"), ResetWatch).enabled(elapsed > 0)
    val actions = row(10)(other.grow(), toggle.grow()).height(42)
    val laps = watch.laps
    val list =
      if (laps.isEmpty) space
      else {
        def record(lap: String, split: String, total: String, heading: Boolean = false) = {
          val size = if (heading) small else Font(if (narrow) 11 else 13, 550, mono = true)
          row(6)(
            label(lap, small, p.muted).width(26),
            label(split, size, if (heading) p.muted else p.secondary, Align.End).grow(),
            label(total, size, if (heading) p.muted else p.text, Align.End).grow(),
          )
        }
        val header = record(words("Lap", "圈"), words("Split", "分段"), words("Total", "累计"), true)
        val rows = lazyColumn(laps.indices.reverse, 34, 1)(i => "lap-" + i) { i =>
          val diff = laps(i) - (if (i == 0) 0 else laps(i - 1))
          record((i + 1).toString, "+" + ClockTools.watchTime(diff), ClockTools.watchTime(laps(i)))
        }.keyed("laps").pad(9, 0).fadeEdges.grow()
        column()(header.pad(9, 0).height(24), rows).grow()
      }
    column(10)(card(dial), actions, list)
  }

  private def timer: View[Message] = {
    val t = time.timer
    val left = t.left(time.sampled)
    val presets = Vector(1, 3, 5, 10, 15, 30)
    val controls = if (t.idle) {
      val h = t.seconds / 3600
      val m = t.seconds / 60 % 60
      val s = t.seconds % 60
      val picker = wheels(
        digits("hour", h, 24)(v => Duration(t.seconds + (v - h) * 3600)),
        digits("minute", m, 60)(v => Duration(t.seconds + (v - m) * 60)),
        digits("second", s, 60)(v => Duration(t.seconds + v - s)),
      )
      val units = row(6)(
        label(words("Hours", "时"), small, p.muted, Align.Center).grow(),
        box(12, 0),
        label(words("Minutes", "分"), small, p.muted, Align.Center).grow(),
        box(12, 0),
        label(words("Seconds", "秒"), small, p.muted, Align.Center).grow(),
      ).pad(8, 0)
      val shortcuts = row(4)(presets.map { n =>
        val active = t.seconds == n * 60
        widgets
          .button(
            "preset-" + n,
            Time(Duration(n * 60)),
            if (active) p.accent.opacity(.16f) else p.surface,
            10,
          )(
            label(words(s"${n}m", s"${n}分"), small, if (active) p.accent else p.text, Align.Center)
          )
          .grow()
      }*).height(34)
      column(10)(
        space,
        column(5)(units, picker),
        shortcuts,
        space,
      )
    } else {
      val size = if (dense || narrow) 144f else 186f
      val name =
        if (left == 0) words("Finished", "计时结束")
        else if (t.running) words("Remaining", "剩余时间")
        else words("Paused", "已暂停")
      val end = t.until.map { until =>
        val finish = state.clock.atDeadline(until)
        val at = finish.clock
        val caption =
          if (finish.date == state.clock.date) words(s"Ends $at", s"$at 结束")
          else words(s"Tomorrow $at", s"明天 $at 结束")
        label(caption, small, p.muted, Align.Center)
      }
      val face = Vector(
        label(name, small, p.muted, Align.Center),
        label(
          t.show(time.sampled),
          Font(if (size < 150) 22 else 30, 650, mono = true),
          p.text,
          Align.Center,
        ),
      ) ++ end
      stack(
        widgets
          .ring(left.toFloat / (t.seconds * ClockTools.second), size, p.warm, 5, animate = false),
        column(4)(face*).wrapHeight,
      )
    }
    val start =
      if (t.running) words("Pause", "暂停")
      else if (left == 0 && !t.idle) words("Again", "再次开始")
      else if (t.idle) words("Start", "开始")
      else words("Resume", "继续")
    val toggle = button("timer-toggle", start, ToggleTimer, true).enabled(t.seconds > 0)
    val actions =
      if (t.idle) toggle
      else
        row(10)(
          button("timer-reset", words("Reset", "重置"), ResetTimer).grow(),
          toggle.grow(),
        ).height(42)
    column(gap)(controls.grow(), actions)
  }
}
