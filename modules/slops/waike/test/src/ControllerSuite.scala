package waike.shell

import munit.FunSuite
import waike.config.{Background, Fields, OsdSettings, Settings, Side, PlayOrder}
import waike.desktop.{Action, Control, Desktop, SystemInfo}
import waike.desktop.bus.{BusAction, BusEvent, CloseReason, Notice, TrayItem, MenuEntry}
import waike.graphics.*

class ControllerSuite extends FunSuite {
  private val output = "DP-1"
  private val other = "eDP-1"
  private val initial = Preview.sample(Settings(), output, None)
  private def act(state: Model, msg: Message, display: String = output) =
    Controller.update(state, display, msg, 100L)
  private def toggle(panel: Panel) = Message.Toggle(panel)

  test("implicit requests follow niri, explicit requests never leak to a different display") {
    val names = Vector(other, output)
    assertEquals(Controller.output(names, initial.desktop, Some(other), ""), Some(output))
    assertEquals(Controller.output(names, Desktop(), Some(output), ""), Some(output))
    assertEquals(Controller.output(names, initial.desktop, None, other), Some(other))
    assertEquals(Controller.output(names, initial.desktop, None, "gone"), None)
    val a = act(initial, toggle(Panel.Controls)).model
    val b = act(a, toggle(Panel.Controls), other).model
    assertEquals(b.popup.map(_.output), Some(other))
    assertEquals(act(b, toggle(Panel.Controls), other).model.popup, None)
  }

  test("scrolling workspaces never runs off the end or focuses an index on the wrong output") {
    val next = act(initial, Message.StepWorkspace(8f))
    assertEquals(next.effects, List(Effect.Niri(Action.FocusWorkspace(12L))))
    assert(act(initial, Message.StepWorkspace(-8f), other).effects.isEmpty)
    val first = initial.copy(desktop =
      initial.desktop.copy(workspaces =
        initial.desktop.workspaces.map(w => w.copy(active = w.id == 10))
      )
    )
    assert(act(first, Message.StepWorkspace(-8f)).effects.isEmpty)
  }

  test("search selects, wraps and resets to the first match") {
    val a = act(initial, toggle(Panel.Launcher)).model
    val b = act(a, Message.Select(-1)).model
    assertEquals(b.popup.map(_.selected), Some(initial.apps.size - 1))
    val c = act(b, Message.Query("火")).model
    assertEquals(c.popup.map(_.selected), Some(0))
    assertEquals(act(c, Message.Select(10)).model.popup.map(_.selected), Some(0))
    assertEquals(act(c, Message.Show(Panel.Launcher)).model, c)
  }

  test("power confirmation does not itself execute a command") {
    val a = act(initial, toggle(Panel.Session)).model
    assertEquals(act(a, Message.Confirm(Some(Power.Lock))).model, a)
    assertEquals(act(a, Message.Confirm(Some(Power.Restart)), other).model, a)
    val b = act(a, Message.Confirm(Some(Power.Shutdown)))
    assertEquals(b.effects, Nil)
    assertEquals(act(b.model, Message.Confirm(None)).model, a)
    assertEquals(act(b.model, Message.Close).model.popup, None)
  }

  test("session actions share one card with confirmation and return focus on cancel") {
    import waike.ui.{Key, PointerButton}
    for (
      (size, hidden) <- List(
        Size(900, 720) -> Set.empty[Power],
        Size(320, 320) -> Set.empty[Power],
        Size(360, 480) -> Set(Power.Hibernate, Power.Restart),
        Size(320, 400) -> Set(Power.Hibernate, Power.Restart, Power.Shutdown),
      )
    ) {
      val state = act(initial, toggle(Panel.Session)).model.copy(unavailable = hidden)
      val screen = new Screen(output, state.bar(output), state.theme, Fixed)
      val sheet = screen.sheet
      def layout(m: Model): Unit = screen.update(m, size, size, Size(376, 100), 0L)
      def bounds(id: String) = sheet.bounds(id).getOrElse(fail("missing " + id))
      def click(id: String): Option[Message] = {
        val r = bounds(id)
        sheet.move(Point(r.cx, r.cy))
        sheet.press(PointerButton.Primary)
        sheet.release(PointerButton.Primary)
      }
      layout(state)
      val frame = screen.panelBounds
      val lock = bounds("Lock")
      val rows = Power.values.filter(p => p.confirm && !hidden(p))
      val top = bounds(rows.head.toString).y
      val bottom = bounds(rows.last.toString).bottom
      assert(bottom <= bounds("viewport").bottom)
      assert(sheet.bounds("overview").isEmpty)
      hidden.foreach(power => assert(sheet.bounds(power.toString).isEmpty))
      for (p <- Power.values if !p.confirm && !hidden(p)) {
        val rect = bounds(p.toString)
        assertEquals(rect.y, lock.y)
        assertEquals(rect.w, lock.w)
        assert(rect.bottom < top)
        assertEquals(click(p.toString), Some(Message.Perform(p)))
      }
      for (p <- rows) {
        val ask = click(p.toString)
        assertEquals(ask, Some(Message.Confirm(Some(p))))
        val confirmation = act(state, ask.get).model
        layout(confirmation)
        assertEquals(screen.panelBounds, frame)
        assertEquals(bounds("Lock"), lock)
        assertEquals(sheet.focused, Some("cancel"))
        assertEquals(sheet.key(Key.Enter), Some(Message.Confirm(None)))
        assertEquals(click("Lock"), None)
        assert(bounds("confirm").y >= top && bounds("confirm").bottom <= bottom)
        assertEquals(click("confirm"), Some(Message.Perform(p)))
        layout(act(confirmation, click("cancel").get).model)
        assertEquals(sheet.focused, Some(p.toString))
        assertEquals(screen.panelBounds, frame)
        assertEquals(bounds("Lock"), lock)
      }
    }
  }

  test("a double click on the last session row cannot also confirm it") {
    import waike.ui.PointerButton.Primary
    val state = act(initial, toggle(Panel.Session)).model
    val screen = new Screen(output, state.bar(output), state.theme, Fixed)
    val size = Size(900, 720)
    val sheet = screen.sheet
    def layout(m: Model): Unit = screen.update(m, size, size, Size(376, 100), 0L)
    def click(point: Point, now: Long) = {
      screen.pointer(sheet, point, now)
      screen.button(Primary, true, now)
      screen.button(Primary, false, now)
    }
    layout(state)
    val row = sheet.bounds("Shutdown").get
    val at = Point(row.right - 46, row.cy)
    val open = click(at, 0L)
    assertEquals(open, Some(Message.Confirm(Some(Power.Shutdown))))
    layout(act(state, open.get).model)
    val confirm = sheet.bounds("confirm").get
    assert(confirm.contains(at))
    assertEquals(click(at.copy(x = at.x + 2), 100000000L), None)
    assertEquals(sheet.focused, Some("cancel"))
    val accept = Some(Message.Perform(Power.Shutdown))
    assertEquals(click(Point(confirm.cx, confirm.cy), 200000000L), accept)
    assertEquals(click(at, 500000000L), accept)
  }

