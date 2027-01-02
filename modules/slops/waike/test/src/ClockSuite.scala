package waike.shell

import java.time.LocalDate
import munit.FunSuite
import waike.config.{Language, Settings}
import waike.desktop.LocalClock
import waike.graphics.*
import waike.ui.{Key, PointerButton}

class ClockSuite extends FunSuite {
  import ClockTools.second
  import ClockAction.*
  private val output = "DP-1"
  private val monday = {
    val date = LocalDate.of(2027, 2, 1)
    LocalClock(date, 8, 59, date.toEpochDay * 1440 + 59)
  }
  private def model = Preview.sample(Settings(), output, None).copy(clock = monday)
  private def act(state: Model, msg: Message, now: Long = 0L) =
    Controller.update(state, output, msg, now).model
  private def tick(state: Model, now: Long) = Controller.tick(state, Some(output), now)
  private def open(s: Model, page: ClockPage) = act(s, Message.OpenClock(page))
  private val metrics = new Metrics {
    def width(text: String, font: Font) = text.length * font.size * .65f
  }

  test("Home prioritizes running clocks, then upcoming alarms and resumable tasks") {
    val idle = ClockTools()
    val paused = Countdown(paused = Some(42 * second))
    val finished = Countdown(paused = Some(0L))
    val watch = Stopwatch(accumulated = second)
    val alarm = ClockBook(alarms = Vector(Alarm(540).schedule(monday)))
    assertEquals(idle.glance, ClockPage.Alarm)
    assertEquals(idle.copy(timer = finished).glance, ClockPage.Alarm)
    assertEquals(idle.copy(timer = finished, watch = watch).glance, ClockPage.Stopwatch)
    assertEquals(idle.copy(timer = paused, watch = watch).glance, ClockPage.Timer)
    val scheduled = idle.copy(book = alarm, timer = paused, watch = watch)
    assertEquals(scheduled.glance, ClockPage.Alarm)
    val active = scheduled.copy(watch = watch.toggle(0))
    assertEquals(active.glance, ClockPage.Stopwatch)
    assertEquals(active.copy(timer = paused.toggle(0)).glance, ClockPage.Timer)
  }

  test("the displayed finish minute stays fixed across wall clock samples") {
    val start = monday.copy(minuteStartNanos = 12 * second)
    val deadline = start.minuteStartNanos + 81 * second
    val finish = start.atDeadline(deadline)
    assertEquals(finish.epochMinute, start.epochMinute + 1)
    assertEquals(finish.minuteStartNanos, start.minuteStartNanos + 60 * second)
    assertEquals(finish.atDeadline(deadline), finish)
    assertEquals(
      start.atDeadline(start.minuteStartNanos + 60 * second - 1).epochMinute,
      start.epochMinute,
    )
  }

  test("countdown keeps fractional seconds when paused and alerts once with the panel closed") {
    val start = Countdown(2).toggle(0)
    val paused = start.toggle(700000000L)
    assertEquals(paused.left(4 * second), 1300000000L)
    val timer = paused.toggle(4 * second)
    val s = model.copy(time = ClockTools(timer = timer), info = waike.desktop.SystemInfo())
    val end = 5300000000L
    assertEquals(Controller.deadline(s), end)
    assertEquals(timer.show(end - 1), "00:01")
    val result = tick(s, end)
    val done = result.model
    assertEquals(done.time.timer.show(end), "00:00")
    assertEquals(done.toasts.visible.flatMap(_.clockPage), Vector(ClockPage.Timer))
    assertEquals(result.effects.count(_.isInstanceOf[Effect.PlaySound]), 1)
    assertEquals(tick(done, end + second).effects, Nil)
    val again = act(open(done, ClockPage.Timer), Message.Time(ToggleTimer), end + second)
    assert(again.toasts.visible.isEmpty)
    assertEquals(again.time.timer.until, Some(end + 3 * second))
  }

