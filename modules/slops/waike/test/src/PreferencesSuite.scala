package waike.config

import java.nio.file.Path
import munit.FunSuite
import waike.shell.preferences.{Catalog, Edit, Editor, Page}
import waike.{Cli, Operation}

class PreferencesSuite extends FunSuite {
  import Edit.*
  private val file = Path.of("/home/test/.config/waike/config.toml")
  private val left = Fields.output("DP-1")
  private val right = Fields.output("eDP-1")
  private val names = Vector(left.name, right.name)
  private val bar = Bar(wallpaper = Background.Landscape)
  private val second =
    bar.copy(side = Side.Right, wallpaper = Background.Aurora, width = 48, margin = 2)
  private val base = Settings(bar = bar, outputs = Map(right.name -> second))
  private val initial = Preferences.from(base)
  private val opening = Editor.start(initial, left.name)
  private def send(e: Editor, action: Edit, now: Long = 100) = e.update(action, names, now)
  private def load(p: Preferences, cfg: Settings = base) =
    PreferenceStore.decode(file, cfg, PreferenceStore.encode(file, p))

  test("settings can be toggled and each settings page has an offline preview") {
    assertEquals(Cli.parse(List("--toggle", "settings")).operation, Operation.Command("Settings"))
    for (page <- Page.values)
      assertEquals(
        Cli.parse(List("--preview", "test.png", "--panel", "settings", "--page", page.id)).page,
        Some(page),
      )
    intercept[IllegalArgumentException](Cli.parse(List("--preview", "x", "--page", "bar")))
    intercept[IllegalArgumentException](Cli.parse(List("--panel", "settings", "--page", "unknown")))
  }

  test("each GUI setting occurs exactly once in the outline and in bilingual search") {
    val all = Fields.global ++ left.all
    val keys = all.map(_.key)
    val entries = Catalog.search(opening)
    assertEquals(entries.map(_.field.key).sorted, keys.sorted)
    assertEquals(keys.distinct, keys)
    assert(all.forall(f => Catalog.title(f).chinese.nonEmpty && Catalog.title(f).english.nonEmpty))
    def find(t: String) = Catalog.search(opening.copy(filter = t)).map(_.field.key)
    assertEquals(find("bar.width"), Vector("bar.width"))
    assert(find("竖栏 宽度").contains("bar.width"))
    assert(find("motion").contains("theme.motion"))
    assert(find("WIFI").contains("services.network"))
    assert(find("通知屏幕").contains("notifications.output"))
    assertEquals(find("屏显 麦克风").toSet, Set("osd.microphone", "osd.audio_input"))
    assert(find("OSD touchpad").contains("osd.touchpad"))
    assert(find("屏显 勿扰").contains("osd.do_not_disturb"))
    assertEquals(find("OSD brightness").head, "osd.brightness")
    assertEquals(find("屏显 胶囊").head, "osd.gauge_style")
  }

  test("search indexes the destination, distinguishes key queries and keeps each field unique") {
    def search(query: String) = Catalog.search(opening.copy(filter = query))
    def keys(query: String) = search(query).map(_.field.key)
    val tray = search("托盘")
    assertEquals(tray.map(_.id).distinct, tray.map(_.id))
    assertEquals(tray.head.field.key, "modules.tray_apps")
    assert(tray.forall(!_.showKey))
    for (f <- Page.moduleFields(left, Module.Tray)) {
      val row = tray.find(_.field.matches(f)).get
      assertEquals(row.subpage.map(_.chinese), Some("系统托盘"))
      assertEquals(
        send(opening, row.open).pane,
        waike.shell.preferences.Pane.Customize(Module.Tray),
      )
    }
    assertEquals(keys("托盘 数量"), Vector("modules.tray_limit"))
    assertEquals(keys("systray size"), Vector("modules.tray_size"))
    assertEquals(keys("提示来源 麦克风").toSet, Set("osd.microphone", "osd.audio_input"))
    assertEquals(keys("快捷设置 IPv4"), Vector("modules.network_address"))
    assertEquals(keys("转场效果 时长"), Vector("wallpaper.duration_ms"))
    assertEquals(keys("  "), keys(""))
    assertEquals(keys("USER_NOT_A_SETTING"), Vector.empty)
    assertEquals(keys("MODULES.TRAY_SIZE"), Vector("modules.tray_size"))
    assert(search("modules.tray").forall(_.showKey))
    assert(search("托盘 tray_limit").head.showKey)
  }

