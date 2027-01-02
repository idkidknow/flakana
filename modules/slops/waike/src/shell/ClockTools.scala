package waike.shell

import waike.config.Limits
import waike.desktop.{LocalClock, NotificationSound}

enum ClockPage {
  case Calendar, Alarm, World, Stopwatch, Timer
  def next: ClockPage = ClockPage.fromOrdinal((ordinal + 1) % ClockPage.values.length)
}

enum ClockAction {
  case EditAlarm(index: Option[Int])
  case AlarmTime(minute: Int)
  case AlarmName(value: String)
  case Weekday(day: Int)
  case SaveAlarm, DeleteAlarm, Cancel
  case EnableAlarm(index: Int, enabled: Boolean)
  case PickCity
  case SearchCity(text: String)
  case AddCity(zone: String)
  case RemoveCity(zone: String)
  case ToggleWatch, Lap, ResetWatch
  case Duration(seconds: Int)
  case ToggleTimer, ResetTimer
}

final case class ClockView(
    page: ClockPage = ClockPage.Calendar,
    draft: Option[Alarm] = None,
    editing: Option[Int] = None,
    search: Option[String] = None,
) {
  def nested: Boolean = draft.isDefined || search.isDefined
}

/** A local calendar minute, not an instant. A change of time zone moves the alarm with the user.
 *  Recording the next occurrence also prevents a second ring in a repeated hour.
 */
final case class Alarm(
    minute: Int,
    name: String = "",
    weekdays: Set[Int] = Set.empty,
    next: Option[Long] = None,
) {
  def show: String = f"${minute / 60}%02d:${minute % 60}%02d"
  def schedule(clock: LocalClock): Alarm = {
    val first = if (minute > clock.minuteOfDay) 0 else 1
    val day = clock.date.getDayOfWeek.getValue
    val offset = (first to 7).find(i => weekdays.isEmpty || weekdays((day + i - 1) % 7 + 1)).get
    copy(next = Some(clock.localMinute - clock.minuteOfDay + offset * 1440L + minute))
  }
  def afterRing(clock: LocalClock): Alarm =
    if (weekdays.isEmpty) copy(next = None) else schedule(clock)

  def missed(clock: LocalClock): Boolean = {
    // Pick the latest matching weekday even if the shell was stopped for several weeks.
    val recent =
      if (weekdays.isEmpty) next.get
      else {
        val today = clock.date.getDayOfWeek.getValue
        val first = if (minute <= clock.minuteOfDay) 0 else 1
        val back = (first to 7).find(i => weekdays(Math.floorMod(today - 1 - i, 7) + 1)).get
        clock.localMinute - clock.minuteOfDay - back * 1440L + minute
      }
    clock.localMinute - recent > 10
  }
}

final case class ClockBook(
    alarms: Vector[Alarm] = Vector.empty,
    zones: Vector[String] = Vector("Asia/Tokyo", "Europe/London", "America/New_York"),
) {
  lazy val upcoming: Option[Alarm] = alarms.filter(_.next.nonEmpty).minByOption(_.next.get)
}

final case class Stopwatch(
    accumulated: Long = 0L,
    start: Option[Long] = None,
    laps: Vector[Long] = Vector.empty,
) {
  def elapsed(now: Long): Long = accumulated + start.fold(0L)(t => (now - t).max(0L))
  def toggle(now: Long): Stopwatch =
    if (start.nonEmpty) copy(accumulated = elapsed(now), start = None)
    else copy(start = Some(now))
  def lap(now: Long): Stopwatch =
    if (start.isEmpty || laps.size >= 999) this else copy(laps = laps :+ elapsed(now))
}

object ClockTools {
  val second = 1000000000L
  def duration(seconds: Long): String = {
    val prefix = if (seconds < 3600) "" else f"${seconds / 3600}%02d:"
    prefix + f"${seconds / 60 % 60}%02d:${seconds % 60}%02d"
  }
  def watchTime(nanos: Long): String =
    duration(nanos / second) + f".${nanos / 10000000L % 100}%02d"
}

