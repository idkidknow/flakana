package waike.shell

import munit.FunSuite
import waike.config.{Language, Settings, Shortcut}
import waike.desktop.{Action, Application, Desktop, Window, Workspace}
import waike.graphics.*
import waike.shell.panels.{HomeTrend, PerformancePanel}
import waike.ui.{Key, PointerButton}

class SearchSuite extends FunSuite {
  private val output = "DP-1"
  private val firefox = Application(
    "org.mozilla.Firefox.desktop",
    "Firefox",
    "firefox",
    None,
    startupClass = "Navigator",
    keywords = Vector("web", "github"),
  )
  private val local = Window(1, "GitHub issues — Firefox", "firefox", Some(11), false, false, 20)
  private val recent = Window(2, "Mail — Firefox", "Navigator", Some(11), false, false, 30)
  private val remote = Window(3, "GitHub", "org.mozilla.firefox", Some(12), false, false, 40)
  private val active = Window(4, "Docs — Firefox", "firefox", Some(11), true, false, 50)
  private val base = Preview
    .sample(Settings(language = Language.English), output, None)
    .copy(
      apps = Vector(firefox),
      desktop = Desktop(
        Vector(
          Workspace(11, 1, "Work", output, true, true, false, Some(4)),
          Workspace(12, 2, "设计", "eDP-1", true, false, false, Some(3)),
        ),
        Vector(active, remote, local, recent),
        connected = true,
      ),
    )
  private def act(state: Model, msg: Message) = Controller.update(state, output, msg, 0)
  private def search(q: String, state: Model = base, panel: Panel = Panel.Home) =
    act(act(state, Message.Show(panel)).model, Message.Query(q)).model
  private def rows(state: Model) = state.popup.get.results(state)
  private def windows(entries: Window*) =
    base.copy(desktop = base.desktop.copy(windows = entries.toVector))

  test("app identity groups across outputs, window classes and suffixes but Apps always launches") {
    for (q <- List("firefox", "NaViGaTor", "org.mozilla.firefox", firefox.id)) {
      val result = rows(search(q))
      assertEquals(result.map(_.action), Vector(Message.Window(2)))
      assertEquals(result.head.count, 4)
      assert(result.head.detail.contains(recent.title))
      assert(result.head.detail.contains("Work"))
      assertEquals(result.head.launch.map(_.id), Some(firefox.id))
    }
    assertEquals(
      rows(search("firefox", panel = Panel.Launcher)).map(_.action),
      Vector(Message.Launch(firefox.id)),
    )
    assertEquals(
      rows(search("firefox", panel = Panel.Windows)).map(_.action),
      Vector(2L, 1L, 3L, 4L).map(Message.Window.apply),
    )
  }

  test("title and position matches expose individual windows, even for a desktop keyword") {
    for (q <- List("github", "firefox github", "github  firefox")) {
      val result = rows(search(q))
      assertEquals(result.map(_.action), Vector(Message.Window(3), Message.Window(1)))
      assert(result.forall(_.count == 0))
      assert(result.head.detail.contains("eDP-1"))
    }
    assertEquals(
      rows(search("firefox DP-1")).map(_.action),
      Vector(Message.Window(2), Message.Window(1), Message.Window(4)),
    )
    for (q <- List("firefox 设计", "2 firefox", "firefox edp-1"))
      assertEquals(rows(search(q)).map(_.action), Vector(Message.Window(3)))
    assert(rows(search("mail 设计")).isEmpty)
    assertEquals(rows(search("docs")).head.action, Message.Window(4))
  }

  test("a full title outranks a longer prefix, including with a partial desktop ID match") {
    val browser = firefox.copy(id = "io.github.firefox.desktop")
    val remoteTab = remote.copy(app = "firefox", title = "GitHub issues")
    val state = windows(local, remoteTab, recent).copy(apps = Vector(browser))
    assertEquals(
      rows(search("github issues", state)).map(_.action),
      Vector(Message.Window(3), Message.Window(1)),
    )
    assertEquals(
      rows(search("github", state)).map(_.action),
      Vector(Message.Window(1), Message.Window(3)),
    )
  }