  test("only selected images enter the playlist, and one undo restores the previous wallpaper") {
    val root = java.nio.file.Files.createTempDirectory("waike-wallpapers")
    val names = Vector("B.jpg", "a.PNG", ".secret.png", "notes.txt")
    try {
      names.foreach(n => java.nio.file.Files.createFile(root.resolve(n)))
      val listing = PictureBrowser.list(root.toString).get
      assertEquals(listing.images.map(_.path.getFileName.toString), Vector("B.jpg", "a.PNG"))
      val page = send(opening, Navigate(Page.Wallpaper))
      val browse = send(page, BrowseFolder(root.toString))
      val chosen = send(
        browse.copy(listing = Some(listing), folderPending = None),
        SelectImages(Vector(listing.images.head)),
      )
      val editor = send(chosen, CommitImages)
      assertEquals(
        left.wallpaperPlaylist.get(editor.values).items,
        Background.scenes :+ listing.images.head,
      )
      assertEquals(right.wallpaperPlaylist.get(editor.values), Playlist.default)
      assertEquals(left.wallpaper.get(editor.values), listing.images.head)
      assertEquals(load(editor.values), editor.values)
      assertEquals(send(editor, Undo).values, initial)
      val cleared = send(editor, Restore(left.wallpaperPlaylist))
      assertEquals(left.wallpaper.get(cleared.values), listing.images.head)
      assertEquals(send(cleared, Restore(left.wallpaper)).values, initial)
      val locked = base.copy(gui = GuiSettings(fixed = Set("wallpaper.playlist")))
      assertEquals(
        load(editor.values, locked),
        left.wallpaper.set(Preferences.from(locked), listing.images.head),
      )
    } finally {
      names.foreach(n => java.nio.file.Files.deleteIfExists(root.resolve(n)))
      java.nio.file.Files.deleteIfExists(root)
    }
  }

  test("reorder, remove playing item, clear and undo are atomic") {
    val page = send(opening, Navigate(Page.Wallpaper))
    val color = Background.Solid(0x103146)
    val added = send(page, Append(Vector(color, color)))
    val list = left.wallpaperPlaylist.get(added.values)
    assertEquals(list.items, Background.scenes :+ color)
    assertEquals(left.wallpaper.get(added.values), color)
    val moved = send(added, MoveTrack(color, 0))
    assertEquals(left.wallpaperPlaylist.get(moved.values).items, color +: Background.scenes)
    val playing = send(moved, PlayPause)
    assert(playing.values.bar(left.name).wallpaperPlaying)
    val removed = send(playing, RemoveTrack(color))
    assertEquals(left.wallpaper.get(removed.values), Background.Landscape)
    val empty = Background.scenes.foldLeft(removed)((e, b) => send(e, RemoveTrack(b)))
    assertEquals(left.wallpaper.get(empty.values), Background.External)
    assert(!empty.values.bar(left.name).wallpaperPlaying)
    assertEquals(send(removed, Undo).values, playing.values)
    assertEquals(load(playing.values), playing.values)
    assertEquals(load(empty.values), empty.values)
  }

  test("all new module, wallpaper and notification overrides round-trip as TOML") {
    val p = left.menuTab.set(
      left.wallpaperTransitions.set(
        left.trayLimit.set(initial, 0),
        Transitions(Set(Transition.Glass, Transition.Zephyr, Transition.Silk)),
      ),
      MenuTab.Tools,
    )
    val overrides =
      Fields.toastPosition.set(Fields.toastSeconds.set(p, 12), ToastPosition.BottomRight)
    val config = Settings.parse(Overrides.toml(overrides))
    assertEquals(config.display(left.name).menuTab, MenuTab.Tools)
    assertEquals(
      config.display(left.name).wallpaperTransitions,
      Transitions(Set(Transition.Glass, Transition.Zephyr, Transition.Silk)),
    )
    assertEquals(config.display(left.name).trayLimit, 0)
    assertEquals(config.services.toastPosition, ToastPosition.BottomRight)
    assertEquals(load(overrides), overrides)
  }

  test("only deviations from the configured defaults are written, by connector and by field") {
    val p = right.side.set(left.margin.set(Fields.radius.set(initial, 7), 20), Side.Left)
    val data = ujson.read(PreferenceStore.encode(file, p))
    assertEquals(data("version").num, 3d)
    assertEquals(data("settings").obj.keys.toSet, Set("theme.radius"))
    assertEquals(data("outputs")(right.name).obj.keys.toSet, Set("bar.side"))
    assertEquals(data("outputs")(left.name)("bar.margin")("base").num, 8d)
    assertEquals(data("outputs")(left.name)("bar.margin")("value").num, 20d)
    assert(!data.obj.contains("commands"))
    assertEquals(load(p), p)
    val reset = p.restore(p.differences(initial))
    assertEquals(reset, initial)
    assert(ujson.read(PreferenceStore.encode(file, reset))("outputs").obj.isEmpty)
  }

  test("a changed TOML field invalidates just the dependent override, preserving unrelated edits") {
    val p = right.width.set(right.margin.set(Fields.motion.set(initial, false), 8), 61)
    val revised = base.copy(
      outputs = Map(right.name -> second.copy(width = 64, showLight = false)),
      commands = base.commands.copy(logout = List("other-logout")),
    )
    val after = load(p, revised)
    assertEquals(after.bar(right.name), revised.display(right.name).copy(margin = 8))
    assert(!after.settings.theme.motion)
    assertEquals(after.settings.commands.logout, List("other-logout"))
    assertEquals(
      after.differences(after.configured).map(_.key),
      Vector("theme.motion", "bar.margin"),
    )
  }