final case class Countdown(
    seconds: Int = 300,
    paused: Option[Long] = None,
    until: Option[Long] = None,
) {
  import ClockTools.*
  def running: Boolean = until.nonEmpty
  def idle: Boolean = paused.isEmpty && !running
  def left(now: Long): Long = until.fold(paused.getOrElse(seconds * second))(t => (t - now).max(0L))
  def show(now: Long): String = duration((left(now) + second - 1) / second)
  def toggle(now: Long): Countdown =
    if (running) copy(paused = Some(left(now)), until = None)
    else if (seconds == 0) this
    else copy(paused = None, until = Some(now + paused.filter(_ > 0).getOrElse(seconds * second)))
}

final case class ClockTools(
    book: ClockBook = ClockBook(),
    timer: Countdown = Countdown(),
    watch: Stopwatch = Stopwatch(),
    sampled: Long = 0L,
    nextChime: Long = Long.MaxValue,
) {
  import ClockTools.*
  def glance: ClockPage =
    if (timer.running) ClockPage.Timer
    else if (watch.start.nonEmpty) ClockPage.Stopwatch
    else if (book.upcoming.nonEmpty) ClockPage.Alarm
    else if (timer.paused.exists(_ > 0)) ClockPage.Timer
    else if (watch.accumulated > 0 || watch.laps.nonEmpty) ClockPage.Stopwatch
    else ClockPage.Alarm

  def deadline(popup: Option[Popup]): Long = {
    val page = popup.filter(_.panel == Panel.Calendar).map(_.clockView.page)
    val home = popup.exists(_.homeCards)
    val watchTick =
      if (watch.start.isEmpty) Long.MaxValue
      else if (page.contains(ClockPage.Stopwatch)) sampled + 33000000L
      else if (home && glance == ClockPage.Stopwatch) sampled + second
      else Long.MaxValue
    val timerTick = timer.until.fold(Long.MaxValue) { end =>
      if (page.contains(ClockPage.Timer) || home)
        end - ((end - sampled - 1).max(0L) / second) * second
      else end
    }
    watchTick.min(timerTick).min(nextChime)
  }
}