  test("notifications replace in place, expire once and honor transient messages") {
    val state = initial.copy(inbox = Inbox())
    val n = Notice(1, "App", "first", "body", timeout = 30)
    def post(s: Model, n: Notice) = Controller.receive(s, Some(output), BusEvent.Post(n), 0).model
    val replaced = post(post(state, n), n.copy(summary = "next"))
    assertEquals(replaced.inbox.entries.map(_.notice.summary), Vector("next"))
    val tmp = post(replaced, n.copy(id = 2, transient = true))
    val expired = Controller.tick(tmp, Some(output), 30000000L)
    assertEquals(expired.model.inbox.entries.map(_.active), Vector(false))
    assertEquals(
      expired.effects,
      List(2, 1).map(id => Effect.Send(BusAction.Close(id, CloseReason.Expired))),
    )
    assertEquals(Controller.tick(expired.model, Some(output), 50000000L).effects, Nil)
  }

  test("quiet notifications stay in the inbox, actions precede dismissal") {
    val state = act(initial, Message.DoNotDisturb).model
    val n = Notice(4, "Test", "Task", "Done", Vector("default" -> "Open"))
    val posted = Controller.receive(state, Some(output), BusEvent.Post(n), 1000).model
    assertEquals(posted.toasts.visible.headOption, None)
    assertEquals(posted.inbox.unread, 3)
    val open = act(posted, toggle(Panel.Notifications)).model
    assertEquals(open.inbox.unread, 0)
    val result = act(open, Message.Invoke(4, "default"))
    assertEquals(
      result.effects,
      List(
        Effect.Send(BusAction.Invoke(4, "default")),
        Effect.Send(BusAction.Close(4, CloseReason.Dismissed)),
      ),
    )
    assertEquals(result.model.popup, None)
    assertEquals(result.model.inbox.entries.size, 2)
  }

  test("tray names never expose unique bus names or numeric IDs") {
    assertEquals(TrayItem.name(":1.125", "125", "Telegram Desktop", "telegram"), "Telegram Desktop")
    assertEquals(TrayItem.name(":1.132", "", "132"), "")
    assertEquals(TrayItem.name("org.test.Vicinae", "", "  "), "Vicinae")
    assertEquals(TrayItem.name(":1.2", "输入法"), "输入法")
  }

  test("rotation follows each output and leaves saved wallpaper and timers alone") {
    val a = initial.settings.bar.copy(
      wallpaper = Background.Landscape,
      wallpaperPlaying = true,
      wallpaperMinutes = 1,
    )
    val b = a.copy(wallpaper = Background.Dunes, wallpaperMinutes = 2)
    val config = initial.settings.copy(bar = a, outputs = Map(other -> b))
    val start = initial.copy(settings = config, connected = Vector(output, other)).rotate(0)
    assertEquals(Controller.deadline(start).min(60000000000L), Controller.deadline(start))
    val first = Controller.tick(start, Some(output), 60000000000L).model
    assertEquals(first.wallpaper(output), Background.Aurora)
    assertEquals(first.wallpaper(other), Background.Dunes)
    val second = first.rotate(120000000000L)
    assertEquals(second.wallpaper(output), Background.Dunes)
    assertEquals(second.wallpaper(other), Background.Landscape)
    assertEquals(second.preferences, start.preferences)
    val changed = second
      .copy(
        settings = second.settings.copy(bar = a.copy(wallpaper = Background.Aurora)),
        connected = Vector(output),
      )
      .rotate(130000000000L)
    assertEquals(changed.wallpaper(output), Background.Aurora)
    assertEquals(changed.slides.keySet, Set(output))
    assertEquals(changed.slides(output).next, 190000000000L)
  }

  test("shuffle exhausts the bag before repeating and previous retraces the choices") {
    val bar = initial.settings.bar.copy(wallpaperOrder = PlayOrder.Shuffle, wallpaperPlaying = true)
    val start = Slide.start(bar, Background.External, 0)
    val steps = Vector.iterate(start, 10)(_.step(1, 0))
    steps.take(9).grouped(3).foreach { round =>
      assertEquals(round.map(_.image).toSet, Background.scenes.toSet)
    }
    assert(steps.sliding(2).forall(pair => pair.head.image != pair.last.image))
    val back = steps.last.step(-1, 1).step(-1, 2)
    assertEquals(back.image, steps(7).image)
    assertEquals(back.step(1, 3).image, steps(8).image)
    assertEquals(back.step(1, 3).step(1, 4).image, steps.last.image)
  }

  test("ping-pong reverses without duplicating endpoints and singletons never wake the loop") {
    val bar =
      initial.settings.bar.copy(wallpaperOrder = PlayOrder.PingPong, wallpaperPlaying = true)
    val first = Slide.start(bar, Background.External, 0)
    val path = Vector.iterate(first, 6)(_.step(1, 0)).map(_.image)
    assertEquals(
      path.map(_.source),
      Vector("landscape", "aurora", "dunes", "aurora", "landscape", "aurora"),
    )
    val single = Slide.start(
      bar.copy(wallpaperPlaylist = waike.config.Playlist(Vector(Background.Dunes))),
      Background.External,
      0,
    )
    assertEquals(single.next, Long.MaxValue)
    assertEquals(single.image, Background.Dunes)
  }

  test("toast hover only extends the display time for default, persistent notifications") {
    val options = initial.settings.services.copy(toastSeconds = 12, historyLimit = 1)
    val start = initial.copy(settings = initial.settings.copy(services = options), inbox = Inbox())
    val n = Notice(
      9,
      "Messages",
      "New reply",
      "Hello",
      Vector("default" -> "Open", "reply" -> "Reply", "read" -> "Mark read"),
    )
    val posted = Controller.receive(start, Some(output), BusEvent.Post(n), 0).model
    assertEquals(posted.inbox.entries.head.expires, Long.MaxValue)
    val paused = Controller.hoverToast(posted, Some(9), 3000000000L)
    assertEquals(paused.toasts.visible.headOption.get.remaining(13000000000L), .75f)
    assertEquals(Controller.tick(paused, Some(output), 13000000000L).effects, Nil)
    val resumed = Controller.hoverToast(paused, None, 13000000000L)
    assertEquals(resumed.toasts.visible.headOption.get.remaining(16000000000L), .5f)
    assertEquals(
      act(resumed, Message.Invoke(9, "read")).effects,
      List(
        Effect.Send(BusAction.Invoke(9, "read")),
        Effect.Send(BusAction.Close(9, CloseReason.Dismissed)),
      ),
    )
    val next =
      Controller.receive(posted, Some(output), BusEvent.Post(n.copy(id = 10, timeout = 100)), 0)
    assertEquals(next.effects, Nil)
    assertEquals(next.model.inbox.entries.size, 2)
    assertEquals(next.model.toasts.visible.last.duration, 100000000L)
    val silent = posted.copy(
      settings = posted.settings.copy(services = options.copy(toastEnabled = false)),
      toasts = ToastQueue(),
    )
    assertEquals(
      Controller.receive(silent, Some(output), BusEvent.Post(n), 0).model.toasts.visible.headOption,
      None,
    )
  }