  test("palette collection and selection are independently editable and exported") {
    val first = Scheme("海风", Scheme.Lagoon.colors.copy(accent = waike.graphics.Color.rgb(0x8aecde)))
    val second = Scheme("Summer", Scheme.Linen.colors)
    val p = Fields.scheme.set(Fields.palettes.set(initial, Vector(second, first)), first.id)
    assertEquals(load(p), p)
    assertEquals(Settings.parse(Overrides.toml(p)).theme, p.settings.theme)
    val switched = Fields.scheme.set(p, "dracula")
    assertEquals(load(switched).settings.theme.palettes, Vector(second, first))
    assertEquals(Fields.scheme.set(switched, first.id), p)
    assertEquals(Fields.scheme.set(p, "missing"), p)
    val review = Editor.start(p, left.name, Page.Review)
    assertEquals(send(send(review, RequestReset), ResetAll).values, initial)
    val changed = base.copy(theme = Theme(preset = "dawn"))
    assertEquals(load(p, changed).settings.theme.preset, "dawn")
    val data = ujson.read(PreferenceStore.encode(file, p))
    data("settings")("theme.palettes")("value")(first.id)("base") = "broken"
    assertEquals(PreferenceStore.decode(file, base, ujson.write(data)), initial)
  }

  test("fixed sections override saved values, reject stale edits and keep siblings editable") {
    val p = left.side.set(
      left.width.set(Fields.scheme.set(Fields.motion.set(initial, false), "plum"), 73),
      Side.Right,
    )
    val gui = Settings
      .parse("""[gui]
      |fixed = ["theme", "bar.side"]
      |""".stripMargin)
      .gui
    val restored = load(p, base.copy(gui = gui))
    assertEquals(restored.settings.theme, base.theme)
    assertEquals(restored.bar(left.name), bar.copy(width = 73))
    assertEquals(left.side.set(restored, Side.Right), restored)
    assertEquals(Fields.radius.set(restored, 5), restored)
    intercept[IllegalArgumentException](Settings.parse("[gui]\nfixed=['bar.wdith']"))
  }

  test("a session-only profile ignores overrides saved in persistent mode") {
    val p = Fields.scheme.set(left.width.set(initial, 61), "dawn")
    val cfg = base.copy(gui = GuiSettings(remember = false))
    assertEquals(load(p, cfg), Preferences.from(cfg))
    val on = Fields.remember.set(Preferences.from(cfg), true)
    assertEquals(load(on, cfg), on)
    assertEquals(load(p), p)
  }

  test("turning auto-save back off in a session-only profile preserves the frozen snapshot") {
    val cfg = base.copy(gui = GuiSettings(remember = false))
    val on = Fields.remember.set(Preferences.from(cfg), true)
    val off = Fields.remember.set(left.width.set(on, 61), false)
    val data = ujson.read(PreferenceStore.encode(file, off))
    assertEquals(data("settings").obj.size, 0)
    assertEquals(load(off, cfg), off)
    assertEquals(load(off, cfg.copy(bar = bar.copy(width = 70))).bar(left.name).width, 70)
    val legacy = Fields.remember.set(left.width.set(initial, 61), false)
    assertEquals(load(legacy, cfg), Preferences.from(cfg))
  }

  test(
    "reload keeps only temporary fields with the same TOML baseline, including pins and resets"
  ) {
    val saved = Fields.remember.set(left.side.set(initial, Side.Right), false)
    val temp = left.width.pin(left.margin.set(left.side.reset(saved), 12))
    val file = base.copy(bar = bar.copy(margin = 4))
    val loaded = load(saved, file).copy(declared = Set("bar.margin"))
    val kept = temp.reapplySession(saved, loaded)
    assertEquals(kept, left.width.pin(left.side.reset(loaded)))
    assertEquals(left.margin.get(kept), 4)
    assert(left.side.inherited(kept))
    assert(!left.width.inherited(kept))
    assertEquals(kept.reapplySession(loaded, loaded), kept)
    assertEquals(load(saved, file).bar(left.name).side, Side.Right)
  }

  test("temporary overrides respect changes of default, inheritance and locks on reload") {
    val cfg = base.copy(gui = GuiSettings(remember = false))
    val saved = Preferences.from(cfg)
    val temp = left.width.set(left.margin.set(right.width.inherit(saved), 12), 60)
    val changed = cfg.copy(
      bar = bar.copy(margin = 4),
      gui = cfg.gui.copy(outputs = Map(left.name -> Set("bar.width"))),
    )
    val loaded = Preferences.from(changed)
    assertEquals(temp.reapplySession(saved, loaded), right.width.inherit(loaded))
    val pinned = cfg.copy(
      outputs = cfg.outputs.updated(left.name, bar),
      profileKeys = Map(left.name -> Set("bar.width")),
    )
    val explicit = Preferences.from(pinned)
    assertEquals(temp.reapplySession(saved, explicit).bar(left.name).width, bar.width)
    assertEquals(temp.reapplySession(saved, saved), temp)
  }

  test("temporary lock rules suppress loaded overrides but cannot replace changed file rules") {
    val saved = Fields.remember.set(left.width.set(initial, 60), false)
    val temp = Fields.fixed.set(saved, Set("bar.width")).enforceLocks
    assertEquals(temp.reapplySession(saved, load(saved)), temp)
    val locked = load(saved, base.copy(gui = GuiSettings(fixed = Set("bar.side"))))
    val next = temp.reapplySession(saved, locked)
    assertEquals(next.settings.gui.fixed, Set("bar.side"))
    assertEquals(next.bar(left.name).width, bar.width)
  }