  test("multi-day countdowns keep their full hours and reject durations outside the wheels") {
    val initial = open(model, ClockPage.Timer)
    val maximum = act(initial, Message.Time(Duration(359999)))
    for (seconds <- List(-1, 360000))
      assertEquals(act(maximum, Message.Time(Duration(seconds))).time.timer, Countdown(359999))
    val active = act(maximum, Message.Time(ToggleTimer))
    val timer = active.time.timer
    assertEquals(timer.show(0L), "99:59:59")
    assertEquals(timer.show(86400 * second), "75:59:59")
    assertEquals(timer.until, Some(359999 * second))
    assertEquals(tick(active, 359999 * second).model.toasts.visible.head.body, "99:59:59")
  }

  test("stopwatch samples only when visible, records splits and excludes pauses") {
    val w = Stopwatch().toggle(0).lap(second).toggle(2 * second)
    assertEquals(w.laps, Vector(second))
    assertEquals(w.elapsed(60 * second), 2 * second)
    val live = w.toggle(60 * second).lap(61 * second)
    assertEquals(live.laps, Vector(second, 3 * second))
    val time = ClockTools(watch = live, sampled = 61 * second)
    assertEquals(time.deadline(None), Long.MaxValue)
    val shown = open(model, ClockPage.Stopwatch)
    assert(time.deadline(shown.popup) < 62 * second)
    assertEquals(ClockTools.watchTime(live.elapsed(61 * second + 450000000L)), "00:03.45")
    assertEquals(ClockTools.watchTime(3661000000000L), "01:01:01.00")
  }

  test("scheduled weekdays roll over midnight and a repeated local minute alerts only once") {
    val one = Alarm(9 * 60, "Once").schedule(monday)
    val weekly = Alarm(9 * 60, "Work", Set(1, 3)).schedule(monday)
    val day = monday.date.toEpochDay * 1440
    assertEquals(one.next, Some(day + 540))
    assertEquals(Alarm(8 * 60).schedule(monday).next, Some(day + 1440 + 480))
    assertEquals(Alarm(8 * 60, weekdays = Set(1)).schedule(monday).next, Some(day + 7 * 1440 + 480))
    val time = ClockTools(book = ClockBook(alarms = Vector(one, weekly)))
    val before = model.copy(time = time, notificationServer = false, inbox = Inbox(quiet = true))
    assert(tick(before, second).model.toasts.visible.isEmpty)
    val due = before.copy(clock = monday.copy(hour = 9, minute = 0))
    val fired = tick(due, second)
    assertEquals(fired.model.time.book.alarms.map(_.next), Vector(None, Some(day + 2 * 1440 + 540)))
    val alert = fired.model.toasts.visible.head
    assert(alert.sticky && alert.body.contains("Work") && alert.body.contains("Once"))
    assert(tick(fired.model, 5 * second).effects.nonEmpty)
    val stopped = act(fired.model, Message.Dismiss(alert.id))
    assert(tick(stopped, 5 * second).effects.isEmpty)
    val again = tick(stopped.copy(clock = monday), 6 * second).model.copy(clock = due.clock)
    assert(tick(again, 7 * second).model.toasts.visible.isEmpty)
  }

  test("a late alarm outside the grace period reports a miss without ringing") {
    val book = ClockBook(alarms = Vector(Alarm(540).schedule(monday)))
    val start = model.copy(time = ClockTools(book = book))
    def resume(after: Int) = tick(start.copy(clock = monday.copy(hour = 9, minute = after)), second)
    assert(resume(10).effects.nonEmpty)
    val late = resume(11)
    assert(late.effects.isEmpty)
    assert(!late.model.toasts.visible.head.sticky)
    assert(late.model.time.book.upcoming.isEmpty)
  }

  test("clock storage preserves disabled alarms, schedules and cities, skipping invalid entries") {
    val book = ClockBook(
      Vector(Alarm(59), Alarm(630, "晨会", Set(2, 7)).schedule(monday)),
      Vector("Asia/Tokyo", "UTC"),
    )
    val encoded = ClockStore.encode(book)
    assertEquals(ClockStore.decode(encoded), book)
    val data = ujson.read(encoded)
    data("alarms")(0)("minute") = 1441
    data("zones").arr += ujson.Str("../localtime")
    assertEquals(ClockStore.decode(ujson.write(data)), book.copy(alarms = book.alarms.tail))
    assertEquals(
      ClockStore.decode(ClockStore.encode(ClockBook(zones = Vector.empty))).zones,
      Vector.empty,
    )
  }