  test("late tray menu replies cannot reopen a closed surface") {
    val item = TrayItem("test", "/tray", ":1.2", "Test", menu = Some("/Menu"))
    val state = act(initial, Message.TrayMenu(item)).model
    val response = BusEvent.Menu(item.id, 0, Vector(MenuEntry(1, "Open")))
    val loaded = Controller.receive(state, Some(output), response, 0).model.popup
    assertEquals(loaded.flatMap(_.tray).map(_.page.entries.size), Some(1))
    val closed = act(state, Message.Close).model
    assertEquals(Controller.receive(closed, Some(output), response, 0).model.popup, None)
  }

  test("continuous control samples coalesce without dropping toggles or reordering actions") {
    val a = List(
      1L -> Control.Volume(1),
      2L -> Control.Volume(33),
      3L -> Control.Mute,
      4L -> Control.Volume(60),
      5L -> Control.Brightness(70),
      6L -> Control.Brightness(90),
    )
    val queued = a.foldLeft(Vector.empty[(Long, Control)]) { (pending, entry) =>
      val (next, accepted) = Session.enqueue(pending, entry)
      assert(accepted)
      next
    }
    assertEquals(queued.map(_._1), Vector(2L, 3L, 4L, 6L))
  }

  test("a stalled control worker keeps the latest slider sample and preserves accepted toggles") {
    val toggles: Session.Controls =
      Vector.tabulate(Session.controlLimit - 1)(n => n.toLong -> Control.Mute)
    val full = Session.enqueue(toggles, 100L -> Control.MicVolume(0))._1
    assertEquals(Session.enqueue(full, 101L -> Control.MuteMic), full -> false)
    assertEquals(Session.enqueue(full, 102L -> Control.Volume(20)), full -> false)
    val latest = (1 to 5000).foldLeft(full) { (pending, i) =>
      Session.enqueue(pending, (i + 102L) -> Control.MicVolume(i % 100))._1
    }
    assertEquals(latest, toggles :+ (5102L -> Control.MicVolume(0)))
  }

  test("control previews expire independently and stale replies never unlock a newer drag") {
    val feedback = new Session.ControlFeedback
    val shown = initial.info.preview(Control.Volume(71)).preview(Control.Brightness(20))
    val sample = shown
      .preview(Control.Volume(35))
      .copy(
        machine = shown.machine.copy(light = Some(40), cpu = Some(98)),
        network = None,
      )
    feedback.pending(1L, Control.Volume(50))
    feedback.pending(2L, Control.Brightness(20))
    feedback.pending(3L, Control.Volume(71))
    feedback.applied(1L, 20L)
    assertEquals(feedback.deadline, Long.MaxValue)
    feedback.applied(2L, 30L)
    val until = feedback.deadline
    assertEquals(until, 120000030L)
    val during = feedback.visible(sample, shown, until - 1)
    assertEquals(during.machine, sample.machine.copy(light = Some(20)))
    assertEquals(during.network, None)
    val later = feedback.visible(sample, shown, until)
    assertEquals(later.machine, sample.machine)
    assertEquals(later.sound.map(_.level), Some(71))
    feedback.applied(3L, until)
    assertEquals(feedback.visible(sample, later, feedback.deadline), sample)
    assertEquals(feedback.deadline, Long.MaxValue)
  }

  private object Fixed extends Metrics {
    def width(s: String, font: Font): Float = s.length * font.size * .56f
  }

  test("all panel bounds fit, mirror and stay flush with each configured rail") {
    for {
      side <- Side.values
      size <- List(Size(384, 460), Size(720, 960), Size(1920, 1080))
      margin <- List(0, 8)
      panel <- Panel.values
    } {
      val bar = initial.settings.bar.copy(side = side, margin = margin)
      val settings = initial.settings.copy(bar = bar)
      val screen = new Screen(output, bar, settings.theme, Fixed)
      val state = initial.copy(settings = settings, popup = Some(Popup(output, panel)))
      screen.update(state, size, size, Size(376, 100), 0)
      val r = screen.panelBounds
      val edge = screen.railBounds
      assert(
        r.x >= 0 && r.y >= 0 && r.right <= size.w && r.bottom <= size.h,
        s"$panel: $r on $size",
      )
      assertEquals(if (side == Side.Left) r.x - edge.right else edge.x - r.right, 0f)
      if (panel == Panel.Settings) assertEquals(r.cy, size.h / 2)
      if (state.popup.exists(_.searchable)) assert(screen.sheet.editing)
    }
  }

  test("a sparse device set does not leave a full-height hole in quick settings") {
    val screen = new Screen(output, initial.settings.bar, initial.settings.theme, Fixed)
    val state = act(initial, toggle(Panel.Controls)).model
    val area = Size(1920, 1080)
    screen.update(state, area, area, area, 0)
    val full = screen.panelBounds.h
    screen.update(state.copy(info = SystemInfo()), area, area, area, 0)
    assert(screen.panelBounds.h < full - 100)
  }

  test("OSD follows the chosen output, skips startup and expires without waking idle monitors") {
    val next = initial.info.preview(Control.Volume(37))
    val awake = Controller.readings(initial, next, Some(other), 100L)
    val hud = awake.indicator.get
    assertEquals(
      (hud.output, hud.source, hud.osd.content),
      (other, LevelSource.Speaker, Osd.Gauge(37)),
    )
    assertEquals(hud.until, 1450000100L)
    assertEquals(Controller.deadline(awake), hud.until)
    val done = Controller.tick(awake, Some(other), hud.until).model
    assertEquals(done.indicator, None)
    assertEquals(Controller.deadline(done), Long.MaxValue)
    assertEquals(
      Controller.readings(initial.copy(info = SystemInfo()), next, Some(other), 100L).indicator,
      None,
    )
    val opened = act(initial, toggle(Panel.Controls)).model
    assertEquals(act(opened, Message.Adjust(Control.Mute)).model.indicator, None)
    val off = initial.copy(settings =
      initial.settings.copy(services = initial.settings.services.copy(osd = false))
    )
    assertEquals(Controller.readings(off, next, Some(output), 100L).indicator, None)
  }

