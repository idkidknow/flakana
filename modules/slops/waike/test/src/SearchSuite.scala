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
    val running = windows(title, title.copy(id = 6))
    val unknown = rows(search("term", running))
    assertEquals(unknown.map(_.count), Vector(2))
    assertEquals(unknown.head.launch, None)
  }

  test("terminal and file manager shortcuts only appear when configured") {
    val items = Vector(Shortcut("Terminal", List("foot")), Shortcut("Files", List("xdg-open", "~")))
    val configured = base.copy(settings = base.settings.copy(shortcuts = items))
    for (panel <- List(Panel.Home, Panel.Tools); item <- items) {
      assert(rows(search(item.name, base, panel)).isEmpty)
      assertEquals(
        rows(search(item.name, configured, panel)).map(_.action),
        Vector(Message.Run(item.command)),
      )
    }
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

  test("Actions groups configured shortcuts first and searches the same actions as Home") {
    val folder = Shortcut(
      "Project",
      List("xdg-open", "/private/folder"),
      "Open directory",
      "files",
      Vector("workdir"),
    )
    val shot = Shortcut("Screenshot", List("mark-shot"))
    val state = base.copy(settings = base.settings.copy(shortcuts = Vector(folder, shot)))
    val all = rows(search("  ", state, Panel.Tools))
    assertEquals(
      all.flatMap(r => Option.when(r.section.nonEmpty)(r.section)),
      Vector("Custom shortcuts", "Desktop actions", "Open panels"),
    )
    assertEquals(all.take(2).map(_.name), Vector(folder.name, shot.name))
    assertEquals((all.head.symbol, all.head.detail), ("files", folder.description))
    assertEquals(all.map(_.key).distinct.size, all.size)
    assertEquals(rows(search("", panel = Panel.Tools)).head.section, "Desktop actions")
    for (panel <- List(Panel.Tools, Panel.Home)) {
      val result = rows(search("workdir", state, panel))
      assertEquals(result.map(_.action), Vector(Message.Run(folder.command)))
      assertEquals(result.head.section, "")
      assertEquals(rows(search("> ", state, panel)).map(_.name), Vector(folder.name, shot.name))
      assert(rows(search(">volume", state, panel)).isEmpty)
      assert(rows(search("private", state, panel)).isEmpty)
      assert(rows(search("echo 987654", state, panel)).isEmpty)
    }
    assert(rows(search("firefox", state, Panel.Tools)).isEmpty)
  }

  test("action aliases work across languages and never dispatch a power command") {
    for (
      language <- List(Language.English, Language.Chinese);
      panel <- List(Panel.Home, Panel.Tools);
      (text, expected) <- List(
        "音量" -> Message.Show(Panel.Audio),
        "AuDio 麦克风" -> Message.Show(Panel.Audio),
        "壁纸" -> Message.Show(Panel.Wallpaper),
        "配色" -> Message.Show(Panel.Settings),
        "Wi-Fi" -> Message.Show(Panel.Network),
        "CPU" -> Message.Show(Panel.Performance),
        "关机" -> Message.Show(Panel.Session),
        "dnd" -> Message.DoNotDisturb,
      )
    ) {
      val state = base.copy(settings = base.settings.copy(language = language))
      val result = rows(search(text, state, panel)).head
      assertEquals(result.action, expected)
      assertEquals(result.launch, None)
    }
    for (panel <- List(Panel.Launcher, Panel.Windows))
      assert(rows(search("音量", panel = panel)).isEmpty)
  }

  test("Home keeps equally named windows, apps and shortcuts ahead of built-in actions") {
    val network = Application("network.desktop", "Network", "nm", None)
    val shortcut = Shortcut("Network", List("custom"))
    val state = base.copy(
      apps = base.apps :+ network,
      settings = base.settings.copy(shortcuts = Vector(shortcut)),
      desktop = base.desktop.copy(windows = Vector(local.copy(title = "Network"))),
    )
    val found = rows(search("network", state))
    assertEquals(found.head.action, Message.Window(local.id))
    assertEquals(found.last.action, Message.Show(Panel.Network))
    assertEquals(
      found.map(_.action).toSet,
      Set[Message](
        Message.Window(local.id),
        Message.Run(shortcut.command),
        Message.Launch(network.id),
        Message.Show(Panel.Network),
      ),
    )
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

  test("all four tabs share the search field and keep the query when changing pages") {
    for (size <- List(Size(1024, 720), Size(354, 418)); text <- List("", "fire")) {
      val h = new Hub(search(text), size)
      def field = h.sheet.bounds("query").get.offset(h.screen.panelBounds.x, h.screen.panelBounds.y)
      val original = field
      for (panel <- Panel.tabs.tail :+ Panel.Home) {
        h.send(Message.Show(panel))
        assertEquals(field, original)
        assertEquals(h.sheet.focused, Some("query"))
        assertEquals(h.state.popup.get.query, text)
        for (id <- List("terminal", "files", "settings")) assertEquals(h.sheet.bounds(id), None)
      }
    }
  }

  test("Apps keeps installed favorites in order, skips headings and mounts only visible rows") {
    val pins = Vector("termi.desktop", "missing.desktop", "firefox.desktop")
    val state = Preview.sample(base.settings.copy(favorites = pins), output, None)
    val h = new Hub(search("", state, Panel.Launcher), Size(354, 418))
    val apps = rows(h.state)
    assertEquals(apps.map(_.id), state.apps.map(_.id))
    assertEquals(apps.take(2).map(_.id), Vector(pins.head, pins.last))
    assertEquals(apps.map(_.id).distinct.size, apps.size)
    assert(h.sheet.bounds("heading-Favorites").nonEmpty)
    assert(h.sheet.bounds("heading-All apps").nonEmpty)
    assertEquals(h.sheet.bounds(apps.last.key), None)
    for (app <- apps) {
      assertEquals(h.key(Key.Enter), Some(app.action))
      assertEquals(h.key(Key.ShiftEnter), Some(app.action))
      h.send(h.key(Key.Down).get)
    }
    assertEquals(h.sheet.scrollOffset("results"), 0f)
    assertEquals(h.key(Key.Enter), Some(apps.head.action))
    h.send(Message.Query("files"))
    assertEquals(h.sheet.bounds("heading-Favorites"), None)
    assertEquals(h.sheet.bounds("heading-All apps"), None)
    assertEquals(h.key(Key.Enter), Some(Message.Launch("org.gnome.Nautilus.desktop")))
  }

  test("right-click pins and unpins the selected app without executing or losing search focus") {
    val pins = Vector("missing.desktop", "termi.desktop")
    val state = Preview.sample(base.settings.copy(favorites = pins), output, None)
    val h = new Hub(search("", state, Panel.Launcher), Size(354, 418))
    val app = rows(h.state).last
    h.sheet.reveal(app.key)
    def toggle(): Unit = {
      val change = h.click(app.key, PointerButton.Secondary)
      assertEquals(change, Some(Message.ToggleFavorite(app.id)))
      assertEquals(act(h.state, change.get).effects, Nil)
      h.send(change.get)
      assertEquals(h.sheet.focused, Some("query"))
      assertEquals(h.key(Key.Enter), Some(app.action))
    }
    toggle()
    assertEquals(h.state.settings.favorites, pins :+ app.id)
    assertEquals(rows(h.state)(1).id, app.id)
    assertEquals(h.state.preferences.base.favorites, pins)
    h.send(Message.Query(app.name))
    toggle()
    assertEquals(h.state.settings.favorites, pins)
    assertEquals(h.state.popup.get.query, app.name)
    assertEquals(h.click(app.key, PointerButton.Middle), Some(app.action))
    h.send(Message.Query(""))
    assertEquals(rows(h.state).last.id, app.id)
  }

  test("favorites honor GUI locks and reject missing apps and shortcut results") {
    val locked =
      base.settings.copy(gui = waike.config.GuiSettings(fixed = Set("launcher.favorites")))
    val h = new Hub(search("", base.copy(settings = locked), Panel.Launcher))
    assertEquals(h.click(rows(h.state).head.key, PointerButton.Secondary), None)
    val configured = base.settings.copy(shortcuts = Vector(Shortcut("Test", List("test"))))
    val shortcut = new Hub(search(">", base.copy(settings = configured), Panel.Launcher))
    assertEquals(shortcut.click(rows(shortcut.state).head.key, PointerButton.Secondary), None)
    assertEquals(shortcut.key(Key.Enter), Some(Message.Run(List("test"))))
    for (
      state <- List(
        h.state,
        shortcut.state,
        search("", base.copy(apps = Vector.empty), Panel.Launcher),
      )
    )
      assertEquals(act(state, Message.ToggleFavorite(firefox.id)).model, state)
  }

  test("Actions skips section headings, scrolls to the selection and filters in place") {
    for (size <- List(Size(1024, 720), Size(320, 320))) {
      val h = new Hub(search("", panel = Panel.Tools), size)
      val origin = h.sheet.bounds("query").get.origin
      val all = rows(h.state)
      assert(h.sheet.editing)
      for (row <- all) {
        assertEquals(h.key(Key.Enter), Some(row.action))
        h.send(h.key(Key.Down).get)
      }
      assertEquals(h.sheet.scrollOffset("results"), 0f)
      assertEquals(h.key(Key.Enter), Some(Message.DoNotDisturb))
      h.send(h.key(Key.Text("音量")).get)
      assertEquals(h.sheet.bounds("query").get.origin, origin)
      assertEquals(h.state.popup.get.panel, Panel.Tools)
      assertEquals(h.key(Key.Enter), Some(Message.Show(Panel.Audio)))
      assertEquals(h.key(Key.ShiftEnter), None)
      h.send(Message.Show(Panel.Home))
      assertEquals(h.key(Key.Enter), Some(Message.Show(Panel.Audio)))
      h.send(Message.Query("dnd"))
      h.send(h.key(Key.Enter).get)
      assert(h.state.inbox.quiet)
      assertEquals(h.state.indicator, None)
      assertEquals(h.key(Key.Enter), Some(Message.DoNotDisturb))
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
          "wallpaper" -> Message.Show(Panel.Wallpaper),
          "perf" -> Message.Toggle(Panel.Performance),
        )
      ) {
        h.sheet.reveal(id)
        assertEquals(h.click(id, PointerButton.Primary), Some(action))
      }
      h.sheet.reveal("wallpaper")
      h.moveTo("wallpaper")
      assertEquals(h.sheet.wheel(12), Option.when(size.h == 720)(Message.ChangeWallpaper(1)))
    }
  }

  test("audio, network and wallpaper keep Back in the same corner while content scrolls") {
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
      for (panel <- List(Panel.Audio, Panel.Network, Panel.Wallpaper)) {
        h.send(Message.Show(panel))
        val back = h.sheet.bounds("back").get
        assertEquals((back.x, back.h, back.bottom), (left, 42f, h.screen.panelBounds.h - 20))
        if (panel == Panel.Wallpaper) {
          val link = h.sheet.bounds("settings").get
          assert(back.right < link.x && back.cy == link.cy)
          assertEquals(
            h.click("settings", PointerButton.Primary),
            Some(Message.WallpaperSettings),
          )
          h.sheet.requestFocus("background-2")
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
