package waike.desktop

import munit.FunSuite

class DesktopSuite extends FunSuite {
  private val initial = Desktop().update(ujson.read("""{"WorkspacesChanged":{"workspaces":[
    {"id":10,"idx":1,"name":"Work","output":"DP-1","is_active":true,"is_focused":true},
    {"id":11,"idx":2,"output":"DP-1","is_active":false,"is_focused":false},
    {"id":12,"idx":1,"output":"eDP-1","is_active":true,"is_focused":false}
    ]}}"""))

  test("notification sounds accept local audio paths and file URIs, never URLs or relative paths") {
    import java.nio.file.Files
    val wave = Files.createTempFile("waike test", ".wav")
    try {
      Files.write(wave, Array[Byte](1))
      assertEquals(NotificationSound(file = wave.toString).resolve, Some(wave))
      assertEquals(NotificationSound(file = wave.toUri.toString).resolve, Some(wave))
      val fallback = NotificationSound().resolve
      assertEquals(NotificationSound(file = "https://example.net/sound.wav").resolve, fallback)
      assertEquals(NotificationSound(file = "sound.wav", name = "../../file").resolve, fallback)
    } finally Files.deleteIfExists(wave)
  }

  test("workspace activation preserves the active workspace on other displays") {
    val next = initial.update(ujson.read("""{"WorkspaceActivated":{"id":11,"focused":true}}"""))
    assertEquals(next.on("DP-1").map(_.active), Vector(false, true))
    assertEquals(next.on("eDP-1").map(_.active), Vector(true))
    assertEquals(next.focusedOutput, Some("DP-1"))
    val switched = next.update(ujson.read("""{"WorkspaceActivated":{"id":12,"focused":true}}"""))
    assertEquals(switched.focusedOutput, Some("eDP-1"))
    assertEquals(switched.on("DP-1").filter(_.active).map(_.id), Vector(11L))
    assertEquals(switched.update(ujson.read("""{"FutureEvent":{}}""")), switched)
  }

  test("niri layout snapshots establish a baseline and switches use the new XKB name") {
    val snapshot = ujson.read(
      """{"KeyboardLayoutsChanged":{"keyboard_layouts":{"names":["English (US)","German"],"current_idx":0}}}"""
    )
    val first = initial.update(snapshot)
    assertEquals(first.layouts.current, Some("English (US)"))
    assertEquals(first.layouts.switchedFrom(initial.layouts), None)
    def switch(d: Desktop, i: Int) =
      d.update(ujson.Obj("KeyboardLayoutSwitched" -> ujson.Obj("idx" -> i)))
    val next = switch(first, 1)
    assertEquals(next.layouts.switchedFrom(first.layouts), Some("German"))
    assertEquals(switch(next, 1).layouts.switchedFrom(next.layouts), None)
    assertEquals(switch(next, -1), next)
    assertEquals(switch(next, 2), next)
    assertEquals(switch(Desktop(), 1), Desktop())
    assertEquals(switch(next, 0).layouts.switchedFrom(next.layouts), Some("English (US)"))
    assertEquals(KeyboardLayouts(Vector("French"), 0).switchedFrom(next.layouts), None)
    assertEquals(Desktop().update(snapshot).layouts.switchedFrom(Desktop().layouts), None)
  }

  test("Fcitx5 tray tooltips identify the input method and ignore the generic title") {
    import bus.TrayItem.fcitxMethod
    assertEquals(fcitxMethod("Fcitx", "输入法", " 中州韵 "), Some("中州韵"))
    assertEquals(fcitxMethod("fcitx5", "Input Method", "Mozc"), Some("Mozc"))
    assertEquals(fcitxMethod("Fcitx", "输入法", "输入法"), None)
    assertEquals(fcitxMethod("Fcitx", "Input Method", "  "), None)
    assertEquals(fcitxMethod("NotFcitx", "输入法", "拼音"), None)
  }