  test(
    "OSD filters each source before prioritizing simultaneous changes and refreshes its deadline"
  ) {
    val options = OsdSettings(speaker = false, durationMs = 825)
    val s = initial.copy(settings =
      Settings(services = initial.settings.services.copy(indicators = options))
    )
    val muted = act(s, Message.Adjust(Control.Mute)).model
    assert(muted.indicator.isEmpty && muted.info.sound.exists(_.muted))
    val next = s.info
      .preview(Control.Volume(21))
      .preview(Control.MicVolume(38))
      .preview(Control.Brightness(72))
    val mic = Controller.readings(s, next, Some(output), 50L)
    val source = LevelSource.Microphone
    assertEquals(
      mic.indicator,
      Some(Indicator(output, source, source.reading(s.labels, 38), 825000050L)),
    )
    val repeated = act(mic, Message.Adjust(Control.MuteMic)).model
    assertEquals(
      repeated.indicator,
      Some(
        Indicator(
          output,
          source,
          source.reading(s.labels, 38, muted = true),
          825000100L,
          muteOnly = true,
        )
      ),
    )
    val quiet = repeated.committed(Fields.osdMicrophone.set(repeated.preferences, false), true)
    assertEquals(quiet.indicator, None)
    val light = Controller.readings(quiet, s.info, Some(output), 100L)
    assertEquals(light.indicator.map(_.source), Some(LevelSource.Light))
    val off = light.committed(Fields.osdBrightness.set(light.preferences, false), true)
    assertEquals(Controller.readings(off, next, Some(output), 200L).indicator, None)
  }

  test("pinned OSD routes live and local changes and falls back on unavailable displays") {
    val prefs = Fields.osdOutput.set(initial.preferences, other)
    val state = initial.committed(prefs, true).copy(connected = Vector(output, other))
    val adjust = Message.Adjust(Control.Volume(33))
    assertEquals(act(state, adjust).model.indicator.map(_.output), Some(other))
    val sample = state.info.preview(Control.Brightness(42))
    def report(m: Model) = Controller.readings(m, sample, Some(output), 0L).indicator.map(_.output)
    assertEquals(report(state), Some(other))
    assertEquals(report(state.copy(connected = Vector(output))), Some(output))
    assertEquals(
      report(state.committed(Fields.output(other).enabled.set(prefs, false), true)),
      Some(output),
    )
    assertEquals(
      report(state.committed(Fields.output(other).light.set(prefs, false), true)),
      Some(other),
    )
    val opened = act(state, toggle(Panel.Controls)).model
    assertEquals(act(opened, adjust).model.indicator, None)
    val external =
      Controller.readings(opened, state.info.preview(Control.Volume(33)), Some(output), 100L)
    assertEquals(external.indicator.map(_.output), Some(other))
    val pinned = act(state, adjust).model
    assertEquals(act(pinned, toggle(Panel.Audio)).model.indicator, pinned.indicator)
    assertEquals(act(pinned, toggle(Panel.Audio), other).model.indicator, None)
  }

  test("hiding the brightness slider leaves live brightness OSDs visible, even in Controls") {
    val hidden =
      initial.committed(Fields.output(output).light.set(initial.preferences, false), true)
    val next = hidden.info.preview(Control.Brightness(42))
    def report(m: Model) = Controller.readings(m, next, Some(output), 100L)
    def open(m: Model) = act(m, toggle(Panel.Controls)).model
    assertEquals(hidden.controlLight(output), None)
    val shown = report(hidden).indicator
    assertEquals(shown.map(_.source), Some(LevelSource.Light))
    assertEquals(open(report(hidden)).indicator, shown)
    assertEquals(report(open(hidden)).indicator, shown)
    val off = hidden.committed(Fields.brightness.set(hidden.preferences, false), true)
    assertEquals(report(off.copy(info = hidden.info)).indicator, None)
    val silent = initial.committed(Fields.osdBrightness.set(initial.preferences, false), true)
    assertEquals(silent.controlLight(output), initial.controlLight(output))
    assertEquals(report(silent).indicator, None)
  }

  test("keyboard discovery updates availability silently and forgets it when monitoring stops") {
    import waike.desktop.KeyboardBacklight.Event
    def send(m: Model, event: Event) = Controller.keyboardBacklight(m, event, Some(output), 100L)
    val missing = send(initial, Event.Devices(Some(false)))
    assertEquals(missing.keyboardBacklightAvailable, Some(false))
    val attached = send(missing, Event.Devices(Some(true)))
    assertEquals(attached.keyboardBacklightAvailable, Some(true))
    assertEquals(attached.indicator, None)
    val shown = send(attached, Event.Changed(67))
    assertEquals(shown.indicator.map(_.osd.content), Some(Osd.Gauge(67)))
    assertEquals(send(shown, Event.Devices(Some(false))).indicator, shown.indicator)
    for (field <- List(Fields.osdKeyboardBacklight, Fields.osd)) {
      val off = missing.committed(field.set(missing.preferences, false), true)
      assertEquals(off.keyboardBacklightAvailable, None)
      assertEquals(send(off, Event.Devices(Some(false))), off)
      assertEquals(send(off, Event.Changed(50)), off)
      val on = off.committed(field.set(off.preferences, true), true)
      assertEquals(on.keyboardBacklightAvailable, None)
    }
  }

  test("panels suppress only the controls they show, in either order") {
    val controls = Set(Panel.Controls)
    val audio = Set(Panel.Audio)
    val both = controls ++ audio
    val cases = List(
      Control.Volume(30) -> both,
      Control.Mute -> both,
      Control.MicVolume(40) -> audio,
      Control.MuteMic -> both,
      Control.DefaultDevice(17) -> both,
      Control.Brightness(75) -> controls,
    )
    for ((control, covered) <- cases; panel <- Panel.values) {
      val adjust = Message.Adjust(control)
      val show = Message.Show(panel)
      val first = act(initial, adjust).model
      assert(first.indicator.isDefined)
      val expected = first.indicator.filterNot(_ => covered(panel))
      assertEquals(act(first, show).model.indicator, expected, s"$control then $panel")
      val opened = act(initial, show).model
      assertEquals(act(opened, adjust).model.indicator, expected, s"$panel then $control")
    }
  }

  test("covered changes neither displace a script nor mask the next change in a batch") {
    val event = BusEvent.ShowOsd(CustomOsd("Volume", Osd.Gauge(40), id = Some("Speaker")), None)
    def custom(s: Model) = Controller.receive(s, Some(output), event, 1L).model
    val shown = custom(initial)
    val open = act(shown, Message.Show(Panel.Audio)).model
    assertEquals(open.indicator, shown.indicator)
    assertEquals(custom(act(initial, Message.Show(Panel.Audio)).model).indicator, shown.indicator)
    val adjusted = act(open, Message.Adjust(Control.Volume(30))).model
    assertEquals(adjusted.indicator, shown.indicator)
    val batch = adjusted.info.preview(Control.DefaultDevice(17)).preview(Control.Brightness(55))
    val next = Controller.readings(adjusted, batch, Some(output), 200L)
    assertEquals(next.indicator.map(_.source), Some(LevelSource.Light))
    assertEquals(next.info, batch)
  }