  test("an app match and another app's title can coexist without duplicates") {
    val title = Window(5, "Firefox build logs", "term", Some(11), false, false)
    val results = rows(search("firefox", windows(local, recent, title)))
    assertEquals(results.map(_.action), Vector(Message.Window(2), Message.Window(5)))
    assertEquals(results.last.launch, None)
    val unknown = rows(search("term", windows(title, title.copy(id = 6))))
    assertEquals(unknown.map(_.count), Vector(2))
    assertEquals(unknown.head.launch, None)
  }

  test("equal matches prefer other windows, then output, recency and stable id") {
    val entries = base.desktop.windows.map(_.copy(title = "Web"))
    assertEquals(
      rows(search("web", windows(entries*))).map(_.action),
      Vector(2L, 1L, 3L, 4L).map(Message.Window.apply),
    )
    assertEquals(rows(search("firefox", windows(active, remote))).head.action, Message.Window(3))
    assertEquals(
      rows(search("firefox", windows(recent.copy(lastFocus = 20), local))).head.action,
      Message.Window(1),
    )
    val state = search("firefox")
    val blur = state.desktop.windows.map(w => w.copy(focused = false, lastFocus = 100 - w.id))
    val after = state.withResults(state.apps, state.desktop.copy(windows = blur))
    assertEquals(rows(after), rows(state))
    val reopen = search("firefox", after.copy(popup = None))
    assertEquals(rows(reopen).head.action, Message.Window(1))
  }

  test("current alone closes, a closed app launches, unknown commands never become launches") {
    val only = search("firefox", windows(active))
    val result = act(only, rows(only).head.action)
    assertEquals(result.effects, Nil)
    assertEquals(result.model.popup, None)
    assertEquals(rows(search("firefox", windows())).head.action, Message.Launch(firefox.id))
    val shared = Vector(firefox, firefox.copy(id = "test.desktop", name = "Other"))
    assertEquals(rows(search("issues", windows(local).copy(apps = shared))).head.launch, None)
    val shortcut = Shortcut("Open project", List("echo", "secret"))
    val configured = base.copy(settings = base.settings.copy(shortcuts = Vector(shortcut)))
    assertEquals(
      rows(search(" >  ", configured)).map(_.action),
      Vector(Message.Run(shortcut.command)),
    )
    assert(rows(search(">secret", configured)).isEmpty)
    assert(rows(search(">", base)).isEmpty)
  }

  private object Fixed extends Metrics {
    def width(s: String, font: Font): Float = s.length * font.size * .56f
  }
  private final class Hub(var state: Model, size: Size = Size(1024, 720)) {
    val screen = new Screen(output, state.settings.bar, state.theme, Fixed)
    val sheet = screen.sheet
    def refresh(): Unit = screen.update(state, size, size, size, 0)
    refresh()
    def key(k: Key) = screen.searchKey(state, state.popup.get, k)
    def send(msg: Message): Unit = {
      state = act(state, msg).model
      refresh()
    }
    def moveTo(id: String): Unit = {
      val r = sheet.bounds(id).get
      sheet.move(Point(r.cx, r.cy))
    }
    def click(id: String, button: PointerButton): Option[Message] = {
      moveTo(id)
      sheet.press(button)
      sheet.release(button)
    }
  }

  test("Home accepts the first keystroke and keeps the query anchored across dashboard updates") {
    for (size <- List(Size(1024, 720), Size(500, 480), Size(320, 320))) {
      val h = new Hub(act(base, Message.Toggle(Panel.Home)).model, size)
      def query = h.sheet.bounds("query").get.offset(h.screen.panelBounds.x, h.screen.panelBounds.y)
      val origin = query.origin
      val clock = h.sheet.bounds("hub-clock")
      assertEquals(h.sheet.focused, Some("query"))
      h.state = h.state.copy(info = h.state.info.copy(track = None))
      h.refresh()
      assertEquals(h.sheet.bounds("hub-clock"), clock)
      assertEquals(h.sheet.bounds("hub-media"), None)
      assertEquals(query.origin, origin)
      assertEquals(h.key(Key.Text("f")), Some(Message.Query("f")))
      h.send(Message.Query("f"))
      assertEquals(h.sheet.bounds("hub-clock"), None)
      assertEquals(query.origin, origin)
      assertEquals(h.key(Key.Enter), Some(Message.Window(recent.id)))
      h.send(h.key(Key.Backspace).get)
      assert(h.sheet.editing && h.sheet.bounds("hub-clock").nonEmpty)
      assertEquals(query.origin, origin)
    }
  }