  test("keyboard backlight discovery ignores lock LEDs and invalid levels and scales each device") {
    import java.nio.file.Files
    val root = Files.createTempDirectory("waike-keyboard-light")
    val entries = List(
      "platform::kbd_backlight" -> 2,
      "input3::capslock" -> 1,
      "usb::kbd_backlight" -> 3,
      "broken::kbd_backlight" -> 0,
    )
    try {
      assertEquals(KeyboardBacklight.discover(root.resolve("missing")), None)
      assertEquals(KeyboardBacklight.discover(root), Some(Vector.empty))
      entries.foreach { (name, maximum) =>
        val dir = Files.createDirectory(root.resolve(name))
        Files.writeString(dir.resolve("max_brightness"), maximum.toString)
        Files.writeString(dir.resolve("brightness"), "1\n")
      }
      val found = KeyboardBacklight.discover(root).get
      assertEquals(found.flatMap(_.percent).sorted, Vector(33, 50))
      val baseline = found.map(led => led -> led.percent.get).toMap
      val full = found.map(_ -> 100).toMap
      assertEquals(KeyboardBacklight.difference(Map.empty, baseline), Vector.empty)
      assertEquals(KeyboardBacklight.difference(baseline, baseline), Vector.empty)
      assertEquals(KeyboardBacklight.difference(baseline, full), Vector(100))
      assertEquals(KeyboardBacklight.difference(full, Map.empty), Vector.empty)
      val led = found.find(_.maximum == 2).get
      val file = led.dir.resolve("brightness")
      for (
        (value, expected) <- List(
          "0" -> Some(0),
          "2" -> Some(100),
          "3" -> None,
          "-1" -> None,
          "bad" -> None,
        )
      ) {
        Files.writeString(file, value)
        assertEquals(led.percent, expected)
      }
      Files.delete(file)
      assertEquals(led.percent, None)
      Files.delete(led.dir.resolve("max_brightness"))
      assertEquals(KeyboardBacklight.discover(root).get.map(_.maximum), Vector(3))
      Files.delete(root.resolve("usb::kbd_backlight/max_brightness"))
      assertEquals(KeyboardBacklight.discover(root), None)
    } finally {
      entries.foreach { (name, _) =>
        val dir = root.resolve(name)
        Files.deleteIfExists(dir.resolve("brightness"))
        Files.deleteIfExists(dir.resolve("max_brightness"))
        Files.deleteIfExists(dir)
      }
      Files.deleteIfExists(root)
    }
  }

  test("a clean end of the niri stream clears the desktop before reconnecting") {
    val state = ujson.read("""{"WorkspacesChanged":{"workspaces":[{"id":10,"idx":1}]}}""")
    val stream = Niri.snapshots(fs2.Stream.emit(state))
    val changes = stream.toList
    assert(changes.exists(_.connected))
    assertEquals(changes.last, Desktop())
  }

  test("a truncated PipeWire batch cannot remove a device from the last complete snapshot") {
    val node =
      """{"id":17,"type":"PipeWire:Interface:Node","info":{"props":{"media.class":"Audio/Sink","node.name":"speaker"}}}"""
    val removed = """{"id":17,"info": null}"""
    val lines = fs2.Stream.emits(List("[", node, "]", "[", removed))
    assertEquals(PipeWire.decode(lines).toList.map(_.devices.map(_.id)), List(Vector(17)))
    assertEquals(PipeWire.decode(lines ++ fs2.Stream.emit("]")).toList.last.devices, Vector.empty)
  }

  test("PipeWire bounds whole batches across chunks and never reuses a partial buffer") {
    val lines = fs2.Stream.emit("[") ++ fs2.Stream.emits(List("  []", "]", "["))
    val frames = PipeWire.frames(lines, 9)
    assertEquals((frames ++ frames).toList, List.fill(2)("[\n  []\n]\n"))
    intercept[java.io.IOException](PipeWire.frames(lines, 8).toList)
    intercept[java.io.IOException](PipeWire.frames(fs2.Stream.constant("["), 32).toList)
  }