  test("profiles are independent even across symlink targets and normalized relative names") {
    val p = left.width.set(initial, 60)
    val other = file.resolveSibling("profile.toml")
    assertEquals(
      PreferenceStore.location(file),
      PreferenceStore.location(file.resolveSibling("./config.toml")),
    )
    assertNotEquals(PreferenceStore.location(file), PreferenceStore.location(other))
    assertEquals(PreferenceStore.decode(other, base, PreferenceStore.encode(file, p)), initial)
  }

  test(
    "invalid command and wallpaper entries and out-of-range values are isolated"
  ) {
    val p =
      Fields.refresh.set(Fields.language.set(left.width.set(initial, 70), Language.Chinese), 12)
    val json = ujson.read(PreferenceStore.encode(file, p))
    json("settings")("general.refresh_seconds")("value") = 1.5
    json("settings")("commands.logout") = ujson.Str("wrong")
    json("outputs")(left.name)("wallpaper.source") =
      ujson.Obj("base" -> "landscape", "value" -> "invalid")
    json("outputs")(left.name)("bar.width")("value") = 9999
    val restored = PreferenceStore.decode(file, base, ujson.write(json))
    assertEquals(restored, Fields.language.set(initial, Language.Chinese))
    json("version") = 999
    assertEquals(PreferenceStore.decode(file, base, ujson.write(json)), initial)
  }

  test("module assignments are distinct, ordered and one atomic preference") {
    val m = Module.Clock
    val groups = Groups.of(bar)
    val changed = groups.place(m, Group.Start, 1)
    assertEquals(changed.start(1), m)
    assert(!changed.center.contains(m))
    assertEquals(changed.shift(m, 1).start(2), m)
    assertEquals(groups.shift(m, -1), groups)
    assertEquals(changed.all.distinct, changed.all)
    val single = Groups(Vector(m), Vector.empty, Vector.empty)
    assertEquals(single.remove(m), single)
    val p = left.groups.set(initial, changed)
    assertEquals(load(p), p)
    assertEquals(left.groups.set(p, changed.copy(center = Vector(m))), p)
    val cfg = base.copy(bar = bar.copy(start = Vector(Module.Launcher)))
    assertEquals(load(p, cfg), Preferences.from(cfg))
  }

  test("displays share one history, undo and redo restore exactly one completed gesture") {
    val first = send(opening, Adjust(left.margin, 13))
    val second = send(first, Adjust(left.margin, 16), 200L)
    val third = send(second, Adjust(left.margin, 24), 300L)
    assertEquals(third.undo, List(initial))
    val rightEditor = send(send(third, Navigate(Page.Bar)), Screen(right.name))
    val fourth = send(rightEditor, Adjust(right.width, 64))
    val one = send(fourth, Undo)
    assertEquals(one.values, third.values)
    assertEquals(one.output, right.name)
    assertEquals(send(one, Redo).values, fourth.values)
    assert(send(one, Undo).overrides.isEmpty)
    assert(send(one, Change(Fields.motion, false)).redo.isEmpty)
    val spaced = send(third, Adjust(left.margin, 27), 1000000000L)
    assertEquals(send(spaced, Undo).values, third.values)
    val backToStart = send(first, Adjust(left.margin, 8))
    val again = send(backToStart, Adjust(left.margin, 20))
    assertEquals(send(again, Undo).values, initial)
  }

  test(
    "copy layout only touches connected displays and excludes wallpaper, modules and visibility"
  ) {
    val hidden = right.enabled.set(initial, false)
    val start = Editor.start(hidden, left.name, Page.Bar)
    val next = send(start, CopyToOthers)
    assertEquals(
      next.values.bar(right.name),
      bar.copy(wallpaper = second.wallpaper, enabled = false),
    )
    assertEquals(send(next, Undo).values, hidden)
    assertEquals(start.update(CopyToOthers, Vector(left.name), 0L), start)
    val grouped = send(
      send(start, Navigate(Page.Modules)),
      Change(left.groups, Groups.of(bar).place(Module.Clock, Group.End)),
    )
    val copied = send(grouped, CopyToOthers)
    assertEquals(right.groups.get(copied.values), left.groups.get(copied.values))
    assertEquals(copied.values.bar(right.name).side, Side.Right)
  }

  test("hidden and offline displays remain selectable") {
    val hidden = send(opening, Change(left.enabled, false))
    assert(!left.enabled.get(hidden.values))
    assert(!right.enabled.get(send(hidden, Change(right.enabled, false)).values))
    assert(hidden.names(Vector(left.name)).contains(right.name))
    assert(hidden.names(Vector(right.name)).contains(left.name))
    assertEquals(send(hidden, Restore(left.enabled)).values, initial)
  }