  test("world clocks use the selected instant for daylight saving, half hours and day boundaries") {
    val winter = monday.date.toEpochDay * 1440
    val summer = monday.date.plusMonths(6).toEpochDay * 1440
    assertEquals(WorldTime.offset("America/New_York", winter), Some(-300))
    assertEquals(WorldTime.offset("America/New_York", summer), Some(-240))
    assertEquals(WorldTime.offset("Asia/Kolkata", winter), Some(330))
    val local = monday.copy(hour = 8, minute = 0, epochMinute = winter)
    val english = new Labels(Language.English)
    val reading = WorldTime.describe("America/New_York", local, english)
    assertEquals(reading.time, "19:00")
    assertEquals(reading.detail, "Yesterday  ·  13h behind")
    assertEquals(reading.tooltip, "America/New_York  ·  UTC−05:00")
    assertEquals(
      WorldTime.describe("Asia/Kolkata", local, english).detail,
      "Today  ·  2h 30m behind",
    )
    assertEquals(WorldTime.describe("Asia/Shanghai", local, english).detail, "Today  ·  Same time")
    val late = local.copy(hour = 23, epochMinute = winter + 15 * 60)
    assertEquals(WorldTime.describe("Asia/Tokyo", late, english).detail, "Tomorrow  ·  1h ahead")
    assert(WorldTime.results("纽约", Vector.empty).contains("America/New_York"))
    assert(!WorldTime.results("New York", Vector("America/New_York")).contains("America/New_York"))
  }

  test("saving an alarm reveals its sorted row above the pinned footer") {
    val alarms = Vector.tabulate(6)(i => Alarm(i * 60))
    val book = ClockBook(alarms)
    val start = open(model.copy(time = ClockTools(book = book)), ClockPage.Alarm)
    val size = Size(800, 720)
    val screen = new Screen(output, start.bar(output), start.theme, metrics)
    val editing = act(start, Message.Time(EditAlarm(None)))
    screen.update(editing, size, size, Size(376, 100), 0)
    val saved = act(editing, Message.Time(SaveAlarm))
    screen.update(saved, size, size, Size(376, 100), second)
    val sheet = screen.sheet
    val row = sheet.bounds("edit-alarm-6").get
    assert(sheet.scrollOffset("alarms") > 0)
    assert(row.bottom <= sheet.bounds("alarms").get.bottom)
    assert(row.bottom < sheet.bounds("new-alarm").get.y)
  }

  test("both clock layouts fit four cities and four laps with stationary controls") {
    val zones = Vector("Asia/Tokyo", "Asia/Shanghai", "Europe/London", "America/New_York")
    val clocks = ClockTools(book = ClockBook(zones = zones))
    for (target <- List(460, 400)) {
      val start = model.copy(time = clocks)
      val size = Size(800, (target + 2 * start.bar(output).margin).toFloat)
      val screen = new Screen(output, start.bar(output), start.theme, metrics)
      val sheet = screen.sheet
      def show(page: ClockPage, state: Model) =
        screen.update(open(state, page), size, size, Size(376, 100), 0)
      def rect(id: String) = sheet.bounds(id).getOrElse(fail("missing " + id))
      show(ClockPage.World, start)
      val tab = rect("clock-tab-World")
      val frame = screen.panelBounds
      assertEquals(frame.h, target.toFloat)
      assertEquals(rect("close").cy == tab.cy, target == 400)
      assert(rect("world-" + zones.last).bottom <= rect("world").bottom)
      show(ClockPage.Stopwatch, start)
      val toggle = rect("watch-toggle")
      val watch = Stopwatch(start = Some(0L), laps = Vector.tabulate(4)(i => (i + 1) * second))
      show(ClockPage.Stopwatch, start.copy(time = clocks.copy(watch = watch)))
      assertEquals(rect("watch-toggle"), toggle)
      assert(rect("lap-0").bottom <= rect("laps").bottom)
      assertEquals(rect("clock-tab-World"), tab)
      assertEquals(screen.panelBounds, frame)
    }
  }