  test("Home trends wait for six paired samples, including idle CPU, after each restart") {
    val first = base.info.machine.copy(cpu = None)
    val idle = first.copy(cpu = Some(0))
    assertEquals(base.labels.percent(first.cpu), "—")
    assertEquals(base.labels.percent(idle.cpu), "0%")
    val warmup = (base.history :+ first) ++ Vector.fill(5)(idle)
    assert(HomeTrend.recent(warmup).isEmpty)
    val ready = warmup :+ base.info.machine
    assertEquals(HomeTrend.recent(ready), ready.takeRight(6).reverse)
    assertEquals(HomeTrend.recent(base.history), base.history.takeRight(20).reverse)
    assertEquals(HomeTrend.columns(23), 0)
    assertEquals(HomeTrend.columns(24), 6)
    assertEquals(HomeTrend.columns(120), 20)
  }

  test("performance history leaves gaps for missing counters and long sampling pauses") {
    def at(t: Long) = base.info.machine.copy(uptime = t)
    val samples =
      Vector(at(0), at(5), at(10), at(15).copy(cpu = None), at(20), at(25), at(90), at(95))
    val runs = PerformancePanel.segments(samples, 5, 5, _.cpu)
    assertEquals(runs.map(_.map(_._1)), Vector(Vector(5L, 10L), Vector(20L, 25L), Vector(90L, 95L)))
    assert(PerformancePanel.segments(samples, 95, 5, _.cpu).isEmpty)
  }

  test("performance sorting and quick settings stay reachable with a fixed heading") {
    for (size <- List(Size(1024, 720), Size(382, 480), Size(320, 320))) {
      val h = new Hub(Preview.sample(base.settings, output, Some(Panel.Performance)), size)
      val close = h.sheet.bounds("close").get
      val origin = h.screen.panelBounds
      for ((id, memory) <- List("sort-memory" -> true, "sort-cpu" -> false)) {
        h.sheet.reveal(id)
        val before = h.sheet.bounds(id).get
        val action = Message.SortProcesses(memory)
        assertEquals(h.click(id, PointerButton.Primary), Some(action))
        h.send(action)
        // The sort arrow widens the highlight to the left, leaving the label in place.
        val after = h.sheet.bounds(id).get
        assertEquals(after.right, before.right)
        assertEquals(after.w - before.w, 16f)
        assertEquals(h.state.popup.get.sortByMemory, memory)
        assertEquals(h.screen.panelBounds, origin)
      }
      h.sheet.reveal("settings")
      assertEquals(h.click("settings", PointerButton.Primary), Some(Message.Toggle(Panel.Controls)))
      assertEquals(h.sheet.bounds("close").get, close)
      h.send(Message.Close)
      h.send(Message.Show(Panel.Performance))
      assert(h.state.popup.get.processes.isEmpty)
      assertEquals(h.screen.panelBounds, origin)
    }
  }

  test("quick settings keep audio and display controls stationary when playback changes") {
    for (size <- List(Size(1024, 720), Size(382, 480), Size(320, 320))) {
      val playing = act(base, Message.Show(Panel.Controls)).model
      val h = new Hub(playing, size)
      def stable = List("volume", "devices", "light", "wallpaper-next", "perf").map(id =>
        h.sheet.bounds(id).get
      )
      val origin = h.screen.panelBounds
      val controls = stable
      assert(h.sheet.bounds("input-device").isEmpty)
      assert(h.sheet.bounds("play").isDefined)
      h.state = playing.copy(info = playing.info.copy(track = None))
      h.refresh()
      assertEquals(stable, controls)
      assertEquals(h.screen.panelBounds, origin)
      assert(h.sheet.bounds("summary").isEmpty && h.sheet.bounds("play").isEmpty)
      val idle = h.state
      h.state = idle.copy(info = idle.info.copy(audio = idle.info.audio.copy(source = "")))
      h.refresh()
      assertEquals(stable, controls)
      assertEquals(h.screen.panelBounds, origin)
      h.state = idle
      h.refresh()
      for (id <- List("devices", "input-device")) {
        h.sheet.reveal(id)
        assertEquals(h.click(id, PointerButton.Primary), Some(Message.Show(Panel.Audio)))
      }
      h.state = playing
      h.refresh()
      h.sheet.reveal("play")
      assertEquals(
        h.click("play", PointerButton.Primary),
        Some(Message.Playback(waike.desktop.Transport.PlayPause)),
      )
      assertEquals(h.sheet.bounds("input-device"), None)
      for (
        (id, action) <- List(
          "wallpaper-prev" -> Message.ChangeWallpaper(-1),
          "wallpaper-next" -> Message.ChangeWallpaper(1),
          "appearance" -> Message.Show(Panel.Appearance),
          "perf" -> Message.Toggle(Panel.Performance),
        )
      ) {
        h.sheet.reveal(id)
        assertEquals(h.click(id, PointerButton.Primary), Some(action))
      }
      h.sheet.reveal("appearance")
      h.moveTo("appearance")
      assertEquals(h.sheet.wheel(12), Option.when(size.h == 720)(Message.ChangeWallpaper(1)))
    }
  }