  test("quick settings suppress OSD only for named devices and distinguish gain from mute") {
    val open = act(initial, Message.Show(Panel.Controls)).model
    val mic = open.info.microphone.get.copy(id = 88, name = "usb", label = "USB")
    val audio = open.info.audio
    val info = open.info.copy(audio = audio.copy(devices = audio.devices :+ mic).select(88))
    def reported(next: SystemInfo) = Controller.readings(open, next, Some(output), 0L).indicator
    assertEquals(reported(info).map(_.source), Some(ChoiceSource.AudioInput))
    assertEquals(reported(info.copy(audio = info.audio.copy(sink = ""))), None)
    val idle = open.copy(info = open.info.copy(track = None))
    val switched = Controller.readings(idle, info.copy(track = None), Some(output), 0L)
    assertEquals(switched.indicator, None)
    val both = open.info.preview(Control.MicVolume(42)).preview(Control.MuteMic)
    assertEquals(reported(both).map(_.source), Some(LevelSource.Microphone))
    val muted = open.info.preview(Control.MuteMic)
    val unmuted = act(open.copy(info = muted), Message.Adjust(Control.MuteMic)).model
    assertEquals(unmuted.indicator, None)
  }

  test("quiet mode follows the visible hub card during search and tab navigation") {
    val home = act(initial, Message.Show(Panel.Home)).model
    val search = act(home, Message.Query("mail")).model
    val quiet = act(search, Message.DoNotDisturb).model
    assertEquals(quiet.indicator.map(_.source), Some(ToggleSource.DoNotDisturb))
    assertEquals(act(quiet, Message.Query("")).model.indicator, None)
    val actions = act(quiet, Message.Show(Panel.Tools)).model
    assertEquals(actions.indicator, quiet.indicator)
    assertEquals(act(actions, Message.Query("dnd")).model.indicator, None)
    assertEquals(act(quiet, Message.Query("勿扰")).model.indicator, None)
    val controls = act(initial.copy(notificationServer = false), Message.Show(Panel.Controls)).model
    assert(act(controls, Message.DoNotDisturb).model.indicator.isDefined)
  }

  test(
    "Fcitx5 OSD compares active tray items from the same owner and respects routing and switches"
  ) {
    import ChoiceSource.InputMethod
    val pinned = Fields.osdOutput.set(initial.preferences, other)
    val prefs = Fields.osdKeyboardLayout.set(pinned, false)
    val state = initial.committed(prefs, true).copy(connected = Vector(output, other))
    val first = TrayItem("test", "/StatusNotifierItem", ":1.5", "输入法", inputMethod = Some("拼音"))
    val second = first.copy(inputMethod = Some("中州韵"))
    def refresh(model: Model, items: TrayItem*) =
      Controller.receive(model, Some(output), BusEvent.Items(items.toVector), 42L).model
    val registered = refresh(state, first)
    assertEquals(registered.indicator, None)
    assertEquals(refresh(registered, first).indicator, None)
    assertEquals(refresh(registered, second.copy(owner = ":1.6")).indicator, None)
    assertEquals(refresh(refresh(registered), second).indicator, None)
    assertEquals(
      refresh(refresh(registered, first.copy(inputMethod = None)), second).indicator,
      None,
    )
    val shown = refresh(registered, second)
    assertEquals(
      shown.indicator,
      Some(Indicator(other, InputMethod, InputMethod.reading(state.labels, "中州韵"), 1450000042L)),
    )
    val disabled = shown.committed(Fields.osdInputMethod.set(pinned, false), true)
    assertEquals(disabled.indicator, None)
    assertEquals(refresh(disabled, first).indicator, None)
    val off = registered.committed(Fields.osd.set(prefs, false), true)
    assertEquals(refresh(off, second).indicator, None)
  }

  test(
    "default device feedback waits for PipeWire nodes and ignores startup, restarts and renames"
  ) {
    import ChoiceSource.{AudioInput, AudioOutput}
    val prefs = Fields.osdOutput.set(initial.preferences, other)
    val start = initial
      .committed(Fields.osdSpeaker.set(prefs, false), true)
      .copy(connected = Vector(output, other))
    val audio = start.info.audio
    val mic = audio.microphone.get.copy(id = 81, name = "usb", label = "USB Mic")
    val added = audio.copy(devices = audio.devices :+ mic)
    def report(s: Model, a: waike.desktop.Audio) =
      Controller.readings(s, s.info.copy(audio = a), Some(output), 20L)
    val empty = report(start, waike.desktop.Audio())
    assertEquals(report(empty, audio.select(17)).indicator, None)
    assertEquals(report(start, added).indicator, None)
    assertEquals(
      report(start, added.adjust(added.output)(_.copy(label = "Updated"))).indicator,
      None,
    )
    val switched = report(start, added.select(17))
    assertEquals(
      switched.indicator,
      Some(
        Indicator(
          other,
          AudioOutput,
          AudioOutput.reading(start.labels, "Built-in speakers"),
          1450000020L,
        )
      ),
    )
    val removed = report(start, added.copy(devices = added.devices.filterNot(_.name == added.sink)))
    assertEquals(removed.indicator, None)
    assertEquals(report(removed, added.select(17)).indicator, switched.indicator)
    assertEquals(report(removed, added).indicator, None)
    val metadata = report(start, audio.copy(source = mic.name))
    assertEquals(metadata.indicator, None)
    val input = report(metadata, added.select(mic.id))
    assertEquals(input.indicator.map(_.osd), Some(AudioInput.reading(start.labels, "USB Mic")))
    val disabled = input.committed(Fields.osdAudioInput.set(input.preferences, false), true)
    assertEquals(disabled.indicator, None)
    assertEquals(report(disabled, audio).indicator, None)
    assertEquals(
      report(
        start.committed(Fields.osdAudioOutput.set(prefs, false), true),
        added.select(17),
      ).indicator,
      None,
    )
    for (panel <- List(Panel.Controls, Panel.Audio))
      assertEquals(
        report(start.copy(popup = Some(Popup(other, panel))), added.select(17)).indicator,
        None,
      )
  }

  test("niri touchpad snapshots are quiet, including after a reconnect") {
    def toggled(state: Model, on: Boolean) = {
      val next = state.desktop.update(ujson.Obj("TouchpadToggled" -> ujson.Obj("on" -> on)))
      Controller.desktop(state, next, Some(output), 10L)
    }
    val first = toggled(initial, true)
    assertEquals(first.indicator, None)
    assertEquals(toggled(first, true).indicator, None)
    val off = toggled(first, false)
    assertEquals(
      off.indicator.map(_.osd),
      Some(ToggleSource.Touchpad.reading(initial.labels, false)),
    )
    assertEquals(
      toggled(off, true).indicator.map(_.osd),
      Some(ToggleSource.Touchpad.reading(initial.labels, true)),
    )
    val disconnected = Controller.desktop(first, Desktop(), Some(output), 11L)
    assertEquals(toggled(disconnected, false).indicator, None)
    val disabled = off.committed(Fields.osdTouchpad.set(off.preferences, false), true)
    assertEquals(toggled(disabled, true).indicator, None)
  }