  test("window snapshots, incremental events and late arrivals") {
    def record(id: Int) =
      ujson.Obj("id" -> id, "workspace_id" -> 10, "app_id" -> "termi", "is_focused" -> true)
    val pending = initial.update(
      ujson.read("""{"WorkspaceActiveWindowChanged":{"workspace_id":10,"active_window_id":1}}""")
    )
    assertEquals(pending.activeWindow("DP-1"), None)
    val opened =
      pending.update(ujson.Obj("WindowsChanged" -> ujson.Obj("windows" -> ujson.Arr(record(1)))))
    assertEquals(opened.activeWindow("DP-1").map(_.app), Some("termi"))
    val changed =
      opened.update(ujson.Obj("WindowOpenedOrChanged" -> ujson.Obj("window" -> record(2))))
    assertEquals(changed.windows.map(_.focused), Vector(false, true))
    val closed = changed.update(ujson.read("""{"WindowClosed":{"id":1}}"""))
    assertEquals(closed.activeWindow("DP-1"), None)
    assert(closed.occupied(10))
  }

  test("window placement follows snapshots, layout events and floating changes") {
    val snapshot = initial.update(
      ujson.read("""{"WindowsChanged":{"windows":[
      {"id":9,"workspace_id":10,"layout":{"pos_in_scrolling_layout":[1,2],"tile_size":[420.5,360]}},
      {"id":7,"workspace_id":10,"is_floating":true,"layout":{"pos_in_scrolling_layout":null}}]}}""")
    )
    assertEquals(snapshot.windows.head.layout, WindowLayout(Some(1 -> 2), Some(420.5 -> 360.0)))
    assert(snapshot.windows(1).floating)
    val changed = snapshot.update(ujson.read("""{"WindowLayoutsChanged":{"changes":[
      [9,{"pos_in_scrolling_layout":[2,1],"tile_size":[720,360],"window_size":[716,356],
          "tile_pos_in_workspace_view":[-19.5,12]}],
      [7,{"tile_size":[-1,0],"window_size":[0,50],"pos_in_scrolling_layout":null,
          "tile_pos_in_workspace_view":[2]}],
      [99,{}]]}}"""))
    assertEquals(changed.windows(1).layout, WindowLayout())
    val renamed = changed.update(
      ujson.read(
        """{"WindowOpenedOrChanged":{"window":{"id":9,"title":"Notes"}}}"""
      )
    )
    assertEquals(renamed.windows.head.layout.aspect, Some(716.0 / 356))
    assertEquals(renamed.windows.head.layout.tileSize, Some(720.0 -> 360.0))
    assertEquals(renamed.windows.head.layout.position, Some(2 -> 1))
    assertEquals(renamed.windows.head.layout.viewPosition, Some(-19.5 -> 12.0))
    val hidden = renamed.update(ujson.read("""{"WindowLayoutsChanged":{"changes":[
      [9,{"pos_in_scrolling_layout":[2,1],"tile_size":[720,360],"tile_pos_in_workspace_view":null}]
    ]}}"""))
    assertEquals(hidden.windows.head.layout.viewPosition, None)
    assertEquals(renamed.windows.head.workspace, Some(10L))
    val detached = renamed.update(
      ujson.read(
        """{"WindowOpenedOrChanged":{"window":{"id":9,"workspace_id":null,"layout":null}}}"""
      )
    )
    assertEquals(detached.windows.head.workspace, None)
    assertEquals(detached.windows.head.layout, WindowLayout())
  }

  test("focus timestamps survive title changes and update with nanosecond precision") {
    val snapshot = initial.update(ujson.read("""{"WindowsChanged":{"windows":[
      {"id":7,"focus_timestamp":{"secs":12,"nanos":913}},
      {"id":8,"focus_timestamp":null}]}}"""))
    assertEquals(snapshot.windows.map(_.lastFocus), Vector(12000000913L, 0L))
    val title = snapshot.update(
      ujson.read(
        """{"WindowOpenedOrChanged":{"window":{"id":7,"title":"Notes"}}}"""
      )
    )
    val changed = title.update(
      ujson.read(
        """{"WindowFocusTimestampChanged":{"id":8,"focus_timestamp":{"secs":12,"nanos":914}}}"""
      )
    )
    assertEquals(changed.windows.map(_.lastFocus), Vector(12000000913L, 12000000914L))
  }