  test("audio, network and appearance keep Back in the same corner while content scrolls") {
    for (
      (size, margin) <- List(
        Size(1024, 720) -> 8,
        Size(360, 480) -> 0,
        Size(320, 320) -> 8,
        Size(360, 320) -> 40,
      )
    ) {
      val settings = base.settings.copy(bar = base.settings.bar.copy(margin = margin))
      val h = new Hub(Preview.sample(settings, output, Some(Panel.Media)), size)
      h.sheet.reveal("audio")
      val audio = h.click("audio", PointerButton.Primary).get
      assertEquals(audio, Message.Show(Panel.Audio))
      h.send(audio)
      val left = h.sheet.bounds("back").get.x
      for (panel <- List(Panel.Audio, Panel.Network, Panel.Appearance)) {
        h.send(Message.Show(panel))
        val back = h.sheet.bounds("back").get
        assertEquals((back.x, back.h, back.bottom), (left, 42f, h.screen.panelBounds.h - 20))
        if (panel == Panel.Appearance) {
          val link = h.sheet.bounds("settings").get
          assert(back.right < link.x && back.cy == link.cy)
          assertEquals(
            h.click("settings", PointerButton.Primary),
            Some(Message.Show(Panel.Settings)),
          )
          h.sheet.requestFocus("color-" + settings.theme.schemes.last.id)
          assertEquals(h.sheet.bounds("back"), Some(back))
          assertEquals(h.sheet.bounds("settings"), Some(link))
        }
        val action = h.click("back", PointerButton.Primary).get
        assertEquals(action, Message.Show(Panel.Controls))
        h.send(action)
        assertEquals(h.state.popup.map(_.panel), Some(Panel.Controls))
      }
    }
  }

  test("Home keeps both wallpaper actions, cards, playback and footer reachable on short outputs") {
    for (size <- List(Size(1024, 720), Size(500, 480), Size(360, 480), Size(320, 320))) {
      val h = new Hub(search(""), size)
      val header = h.sheet.bounds("query").get
      val frame = h.screen.panelBounds.size.bounds
      for (
        (id, action) <- List(
          "hub-clock" -> Message.Show(Panel.Calendar),
          "hub-performance" -> Message.Show(Panel.Performance),
          "hub-time" -> Message.OpenClock(ClockPage.Alarm),
          "hub-inbox" -> Message.Show(Panel.Notifications),
          "play" -> Message.Playback(waike.desktop.Transport.PlayPause),
          "hub-controls" -> Message.Show(Panel.Controls),
          "hub-settings" -> Message.Show(Panel.Settings),
          "hub-session" -> Message.Show(Panel.Session),
        )
      ) {
        if (size.h < 480) h.sheet.reveal(id)
        val b = h.sheet.bounds(id).get
        assert(b.y >= header.bottom && b.bottom <= frame.bottom && b.h >= 30, s"$id at $b on $size")
        assertEquals(h.click(id, PointerButton.Primary), Some(action))
        assertEquals(h.sheet.bounds("query"), Some(header))
      }
    }
  }