  test("Do Not Disturb feedback follows the switch unless already shown in a panel") {
    def toggleQuiet(s: Model) = act(s, Message.DoNotDisturb).model
    val on = toggleQuiet(initial)
    assert(on.inbox.quiet)
    assertEquals(
      on.indicator.map(_.osd),
      Some(ToggleSource.DoNotDisturb.reading(initial.labels, true)),
    )
    assertEquals(
      toggleQuiet(on).indicator.map(_.osd),
      Some(ToggleSource.DoNotDisturb.reading(initial.labels, false)),
    )
    val disabled = on.committed(Fields.osdDoNotDisturb.set(on.preferences, false), true)
    assertEquals(toggleQuiet(disabled).indicator, None)
    for (panel <- List(Panel.Controls, Panel.Notifications, Panel.Home, Panel.Tools)) {
      val opened = toggleQuiet(initial.copy(popup = Some(Popup(output, panel))))
      assert(opened.inbox.quiet)
      assertEquals(opened.indicator, None)
    }
  }

  test("device picker uses node IDs and microphone changes never alter the speaker") {
    val step = act(initial, Message.Adjust(Control.DefaultDevice(17)))
    assertEquals(step.model.info.sound.map(_.name), Some("internal"))
    assertEquals(step.effects, List(Effect.Change(Control.DefaultDevice(17))))
    val mic = act(step.model, Message.Adjust(Control.MuteMic)).model
    assertEquals(mic.info.sound, step.model.info.sound)
    assertEquals(mic.indicator.map(_.source), Some(LevelSource.Microphone))
    assert(mic.info.microphone.exists(_.muted))
  }

  test("an application refresh follows the selected desktop ID and clears a vanished selection") {
    val popup = Popup(output, Panel.Launcher, selected = initial.apps.size - 1)
    val a = initial.copy(popup = Some(popup))
    val b = a.withResults(initial.apps.reverse, initial.desktop)
    assertEquals(b.popup.map(_.selected), Some(0))
    val c = a.withResults(initial.apps.take(2), initial.desktop)
    assertEquals(c.popup.map(_.selected), Some(-1))
    assertEquals(c.withResults(Vector.empty, initial.desktop).popup.map(_.selected), Some(-1))
  }

  test("Apps keeps shortcuts behind the explicit prefix and Home still finds them by keyword") {
    val shortcut =
      waike.config.Shortcut("Work folder", List("xdg-open", "/tmp/a b"), keywords = Vector("项目"))
    val state = initial.copy(settings =
      Settings(favorites = Vector(initial.apps.head.id), shortcuts = Vector(shortcut))
    )
    val panel = Popup(output, Panel.Launcher)
    val action = Message.Run(shortcut.command)
    assertEquals(panel.results(state).map(_.id), initial.apps.map(_.id))
    assertEquals(panel.copy(query = ">").results(state).map(_.action), Vector(action))
    assert(panel.copy(query = "项目").results(state).isEmpty)
    assertEquals(panel.copy(query = ">项目").results(state).map(_.action), Vector(action))
    assertEquals(
      panel.copy(panel = Panel.Home, query = "项目").results(state).map(_.action),
      Vector(action),
    )
    assert(panel.copy(query = "> echo hi").results(state).isEmpty)
    assertEquals(act(state, action).effects, List(Effect.Niri(Action.Spawn(shortcut.command))))
  }

  test("notification placement follows a pinned output, falling back to focus after unplug") {
    val settings =
      initial.settings.copy(services = initial.settings.services.copy(notificationOutput = other))
    val state = initial.copy(settings = settings)
    assertEquals(Controller.notificationOutput(Vector(output, other), state, None), Some(other))
    assertEquals(Controller.notificationOutput(Vector(output), state, None), Some(output))
    assertEquals(Controller.notificationOutput(Vector.empty, state, None), None)
    assertEquals(
      Controller.notificationOutput(Vector(output, other), initial, Some(other)),
      Some(output),
    )
  }

  test("transient animations rest between fade-in and expiry and survive volume repeats") {
    val motion = new Appearance[OsdSource](true)
    motion.update(Some(LevelSource.Speaker -> 1500000000L), 0)
    assertEquals(motion.opacity(0), 0f)
    assert(motion.needsFrame(50000000))
    assertEquals(motion.opacity(180000000), 1f)
    assert(!motion.needsFrame(180000000))
    val due = motion.deadline(200000000)
    assert(due > 1200000000L && due < 1500000000L)
    motion.update(Some(LevelSource.Speaker -> 2400000000L), 1200000000L)
    assertEquals(motion.opacity(1200000000L), 1f)
    assert(!motion.needsFrame(due))
    assert(motion.needsFrame(2350000000L))
    assert(motion.opacity(2350000000L) < 1)
    motion.update(None, 2400000000L)
    assert(!motion.needsFrame(2400000000L))
    assertEquals(motion.deadline(2400000000L), Long.MaxValue)
    val instant = new Appearance[Int](false)
    instant.update(Some(42 -> 1000000000L), 10)
    assertEquals(instant.opacity(10), 1f)
    assertEquals(instant.deadline(10), Long.MaxValue)
    assert(!instant.needsFrame(10))
  }

  test("network navigation never toggles the radio or reconnects stale profiles") {
    val controls = act(initial, toggle(Panel.Controls)).model
    val detail = act(controls, Message.Show(Panel.Network))
    assertEquals(detail.effects, Nil)
    val networks = detail.model.info.network.get.details.get.profiles
    assertEquals(
      act(detail.model, Message.Network(NetworkEdit.Connect(networks.head))).effects,
      Nil,
    )
    assertEquals(
      act(detail.model, Message.Network(NetworkEdit.Connect(networks(1)))).effects,
      List(Effect.NetworkRequest(100L, waike.desktop.NetworkCommand.Connect(networks(1)))),
    )
    val off = act(detail.model, Message.Adjust(Control.Wifi(false)))
    assertEquals(off.effects, List(Effect.Change(Control.Wifi(false))))
    assertEquals(off.model.info.network.map(_.name), Some(""))
    assertEquals(act(off.model, Message.Network(NetworkEdit.Connect(networks(1)))).effects, Nil)
    val wired = initial.info.copy(network =
      initial.info.network.map(n =>
        n.copy(links =
          n.links.map(_.copy(name = "Ethernet", kind = waike.desktop.LinkKind.Ethernet))
        )
      )
    )
    assertEquals(wired.preview(Control.Wifi(false)).network.map(_.name), Some("Ethernet"))
  }

  test("previews respect service flags and pin order without querying the desktop") {
    val s = Settings(favorites = Vector("firefox.desktop", "termi.desktop"))
    val off = s.services.copy(
      audio = false,
      network = false,
      notifications = false,
      media = false,
      brightness = false,
    )
    val sample = Preview.sample(s.copy(services = off), output, Some(Panel.Controls))
    assertEquals(sample.apps.take(2).map(_.id), s.favorites)
    assertEquals(sample.info.sound, None)
    assertEquals(sample.info.network, None)
    assertEquals(sample.info.track, None)
    assertEquals(sample.info.machine.light, None)
    assertEquals(sample.inbox.entries, Vector.empty)
    assert(!sample.notificationServer)
  }