  test("page reset has narrow scope, a global reset remains undoable") {
    val e = send(send(opening, Change(Fields.radius, 10)), Change(right.margin, 12))
    val ready = send(e, PageReset)
    assertEquals(ready.values, right.margin.set(initial, 12))
    val review = send(ready, Section(Page.Review))
    assertEquals(send(review, ResetAll).values, ready.values)
    val clear = send(send(review, RequestReset), ResetAll)
    assertEquals(clear.values, initial)
    assertEquals(send(clear, Undo).values, ready.values)
  }

  test("undo after hot-unplug can return to a hidden rail") {
    val hidden = send(opening, Change(left.enabled, false))
    val visible = send(hidden, Change(left.enabled, true))
    assertEquals(visible.update(Undo, Vector(left.name), 0).values, hidden.values)
    assertEquals(send(visible, Undo).values, hidden.values)
  }

  test("empty module sets are invalid even on a hidden display") {
    val hidden = right.enabled.set(initial, false)
    assertEquals(right.groups.set(hidden, Groups(Vector.empty, Vector.empty, Vector.empty)), hidden)
  }

  test("one malformed wallpaper leaves the other display, palette and valid preferences intact") {
    val p = Fields.scheme.set(
      left.wallpaper.set(Fields.refresh.set(initial, 41), Background.Dunes),
      "fjord",
    )
    val saved = ujson.read(PreferenceStore.encode(file, p))
    saved("outputs")(right.name) = ujson.Str("damaged")
    saved("outputs")("HDMI-A-1") = ujson.Obj("default" -> "landscape", "source" -> "landscape")
    assertEquals(PreferenceStore.decode(file, base, ujson.write(saved)), p)
    saved("settings").obj.remove("theme.preset")
    assertEquals(PreferenceStore.decode(file, base, ujson.write(saved)), Fields.scheme.reset(p))
  }

  test("every editable value round-trips together and rejects changes under a section lock") {
    val edits = Vector[Preferences => Preferences](
      Fields.palettes.set(_, Vector(Scheme("Night", Scheme.Plum.colors))),
      Fields.font.set(_, "Noto Sans"),
      Fields.mono.set(_, "Iosevka"),
      Fields.iconTheme.set(_, "Papirus"),
      Fields.shortcuts.set(
        _,
        Vector(Shortcut("项目", List("open", "two words", ""), "说明", "files", Vector("a,b", "中文"))),
      ),
      Fields.language.set(_, Language.Chinese),
      Fields.motion.set(_, false),
      Fields.radius.set(_, 0),
      Fields.opacity.set(_, 40),
      Fields.scheme.set(_, "plum"),
      Fields.notifications.set(_, false),
      Fields.notificationOutput.set(_, left.name),
      Fields.toastEnabled.set(_, false),
      Fields.notificationSound.set(_, false),
      Fields.mutedApps.set(_, Vector("Calendar", "org.example.Reader")),
      Fields.toastBody.set(_, false),
      Fields.toastLimit.set(_, 2),
      Fields.notificationRules.set(
        _,
        Vector(
          NotificationRule(
            "org.example.Chat",
            Delivery.Priority,
            preview = false,
            seconds = 9,
            category = "im.received",
            urgency = Some(Urgency.Normal),
            sound = false,
          ),
          NotificationRule("Files", Delivery.Quiet, archive = false),
        ),
      ),
      Fields.toastSeconds.set(_, 12),
      Fields.toastCountdown.set(_, false),
      Fields.toastPosition.set(_, ToastPosition.TopRight),
      Fields.historyLimit.set(_, 20),
      Fields.osd.set(_, false),
      Fields.osdSpeaker.set(_, false),
      Fields.osdMicrophone.set(_, false),
      Fields.osdAudioOutput.set(_, false),
      Fields.osdAudioInput.set(_, false),
      Fields.osdKeyboardBacklight.set(_, false),
      Fields.osdTouchpad.set(_, false),
      Fields.osdDoNotDisturb.set(_, false),
      Fields.osdBrightness.set(_, false),
      Fields.osdKeyboardLayout.set(_, false),
      Fields.osdInputMethod.set(_, false),
      Fields.osdOutput.set(_, right.name),
      Fields.osdPosition.set(_, OsdPosition.Center),
      Fields.osdMargin.set(_, 0),
      Fields.osdGaugeStyle.set(_, GaugeStyle.Capsule),
      Fields.osdWidth.set(_, 420),
      Fields.osdDurationMs.set(_, 800),
      Fields.osdPercentage.set(_, false),
      Fields.tray.set(_, false),
      Fields.audio.set(_, false),
      Fields.brightness.set(_, false),
      Fields.network.set(_, false),
      Fields.media.set(_, false),
      Fields.idleLock.set(_, 0),
      Fields.idleOff.set(_, 7201),
      Fields.idleSuspend.set(_, 359999),
      Fields.lockBeforeSleep.set(_, false),
      Fields.refresh.set(_, 120),
      Fields.favorites.set(_, Vector("a.desktop", "常用应用.desktop")),
      Fields.trayApps.set(_, TrayApps(Vector("org.chat", "输入法"), Vector("sync"))),
      left.enabled.set(_, false),
      left.side.set(_, Side.Right),
      left.width.set(_, 44),
      left.margin.set(_, 40),
      left.reserve.set(_, false),
      left.workspace.set(_, WorkspaceStyle.Dots),
      left.empty.set(_, false),
      left.previews.set(_, false),
      left.date.set(_, ClockDate.MonthDay),
      left.battery.set(_, true),
      left.light.set(_, false),
      left.menuTab.set(_, MenuTab.Tools),
      left.windowIcon.set(_, true),
      left.clock12H.set(_, true),
      left.mediaCover.set(_, false),
      left.statsNumbers.set(_, true),
      left.trayLimit.set(_, 0),
      left.traySize.set(_, 22),
      left.unreadCount.set(_, true),
      left.showNetwork.set(_, false),
      left.networkAddress.set(_, true),
      left.showVolume.set(_, false),
      left.wallpaperPlaylist.set(
        _,
        Playlist(
          Vector(
            Background.Solid(0x012afc),
            Background.Dunes,
            Background.Image(Path.of("/home/test/夜.jpg")),
          )
        ),
      ),
      left.wallpaperPlaying.set(_, true),
      left.wallpaperOrder.set(_, PlayOrder.PingPong),
      left.wallpaperDuration.set(_, 1800),
      left.wallpaperMinutes.set(_, 20),
      left.wallpaperTransitions
        .set(_, Transitions(Set(Transition.Glass, Transition.Zephyr, Transition.Silk))),
      left.groups.set(_, Groups.of(bar).place(Module.Workspaces, Group.Center)),
      left.wallpaper.set(_, Background.Dunes),
    )
    def edit(p: Preferences) =
      (edits ++ Fields.commands.map(f => (q: Preferences) => f.set(q, List("custom", "a b", ""))))
        .foldLeft(p)((x, f) => f(x))
    val all = edit(Preferences.from(Settings()))
    val snippet = Overrides.toml(all)
    val restored = Settings.parse(snippet)
    assertEquals(restored, all.settings)
    val complete = edit(initial)
    assertEquals(
      complete.differences(initial).map(_.key),
      (Fields.global.filterNot(Fields.policy.contains) ++ left.all).map(_.key),
    )
    assertEquals(load(complete), complete)
    assertEquals(complete.restore(complete.differences(initial)), initial)
    val cfg =
      base.copy(gui = GuiSettings(fixed = Fields.lockable))
    val locked = Preferences.from(cfg)
    assertEquals(edit(locked), locked)
    assertEquals(load(complete, cfg), locked)
  }