  test("expand selects the advertised window, arrows walk children, Escape folds then closes") {
    val h = new Hub(search("firefox"))
    assertEquals(h.key(Key.Enter), Some(Message.Window(2)))
    assertEquals(h.key(Key.ShiftEnter), Some(Message.Launch(firefox.id)))
    h.send(h.key(Key.AltDown).get)
    assertEquals(h.key(Key.Enter), Some(Message.Window(2)))
    assertEquals(
      rows(h.state).drop(1).map(_.action),
      Vector(2L, 1L, 3L, 4L).map(Message.Window.apply),
    )
    h.send(h.key(Key.Down).get)
    assertEquals(h.key(Key.Enter), Some(Message.Window(1)))
    assertEquals(
      act(h.state, h.key(Key.Enter).get).effects,
      List(Effect.Niri(Action.FocusWindow(1))),
    )
    h.send(h.key(Key.Escape).get)
    assertEquals(h.state.popup.get.selected, 0)
    assertEquals(h.state.popup.get.query, "firefox")
    assertEquals(h.key(Key.Escape), Some(Message.Close))
    assert(h.sheet.editing)
    h.send(Message.Query(""))
    assertEquals(h.key(Key.Enter), Some(Message.Show(Panel.Launcher)))
  }

  test("pointer disclosure keeps other matches and restores query focus on a narrow screen") {
    val title = Window(5, "Firefox build logs", "term", Some(11), false, false)
    val h = new Hub(search("firefox", windows(local, recent, title)), Size(360, 520))
    val row = rows(h.state).head
    h.send(h.click(row.disclosure, PointerButton.Primary).get)
    assert(h.sheet.editing)
    assertEquals(rows(h.state).last.action, Message.Window(5))
    assertEquals(h.key(Key.Enter), Some(row.action))
    h.send(h.key(Key.AltUp).get)
    assertEquals(h.click(row.key, PointerButton.Middle), Some(Message.Launch(firefox.id)))
    assertEquals(h.click(row.key, PointerButton.Primary), Some(Message.Window(2)))
    h.send(Message.Query("issues"))
    assertEquals(h.key(Key.ShiftEnter), Some(Message.Launch(firefox.id)))
    assertEquals(
      h.click(rows(h.state).head.key, PointerButton.Middle),
      Some(Message.Launch(firefox.id)),
    )
  }

  test("a target closing during a press cannot redirect click or Enter to a neighbor or launch") {
    for (remaining <- List(Vector(local), Vector.empty[Window])) {
      val h = new Hub(search("firefox"))
      h.moveTo(rows(h.state).head.key)
      h.sheet.press(PointerButton.Primary)
      h.state = h.state.withResults(h.state.apps, h.state.desktop.copy(windows = remaining))
      h.refresh()
      assertEquals(h.sheet.release(PointerButton.Primary), None)
      assertEquals(h.state.popup.get.selected, -1)
      assertEquals(h.key(Key.Enter), None)
      assertEquals(h.key(Key.ShiftEnter), None)
      h.send(h.key(Key.Down).get)
      assertEquals(h.key(Key.Enter), Some(rows(h.state).head.action))
    }
  }

  test("a new window cannot silently replace a launch, and a new query resets the choice") {
    val closed = search("firefox", windows())
    val h = new Hub(closed.withResults(base.apps, base.desktop))
    assertEquals(h.key(Key.Enter), None)
    h.send(Message.Query("fire"))
    assertEquals(h.key(Key.Enter), Some(Message.Window(2)))
    h.send(h.key(Key.AltDown).get)
    h.send(Message.Query("mail"))
    assertEquals(h.state.popup.get.openGroup, None)
    assertEquals(h.key(Key.Enter), Some(Message.Window(2)))
  }

  test("Enter reveals an off-screen result first and ignores an unfinished composition") {
    val many = Vector.tabulate(20)(i => local.copy(id = 100 + i))
    val h = new Hub(search("issues", windows(many*)))
    val results = rows(h.state)
    h.sheet.reveal(results.last.key)
    assertEquals(h.key(Key.Enter), None)
    assertEquals(h.key(Key.Enter), Some(results.head.action))
    h.sheet.compose("文字")
    assertEquals(h.key(Key.Enter), None)
    assertEquals(h.key(Key.ShiftEnter), None)
  }
}