  test("niri commands encode stable IDs and literal argument vectors") {
    assertEquals(
      Action.FocusWorkspace(17L).request,
      ujson.read("""{"Action":{"FocusWorkspace":{"reference":{"Id":17}}}}"""),
    )
    assertEquals(
      Action.Spawn(List("a", "two words", "$HOME")).request,
      ujson.read("""{"Action":{"Spawn":{"command":["a","two words","$HOME"]}}}"""),
    )
  }

  test("launcher ranks title prefixes above executable matches and respects all words") {
    val editor = Application("a", "Photo Editor", "studio", None)
    val player = Application("b", "Player", "photo-show", None)
    assertEquals(Applications.filter(Vector(player, editor), "PhOtO"), Vector(editor, player))
    assertEquals(Applications.filter(Vector(player, editor), "photo   edit"), Vector(editor))
  }

  test("status sources restrict artwork and handle changing counters") {
    assertEquals(Track.artwork("https://example.test/cover"), None)
    val old = SystemInfo.times("cpu  20 0 0 60 20 0 0 0")
    val current = SystemInfo.times("cpu  30 0 10 120 40 0 0 0")
    assertEquals(current.percent(old), Some(20))
    assertEquals(current.percent(current), None)
    assertEquals(old.percent(current), None)
    val idle = SystemInfo.times("cpu  30 0 10 220 40 0 0 0")
    assertEquals(idle.percent(current), Some(0))
  }

  test("logical CPU counters survive hotplug and match by ID rather than row") {
    val before = SystemInfo.cpuTimes(
      Iterator("cpu  25 0 0 75", "cpu0 5 0 0 45", "cpu2 20 0 0 30", "intr 0")
    )
    val after = SystemInfo.cpuTimes(
      Iterator("cpu  90 0 0 110", "cpu1 10 0 0 40", "cpu2 70 0 0 30", "intr 0")
    )
    assertEquals(after.loads(None), Vector(None, None))
    assertEquals(after.loads(Some(before)), Vector(None, Some(100)))
    assertEquals(after.total.percent(before.total), Some(65))
  }

  test("RAM and swap use available and free KiB independently of field order") {
    val ram = SystemInfo.memory(
      Iterator(
        "MemTotal: 1000 kB",
        "MemFree: 10 kB",
        "Cached: 300 kB",
        "SwapFree: 80 kB",
        "SwapTotal: 512 kB",
        "MemAvailable: 400 kB",
      )
    )
    assertEquals(ram.used, 600L)
    assertEquals(ram.percent, Some(60))
    assertEquals(ram.swapUsed, 432L)
    assertEquals(SystemInfo.memory(Iterator.empty).percent, None)
    assertEquals(SystemInfo.memory(Iterator("SwapTotal: 0 kB")).swapUsed, 0L)
  }

  test("process names can contain spaces and parentheses, RSS uses the system page size") {
    val stat = "55 (hello) \nworld) S 1 2 3 4 5 6 7 8 9 10 23 17 0 0 0 0 0 0 300 99999 80 0"
    assertEquals(Processes.parse(stat, 16), Some(Processes.Task("hello) world", 300, 40, 1280)))
    assertEquals(Processes.parse("12 (partial) S 1", 4), None)
    assertEquals(Processes.parse("bad", 4), None)
  }

  test("top processes use whole-machine CPU and never reuse a departed PID's counters") {
    import Processes.*
    val tasks = (1 to 6).map(i => i -> Task(s"worker$i", i, 100, i * 1024L)).toMap
    val before = Snapshot(3000, tasks)
    val current = tasks.map { (id, task) => id -> task.copy(ticks = 100 + (6 - id) * 10) }
    val after = Snapshot(3500, current.removed(5).updated(6, Task("new", 25, 900, 6000)))
    val top = rank(before, after)
    assertEquals(top.cpu.map(_.name), Vector("worker1", "worker2", "worker3"))
    assertEquals(top.cpu.head.cpu, Some(10d))
    assertEquals(top.memory.map(_.name), Vector("new", "worker4", "worker3"))
    assertEquals(top.memory.head.cpu, None)
    assert(rank(before, before).cpu.isEmpty)
  }