private[waike] object ClockController {
  import ClockAction.*
  import ClockPage.{Alarm as AlarmPage, Stopwatch as WatchPage, Timer, World}
  import ClockTools.second

  def edit(state: Model, output: String, action: ClockAction, now: Long): Model = {
    val popup = state.popup.filter(p => p.output == output && p.panel == Panel.Calendar)
    popup.fold(state) { p =>
      val view = p.clockView
      val time = state.time
      val book = time.book
      def change(v: ClockView) = state.withPopup(p.copy(clockView = v))
      def save(b: ClockBook) = change(ClockView(view.page)).copy(time = time.copy(book = b))
      def draft(f: Alarm => Alarm) =
        change(view.copy(draft = view.draft.map(f)))
      def countdown(t: Countdown) =
        state.copy(
          time = time.copy(timer = t, sampled = now),
          toasts = state.toasts.filter(!_.clockPage.contains(Timer)),
        )
      def watch(w: Stopwatch) = state.copy(time = time.copy(watch = w, sampled = now))
      action match {
        case Cancel => change(ClockView(view.page))
        case EditAlarm(index) if view.page == AlarmPage =>
          val at = (state.clock.minuteOfDay + 5) % 1440
          val alarm = index.fold(Option(Alarm(at)))(book.alarms.lift)
          change(view.copy(draft = alarm, editing = index))
        case AlarmTime(m) if m >= 0 && m < 1440 => draft(_.copy(minute = m))
        case AlarmName(s) => draft(_.copy(name = s.take(64)))
        case Weekday(d) if d >= 1 && d <= 7 =>
          draft { a =>
            a.copy(weekdays = if (a.weekdays(d)) a.weekdays - d else a.weekdays + d)
          }
        case SaveAlarm if view.draft.nonEmpty =>
          val alarm = view.draft.get
          val next = alarm.copy(name = alarm.name.trim).schedule(state.clock)
          val alarms = view.editing match {
            case Some(i) => book.alarms.updated(i, next)
            case None => book.alarms :+ next
          }
          if (alarms.size > ClockStore.maxAlarms) state else save(book.copy(alarms = alarms))
        case DeleteAlarm if view.editing.nonEmpty =>
          save(book.copy(alarms = book.alarms.patch(view.editing.get, Nil, 1)))
        case EnableAlarm(i, on) if view.page == AlarmPage && book.alarms.indices.contains(i) =>
          val alarm = book.alarms(i)
          val next = if (on) alarm.schedule(state.clock) else alarm.copy(next = None)
          save(book.copy(alarms = book.alarms.updated(i, next)))
        case PickCity if view.page == World => change(view.copy(search = Some("")))
        case SearchCity(text) if view.search.nonEmpty =>
          change(view.copy(search = Some(text.take(80))))
        case AddCity(zone)
            if view.search.nonEmpty && book.zones.size < ClockStore.maxCities &&
              !book.zones.contains(zone) && WorldTime.zones.contains(zone) =>
          save(book.copy(zones = book.zones :+ zone))
        case RemoveCity(zone) if view.page == World =>
          save(book.copy(zones = book.zones.filterNot(_ == zone)))
        case ToggleWatch if view.page == WatchPage => watch(time.watch.toggle(now))
        case Lap if view.page == WatchPage => watch(time.watch.lap(now))
        case ResetWatch if view.page == WatchPage && time.watch.start.isEmpty =>
          watch(Stopwatch())
        case Duration(n)
            if view.page == Timer && time.timer.idle && Limits.durationSeconds.contains(n) =>
          countdown(Countdown(n))
        case ToggleTimer if view.page == Timer => countdown(time.timer.toggle(now))
        case ResetTimer if view.page == Timer => countdown(Countdown(time.timer.seconds))
        case _ => state
      }
    }
  }

  /** Check wall-clock alarms separately from the monotonic stopwatch and countdown. */
  def tick(state: Model, output: Option[String], now: Long): Update = {
    val t = state.time
    val clock = state.clock
    val words = state.labels
    var time = t
    var queue = state.toasts
    var sound = false
    def alert(page: ClockPage, title: String, detail: String, ring: Boolean): Unit = {
      output.foreach { name =>
        val span = if (ring) Long.MaxValue else 12 * second
        queue = queue.enqueue(
          Toast(
            name,
            title,
            detail,
            if (ring) span else now + span,
            duration = span,
            priority = true,
            clockPage = Some(page),
            rangAt = Some(now),
          )
        )
      }
      if (ring) sound = true
    }
    // Startup can drain the bus before the first output attaches. Keep due alarms pending.
    if (output.nonEmpty && t.book.upcoming.exists(_.next.exists(_ <= clock.localMinute))) {
      val due = t.book.alarms.filter(_.next.exists(_ <= clock.localMinute))
      val ringing = due.filterNot(_.missed(clock))
      val active = ringing.nonEmpty
      val alarms =
        t.book.alarms.map(a => if (a.next.exists(_ <= clock.localMinute)) a.afterRing(clock) else a)
      time = time.copy(
        book = t.book.copy(alarms = alarms),
        nextChime = if (active) now + 4 * second else Long.MaxValue,
      )
      val text =
        (if (active) ringing else due).map(a => (a.show + "  " + a.name).trim).mkString(" · ")
      alert(AlarmPage, if (active) words.alarm else words("Missed alarm", "错过的闹钟"), text, active)
    }
    if (t.timer.until.exists(_ <= now)) {
      time = time.copy(timer = t.timer.copy(until = None, paused = Some(0L)))
      alert(Timer, words("Timer finished", "计时结束"), ClockTools.duration(t.timer.seconds), true)
    }
    if (time.nextChime <= now) {
      val repeat = queue.visible.exists(a =>
        a.clockPage.contains(AlarmPage) && a.sticky &&
          a.rangAt.exists(start => now - start < 30 * second)
      )
      if (repeat) sound = true
      time = time.copy(nextChime = if (repeat) now + 4 * second else Long.MaxValue)
    }
    if (now >= time.deadline(state.popup) || time.timer != t.timer)
      time = time.copy(sampled = now)
    val next =
      if (time == t && queue == state.toasts) state else state.copy(time = time, toasts = queue)
    Update(
      next,
      Option.when(sound)(Effect.PlaySound(NotificationSound("alarm-clock-elapsed"))).toList,
    )
  }
}