  test("file declarations survive when a value equals the built-in or display default") {
    val p = ConfigFile.parse(s"""[bar]
width = ${bar.width}
[outputs.DP-1.bar]
width = ${bar.width}
margin = 7
""")
    assertEquals(p.declared, Set("bar.width"))
    assertEquals(p.configured.declared, p.declared)
    assert(!left.width.inherited(p))
    assert(right.width.inherited(p))
    assert(p.differences(p.configured).isEmpty)
  }

  test("editing back to an equal default keeps a display independent across save and undo") {
    val changed = left.width.set(initial, 71)
    val same = left.width.set(changed, bar.width)
    assert(!left.width.inherited(same))
    assertEquals(load(same), same)
    val revised = base.copy(bar = bar.copy(width = 64))
    assertEquals(load(same, revised), Preferences.from(revised))
    val declared = Settings.parse("[outputs.DP-1.bar]\nwidth=64")
    assertEquals(load(same, declared), Preferences.from(declared))
    assertEquals(Fields.defaults.width.set(same, 56).bar(left.name).width, bar.width)
    assertEquals(left.width.inherit(same), initial)
    val editor = send(opening, Inherit(left.width, false))
    assertEquals(editor.values, same)
    assertEquals(send(editor, Undo).values, initial)
    assertEquals(send(send(editor, Undo), Redo).values, same)
  }

  test("default edits propagate only to inherited values, including offline connectors") {
    val cfg = Settings.parse("[outputs.\"Studio.2\".bar]\nwidth=52\nside='right'")
    val start = Preferences.from(cfg)
    val studio = Fields.output("Studio.2")
    val p = Fields.defaults.margin.set(Fields.defaults.width.set(start, 64), 18)
    assertEquals(p.bar("new").width, 64)
    assertEquals(p.bar(studio.name).width, 52)
    assertEquals(p.bar(studio.name).margin, 18)
    assertEquals(p.differences(start).map(_.key), Vector("bar.width", "bar.margin"))
    val inherit = studio.width.inherit(p)
    assertEquals(inherit.bar(studio.name).width, 64)
    assertEquals(load(inherit, cfg), inherit)
    assertEquals(studio.width.reset(inherit), p)
    val pin = left.margin.pin(inherit)
    assertEquals(load(pin, cfg), pin)
    val q = Fields.defaults.margin.set(pin, 22)
    assertEquals(q.bar(left.name).margin, 18)
    assertEquals(q.bar(studio.name).margin, 22)
    assertEquals(Settings.parse(Overrides.toml(q, full = true)), q.settings)
  }