  test("media position advances with playback rate, caps at the end and sleeps when paused") {
    val song =
      Track("Track", "Artist", true, "Music", None, 20000000L, 7500000L, 100000000L, rate = 2d)
    assertEquals(song.elapsed(100000000), 7L)
    assertEquals(song.deadline(7), 350000000L)
    assertEquals(song.elapsed(350000000), 8L)
    assertEquals(song.elapsed(60000000000L), 20L)
    assertEquals(song.deadline(20), Long.MaxValue)
    val paused = song.copy(playing = false)
    assertEquals(paused.elapsed(60000000000L), 7L)
    assertEquals(paused.deadline(7), Long.MaxValue)
    assertEquals(Track.time(3661), "1:01:01")
  }

  test("PipeWire resolves defaults, maps cubic volume and removes unplugged devices") {
    val graph = ujson.read("""[
      {"id":50,"type":"PipeWire:Interface:Metadata","props":{"metadata.name":"default"},
        "metadata":[{"key":"default.audio.sink","value":{"name":"phones"}}]},
      {"id":31,"type":"PipeWire:Interface:Node","info":{
        "props":{"media.class":"Audio/Sink","node.name":"phones","node.description":"Studio"},
        "params":{"Props":[{"mute":true,"channelVolumes":[0.042875,0.042875]}]}}},
      {"id":33,"type":"PipeWire:Interface:Node","info":{"props":{"media.class":"Video/Source"}}}
    ]""")
    val audio = PipeWire.update(Audio(), graph)
    assertEquals(audio.devices.size, 1)
    assertEquals(audio.output, Some(AudioDevice(31, "phones", "Studio", false, 35, true)))
    assertEquals(PipeWire.update(audio, ujson.read("""[{"id":31,"info":null}]""")).output, None)
  }

  test("launcher accepts initials, ordered abbreviations, localized keywords and window classes") {
    val code = Application(
      "code.desktop",
      "Visual Studio Code",
      "code",
      None,
      startupClass = "VSCode",
      keywords = Vector("编辑器"),
    )
    val other = Application("f.desktop", "Firefox", "firefox", None)
    val apps = Vector(code, other)
    assertEquals(Applications.filter(apps, "vsc 编辑"), Vector(code))
    assertEquals(Applications.filter(apps, "ffx"), Vector(other))
    assertEquals(Applications.filter(apps, "xff"), Vector.empty)
    assert(code.matchesWindow("vscode"))
    assert(!other.matchesWindow(""))
  }

  test("the niri process sees programs supplied by the shell wrapper without expanding arguments") {
    val path = sys.env("PATH")
    val command = Niri.resolve(Action.Spawn(List("sh", "a b", "$HOME")), path)
    command match {
      case Action.Spawn(head :: args) =>
        assert(head.startsWith("/") && head.endsWith("/sh"))
        assertEquals(args, List("a b", "$HOME"))
      case _ => fail("expected a resolved command")
    }
    val error = intercept[Niri.ProgramUnavailable] {
      Niri.resolve(Action.Spawn(List("waike-not-installed", "private argument")), path)
    }
    assertEquals(error.program, "waike-not-installed")
    assert(!error.getMessage.contains("private argument"))
  }

  test("system battery excludes peripherals, missing packs and invalid charge data") {
    def pack(level: Int, fields: (String, String)*) =
      (Map(
        "capacity" -> level.toString,
        "status" -> "Discharging",
        "type" -> "Battery",
      ) ++ fields).get
    val skipped = List(pack(95, "scope" -> "Device"), pack(0, "present" -> "0"), pack(110))
    assertEquals(SystemInfo.systemBattery(skipped), None)
    val main = pack(80, "energy_full" -> "60000000")
    val extra = pack(20, "energy_full" -> "30000000")
    assertEquals(
      SystemInfo.systemBattery(main :: extra :: skipped),
      Some(Battery(60, "Discharging")),
    )
    assertEquals(SystemInfo.systemBattery(List(main, pack(20))), Some(Battery(50, "Discharging")))
  }

  test("launcher initials keep whole code points across punctuation and full-width spaces") {
    val entry = Application("music", "🎻 Player..Audio　Tools", "listen", None)
    assertEquals(entry.score(List("🎻pat")), 110)
    val pinned = Application("fixed-app.desktop", "fixed-app", "", None)
    assertEquals(pinned.score(List("fa")), 110)
  }
}