  test("hover pauses exactly one notification and preserves its remaining action time") {
    val first = Notice(5, "Chat", "First", "body", timeout = 300)
    def post(state: Model, notice: Notice) =
      Controller.receive(state, Some(output), BusEvent.Post(notice), 0).model
    val ready = post(post(initial.copy(inbox = Inbox()), first), first.copy(id = 6))
    assertEquals(Controller.hoverToast(ready, Some(7), 100000000L), ready)
    val held = Controller.hoverToast(ready, Some(6), 100000000L)
    val late = Controller.tick(held, Some(output), 1100000000L)
    assertEquals(late.effects, List(Effect.Send(BusAction.Close(5, CloseReason.Expired))))
    assertEquals(Controller.deadline(late.model), Long.MaxValue)
    assert(late.model.inbox.entries.head.active)
    val released = Controller.hoverToast(late.model, None, 1100000000L)
    assertEquals(Controller.deadline(released), 1300000000L)
    assertEquals(
      Controller.tick(released, Some(output), 1300000000L).effects,
      List(Effect.Send(BusAction.Close(6, CloseReason.Expired))),
    )
  }

  test("playback buttons and rail gestures respect player capabilities") {
    import waike.desktop.Transport
    val limited =
      initial.info.track.get.copy(canToggle = false, canGoNext = false, seekable = false)
    val state = initial.copy(info = initial.info.copy(track = Some(limited)))
    List(Transport.PlayPause, Transport.Next, Transport.Seek(.5f), Transport.CyclePlayer).foreach {
      request =>
        assertEquals(act(state, Message.Playback(request)).effects, Nil)
    }
    assertEquals(
      act(state, Message.Playback(Transport.Previous)).effects,
      List(Effect.Send(BusAction.Playback(limited, Transport.Previous))),
    )
  }

  test("quick settings only change the open output and respect locks and playlist limits") {
    import waike.config.{GuiSettings, Playlist}
    val first = act(initial, Message.Show(Panel.Controls)).model
    val advance = Message.ChangeWallpaper(1)
    val changed = act(first, advance).model
    assertEquals(changed.wallpaper(output), Background.Landscape)
    assertEquals(changed.wallpaper(other), initial.wallpaper(other))
    assertEquals(changed.popup, first.popup)
    assertEquals(act(first, advance, other).model, first)
    assertEquals(act(initial, advance).model, initial)
    assertEquals(act(changed, Message.SelectWallpaper(Background.Aurora)).model, changed)
    assertEquals(act(changed, Message.ResetWallpaper).model, changed)
    val lock = GuiSettings(outputs = Map(output -> Set("wallpaper.source")))
    val locked = first.copy(settings = first.settings.copy(gui = lock))
    assertEquals(act(locked, advance).model, locked)
    def withList(items: Background*) = {
      val bar = first.settings.bar.copy(wallpaperPlaylist = Playlist(items.toVector))
      first.copy(settings = first.settings.copy(bar = bar))
    }
    val empty = withList()
    assertEquals(act(empty, advance).model, empty)
    val one = act(withList(Background.Aurora), advance).model
    assertEquals(one.wallpaper(output), Background.Aurora)
    assertEquals(act(one, advance).model, one)
  }

  test("wallpaper picks survive dismissal and resetting one display leaves the palette alone") {
    val tinted = initial.copy(
      settings = initial.settings.copy(theme = initial.theme.copy(preset = "dawn")),
      baseConfig = Some(initial.settings),
    )
    val first = act(tinted, toggle(Panel.Wallpaper)).model
    val pick = Message.SelectWallpaper(Background.Aurora)
    assertEquals(act(first, pick, other).model, first)
    assertEquals(act(first, Message.SelectWallpaper(Background.Solid(0x123456))).model, first)
    val next = act(first, pick).model
    assertEquals(next.wallpaper(output), Background.Aurora)
    assertEquals(next.wallpaper(other), Background.External)
    assertEquals(next.popup, first.popup)
    val closed = act(next, Message.Close).model
    assertEquals(closed.wallpaper(output), Background.Aurora)
    val second = act(closed, toggle(Panel.Wallpaper), other).model
    val changed = act(second, Message.ChangeWallpaper(-1), other).model
    assertEquals(changed.wallpaper(other), Background.Dunes)
    val restored = act(changed, Message.ResetWallpaper, other).model
    assertEquals(restored.wallpaper(other), Background.External)
    assertEquals(restored.wallpaper(output), Background.Aurora)
    assertEquals(restored.theme, tinted.theme)
    val editor = act(restored, Message.WallpaperSettings, other).model.editor.get
    assertEquals(editor.output, other)
    assert(editor.isPage(waike.shell.preferences.Page.Wallpaper))
  }

  test("picking the original slide during playback restarts rotation from that image") {
    val bar = initial.settings.bar.copy(wallpaper = Background.Landscape, wallpaperPlaying = true)
    val state = initial.copy(settings = initial.settings.copy(bar = bar))
    val started = act(state, toggle(Panel.Wallpaper)).model
    val next = started.player(output, 0L).step(1, 50L)
    val playing = started.copy(slides = Map(output -> next))
    assertEquals(playing.wallpaper(output), Background.Aurora)
    val picked = act(playing, Message.SelectWallpaper(Background.Landscape)).model
    assertEquals(picked.wallpaper(output), Background.Landscape)
    assert(picked.bar(output).wallpaperPlaying)
    assertEquals(picked.player(output, 100L).next, Slide.deadline(100L, bar.wallpaperMinutes))
  }

  test("hub tabs change in place and typing at the logo keeps Home active") {
    val hub = act(initial, toggle(Panel.Home)).model
    val search = act(hub, Message.Query("term")).model
    assertEquals(search.popup.map(p => (p.panel, p.query)), Some((Panel.Home, "term")))
    val windows = act(search, Message.Show(Panel.Windows)).model
    assertEquals(windows.popup.map(_.query), Some("term"))
    val tools = act(windows, Message.Show(Panel.Tools)).model
    assertEquals(tools.popup.map(_.query), Some("term"))
    assertEquals(act(tools, Message.Show(Panel.Home)).model.popup, search.popup)
    Panel.tabs.foreach { tab =>
      val state = act(hub, Message.Show(tab)).model
      assertEquals(state.popup.map(_.panel), Some(tab))
      assertEquals(act(state, toggle(Panel.Home)).model.popup, None)
    }
  }