  test("removing the last pinned value survives reload, export and a new TOML baseline") {
    val cfg = Settings.parse("[outputs.DP-1.bar]\nwidth=52")
    val original = Preferences.from(cfg)
    val following = left.width.inherit(original)
    assert(following.settings.outputs.isEmpty)
    assertEquals(following.differences(original).map(_.key), Vector("bar.width"))
    assertEquals(load(following, cfg), following)
    assertEquals(Settings.parse(Overrides.toml(following, full = true)), following.settings)
    assertEquals(left.width.reset(following), original)
    val pin = left.width.set(Preferences.from(Settings()), 61)
    assertEquals(load(pin, cfg), original)
  }

  test("resetting a deleted preset brings back only the missing configured palette") {
    val cfg = Settings.parse("""[theme]
      |preset = "coast"
      |[theme.palettes.coast]
      |preset = "lagoon"
      |[theme.palettes.sky]
      |preset = "dawn"
      |""".stripMargin)
    val extra = Scheme("other", Scheme.Linen.colors)
    val removed = Fields.palettes.set(Preferences.from(cfg), Vector(extra))
    assertEquals(removed.settings.theme.preset, "midnight")
    val restored = Fields.scheme.reset(removed)
    assertEquals(restored.settings.theme.selected, cfg.theme.selected)
    assertEquals(restored.settings.theme.palettes.map(_.id), Vector("coast", "other"))
    assertEquals(load(restored, cfg), restored)
    val locked = cfg.copy(gui = GuiSettings(fixed = Set("theme.preset")))
    assertEquals(load(removed, locked), Preferences.from(locked))
  }

  test("full TOML exports multi-line arrays, literal arguments, rules and quoted connector locks") {
    val command = List("open", "a b", "", "含空格 和 \"引号\"", "c:\\logs", "长" * 120)
    val shortcuts = Vector(Shortcut("One", command), Shortcut("Two", command.reverse))
    val rules = Vector(NotificationRule("Chat", category = "update"), NotificationRule("Chat"))
    val p = Fields.fixedOutputs.set(
      Fields.shortcuts
        .set(Fields.notificationRules.set(Preferences.from(Settings()), rules), shortcuts),
      Map("Desk.2" -> Set("wallpaper.source", "bar")),
    )
    val text = Overrides.toml(p, full = true)
    assert(text.contains("[[launcher.shortcuts]]") && text.contains("[[notifications.rules]]"))
    assertEquals(Settings.parse(text), p.settings)
  }

  test("retired app commands and locks are ignored without creating shortcuts") {
    val cfg = ConfigFile.parse("""[commands]
terminal = ["foot"]
files = ["xdg-open", "~"]
logout = ["quit"]
[gui]
fixed = ["commands.files", "commands.terminal", "commands.logout"]
""")
    assertEquals(cfg.settings.commands.logout, List("quit"))
    assertEquals(cfg.settings.gui.fixed, Set("commands.logout"))
    assertEquals(cfg.settings.shortcuts, Vector.empty)
    val exported = Overrides.toml(cfg, full = true)
    assert(!exported.contains("terminal") && !exported.contains("files ="))

    val updated = Fields.shortcuts.set(initial, Vector(Shortcut("Shell", List("my-shell"))))
    val json = ujson.read(PreferenceStore.encode(file, updated))
    for (key <- List("commands.terminal", "commands.files"))
      json("settings")(key) = ujson.Obj("base" -> ujson.Arr(), "value" -> ujson.Arr("old"))
    assertEquals(PreferenceStore.decode(file, base, ujson.write(json)), updated)
  }

  test("old focus settings are ignored and no longer exported") {
    val cfg = ConfigFile.parse("[general]\nfocus_minutes = 25\nrefresh_seconds = 9\n")
    assertEquals(cfg.settings.services.refresh, 9)
    assert(!Overrides.toml(cfg, full = true).contains("focus_minutes"))
  }

  test("the retired session shortcut is ignored in defaults, display profiles and locks") {
    val cfg = ConfigFile.parse("""[modules]
session_overview = true
[outputs.DP-1.modules]
session_overview = false
show_volume = false
[gui]
fixed = ["modules.session_overview", "modules.show_volume"]
""")
    assert(!cfg.bar("DP-1").showVolume)
    assertEquals(cfg.settings.gui.fixed, Set("modules.show_volume"))
    assert(!Overrides.toml(cfg, full = true).contains("session_overview"))
  }

  test("retired modules do not invalidate a saved bar order against its previous baseline") {
    val updated = left.groups.set(initial, Groups.of(bar).place(Module.Clock, Group.Start))
    val data = ujson.read(PreferenceStore.encode(file, updated))
    val groups = data("outputs")(left.name)("bar.modules")
    groups("base")("center").arr += ujson.Str("dock")
    groups("value")("end").arr += ujson.Str("dock")
    assertEquals(PreferenceStore.decode(file, base, ujson.write(data)), updated)
  }

  test("exact setting names win over module and section keyword matches") {
    def first(text: String) = Catalog.search(opening.copy(filter = text)).head.field.key
    assertEquals(first("Notifications"), "notifications.enabled")
    assertEquals(first("系统托盘"), "services.tray")
    assertEquals(first("常驻图标上限"), "modules.tray_limit")
    assertEquals(first("托盘应用"), "modules.tray_apps")
  }