  test("two digits per column edit alarms and timers without carrying into other columns") {
    val screen = new Screen(output, model.bar(output), model.theme, metrics)
    val size = Size(800, 720)
    val sheet = screen.sheet
    var state = act(open(model, ClockPage.Alarm), Message.Time(EditAlarm(None)))
    def layout(): Unit = screen.update(state, size, size, Size(376, 100), 0L)
    def send(msg: Message): Unit = {
      state = act(state, msg)
      layout()
    }
    def key(k: Key): Unit = sheet.key(k).foreach(send)
    def typeTime(s: String) = s.foreach(c => key(Key.Text(c.toString)))
    def selectHours(): Unit = {
      layout()
      val r = sheet.bounds("hour").get
      sheet.move(Point(r.cx, r.cy))
      sheet.press(PointerButton.Primary)
      sheet.release(PointerButton.Primary)
      assert(sheet.editingNumber)
    }
    def alarm = state.popup.get.clockView.draft.get.minute
    selectHours()
    typeTime("0730")
    assertEquals(alarm, 450)
    assertEquals(sheet.focused, Some("minute"))
    key(Key.Tab(true))
    assertEquals(sheet.focused, Some("hour"))
    typeTime("29")
    assertEquals(alarm, 450)
    key(Key.Tab(false))
    typeTime("4")
    assertEquals(alarm, 424)
    key(Key.Escape)
    assertEquals(alarm, 450)
    assert(!sheet.editingNumber)
    send(Message.Time(SaveAlarm))
    assertEquals(state.time.book.alarms.head.minute, 450)
    send(Message.OpenClock(ClockPage.Timer))
    selectHours()
    typeTime("995959")
    assertEquals(state.time.timer.seconds, 359999)
    key(Key.Up)
    assertEquals(state.time.timer.seconds, 359940)
    key(Key.Down)
    key(Key.Enter)
    assert(!sheet.editingNumber)
    assertEquals(state.time.timer.seconds, 359999)
  }

  test(
    "all five tabs, alarm editing, cities, stopwatch and timer work on small and large outputs"
  ) {
    for (size <- List(Size(800, 720), Size(800, 440), Size(320, 360))) {
      var state = open(model, ClockPage.Calendar)
      val screen = new Screen(output, state.bar(output), state.theme, metrics)
      val sheet = screen.sheet
      var now = 0L
      def layout(): Unit = screen.update(state, size, size, Size(376, 100), now)
      def click(id: String, dy: Float = 0): Unit = {
        sheet.reveal(id)
        val r = sheet.bounds(id).getOrElse(fail("missing " + id))
        assert(r.h >= 20 && r.y >= 0 && r.bottom <= screen.panelBounds.h, s"$id $r on $size")
        sheet.move(Point(r.cx, r.cy + dy))
        sheet.press(PointerButton.Primary)
        val action = sheet.release(PointerButton.Primary).getOrElse(fail("cannot click " + id))
        now += second
        state = act(state, action, now)
        layout()
      }
      layout()
      val frame = screen.panelBounds
      click("next")
      assertEquals(state.popup.get.month, 1)
      click("today")
      click("clock-tab-Alarm")
      click("new-alarm")
      click("hour", -35)
      click("weekday-1")
      click("alarm-save")
      assertEquals(state.time.book.alarms.head.weekdays, Set(1))
      click("alarm-enabled-0")
      assertEquals(state.time.book.alarms.head.next, None)
      click("edit-alarm-0")
      click("delete-alarm")
      assert(state.time.book.alarms.isEmpty)
      click("clock-tab-World")
      click("remove-Asia/Tokyo")
      click("pick-city")
      state = act(state, Message.Time(SearchCity("tokyo")))
      layout()
      click("add-Asia/Tokyo")
      assert(state.time.book.zones.contains("Asia/Tokyo"))
      click("clock-tab-Stopwatch")
      click("watch-toggle")
      click("lap")
      click("watch-toggle")
      assertEquals(state.time.watch.laps, Vector(second))
      click("watch-reset")
      click("clock-tab-Timer")
      click("preset-3")
      click("second", -35)
      assertEquals(state.time.timer.seconds, 181)
      click("timer-toggle")
      click("timer-toggle")
      click("timer-reset")
      assertEquals(state.time.timer, Countdown(181))
      assertEquals(screen.panelBounds, frame)
    }
  }
}