  test("rail controls keep direct toggles and separate audio devices from mute") {
    import waike.ui.PointerButton.*
    import waike.desktop.Transport
    val screen = new Screen(output, initial.settings.bar, initial.theme, Fixed)
    val size = Size(1280, 900)
    screen.update(initial, size, size, size, 0)
    def click(id: String, button: waike.ui.PointerButton): Message = {
      val r = screen.rail.bounds(id).get
      screen.pointer(screen.rail, Point(r.cx, r.cy), 0)
      screen.button(button, true)
      screen.button(button, false).get
    }
    assertEquals(click("network", Secondary), toggle(Panel.Network))
    assertEquals(click("volume", Primary), toggle(Panel.Controls))
    assertEquals(click("volume", Secondary), toggle(Panel.Audio))
    assertEquals(click("volume", Middle), Message.Adjust(Control.Mute))
    val level = initial.info.sound.get.level
    assertEquals(screen.wheel(-10), Some(Message.Adjust(Control.Volume(level + 5))))
    assertEquals(click("clock", Secondary), Message.OpenClock(ClockPage.Timer))
    assertEquals(click("notifications", Secondary), Message.DoNotDisturb)
    assertEquals(click("media", Secondary), Message.Playback(Transport.PlayPause))
    assertEquals(screen.wheel(10), Some(Message.Playback(Transport.Next)))
  }

  test("hub buttons keep their position through tab changes and dispatch real controls") {
    import waike.ui.PointerButton
    val screen = new Screen(output, initial.settings.bar, initial.theme, Fixed)
    val size = Size(1280, 900)
    var state = act(initial, toggle(Panel.Home)).model
    def refresh(): Unit = screen.update(state, size, size, size, 0)
    def click(id: String, button: PointerButton = PointerButton.Primary): Unit = {
      val r = screen.sheet.bounds(id).get
      screen.pointer(screen.sheet, Point(r.cx, r.cy), 0)
      screen.button(button, true)
      state = act(state, screen.button(button, false).get).model
      refresh()
    }
    refresh()
    val anchor = screen.panelBounds.origin
    click("hub-inbox", PointerButton.Secondary)
    assert(state.inbox.quiet)
    for (tab <- Panel.tabs.tail :+ Panel.Home) {
      click("tab-" + tab)
      assertEquals(state.popup.map(_.panel), Some(tab))
      assertEquals(screen.panelBounds.origin, anchor)
      assertEquals(screen.sheet.editing, state.popup.exists(_.searchable))
      if (tab == Panel.Tools) {
        click("tool-quiet")
        assert(!state.inbox.quiet)
      }
    }
    click("hub-time")
    assertEquals(state.popup.map(_.clockView.page), Some(ClockPage.Alarm))
    click("clock-tab-Timer")
    assertEquals(state.popup.map(_.clockView.page), Some(ClockPage.Timer))
    click("timer-toggle")
    assert(state.time.timer.running)
    val running = state.time.timer
    state = act(state, Message.Show(Panel.Home)).model
    refresh()
    click("hub-time")
    assertEquals(state.popup.map(_.clockView.page), Some(ClockPage.Timer))
    state = act(state, Message.Show(Panel.Home)).model
    refresh()
    click("hub-time", PointerButton.Secondary)
    assertEquals(state.popup.map(_.clockView.page), Some(ClockPage.Alarm))
    assertEquals(state.time.timer, running)
  }

  test("blank space on an idle output dismisses a sheet opened on the other output") {
    import waike.ui.PointerButton
    val screen = new Screen(other, initial.settings.bar, initial.theme, Fixed)
    val size = Size(1280, 900)
    screen.update(initial, size, size, size, 0)
    val state = act(initial, toggle(Panel.Settings)).model
    screen.update(state, size, size, size, 1)
    val edge = screen.railBounds
    screen.pointer(screen.rail, Point(edge.x + 1, edge.cy), 1)
    screen.button(PointerButton.Primary, true)
    assertEquals(screen.button(PointerButton.Primary, false), Some(Message.Close))
  }

  test("only panels dismissed by the quick settings button mark the status group") {
    for (panel <- Panel.values) {
      val popup = Popup(output, panel)
      assertEquals(Rail.anchor(popup).contains("status"), popup.toggledBy(Panel.Controls), panel)
    }
  }

  test("toggling a parent dismisses its subpanel, while Show goes back") {
    for (panel <- List(Panel.Wallpaper, Panel.Audio, Panel.Network)) {
      val child = act(initial, toggle(panel)).model
      assertEquals(act(child, toggle(Panel.Controls)).model.popup, None)
      assertEquals(
        act(child, Message.Show(Panel.Controls)).model.popup.map(_.panel),
        Some(Panel.Controls),
      )
    }
  }

  test("missing icons distinguish desktop IDs and names behind a shared executable") {
    assertEquals(
      Icons.fallback("org.mozilla.firefox.desktop", "flatpak", "Firefox"),
      Some(Icons.globe),
    )
    assertEquals(Icons.fallback("org.gnome.Nautilus.desktop", "flatpak", "文件"), Some(Icons.files))
    assertEquals(Icons.fallback("unrelated.desktop", "termi", "终端"), Some(Icons.terminal))
    assertEquals(
      Icons.fallback("org.wrappers.custom", "env", "Visual Studio Code"),
      Some(Icons.code),
    )
    assertEquals(Icons.fallback("unknown.desktop", "flatpak", "墨"), None)
  }

  test(
    "wallpaper grid follows the playlist, reveals the current tile and keeps the footer visible"
  ) {
    import waike.ui.Key
    import waike.config.Playlist
    val images = Vector.tabulate(29)(i => Background.Solid(i))
    val bar =
      initial.settings.bar.copy(wallpaper = images.last, wallpaperPlaylist = Playlist(images))
    val first = initial.copy(settings = initial.settings.copy(bar = bar))
    for (area <- List(Size(1440, 900), Size(360, 480), Size(320, 320))) {
      val state = act(first, toggle(Panel.Wallpaper)).model
      val screen = new Screen(output, bar, state.theme, Fixed)
      screen.update(state, area, area, area, 0)
      val scene = screen.sheet
      val link = scene.bounds("settings").get
      assert(scene.scrollOffset("wallpapers") > 0)
      assert(scene.bounds("background-28").get.bottom < link.y)
      assertEquals(scene.bounds("color-" + state.theme.preset), None)
      assertEquals(scene.bounds("background-29"), None)
      for ((image, index) <- images.zipWithIndex) {
        val id = "background-" + index
        scene.requestFocus(id)
        assertEquals(scene.focused, Some(id))
        val tile = scene.bounds(id).get
        assert(
          tile.w >= 44 && tile.h >= 44 && tile.y > 48 && tile.bottom < link.y,
          s"$area: $id $tile",
        )
        assertEquals(scene.key(Key.Enter), Some(Message.SelectWallpaper(image)))
      }
      assertEquals(scene.bounds("settings"), Some(link))
    }
  }

  test("an OSD repeat during exit reverses the same spring without replaying the entrance") {
    val m = new Appearance[OsdSource](true)
    m.update(Some(LevelSource.Speaker -> 1000000000L), 0)
    assertEquals(m.opacity(500000000), 1f)
    val t = 890000000L
    val midway = m.opacity(t)
    assert(midway > 0 && midway < 1)
    m.update(Some(LevelSource.Speaker -> 1800000000L), t)
    assertEquals(m.opacity(t), midway)
    assert(m.opacity(t + 85000000L) > midway)
    assertEquals(m.opacity(1250000000), 1f)
    assertEquals(m.opacity(1800000000), 0f)
  }
}