  test("tray rules are global, disjoint and revert together without affecting display limits") {
    val config = Settings.parse("""[modules.tray_apps]
      |priority=["Fcitx5", "Chat"]
      |[outputs.DP-1.modules]
      |tray_limit=1
      |""".stripMargin)
    val before = Preferences.from(config)
    val apps = config.trayApps.hide("Chat")
    assertEquals(apps, TrayApps(Vector("Fcitx5"), Vector("Chat")))
    val after = Fields.trayApps.set(before, apps)
    assertEquals(load(after, config), after)
    assertEquals(Fields.trayApps.reset(after), before)
    assertEquals(Settings.parse(Overrides.toml(after, full = true)).trayApps, apps)
    assertEquals(after.bar("DP-1").trayLimit, 1)
    for (
      bad <- Vector(
        """[modules.tray_apps]
        |priority=["Chat"]
        |hidden=["Chat"]""".stripMargin,
        """[modules.tray_apps]
        |priority=["Chat", "Chat"]""".stripMargin,
        """[modules.tray_apps]
        |hidden=[" "]""".stripMargin,
        """[modules.tray_apps]
        |unknown=[]""".stripMargin,
        """[outputs.DP-1.modules]
        |tray_apps={hidden=["Chat"]}""".stripMargin,
      )
    ) intercept[IllegalArgumentException](Settings.parse(bad))
  }

  test("per-connector locks intersect global locks during editing, copying and restoring state") {
    val gui = Settings
      .parse("""[gui]
      |fixed = ["bar.margin"]
      |[gui.outputs]
      |eDP-1 = ["bar.width", "wallpaper.source"]
      |"HDMI.1" = ["bar"]
      |""".stripMargin)
      .gui
    val cfg = base.copy(gui = gui)
    val saved = left.width.set(
      left.wallpaper.set(
        right.wallpaper
          .set(right.width.set(right.margin.set(initial, 20), 66), Background.Landscape),
        Background.Aurora,
      ),
      72,
    )
    val p = load(saved, cfg)
    assertEquals(p.bar(right.name), second)
    assertEquals(right.wallpaper.get(p), Background.Aurora)
    assertEquals(left.wallpaper.get(p), Background.Aurora)
    assertEquals(left.width.get(p), 72)
    assertEquals(right.wallpaper.set(p, Background.Dunes), p)
    assert(Fields.output("HDMI.1").groups.locked(p))
    val copied = send(Editor.start(p, left.name, Page.Bar), CopyToOthers)
    assertEquals(copied.values.bar(right.name), second.copy(side = Side.Left))
    assert(copied.names(names).contains("HDMI.1"))
    intercept[IllegalArgumentException](Settings.parse("[gui.outputs]\neDP-1=['services.media']"))
    intercept[IllegalArgumentException](Settings.parse("[gui.outputs]\neDP-1=['bar.sdie']"))
  }

  test("review names an app moved within the pinned list without unrelated index shifts") {
    val old = Vector("a", "b", "c", "d")
    def summary(next: String*) =
      Catalog
        .listChanges(old, next.toVector)(_.toUpperCase(java.util.Locale.ROOT))
        .mkString("   ·   ")
    assertEquals(summary("b", "c", "a", "d"), "A  1 → 3")
    assertEquals(summary("d", "a", "b", "c"), "D  4 → 1")
    assertEquals(summary("a", "b", "c", "d"), "")
    assertEquals(summary("e", "a", "b", "d"), "+ E   ·   − C")
  }

  test("duplicate rules are counted separately when expanding changes") {
    val rule = NotificationRule("Messages", delivery = Delivery.Quiet)
    val both = Vector(rule, rule)
    assertEquals(Catalog.listChanges(both, Vector(rule))(_.app), Vector("− Messages"))
    assertEquals(Catalog.listChanges(Vector(rule), both)(_.app), Vector("+ Messages"))
  }

  test("TOML snippets are minimal, stable, escaped and independent of read-only baselines") {
    val cfg = base.copy(
      commands = Commands(logout = List("do-not-copy")),
      shortcuts = Vector(Shortcut("personal", List("private-command"))),
      gui = GuiSettings(fixed = Set("services", "bar.side")),
    )
    val name = "meeting.2 \"north\""
    val ids = Vector("普通.desktop", "workspace\\\".desktop", "🎻.desktop")
    val out = Fields.output(name)
    val defaults = Preferences.from(cfg)
    assertEquals(Overrides.toml(defaults), "")
    val pins = Fields.favorites.set(defaults, ids)
    val changed = Fields.language.set(out.width.set(pins, 68), Language.English)
    val snippet = Overrides.toml(changed)
    assertEquals(Overrides.toml(load(changed, cfg)), snippet)
    val parsed = Settings.parse(snippet)
    assertEquals(parsed.favorites, ids)
    assertEquals(parsed.language, Language.English)
    assertEquals(parsed.outputs.keySet, Set(name))
    assertEquals(parsed.display(name).width, 68)
    assert(
      !snippet.contains("command") && !snippet.contains("private") && !snippet.contains("services")
    )
    assert(!snippet.contains("wallpaper") && !snippet.contains("do-not-copy"))
    assertEquals(Overrides.toml(Fields.favorites.reset(pins)), "")
  }
}
