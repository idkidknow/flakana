package waike.shell

import munit.FunSuite
import waike.config.*
import waike.graphics.*
import waike.desktop.bus.{BusEvent, Notice, TrayItem}
import waike.shell.preferences.{Edit, Editor, Page, Pane, RuleList, SettingsPanel}
import waike.ui.{Key, PointerButton}

class SettingsUISuite extends FunSuite {
  private val left = "DP-1"
  private val right = "eDP-1"
  private val base = Settings(outputs = Map(right -> Bar(side = Side.Right, width = 47)))
  private val full = Size(1440, 900)
  private object Fixed extends Metrics {
    def width(text: String, font: Font): Float =
      text.codePointCount(0, text.length) * font.size * .6f
  }

  private class Harness(
      size: Size = full,
      cfg: Settings = base,
      declared: Set[String] = Set.empty,
  ) {
    val screen = new Screen(left, cfg.display(left), cfg.theme, Fixed)
    val sheet = screen.sheet
    var time = 0L
    var state = Preview.sample(cfg, left, None).copy(declared = declared)
    var effects = List.empty[Effect]
    def editor: Editor = state.editor.get
    def layout(): Unit = screen.update(state, size, size, Size(376, 100), time)
    def emit(action: Message): Unit = {
      time += 16000000L
      val result = Controller.update(state, left, action, time)
      effects = result.effects
      state = result.model
      layout()
    }
    def edit(action: Edit): Unit = emit(Message.Configure(action))
    def bounds(id: String) = sheet.bounds(id).getOrElse(fail("missing control " + id))
    def click(id: String, button: PointerButton = PointerButton.Primary): Unit = {
      val r = bounds(id)
      assert(r.w > 0 && r.h > 0, s"empty $id at $r")
      sheet.move(Point(r.cx, r.cy))
      sheet.press(button).foreach(emit)
      sheet.release(button).foreach(emit)
    }
    def drag(from: String, to: String): Unit = {
      val src = bounds(from)
      val dst = bounds(to)
      sheet.move(Point(src.cx, src.cy))
      sheet.press(PointerButton.Primary).foreach(emit)
      sheet.move(Point(dst.cx, dst.bottom - 6)).foreach(emit)
      assert(sheet.reordering)
      sheet.release(PointerButton.Primary).foreach(emit)
    }
    def key(k: Key): Unit =
      SettingsPanel
        .key(editor, k, sheet.editing, sheet.focused)
        .map(Message.Configure.apply)
        .orElse(sheet.key(k))
        .foreach(emit)
    def find(text: String): Unit = {
      key(Key.Find)
      assertEquals(sheet.focused, Some("settings-filter"))
      key(Key.Text(text))
      assertEquals(editor.filter, text)
      key(Key.Enter)
    }
    emit(Message.Toggle(Panel.Settings))
  }

  test(
    "diagnostics runs on demand, copies the whole report and returns to a fresh check after editing"
  ) {
    import Doctor.{Check, Report, Status}
    import waike.shell.preferences.CopyTarget
    val report = Report(
      Vector(
        Check(Status.Warning, "Sign out", "Program unavailable", Some(Fields.logout)),
        Check(Status.Disabled, "Audio", "Off", Some(Fields.audio)),
        Check(Status.Skipped, "Backlight", "No device"),
      ) ++ Vector.fill(15)(Check(Status.Ok, "Fonts", "Available"))
    )
    for (size <- List(full, Size(430, 600))) {
      val h = new Harness(size)
      h.edit(Edit.Section(Page.Services))
      assertEquals(h.effects, Nil)
      h.click("diagnostics")
      val token = h.editor.diagnosis.pending.get
      assertEquals(h.effects, List(Effect.Diagnose(token)))
      h.edit(Edit.Diagnose)
      assertEquals(h.effects, Nil)
      def complete(id: Long): Unit = {
        h.state = h.state.withEditor(h.editor.diagnosed(id, Some(report)))
        h.layout()
      }
      complete(token)
      h.bounds("checks-WARN-0")
      for (id <- List("OK", "OFF", "N/A"))
        assert(h.sheet.bounds("checks-" + id + "-0").isEmpty)
      h.key(Key.Copy)
      assertEquals(h.effects, List(Effect.CopyText(CopyTarget.Report, report.text)))
      val refresh = h.bounds("check-again")
      h.click("checks-OK")
      assertEquals(h.bounds("check-again"), refresh)
      h.bounds("checks-OK-0")
      h.click("checks-WARN-0")
      assert(h.editor.isPage(Page.Actions))
      assertEquals(h.sheet.focused, Some("edit-commands.logout"))
      h.key(Key.AltLeft)
      assertEquals(h.editor.pane, Pane.Diagnostics)
      assertEquals(h.effects, Nil)
      h.bounds("checks-OK-0")
      h.click("checks-WARN-0")
      h.edit(Edit.Change(Fields.logout, List("custom-logout")))
      h.key(Key.AltLeft)
      val again = h.editor.diagnosis.pending.get
      assertEquals(h.effects, List(Effect.Diagnose(again)))
      complete(token)
      assert(h.editor.report.isEmpty)
      complete(again)
      h.click("check-again")
      assert(h.editor.diagnosis.pending.nonEmpty)
      h.key(Key.AltLeft)
      assert(h.editor.isPage(Page.Services))
    }
  }

  test("service tabs keep their own reset scope and route settings search to the right controls") {
    val h = new Harness()
    h.click("page-services")
    assert(h.sheet.bounds("notifications-settings").isEmpty)
    h.click("edit-services.media")
    h.click("services-tab-Idle")
    assert(h.editor.showingIdle)
    assert(h.sheet.bounds("diagnostics").isEmpty)
    h.click("edit-idle.lock_seconds")
    h.sheet.reveal("idle-option-900")
    h.click("idle-option-900")
    assertEquals(h.state.settings.services.idle.lockSeconds, 900)
    h.click("reset-page")
    assertEquals(h.state.settings.services.idle.lockSeconds, 300)
    assert(!h.state.settings.services.media)
    h.key(Key.Undo)
    h.click("services-tab-Integrations")
    h.click("reset-page")
    assert(h.state.settings.services.media)
    assertEquals(h.state.settings.services.idle.lockSeconds, 900)
    h.find("idle.lock_before_sleep")
    assert(h.editor.showingIdle)
    assertEquals(h.sheet.focused, Some("edit-idle.lock_before_sleep"))
    h.find("services.network")
    assertEquals(h.sheet.focused, Some("edit-services.network"))
    h.key(Key.AltLeft)
    h.key(Key.AltLeft)
    assert(h.editor.showingIdle)
    assertEquals(h.sheet.focused, Some("edit-idle.lock_before_sleep"))
  }

  test("idle timers sort by duration, combine simultaneous actions and turn off independently") {
    val h = new Harness()
    h.click("page-services")
    h.click("services-tab-Idle")
    def choose(f: Field[Int], n: Int) = {
      h.click("edit-" + f.key)
      h.sheet.reveal("idle-option-" + n)
      h.click("idle-option-" + n)
    }
    assert(h.bounds("idle-stop-300").x < h.bounds("idle-stop-600").x)
    choose(Fields.idleOff, 30)
    assert(h.bounds("idle-stop-30").x < h.bounds("idle-stop-300").x)
    val joint = h.bounds("idle-stop-300")
    choose(Fields.idleSuspend, 300)
    assertEquals(h.state.settings.services.idle, IdleSettings(300, 30, 300))
    assertEquals(h.bounds("idle-stop-300"), joint)
    for (f <- Vector(Fields.idleLock, Fields.idleOff, Fields.idleSuspend)) choose(f, 0)
    h.bounds("idle-empty")
    assert(h.state.settings.services.idle.lockBeforeSleep)
  }

  test("idle presets and custom times support keyboard entry on short and wide screens") {
    for (size <- Vector(Size(320, 360), Size(420, 560), full)) {
      val h = new Harness(size)
      h.find("idle.lock_seconds")
      val field = "edit-idle.lock_seconds"
      assertEquals(h.sheet.focused, Some(field))
      h.key(Key.Enter)
      assertEquals(h.sheet.focused, Some("idle-option-300"))
      h.key(Key.Down)
      h.key(Key.Enter)
      assertEquals(h.sheet.focused, Some(field))
      assertEquals(h.state.settings.services.idle.lockSeconds, 600)
      h.key(Key.Enter)
      h.sheet.reveal("idle-custom")
      val item = h.bounds("idle-custom")
      assert(item.y >= 0 && item.bottom <= h.screen.panelBounds.h, s"$size: $item")
      h.click("idle-custom")
      assertEquals(h.sheet.focused, Some("minute"))
      h.key(Key.Text("0"))
      h.key(Key.Text("3"))
      assertEquals(h.sheet.focused, Some("second"))
      h.key(Key.Text("1"))
      h.key(Key.Text("7"))
      assertEquals(h.editor.pane, Pane.IdleTime(Fields.idleLock, 197))
      assertEquals(h.state.settings.services.idle.lockSeconds, 600)
      h.key(Key.Enter)
      assert(h.editor.showingIdle)
      assertEquals(h.sheet.focused, Some(field))
      assertEquals(h.state.settings.services.idle.lockSeconds, 197)
      h.key(Key.Enter)
      assertEquals(h.sheet.focused, Some("idle-custom"))
      h.key(Key.Enter)
      h.sheet.requestFocus("hour", showRing = true)
      h.key(Key.Down)
      assertEquals(h.editor.pane, Pane.IdleTime(Fields.idleLock, 99 * 3600 + 197))
      h.click("cancel-draft")
      assertEquals(h.state.settings.services.idle.lockSeconds, 197)
      h.key(Key.Enter)
      h.key(Key.Enter)
      h.key(Key.Left)
      "995959".foreach(c => h.key(Key.Text(c.toString)))
      assertEquals(h.editor.pane, Pane.IdleTime(Fields.idleLock, 359999))
      h.edit(Edit.SetIdleTime(360000))
      assertEquals(h.editor.pane, Pane.IdleTime(Fields.idleLock, 359999))
      h.key(Key.Enter)
      assertEquals(h.state.settings.services.idle.lockSeconds, 359999)
      h.key(Key.Undo)
      assertEquals(h.state.settings.services.idle.lockSeconds, 197)
      h.key(Key.Undo)
      assertEquals(h.state.settings.services.idle.lockSeconds, 600)
    }
  }

  test("a fling changes the idle draft after release without applying intermediate values") {
    val h = new Harness()
    h.find("idle.suspend_seconds")
    h.edit(Edit.CustomIdle(Fields.idleSuspend))
    val r = h.bounds("second")
    val start = h.time
    h.sheet.move(Point(r.cx, r.cy), start)
    h.sheet.press(PointerButton.Primary, start).foreach(h.emit)
    h.sheet.move(Point(r.cx, r.cy + 35), start + 40000000L).foreach(h.emit)
    h.sheet.release(PointerButton.Primary, start + 41000000L).foreach(h.emit)
    assertEquals(h.editor.pane, Pane.IdleTime(Fields.idleSuspend, 1))
    h.sheet.advanceWheel(start + 700000000L).foreach(h.emit)
    val duration = h.editor.pane.asInstanceOf[Pane.IdleTime].seconds
    assert(duration > 1)
    assert(h.editor.undo.isEmpty)
    h.click("save-draft")
    assertEquals(h.state.settings.services.idle.suspendSeconds, duration)
    h.key(Key.Undo)
    assertEquals(h.state.settings.services.idle.suspendSeconds, 0)
  }

  test(
    "idle warnings link to missing commands and reflect lock readiness without changing timers"
  ) {
    val cfg = base.copy(
      commands = Commands(lock = Nil, suspend = Nil),
      services = Services(idle = IdleSettings(300, 0, 600)),
    )
    val h = new Harness(cfg = cfg)
    h.find("idle.lock_seconds")
    h.bounds("idle-empty")
    h.click("idle-suspend-warning")
    assert(h.editor.isPage(Page.Actions))
    assertEquals(h.sheet.focused, Some("edit-commands.suspend"))
    h.key(Key.AltLeft)
    h.click("idle-lock-warning")
    assertEquals(h.sheet.focused, Some("edit-commands.lock"))
    h.edit(Edit.Change(Fields.lock, List("custom-lock")))
    h.key(Key.AltLeft)
    assert(h.editor.showingIdle)
    h.bounds("idle-lock-warning")
    h.bounds("idle-stop-300")
    h.click("edit-idle.lock_before_sleep")
    assertEquals(h.sheet.bounds("idle-lock-warning"), None)
    h.edit(Edit.Change(Fields.suspend, List("logind")))
    assertEquals(h.sheet.bounds("idle-suspend-warning"), None)
    h.bounds("idle-stop-600")
    h.edit(Edit.Change(Fields.lock, List("swaylock")))
    h.click("edit-idle.lock_before_sleep")
    assertEquals(h.state.settings.services.idle, cfg.services.idle)
    assertEquals(h.sheet.bounds("idle-lock-warning"), None)
  }

  test("service hints require a reading, disappear on recovery and never trigger diagnostics") {
    val h = new Harness()
    h.click("page-services")
    for (f <- Vector(Fields.network, Fields.audio, Fields.brightness)) {
      val normal = h.bounds(f.key).h
      h.state = h.state.integrationSample(f, false)
      h.layout()
      assert(h.bounds(f.key).h > normal)
      h.state = h.state.integrationSample(f, true)
      h.layout()
      assertEquals(h.bounds(f.key).h, normal)
      h.state = h.state.integrationSample(f, false)
      h.layout()
      h.click("edit-" + f.key)
      assert(!h.state.unavailableIntegrations(f))
      h.state = h.state.integrationSample(f, false)
      h.click("edit-" + f.key)
      assertEquals(h.bounds(f.key).h, normal)
      assertEquals(h.effects, Nil)
    }
  }

  test("each page fits the keyboard-grabbing sheet on compact, wide and fractional outputs") {
    for (
      size <- Vector(Size(320, 360), Size(420, 480), Size(680, 940), Size(780, 620), full);
      page <- Page.values
    ) {
      val h = new Harness(size)
      h.edit(Edit.Section(page))
      val frame = h.screen.panelBounds
      assert(frame.x >= 0 && frame.right <= size.w && frame.y >= 0 && frame.bottom <= size.h)
      val close = h.bounds("settings-close")
      val undo = h.bounds("undo")
      val redo = h.bounds("redo")
      val reset = h.bounds("reset-page")
      for (r <- List(close, undo, redo, reset))
        assert(
          r.x >= 0 && r.y >= 0 && r.right <= frame.w && r.bottom <= frame.h && r.w >= 28 && r.h >= 28,
          s"$size $page: $r",
        )
      assert(undo.right <= redo.x && redo.right <= reset.x)
      assert(close.bottom <= reset.y || reset.right <= close.x)
      if (page.scoped) {
        val tabs = h.sheet.bounds("output-" + left).orElse(h.sheet.bounds("select-display"))
        assert(
          tabs.exists(r => r.h >= 24 && r.y > reset.bottom && r.bottom < frame.h),
          s"$size $page: $tabs",
        )
      }
    }
  }

  test(
    "compact menu selects a page, search reveals its field and keyboard edits are immediately live"
  ) {
    val h = new Harness(Size(420, 560))
    h.click("menu")
    assert(h.editor.menu)
    h.click("page-bar")
    assert(h.editor.isPage(Page.Bar))
    h.find("modules.tray_limit")
    assertEquals(h.sheet.focused, Some("edit-modules.tray_limit"))
    assert(h.bounds("edit-modules.tray_limit").bottom <= h.screen.panelBounds.h)
    val tabs = h.bounds("output-" + left)
    h.key(Key.Right)
    assertEquals(h.editor.values.bar(left).trayLimit, 5)
    assertEquals(h.state.bar(left).trayLimit, 5)
    h.key(Key.PageUp)
    assertEquals(h.bounds("output-" + left), tabs)
    h.key(Key.Undo)
    assert(h.editor.overrides.isEmpty)
    h.key(Key.Redo)
    assertEquals(h.state.preferences, h.editor.values)
    assert(h.state.popup.nonEmpty)
  }

  test("Alt+Left retraces nested searches without touching the undo or redo stacks") {
    val h = new Harness()
    h.click("page-bar")
    h.click("output-" + right)
    h.sheet.requestFocus("edit-bar.width", showRing = true)
    h.key(Key.Find)
    h.key(Key.Text("modules."))
    h.key(Key.PageDown)
    h.key(Key.PageDown)
    val selected = h.editor.highlighted.get
    val before = h.bounds(selected)
    h.key(Key.Enter)
    val target = h.sheet.focused
    assert(target.isDefined)
    h.find("bar.width")
    h.key(Key.Right)
    h.key(Key.Undo)
    h.key(Key.AltLeft)
    assertEquals(h.editor.filter, "bar.width")
    h.click("back")
    assertEquals(h.sheet.focused, target)
    h.key(Key.AltLeft)
    assertEquals(h.editor.filter, "modules.")
    assertEquals(h.editor.highlighted, Some(selected))
    assertEquals(h.sheet.focused, Some("settings-filter"))
    assertEquals(h.bounds(selected), before)
    h.key(Key.Enter)
    assertEquals(h.sheet.focused, target)
    h.key(Key.AltLeft)
    h.key(Key.AltLeft)
    assert(h.editor.isPage(Page.Bar))
    assertEquals(h.editor.output, right)
    assertEquals(h.sheet.focused, Some("edit-bar.width"))
    h.key(Key.Redo)
    assertEquals(h.state.bar(right).width, 48)
    h.key(Key.AltLeft)
    assert(h.editor.isPage(Page.Bar))
    assertEquals(h.sheet.bounds("back"), None)
  }

  test("Esc dismisses field menus and drafts, then exits directly from a module") {
    val h = new Harness()
    h.find("modules.tray_limit")
    h.key(Key.Right)
    h.key(Key.ContextMenu)
    assert(h.editor.popupMenu.isDefined)
    h.key(Key.Escape)
    assert(h.editor.popupMenu.isEmpty)
    h.click("value-modules.tray_limit")
    h.key(Key.Text("7"))
    h.key(Key.Escape)
    assertEquals(h.editor.pane, Pane.Customize(Module.Tray))
    assertEquals(h.sheet.focused, Some("value-modules.tray_limit"))
    h.key(Key.Escape)
    assert(h.state.popup.isEmpty)
    assertEquals(h.state.bar(left).trayLimit, 5)
  }

  test("empty search follows the settings outline and keyboard navigation skips section headings") {
    for (size <- Vector(full, Size(340, 460))) {
      val h = new Harness(size)
      h.key(Key.Find)
      val pages = Page.values.toVector.filter(_.fields(left).nonEmpty)
      val groups = pages.map(page => h.bounds("search-group-" + page.id))
      assertEquals(groups.map(_.y), groups.map(_.y).sorted)
      assert(h.sheet.bounds("search-group-review").isEmpty)
      val start = groups.head
      for (_ <- Page.Appearance.fields(left)) h.key(Key.Down)
      val row = "match-wallpaper.source"
      assertEquals(h.editor.highlighted, Some(row))
      val before = h.bounds(row)
      assert(before.bottom <= h.screen.panelBounds.h)
      h.key(Key.Enter)
      assertEquals(h.sheet.focused, Some("browse-wallpapers"))
      h.key(Key.AltLeft)
      assertEquals(h.sheet.focused, Some("settings-filter"))
      assertEquals(h.bounds(row), before)
      h.key(Key.Text("tray"))
      assert(h.sheet.bounds("search-group-appearance").isEmpty)
      h.click("clear-settings-filter")
      assertEquals(h.bounds("search-group-appearance"), start)
    }
  }

  test("search shows the live value, exact scope and key without changing the setting") {
    val h = new Harness(cfg = base.copy(language = Language.Chinese))
    def tip(key: String) = {
      val id = "match-" + key
      h.sheet.reveal(id)
      val r = h.bounds(id)
      for (x <- List(r.x + 1, r.right - 1)) {
        h.sheet.move(Point(x, r.cy))
        assertEquals(h.sheet.hovered, Some(id))
      }
      val tooltip = h.sheet.tooltip.get._1
      assertEquals(tooltip.title, key)
      tooltip.gestures
    }
    h.key(Key.Find)
    h.key(Key.Text("托盘"))
    assert(tip("modules.tray_apps").contains("模块 / 系统托盘 · 全局"))
    assert(tip("modules.tray_limit").contains(s"模块 / 系统托盘 · $left · 跟随默认值"))
    h.click("match-modules.tray_limit")
    assertEquals(h.sheet.focused, Some("edit-modules.tray_limit"))
    assert(h.editor.overrides.isEmpty)
    h.key(Key.Right)
    h.key(Key.AltLeft)
    val changed = tip("modules.tray_limit")
    assert(changed.contains(s"$left · 独立设置"))
    assert(changed.contains(s"常驻图标上限 · ${h.state.bar(left).trayLimit}"))
    h.key(Key.Escape)
    h.edit(Edit.Screen(""))
    h.key(Key.Find)
    h.key(Key.Text("bar.width"))
    assert(tip("bar.width").contains("侧栏 · 默认值"))
  }

  test("a clicked search match remains selected and a compact sheet keeps its section menu") {
    val h = new Harness(Size(420, 560))
    h.key(Key.Find)
    h.key(Key.Text("modules.tray"))
    h.click("match-modules.tray_size")
    h.click("back")
    assertEquals(h.editor.highlighted, Some("match-modules.tray_size"))
    assertEquals(h.sheet.focused, Some("settings-filter"))
    h.key(Key.Enter)
    assertEquals(h.sheet.focused, Some("edit-modules.tray_size"))
    h.find("bar.width")
    assert(h.bounds("back").right <= h.bounds("menu").x)
    h.click("menu")
    h.key(Key.Escape)
    assert(h.editor.isPage(Page.Bar))
    h.sheet.requestFocus("edit-bar.width", showRing = true)
    h.key(Key.ContextMenu)
    assert(h.editor.popupMenu.isDefined)
    h.click("settings-close")
    assert(h.state.popup.isEmpty)
  }

  test("a module survives scope changes, and selecting a section clears its trail") {
    val h = new Harness()
    h.click("page-modules")
    h.click("customize-Tray")
    h.click("display-more")
    h.click("display-profiles")
    h.click("choose-display-" + right)
    assertEquals(h.editor.pane, Pane.Customize(Module.Tray))
    assertEquals(h.editor.output, right)
    h.click("more-modules.tray_limit")
    assertEquals(h.state.bar(right).trayLimit, 5)
    h.click("more-settings")
    assert(h.editor.isPage(Page.Services))
    h.key(Key.AltLeft)
    assertEquals(h.sheet.focused, Some("more-settings"))
    h.click("page-general")
    h.key(Key.AltLeft)
    assert(h.editor.isPage(Page.General))
    assertEquals(h.sheet.bounds("back"), None)
    h.key(Key.Undo)
    assert(h.sheet.bounds("back").isEmpty)
    assertEquals(h.state.bar(right).trayLimit, 4)
  }

  test("the session module gear jumps to the session commands and back") {
    val h = new Harness()
    h.click("page-modules")
    h.click("customize-Session")
    assert(h.editor.isPage(Page.Actions))
    assertEquals(h.sheet.focused, Some("edit-commands.lock"))
    h.key(Key.AltLeft)
    assert(h.editor.isPage(Page.Modules))
  }

  test("window snapshots can be disabled for just the selected display") {
    val h = new Harness()
    h.click("page-modules")
    h.click("customize-Workspaces")
    h.click("display-more")
    h.click("display-profiles")
    h.click("choose-display-" + right)
    h.click("edit-modules.workspace_previews")
    assert(!h.editor.values.bar(right).workspacePreviews)
    assert(h.editor.values.bar(left).workspacePreviews)
    h.key(Key.Undo)
    assert(h.editor.values.bar(right).workspacePreviews)
  }

  test("returning to Changes restores the display and the closest surviving row") {
    val h = new Harness()
    h.click("page-bar")
    h.click("more-bar.width")
    h.click("output-" + right)
    h.click("more-bar.width")
    h.click("page-review")
    val row = "review-bar.width/" + left
    h.click(row)
    assertEquals(h.editor.output, left)
    h.key(Key.AltLeft)
    assertEquals(h.editor.output, right)
    assertEquals(h.sheet.focused, Some(row))
    h.key(Key.Enter)
    h.click("reset-bar.width")
    h.click("back")
    assert(h.editor.isPage(Page.Review))
    assertEquals(h.sheet.focused, Some("review-bar.width/" + right))
    h.key(Key.Enter)
    h.click("reset-bar.width")
    h.key(Key.AltLeft)
    assert(h.editor.isPage(Page.Review))
    assert(h.editor.overrides.isEmpty)
  }

  test("heading controls undo, redo and close on small and large screens") {
    for (size <- Vector(Size(320, 360), Size(520, 620), full)) {
      val h = new Harness(size)
      h.edit(Edit.Change(Fields.motion, !base.theme.motion))
      h.click("undo")
      assertEquals(h.state.theme.motion, base.theme.motion)
      h.click("redo")
      assertEquals(h.state.theme.motion, !base.theme.motion)
      h.click("settings-close")
      assertEquals(h.state.popup, None)
    }
  }

  test("appearance is global but the wallpaper selector and bar are per display") {
    val h = new Harness()
    assertEquals(h.sheet.bounds("display-more"), None)
    assertEquals(h.sheet.bounds("output-" + left), None)
    assertEquals(h.sheet.bounds("browse-wallpapers"), None)
    h.edit(Edit.BrowseWallpapers)
    h.edit(Edit.Step(1))
    assert(h.editor.isPage(Page.Appearance) && h.editor.overrides.isEmpty)
    h.key(Key.SwitchTab)
    assert(h.editor.isPage(Page.Wallpaper))
    h.click("output-" + right)
    h.click("wallpaper-next")
    assertEquals(h.editor.changedPages, Set(Page.Wallpaper))
    h.click("page-appearance")
    h.click("color-dawn")
    assertEquals(h.state.theme.colors, Scheme.Dawn.colors)
    assertEquals(h.state.wallpaper(left), Background.External)
    assertEquals(h.state.wallpaper(right), Background.Landscape)
    h.click("page-bar")
    h.click("more-bar.width")
    assertEquals(h.editor.values.bar(right).width, 48)
    assertEquals(h.state.bar(right).width, 48)
    h.click("output-" + left)
    assertEquals(h.editor.values.bar(left), base.bar)
    h.key(Key.Escape)
    assert(h.state.popup.isEmpty)
    assertEquals(h.state.theme.colors, Scheme.Dawn.colors)
    assertEquals(h.state.wallpaper(right), Background.Landscape)
    assert(h.effects.isEmpty)
  }

  test("resetting Appearance and Wallpaper affects only the settings owned by that page") {
    val h = new Harness()
    h.click("color-dawn")
    h.click("page-wallpaper")
    h.click("wallpaper-next")
    h.click("wallpaper.order-Shuffle")
    h.click("page-appearance")
    h.click("reset-page")
    assertEquals(h.state.theme, base.theme)
    assertEquals(h.state.wallpaper(left), Background.Landscape)
    assertEquals(h.state.bar(left).wallpaperOrder, PlayOrder.Shuffle)
    h.key(Key.Undo)
    h.click("page-wallpaper")
    h.click("reset-page")
    assertEquals(h.state.theme.colors, Scheme.Dawn.colors)
    assertEquals(h.state.bar(left), base.bar)
  }

  test("custom palette previews locally, applies once, and is reusable in settings") {
    val h = new Harness()
    h.click("color-lagoon")
    h.click("customize-palette")
    assertEquals(h.sheet.focused, Some("palette-hex"))
    h.key(Key.Text("bad"))
    h.click("save-palette")
    assert(h.editor.paletteDraft.nonEmpty)
    assertEquals(h.state.theme.colors, Scheme.Lagoon.colors)
    h.key(Key.SelectAll)
    h.key(Key.Text("8AeCdE"))
    h.click("tone-text")
    h.key(Key.Text("#fffbee"))
    h.click("palette-name")
    h.key(Key.SelectAll)
    h.key(Key.Text("midnight"))
    h.key(Key.Enter)
    assert(h.editor.paletteDraft.nonEmpty)
    h.key(Key.SelectAll)
    h.key(Key.Text("海风"))
    val colors = Scheme.Lagoon.colors.copy(accent = Color.rgb(0x8aecde), text = Color.rgb(0xfffbee))
    assertEquals(h.editor.paletteDraft.get.colors, colors)
    assertEquals(h.state.theme.colors, Scheme.Lagoon.colors)
    h.click("save-palette")
    assertEquals(h.state.theme.colors, colors)
    assertEquals(h.sheet.focused, Some("color-海风"))
    assertEquals(h.state.theme.palettes, Vector(Scheme("海风", colors)))
    h.key(Key.Undo)
    assertEquals(h.state.theme.colors, Scheme.Lagoon.colors)
    assert(h.state.theme.palettes.isEmpty)
    h.key(Key.Redo)
    h.click("color-ember")
    assertEquals(h.state.theme.colors, Scheme.Ember.colors)
    h.click("color-海风")
    assertEquals(h.state.theme.colors, colors)
    h.click("reset-theme.preset")
    assertEquals(h.state.theme.colors, base.theme.colors)
    h.click("color-海风")
    assertEquals(h.state.theme.colors, colors)
  }

  test("RGB adjustment, cancel, editing, saving a copy and deleting work on compact screens") {
    for (area <- Vector(full, Size(360, 480))) {
      val h = new Harness(area)
      def customize(): Unit = {
        h.sheet.requestFocus("customize-palette")
        h.key(Key.Enter)
        assert(h.editor.paletteDraft.nonEmpty)
        val save = h.bounds("save-palette")
        assert(save.right <= h.screen.panelBounds.w && save.bottom <= h.screen.panelBounds.h)
      }
      customize()
      h.sheet.requestFocus("palette-R")
      h.key(Key.End)
      assertEquals(h.editor.paletteDraft.get.hex, "#FFE1DC")
      h.key(Key.Escape)
      assertEquals(h.state.theme, base.theme)
      customize()
      h.key(Key.Text("89ABCD"))
      h.click("save-palette")
      val first = h.state.theme.selected
      assertEquals(first.colors.accent, Color.rgb(0x89abcd))
      customize()
      h.sheet.requestFocus("palette-G")
      h.key(Key.Home)
      h.click("save-palette")
      assertEquals(
        h.state.theme.palettes,
        Vector(first.copy(colors = first.colors.copy(accent = Color.rgb(0x8900cd)))),
      )
      customize()
      h.sheet.requestFocus("palette-name")
      h.key(Key.SelectAll)
      h.key(Key.Text("Copy"))
      h.key(Key.Enter)
      val copied = h.state.theme
      assertEquals(copied.palettes.size, 2)
      customize()
      h.click("remove-palette")
      h.click("delete-palette")
      assertEquals(h.state.theme.custom, None)
      assertEquals(h.state.theme.palettes, copied.palettes.filterNot(_.id == "Copy"))
      h.key(Key.Undo)
      assertEquals(h.state.theme, copied)
    }
  }

  test("TOML palettes are editable in place") {
    val settings = Settings.parse("[theme.palettes.reef]\npreset='lagoon'\naccent='#abcdef'")
    val h = new Harness(full, settings)
    h.click("color-reef")
    assertEquals(h.state.theme.colors.accent, Color.rgb(0xabcdef))
    h.click("customize-palette")
    assert(h.sheet.bounds("remove-palette").nonEmpty)
    h.key(Key.Text("ABC999"))
    h.key(Key.Enter)
    assertEquals(h.state.theme.palettes.head.colors.accent, Color.rgb(0xabc999))
    assertEquals(h.state.preferences.base.theme.palettes.head.colors.accent, Color.rgb(0xabcdef))
  }

  test("focus and input capture survive continuous numeric changes, undo is one step") {
    val h = new Harness()
    val r = h.bounds("edit-theme.radius")
    val previous = h.screen.panelBounds
    h.sheet.move(Point(r.x + 19, r.cy))
    h.sheet.press(PointerButton.Primary).foreach(h.emit)
    for (i <- List(1, 4, 7, 10)) {
      h.sheet.move(Point(r.x + r.w * i / 10, r.cy)).foreach(h.emit)
      assertEquals(h.screen.panelBounds, previous)
      assertEquals(h.bounds("edit-theme.radius"), r)
      assert(h.sheet.capturing)
    }
    h.sheet.release(PointerButton.Primary).foreach(h.emit)
    assertEquals(h.state.theme.radius, 32)
    assertEquals(h.editor.undo.size, 1)
    h.click("undo")
    assertEquals(h.state.theme.radius, base.theme.radius)
    assert(h.editor.overrides.isEmpty)
  }

  test("instant edits survive outside dismissal, toggles and stale events on other outputs") {
    for (m <- Vector(Message.Toggle(Panel.Settings), Message.Show(Panel.Controls), Message.Close)) {
      val h = new Harness()
      h.click("color-plum")
      val cross = Controller.update(h.state, right, Message.Configure(Edit.ResetAll), h.time)
      assertEquals(cross, Update(h.state))
      h.emit(m)
      assert(h.state.editor.isEmpty)
      assertEquals(h.state.theme.colors, Scheme.Plum.colors)
    }
  }

  test("review can restore one override and navigate to the right output") {
    val h = new Harness()
    h.click("color-plum")
    h.click("page-wallpaper")
    h.click("output-" + right)
    h.click("wallpaper-next")
    h.click("output-" + left)
    h.click("page-review")
    h.click("reset-theme.preset")
    assertEquals(h.state.theme.colors, base.theme.colors)
    assertEquals(h.editor.overrides.map(_.key), Vector("wallpaper.source"))
    h.click("review-wallpaper.source/" + right)
    assert(h.editor.isPage(Page.Wallpaper))
    assertEquals(h.editor.output, right)
    assertEquals(h.sheet.focused, Some("browse-wallpapers"))
  }

  test("module gears edit one display independently of the order") {
    val h = new Harness()
    h.click("page-modules")
    h.click("drag-module-Tray")
    assertEquals(h.editor.pane, Pane.Customize(Module.Tray))
    h.key(Key.AltLeft)
    h.click("customize-Tray")
    h.click("more-modules.tray_limit")
    assertEquals(h.state.bar(left).trayLimit, 5)
    assertEquals(h.state.bar(right).trayLimit, 4)
    h.key(Key.AltLeft)
    assert(h.editor.isPage(Page.Modules))
    h.find("modules.clock_12h")
    h.key(Key.Enter)
    assert(h.state.bar(left).clock12H)
    h.key(Key.Undo)
    assert(!h.state.bar(left).clock12H)
    h.click("page-notifications")
    h.sheet.reveal("edit-notifications.toast_countdown")
    h.click("edit-notifications.toast_countdown")
    assert(!h.state.settings.services.toastCountdown)
  }

  test("a silent preview uses the chosen output without taking a real notification slot") {
    val cfg =
      base.copy(services = Services(notificationOutput = right, toastSeconds = 3, toastLimit = 1))
    val h = new Harness(cfg = cfg)
    h.click("page-notifications")
    val before = h.state
    h.click("notification-replay")
    assertEquals(h.editor.countdownEnd, h.time + 3000000000L)
    h.click("notification-preview")
    val trial = h.state.trial.get
    assertEquals(trial.output, right)
    assertEquals(trial.until, h.time + 3000000000L)
    assertEquals(h.state.banners(left), Vector.empty)
    assertEquals(h.state.banners(right), Vector(trial))
    assertEquals(h.effects, Nil)
    assertEquals(h.state.inbox, before.inbox)
    assertEquals(h.state.toasts, before.toasts)
    assertEquals(h.editor.undo, Nil)
    assertEquals(Controller.tick(h.state, Some(left), trial.until).model.trial, None)
    val second = new Screen(right, h.state.bar(right), h.state.theme, Fixed)
    second.update(h.state, full, full, Size(376, 100), h.time)
    assert(second.toastVisible)
    val dismiss = second.toast.bounds("dismiss").get
    second.toast.move(Point(dismiss.cx, dismiss.cy))
    second.toast.press(PointerButton.Primary).foreach(h.emit)
    second.toast.release(PointerButton.Primary).foreach(h.emit)
    assertEquals(h.state.trial, None)
    h.click("notification-preview")
    val n = Notice(88, "Chat", "Incoming", "Message")
    h.state = Controller.receive(h.state, Some(right), BusEvent.Post(n), h.time).model
    h.layout()
    assertEquals(h.state.banners(right).map(_.id), Vector(88))
    assertEquals(h.state.toasts.waiting, Vector.empty)
    h.emit(Message.DismissPreview)
    h.edit(Edit.PreviewNotification)
    assertEquals(h.state.trial, None)
    h.click("notice-tab-Rules")
    assertEquals(h.state.trial, None)
    assertEquals(h.state.toasts.on(right).map(_.id), Vector(88))
  }

  test("rule coverage requires every matching category and urgency to be intercepted") {
    val chat = NotificationRule("Chat", category = "message")
    val low = chat.copy(urgency = Some(Urgency.Low))
    def covered(previous: NotificationRule*)(rule: NotificationRule) =
      RuleList.covering(previous.toVector :+ rule, previous.size)
    assertEquals(covered(chat)(NotificationRule("Chat")), Vector.empty)
    assertEquals(covered(low)(chat), Vector.empty)
    assertEquals(covered(low)(low.copy(app = "Other")), Vector.empty)
    assertEquals(covered(chat)(low.copy(app = "CHAT")), Vector(0))
    assertEquals(covered(NotificationRule("*"))(chat), Vector(0))
    val levels = Urgency.values.toVector.map(level => chat.copy(urgency = Some(level)))
    assertEquals(covered(levels*)(chat), Vector(0, 1, 2))
  }

  test("drag and keyboard moves keep the rule selected and refresh precedence warnings") {
    val rules = Vector(NotificationRule("*"), NotificationRule("Mail"))
    val h = new Harness(cfg = base.copy(services = Services(notificationRules = rules)))
    h.click("page-notifications")
    h.click("notice-tab-Rules")
    h.drag("open-rule-0", "open-rule-1")
    assertEquals(h.state.settings.services.notificationRules, rules.reverse)
    assertEquals(h.sheet.focused, Some("open-rule-1"))
    h.key(Key.AltUp)
    assertEquals(h.state.settings.services.notificationRules, rules)
    assertEquals(h.sheet.focused, Some("open-rule-0"))
    h.click("open-rule-1")
    h.bounds("rule-warning")
    h.key(Key.AltUp)
    assertEquals(h.editor.selectedRule, Some(0))
    assert(h.sheet.bounds("rule-warning").isEmpty)
    h.key(Key.Undo)
    assertEquals(h.editor.selectedRule, Some(1))
    h.bounds("rule-warning")
    h.key(Key.Redo)
    assertEquals(h.editor.selectedRule, Some(0))
    h.click("urgency-Some(Critical)")
    assert(h.sheet.bounds("rule-duration").isEmpty)
    h.click("urgency-Some(Low)")
    assert(h.sheet.bounds("rule-sound").isEmpty)
    h.sheet.requestFocus("rule-duration", showRing = true)
    h.key(Key.Right)
    assertEquals(h.state.settings.services.notificationRules.head.seconds, 1)
    h.key(Key.Escape)
    assert(h.editor.showingRules)
    assertEquals(h.sheet.focused, Some("open-rule-0"))
    h.find("notifications.muted_apps")
    assert(h.editor.showingRules)
    assertEquals(h.sheet.focused, Some("edit-notifications.muted_apps"))
    h.find("notifications.toast_body")
    assert(h.editor.showingNotifications)
  }

  test("returning from search follows a moved rule and skips a removed rule") {
    val rules = Vector(NotificationRule("Mail"), NotificationRule("Chat"))
    val h = new Harness(cfg = base.copy(services = Services(notificationRules = rules)))
    h.click("page-notifications")
    h.click("notice-tab-Rules")
    h.click("open-rule-1")
    h.find("notifications.rules")
    h.click("open-rule-1")
    h.click("rule-up")
    h.key(Key.AltLeft)
    h.key(Key.AltLeft)
    h.key(Key.AltLeft)
    assertEquals(h.editor.selectedRule, Some(0))
    h.find("notifications.rules")
    h.click("open-rule-0")
    h.click("remove-rule")
    h.key(Key.AltLeft)
    h.key(Key.AltLeft)
    assert(h.editor.showingRules)
    assertEquals(h.state.settings.services.notificationRules, Vector(NotificationRule("Mail")))
  }

  test("group actions are distinct from child actions and the rule shortcut opens a draft") {
    val h = new Harness()
    val n = Notice(42, "Chat", "Hello", "Body", Vector("default" -> "Open"))
    h.state = h.state.copy(inbox = Inbox())
    for (id <- 41 to 42)
      h.state =
        Controller.receive(h.state, Some(left), BusEvent.Post(n.copy(id = id)), h.time).model
    h.emit(Message.Show(Panel.Notifications))
    assertEquals(h.sheet.bounds("notice-41"), None)
    h.click("toggle-group-chat")
    assert(h.sheet.bounds("notice-41").isDefined)
    h.click("notice-42", PointerButton.Secondary)
    h.click("mute-app-42")
    assert(h.state.settings.services.muted("Chat"))
    h.click("notice-41", PointerButton.Secondary)
    h.click("notice-rule-41")
    assert(h.editor.pane.isInstanceOf[Pane.Rule])
    h.bounds("rule-warning")
    assert(h.state.settings.services.notificationRules.isEmpty)
    assertEquals(h.editor.draftRule, Some(NotificationRule("Chat")))
    h.click("rule-sound")
    assertEquals(
      h.state.settings.services.notificationRules,
      Vector(NotificationRule("Chat", sound = false)),
    )
    assertEquals(h.editor.draftRule, None)
    h.emit(Message.Show(Panel.Notifications))
    h.click("notice-42", PointerButton.Secondary)
    h.click("notice-rule-42")
    assertEquals(h.editor.selectedRule, Some(0))
    h.sheet.reveal("unmute-Chat")
    h.click("unmute-Chat")
    assert(!h.state.settings.services.muted("Chat"))
    h.emit(Message.Show(Panel.Notifications))
    assertEquals(h.sheet.bounds("clear-group-chat"), None)
    h.click("toggle-group-chat")
    h.click("clear-group-chat")
    assert(h.state.inbox.entries.isEmpty)
    assertEquals(h.effects.size, 2)
  }

  test("typing into a new notification rule keeps the text cursor after the first change") {
    val h = new Harness()
    val n = Notice(44, "Files", "Move", "Done")
    h.state = Controller.receive(h.state, Some(left), BusEvent.Post(n), h.time).model
    h.emit(Message.NoticeRule(44))
    h.click("rule-category")
    h.key(Key.Text("im"))
    h.key(Key.Text(".received"))
    assertEquals(h.editor.values.settings.services.notificationRules.head.category, "im.received")
  }

  test("a notification arriving during settings remains interactive and keeps the editor open") {
    val h = new Harness()
    h.find("osd.duration_ms")
    val before = h.editor
    val n = Notice(48, "Files", "Finished", "One file copied")
    h.state = Controller.receive(h.state, Some(left), BusEvent.Post(n), h.time).model
    h.layout()
    assert(h.screen.toastVisible)
    val area = h.screen.toastRegions.head
    assertEquals(h.screen.toastAt(Point(area.cx, area.cy)), Some(48))
    val dismiss = h.screen.toast.bounds("dismiss").get
    h.screen.toast.move(Point(dismiss.cx, dismiss.cy))
    h.screen.toast.press(PointerButton.Primary).foreach(h.emit)
    h.screen.toast.release(PointerButton.Primary).foreach(h.emit)
    assertEquals(h.state.toasts, ToastQueue())
    assertEquals(h.editor, before)
  }

  test("right clicking a popup selects the matching category and edits neither it nor a wildcard") {
    val rules = Vector(
      NotificationRule("Chat", category = "request"),
      NotificationRule("org.example.chat", category = "message"),
      NotificationRule("*"),
    )
    val h = new Harness(cfg = base.copy(services = Services(notificationRules = rules)))
    h.emit(Message.Close)
    val n =
      Notice(49, "Chat", "Hello", "Body", desktopEntry = "org.example.chat", category = "message")
    h.state = Controller.receive(h.state, Some(left), BusEvent.Post(n), h.time).model
    h.layout()
    def clickToast(id: String, b: PointerButton): Unit = {
      val toast = h.screen.toast
      val r = toast.bounds(id).getOrElse(fail("missing popup control " + id))
      toast.move(Point(r.cx, r.cy))
      toast.press(b).foreach(h.emit)
      toast.release(b).foreach(h.emit)
    }
    clickToast("toast", PointerButton.Secondary)
    clickToast("notice-rule-49", PointerButton.Primary)
    assertEquals(h.editor.selectedRule, Some(1))
    assertEquals(h.editor.values.settings.services.notificationRules, rules)
  }

  test("notification rule picker supports recent apps, direct input, reset and undo") {
    val h = new Harness()
    h.find("notifications.rules")
    assertEquals(h.sheet.focused, Some("rule-search"))
    assert(h.sheet.bounds("add-rule-Calendar").isEmpty)
    h.click("pick-rule-app")
    h.click("add-rule-Calendar")
    assertEquals(h.editor.draftRule, Some(NotificationRule("Calendar")))
    h.click("delivery-Quiet")
    val rules = h.state.settings.services.notificationRules
    assertEquals(rules, Vector(NotificationRule("Calendar", Delivery.Quiet)))
    assert(h.sheet.bounds("rule-preview").isEmpty)
    assert(h.sheet.bounds("rule-sound").isEmpty)
    h.bounds("rule-archive")
    h.click("delivery-Block")
    assert(h.sheet.bounds("rule-archive").isEmpty)
    h.click("delivery-Priority")
    h.click("rule-preview")
    assertEquals(h.state.settings.services.notificationRules.head.preview, false)
    h.sheet.reveal("remove-rule")
    h.click("remove-rule")
    assert(h.editor.showingRules)
    assert(h.state.settings.services.notificationRules.isEmpty)
    h.edit(Edit.Undo)
    assertEquals(h.state.settings.services.notificationRules.head.delivery, Delivery.Priority)
    h.sheet.reveal("rule-search")
    h.click("rule-search")
    h.key(Key.Text("org.example.MyApp"))
    h.key(Key.Enter)
    assertEquals(h.editor.draftRule, Some(NotificationRule("org.example.MyApp")))
    h.sheet.reveal("create-rule")
    h.click("create-rule")
    assertEquals(h.state.settings.services.notificationRules.head.app, "org.example.MyApp")
    h.key(Key.AltLeft)
    assertEquals(h.editor.ruleQuery, "org.example.MyApp")
    assertEquals(h.editor.selectedRule, None)
    h.click("open-rule-0")
    h.sheet.reveal("rule-category")
    h.click("rule-category")
    h.key(Key.Text("im.received"))
    h.click("rule-down")
    assertEquals(h.editor.selectedRule, Some(1))
    assertEquals(h.state.settings.services.notificationRules.last.category, "im.received")
    h.edit(Edit.Restore(Fields.notificationRules))
    assertEquals(h.state.settings.services.notificationRules, Vector.empty)
  }

  test("top and bottom stacks keep action targets, gaps and countdown independent") {
    for (position <- Vector(ToastPosition.TopRight, ToastPosition.BottomLeft)) {
      val h = new Harness(Size(940, 580), base.copy(services = Services(toastPosition = position)))
      h.emit(Message.Close)
      for (i <- 1 to 4) {
        val n =
          waike.desktop.bus.Notice(i + 10, "Chat", "Photo", "Hello", Vector("reply" -> "Reply"))
        h.state =
          Controller.receive(h.state, Some(left), waike.desktop.bus.BusEvent.Post(n), h.time).model
      }
      h.layout()
      val screen = h.screen
      val rects = screen.toastRegions
      assertEquals(rects.size, 3)
      assert(rects.last.bottom <= 580)
      assertEquals(screen.toastAt(Point(rects.head.cx, rects.head.bottom + 3)), None)
      val ids = rects.map(r => screen.toastAt(Point(r.cx, r.cy)).get)
      val expect = Vector(11, 12, 13)
      assertEquals(ids, if (position == ToastPosition.TopRight) expect else expect.reverse)
      rects.zip(ids).foreach { (r, i) =>
        val toast = screen.toast
        toast.move(Point(r.cx, r.bottom - 38))
        toast.press(PointerButton.Primary)
        assertEquals(toast.release(PointerButton.Primary), Some(Message.Invoke(i, "reply")))
      }
      assert(screen.toast.bounds("queued").nonEmpty)
    }
  }

  test("long toast actions remain reachable, invoke the chosen key and can expand") {
    val h = new Harness()
    h.emit(Message.Close)
    val actions = Vector.tabulate(8)(i => s"key$i" -> s"Action $i")
    val n = waike.desktop.bus.Notice(99, "App", "Test", "line " * 120, actions)
    h.state =
      Controller.receive(h.state, Some(left), waike.desktop.bus.BusEvent.Post(n), h.time).model
    h.layout()
    val toast = h.screen.toast
    val height = h.screen.bannerHeight.toFloat
    assert(height > 240)
    h.screen.update(h.state, full, full, Size(376, height), h.time)
    def click(name: String): Option[Message] = {
      val r = toast.bounds(name).get
      toast.move(Point(r.cx, r.cy))
      toast.press(PointerButton.Primary)
      toast.release(PointerButton.Primary)
    }
    assertEquals(click("action-key7"), Some(Message.Invoke(99, "key7")))
    assertEquals(click("expand"), Some(Message.ExpandToast(99)))
    h.emit(Message.ExpandToast(99))
    assert(h.screen.bannerHeight > height)
    assert(h.screen.bannerHeight < full.h)
  }

  test("module movement, favorite search and service controls do not run desktop actions") {
    val h = new Harness()
    h.click("page-modules")
    h.click("move-module-Launcher")
    h.click("module-Launcher-Center")
    assertEquals(h.editor.values.bar(left).center, Vector(Module.Clock, Module.Launcher))
    h.click("up-module-Launcher")
    assertEquals(h.editor.values.bar(left).center, Vector(Module.Launcher, Module.Clock))
    h.click("page-favorites")
    h.click("app-filter")
    h.key(Key.Text("firefox"))
    h.key(Key.Enter)
    assertEquals(h.editor.values.settings.favorites, Vector("firefox.desktop"))
    assert(h.effects.isEmpty)
    h.click("page-osd")
    h.click("edit-osd.enabled")
    assert(!h.editor.values.settings.services.osd)
    assert(h.effects.isEmpty)
    assertEquals(h.state.preferences, h.editor.values)
  }

  test("OSD previews use the selected display and never adjust devices or enter undo history") {
    val h = new Harness()
    val info = h.state.info
    h.click("page-osd")
    h.click("next-osd-output")
    h.click("next-osd-output")
    assertEquals(h.state.settings.services.indicators.output, right)
    h.click("osd.position-Top")
    assertEquals(h.state.settings.services.indicators.position, OsdPosition.Top)
    h.click("more-osd.duration_ms")
    assertEquals(h.state.settings.services.indicators.durationMs, 1500)
    val history = h.editor.undo
    h.click("osd-preview")
    assertEquals(h.state.indicator.map(_.source), Some(LevelSource.Speaker))
    h.click("osd-sample-toggle")
    h.click("osd-preview")
    assertEquals(h.state.indicator.map(_.source), Some(ToggleSource.Touchpad))
    h.click("osd-sample-choice")
    h.click("osd-preview")
    assertEquals(h.state.indicator.map(_.source), Some(ChoiceSource.AudioOutput))
    h.click("osd-sample-gauge")
    assertEquals(h.editor.undo, history)
    h.click("osd-tab-Sources")
    val sources = LevelSource.values.toVector ++ ToggleSource.values ++ ChoiceSource.values
    assertEquals(sources.map(_.field).toSet, Fields.osdSources.toSet)
    for (source <- sources) {
      h.sheet.reveal(source.field.key)
      h.click("preview-" + source.key)
      val sample = source.sample(h.state.labels)
      assertEquals(h.state.indicator, Some(Indicator(right, source, sample, h.time + 1500000000L)))
      assertEquals(h.state.info, info)
      assertEquals(h.editor.undo, history)
      assert(h.effects.isEmpty)
    }
    h.find("osd.brightness")
    h.click("preview-Light")
    h.click("edit-osd.brightness")
    assertEquals(h.state.indicator, None)
    h.click("preview-Light")
    assertEquals(h.state.indicator, None)
    h.key(Key.Undo)
    assert(h.state.settings.services.indicators.brightness)
    h.click("reset-page")
    assert(h.editor.overrides.isEmpty)
  }

  test("OSD preview follows gauge edits, but not shared settings or disabled source events") {
    import preferences.OsdSample
    val h = new Harness()
    h.click("page-osd")
    h.click("osd-sample-toggle")
    h.click("edit-osd.gauge_style")
    assertEquals(h.editor.osdSample, OsdSample.Gauge)
    assert(h.editor.undo.isEmpty)
    h.click("osd-sample-choice")
    h.click("more-osd.width")
    assertEquals(h.editor.osdSample, OsdSample.Choice)
    h.click("osd.gauge_style-Card")
    assertEquals(h.editor.osdSample, OsdSample.Gauge)
    h.click("osd-sample-toggle")
    h.click("edit-osd.percentage")
    assertEquals(h.editor.osdSample, OsdSample.Gauge)
    h.click("osd-sample-choice")
    h.key(Key.Undo)
    assertEquals(h.editor.osdSample, OsdSample.Gauge)
    h.click("osd-sample-toggle")
    h.key(Key.Redo)
    assertEquals(h.editor.osdSample, OsdSample.Gauge)
    h.click("osd-sample-toggle")
    h.click("reset-osd.gauge_style")
    assertEquals(h.editor.osdSample, OsdSample.Gauge)
    assert(h.state.indicator.isEmpty)
    h.edit(Edit.Change(Fields.osdSpeaker, false))
    h.click("osd-preview")
    assertEquals(h.state.indicator.map(_.source), Some(LevelSource.Microphone))
    LevelSource.values.foreach(s => h.edit(Edit.Change(s.field, false)))
    h.click("osd-preview")
    assert(h.state.indicator.isEmpty)
    h.click("osd-sample-choice")
    h.click("osd-preview")
    assertEquals(h.state.indicator.map(_.source), Some(ChoiceSource.AudioOutput))
  }

  test("OSD preview shows the actual host and reports offline or hidden target fallbacks") {
    val h = new Harness(cfg = base.copy(language = Language.English))
    h.click("page-bar")
    h.click("output-" + right)
    h.click("page-osd")
    def preview(target: String): String = {
      val r = h.bounds("osd-preview-target")
      h.sheet.move(Point(r.cx, r.cy))
      val hint = h.sheet.tooltip.get._1.title
      assert(hint.endsWith(target), hint)
      h.click("osd-preview")
      assertEquals(h.state.indicator.map(_.output), Some(target))
      hint
    }
    assertEquals(h.editor.output, right)
    preview(left)
    h.edit(Edit.Change(Fields.osdOutput, right))
    preview(right)
    h.state = h.state.copy(connected = Vector(left))
    h.layout()
    assert(preview(left).contains("Offline"))
    h.state = h.state.copy(connected = Vector(left, right))
    h.edit(Edit.Change(Fields.output(right).enabled, false))
    assert(preview(left).contains("Sidebar off"))
    assertEquals(h.state.settings.services.indicators.output, right)
  }

  test("OSD display controls stay reachable in both compact and wide layouts") {
    for (size <- List(Size(320, 360), Size(420, 480), Size(600, 800), full)) {
      val h = new Harness(size)
      h.edit(Edit.Section(Page.Osd))
      val panel = h.screen.panelBounds.size.bounds
      for (
        key <- List(
          "osd-sample-gauge",
          "osd-sample-toggle",
          "osd-sample-choice",
          "osd-preview-target",
          "osd-preview",
          "edit-osd.duration_ms",
          "osd.gauge_style-Capsule",
          "edit-osd.percentage",
        )
      ) {
        h.sheet.reveal(key)
        val r = h.bounds(key)
        assert(
          r.w > 0 && r.h > 0 && r.x >= 0 && r.right <= panel.right && r.y >= 0 && r.bottom <= panel.bottom,
          s"$size $key $r in $panel",
        )
      }
    }
  }

  test("OSD source labels and tracks share one row, with separate preview and reset actions") {
    for (size <- List(full, Size(420, 480), Size(320, 360))) {
      val h = new Harness(size, base.copy(language = Language.English))
      h.edit(Edit.Section(Page.Osd))
      h.edit(Edit.Change(Fields.osdOutput, right))
      h.click("osd-tab-Sources")
      val source = LevelSource.Speaker
      val field = source.field
      val id = "edit-" + field.key
      val play = "preview-" + source.key
      val label = "label-" + field.key
      h.sheet.reveal(field.key)
      val r = h.bounds(field.key)
      assertEquals(h.bounds(id), r)
      val button = h.bounds(play)
      assert(button.right < r.right - 42)
      for (x <- List(r.x + 1, h.bounds(label).cx, button.x - 2, r.right - 30, r.right - 1)) {
        h.sheet.move(Point(x, r.cy))
        assertEquals(h.sheet.hovered, Some(id), s"$size at $x")
      }
      h.sheet.move(Point(button.cx, button.cy))
      assertEquals(h.sheet.hovered, Some(play))
      val hint = h.sheet.tooltip.get._1
      assert(hint.title.contains("65%") && hint.gestures.contains(right), hint.toString)
      h.click(play)
      assertEquals(h.state.indicator.map(_.output), Some(right))
      assert(field.get(h.state.preferences))
      h.click(label)
      assert(!field.get(h.state.preferences))
      h.click(play)
      assert(!field.get(h.state.preferences))
      assert(h.state.indicator.isEmpty)
      h.click("reset-" + field.key)
      assert(field.get(h.state.preferences))
      h.edit(Edit.Change(Fields.output(right).enabled, false))
      h.sheet.move(Point(button.cx, button.cy))
      assert(h.sheet.tooltip.get._1.gestures.contains(left))
      h.click(play)
      assertEquals(h.state.indicator.map(_.output), Some(left))
    }
  }

  test("OSD service links preserve source preferences, previews and the return location") {
    val cfg =
      base.copy(services = base.services.copy(audio = false, brightness = false, tray = false))
    for (size <- List(full, Size(420, 480), Size(320, 360))) {
      val h = new Harness(size, cfg)
      h.edit(Edit.Section(Page.Osd))
      h.click("osd-tab-Sources")
      val services = List(
        Fields.audio -> LevelSource.Speaker,
        Fields.brightness -> LevelSource.Light,
        Fields.tray -> ChoiceSource.InputMethod,
      )
      h.click("edit-osd.enabled")
      services.foreach { (field, _) => assert(h.sheet.bounds("osd-requires-" + field.key).isEmpty) }
      h.click("edit-osd.enabled")
      for ((field, source) <- services) {
        val link = "osd-requires-" + field.key
        h.sheet.reveal(source.field.key)
        h.click("preview-" + source.key)
        assertEquals(h.state.indicator.map(_.osd), Some(source.sample(h.state.labels)))
        assert(!field.get(h.state.preferences))
        assert(h.effects.isEmpty)
        h.sheet.reveal(link)
        if (field != Fields.audio) {
          val label = h.bounds("label-" + source.field.key)
          assertEquals(h.bounds(link).x, label.x)
          assert(h.bounds(link).y >= label.bottom)
        }
        val offset = h.sheet.scrollOffset("scroll-osd-Details")
        h.click(link)
        h.key(Key.AltLeft)
        assertEquals(h.sheet.focused, Some(link))
        assertEquals(h.sheet.scrollOffset("scroll-osd-Details"), offset)
        h.click(link)
        assert(h.editor.isPage(Page.Services))
        assertEquals(h.sheet.focused, Some("edit-" + field.key))
        h.click("edit-" + field.key)
        h.key(Key.AltLeft)
        assert(h.editor.isPage(Page.Osd))
        assertEquals(h.editor.osdTab, preferences.OsdTab.Sources)
        assert(field.get(h.state.preferences))
        assert(h.sheet.bounds(link).isEmpty)
        assertEquals(h.sheet.focused, Some("edit-" + source.field.key))
      }
      assertEquals(h.state.settings.services.indicators, cfg.services.indicators)
    }
  }

  test("OSD advice only appears for enabled sources and groups shared audio requirements") {
    val h =
      new Harness(cfg = base.copy(services = base.services.copy(audio = false, brightness = false)))
    h.click("page-osd")
    h.click("osd-tab-Sources")
    def toggle(field: Field[Boolean]): Unit = {
      h.sheet.reveal(field.key)
      h.click("edit-" + field.key)
    }
    toggle(Fields.osdBrightness)
    assert(h.sheet.bounds("osd-requires-services.brightness").isEmpty)
    toggle(Fields.osdBrightness)
    h.bounds("osd-requires-services.brightness")
    List(Fields.osdSpeaker, Fields.osdMicrophone, Fields.osdAudioOutput).foreach(toggle)
    h.bounds("osd-requires-services.audio")
    toggle(Fields.osdAudioInput)
    assert(h.sheet.bounds("osd-requires-services.audio").isEmpty)
    toggle(Fields.osdMicrophone)
    h.bounds("osd-requires-services.audio")
  }

  test(
    "the open OSD page reacts to keyboard hotplug and niri without guessing from missing events"
  ) {
    import waike.desktop.{Desktop, KeyboardLayouts}
    val h = new Harness()
    h.state = h.state.copy(desktop = Desktop(connected = true), items = Vector.empty)
    h.click("page-osd")
    h.click("osd-tab-Sources")
    def detail(source: BuiltinSource) =
      h.bounds(source.field.key).h > h.bounds(Fields.osdDoNotDisturb.key).h
    val keyboard = LevelSource.KeyboardBacklight
    val layout = ChoiceSource.KeyboardLayout
    val touchpad = ToggleSource.Touchpad
    assert(
      !detail(keyboard) && !detail(layout) && !detail(touchpad) && !detail(ChoiceSource.InputMethod)
    )
    h.state = h.state.copy(keyboardBacklightAvailable = Some(false))
    h.layout()
    assert(detail(keyboard))
    h.sheet.reveal(keyboard.field.key)
    h.click("preview-" + keyboard.key)
    assertEquals(h.state.indicator.map(_.osd), Some(keyboard.sample(h.state.labels)))
    h.state = h.state.copy(keyboardBacklightAvailable = Some(true))
    h.layout()
    assert(!detail(keyboard))
    h.state = h.state.copy(desktop = Desktop())
    h.layout()
    assert(detail(layout) && detail(touchpad))
    for (names <- List(Vector("US"), Vector("US", "DE"))) {
      h.state =
        h.state.copy(desktop = Desktop(connected = true, layouts = KeyboardLayouts(names, 0)))
      h.layout()
      assertEquals(detail(layout), names.size == 1)
      assert(!detail(touchpad))
    }
  }

  test("custom OSD examples keep independent drafts and never change settings or hardware") {
    import waike.shell.preferences.{CopyTarget, OsdKind}
    val h = new Harness()
    val before = h.state
    h.click("page-osd")
    h.click("osd-tab-Custom")
    val initial = h.editor.osdDraft
    assertEquals(initial.kind, OsdKind.Gauge)
    h.click("custom-value")
    h.key(Key.SelectAll)
    h.key(Key.Text("1500"))
    assertEquals(h.editor.osdDraft.value, "1500")
    h.click("custom-muted")
    h.click("custom-tone-secondary")
    h.click("custom-icons")
    h.click("custom-icon-mic")
    h.click("custom-icons")
    h.click("custom-play")
    val custom = h.editor.osdDraft.request.toOption.get
    assertEquals(custom.content, Osd.Gauge(1500, 2400, " RPM", true))
    assertEquals(h.state.indicator.map(_.osd), Some(custom.osd(None)))
    assertEquals(custom.icon, Some("mic"))
    assertEquals(custom.color, Some("secondary"))
    h.click("custom-copy")
    val command = h.editor.osdDraft.command.get
    assertEquals(h.effects, List(Effect.CopyText(CopyTarget.OsdCommand, command)))
    assert(command.contains("--value 1500 --max 2400 --unit ' RPM' --muted"))
    for (kind <- List(OsdKind.Toggle, OsdKind.Text, OsdKind.Choice)) {
      h.click("custom-" + kind.key)
      if (kind == OsdKind.Toggle) h.click("custom-state")
      h.click("custom-play")
      assertEquals(
        h.state.indicator.map(_.osd),
        h.editor.osdDraft.request.toOption.map(_.osd(None)),
      )
      if (kind == OsdKind.Toggle) assertEquals(h.state.indicator.get.osd.content, Osd.Toggle(false))
      assert(h.effects.isEmpty)
    }
    h.click("custom-gauge")
    assertEquals(h.editor.osdDraft.request, Right(custom))
    h.click("osd-tab-Display")
    h.click("osd-tab-Custom")
    assertEquals(h.editor.osdDraft.request, Right(custom))
    assertEquals(h.editor.undo, Nil)
    assertEquals(h.state.preferences, before.preferences)
    assertEquals(h.state.info, before.info)
    assertEquals(h.state.saves, before.saves)
    h.click("settings-close")
    h.emit(Message.Toggle(Panel.Settings))
    assertEquals(h.editor.osdDraft, initial)
  }

  test(
    "custom preview honors overrides, rejects incomplete edits and keeps copying available when disabled"
  ) {
    import waike.shell.preferences.CopyTarget
    val h = new Harness()
    h.click("page-osd")
    h.click("osd-tab-Custom")
    h.click("custom-more")
    h.click("custom-duration-ms")
    h.key(Key.Text("700"))
    h.sheet.reveal("next-custom-output")
    h.click("next-custom-output")
    if (h.editor.osdDraft.output.contains(left)) h.click("next-custom-output")
    assertEquals(h.editor.osdDraft.output, Some(right))
    h.click("custom-play")
    val preview = h.state.indicator.get
    assertEquals(preview.output, right)
    assertEquals(preview.until, h.time + 700000000L)
    assertEquals(h.state.settings.services.indicators.output, "focused")
    h.sheet.reveal("custom-max")
    h.click("custom-max")
    h.key(Key.SelectAll)
    h.key(Key.Text("0"))
    assertEquals(h.editor.osdDraft.request.left.toOption, Some("max"))
    h.click("custom-copy")
    assert(h.effects.isEmpty)
    h.edit(Edit.PreviewCustomOsd)
    assertEquals(h.state.indicator, Some(preview))
    h.edit(Edit.Copy(CopyTarget.OsdCommand))
    assert(h.effects.isEmpty)
    h.click("custom-max")
    h.key(Key.SelectAll)
    h.key(Key.Text("2000"))
    h.click("edit-osd.enabled")
    h.edit(Edit.PreviewCustomOsd)
    assertEquals(h.state.indicator, None)
    h.key(Key.Copy)
    val command = h.editor.osdDraft.command.get
    assert(command.endsWith("--duration-ms 700 --output " + right))
    assertEquals(h.effects, List(Effect.CopyText(CopyTarget.OsdCommand, command)))
  }

  test("custom OSD keeps the preview and actions reachable on small displays") {
    for (size <- List(Size(320, 360), Size(420, 480), Size(680, 940), full)) {
      val h = new Harness(size)
      h.edit(Edit.Section(Page.Osd))
      h.click("osd-tab-Custom")
      val panel = h.screen.panelBounds.size.bounds
      for (
        key <- List("custom-copy", "custom-play", "custom-value", "custom-icon", "custom-tone-warm")
      ) {
        h.sheet.reveal(key)
        val r = h.bounds(key)
        assert(
          r.w > 0 && r.h > 0 && r.x >= 0 && r.right <= panel.right && r.y >= 0 && r.bottom <= panel.bottom,
          s"$size $key $r in $panel",
        )
      }
    }
  }

  test("gauge styles can change during a preview and follow undo and reset") {
    for (size <- List(full, Size(420, 480))) {
      val h = new Harness(size)
      h.find("osd.gauge_style")
      assertEquals(h.sheet.focused, Some("edit-osd.gauge_style"))
      def style = h.state.settings.services.indicators.gaugeStyle
      assertEquals(style, GaugeStyle.Value)
      h.edit(Edit.PreviewOsd(LevelSource.Speaker))
      val preview = h.state.indicator
      assert(preview.nonEmpty)
      h.click("osd.gauge_style-Card")
      assertEquals(style, GaugeStyle.Card)
      h.click("osd.gauge_style-Capsule")
      assertEquals(style, GaugeStyle.Capsule)
      assertEquals(h.state.indicator, preview)
      h.key(Key.Undo)
      assertEquals(style, GaugeStyle.Card)
      h.click("reset-page")
      assertEquals(style, GaugeStyle.Value)
    }
  }

  test("compact OSD settings reveal sliders and keep their own switch") {
    val h = new Harness(Size(420, 480))
    h.find("osd.duration_ms")
    assertEquals(h.sheet.focused, Some("edit-osd.duration_ms"))
    h.key(Key.Left)
    assertEquals(h.state.settings.services.indicators.durationMs, 1400)
    h.find("osd.output")
    assertEquals(h.sheet.focused, Some("next-osd-output"))
    h.find("osd.width")
    h.click("more-osd.width")
    assertEquals(h.state.settings.services.indicators.width, 305)
    h.find("osd.enabled")
    assert(h.editor.isPage(Page.Osd))
    h.key(Key.Enter)
    assert(!h.state.settings.services.osd)
    h.edit(Edit.Navigate(Page.Services))
    assertEquals(h.sheet.bounds("osd-settings"), None)
    h.key(Key.AltLeft)
    h.click("edit-osd.enabled")
    assert(h.state.settings.services.osd)
  }

  test("tray app settings track live icons, keep offline rules and reorder priorities atomically") {
    val h = new Harness(cfg = base.copy(bar = Bar(trayLimit = 1)))
    def item(id: String) = TrayItem(id, "/Tray", ":1.1", id, appId = Some(id))
    val apps = Vector("Music", "Chat", "Input").map(item)
    def update(items: Vector[TrayItem]): Unit = {
      h.state = h.state.copy(items = items)
      h.layout()
    }
    def visible =
      h.state.items.filter(i => h.screen.rail.bounds("item-" + i.id).nonEmpty).map(_.title)
    h.find("modules.tray_apps")
    assertEquals(h.editor.pane, Pane.Customize(Module.Tray))
    update(apps)
    h.find("modules.tray_apps")
    assertEquals(h.sheet.focused, Some("prefer-tray-app-Music"))
    assertEquals(visible, Vector("Music"))
    h.click("hide-tray-app-Music")
    assertEquals(visible, Vector("Chat"))
    h.click("prefer-tray-app-Input")
    assertEquals(visible, Vector("Input"))
    h.click("prefer-tray-app-Chat")
    val src = h.bounds("drag-tray-app-Input")
    val dst = h.bounds("tray-app-Chat")
    h.sheet.move(Point(src.cx, src.cy))
    h.sheet.press(PointerButton.Primary).foreach(h.emit)
    h.sheet.move(Point(dst.cx, dst.bottom - 5)).foreach(h.emit)
    assert(h.sheet.reordering)
    h.sheet.release(PointerButton.Primary).foreach(h.emit)
    assertEquals(h.state.settings.trayApps, TrayApps(Vector("Chat", "Input"), Vector("Music")))
    assertEquals(visible, Vector("Chat"))
    h.key(Key.Undo)
    assertEquals(visible, Vector("Input"))
    h.click("up-tray-app-Chat")
    assertEquals(visible, Vector("Chat"))
    update(Vector(apps.head, apps.last))
    assertEquals(visible, Vector("Input"))
    h.bounds("tray-app-Chat")
    h.click("auto-tray-app-Chat")
    assertEquals(h.sheet.bounds("tray-app-Chat"), None)
    h.edit(Edit.Screen(right))
    assertEquals(h.editor.values.settings.trayApps, TrayApps(Vector("Input"), Vector("Music")))
    h.click("reset-modules.tray_apps")
    assertEquals(h.state.settings.trayApps, TrayApps())
    assertEquals(visible, Vector("Music"))
  }

  test("module menu follows the row by keyboard, including compact and scrolled pages") {
    for (size <- Vector(full, Size(430, 535), Size(320, 360))) {
      val h = new Harness(size)
      h.find("bar.modules")
      h.key(Key.Enter)
      assertEquals(h.sheet.focused, Some("module-Launcher-Start"))
      assert(h.bounds("field-menu").bottom <= h.screen.panelBounds.h)
      h.key(Key.Down)
      h.key(Key.Escape)
      assertEquals(h.sheet.focused, Some("move-module-Launcher"))
      assertEquals(h.editor.undo.size, 0)
      h.key(Key.Enter)
      h.key(Key.Down)
      h.key(Key.Down)
      h.key(Key.Down)
      h.key(Key.Enter)
      assertEquals(h.sheet.focused, Some("move-module-Launcher"))
      assertEquals(h.editor.moved.map(_.module), Some(Module.Launcher))
      assert(!Groups.of(h.state.bar(left)).all.contains(Module.Launcher))
      assert(h.bounds("module-Launcher").bottom <= h.screen.panelBounds.h)
      h.key(Key.Enter)
      assertEquals(h.sheet.focused, Some("module-Launcher-off"))
      assert(h.bounds("field-menu").y >= 0)
      h.key(Key.Enter)
      assertEquals(h.editor.undo.size, 1)
      h.key(Key.Undo)
      assertEquals(h.state.bar(left), base.bar)
      h.key(Key.Redo)
      assert(!Groups.of(h.state.bar(left)).all.contains(Module.Launcher))
    }
  }

  test(
    "module names open settings, drag to hide, refill empty sections and preserve the last module"
  ) {
    val h = new Harness()
    h.click("page-modules")
    h.click("drag-module-Clock")
    assertEquals(h.editor.pane, Pane.Customize(Module.Clock))
    h.key(Key.AltLeft)
    h.drag("drag-module-Clock", "zone-off")
    assert(h.editor.isPage(Page.Modules))
    assertEquals(h.state.bar(left).center, Vector.empty[Module])
    assertEquals(h.state.bar(right), base.display(right))
    assertEquals(h.editor.undo.size, 1)
    h.drag("drag-module-Launcher", "module-Clock")
    assert(!h.state.bar(left).start.contains(Module.Launcher))
    h.drag("drag-module-Clock", "zone-Center")
    assertEquals(h.state.bar(left).center, Vector(Module.Clock))
    h.drag("drag-module-Launcher", "module-Clock")
    assertEquals(h.state.bar(left).center, Vector(Module.Clock, Module.Launcher))
    assertEquals(h.editor.undo.size, 4)
    h.click("reset-bar.modules")
    assertEquals(h.state.bar(left), base.bar)
    val last = new Harness(full, Settings(bar = Bar(start = Vector.empty, end = Vector.empty)))
    last.click("page-modules")
    last.drag("drag-module-Clock", "module-Launcher")
    last.click("move-module-Clock")
    last.click("module-Clock-off")
    assert(last.editor.popupMenu.nonEmpty)
    last.key(Key.Escape)
    assertEquals(last.editor.undo.size, 0)
    assertEquals(last.state.bar(left).center, Vector(Module.Clock))
  }

  test("module preview follows child buttons on the chosen display and clears after a move") {
    val h = new Harness()
    val other = new Screen(right, base.display(right), base.theme, Fixed)
    def sync(): Unit = Screen.previewModules(h.state, List(h.screen, other), h.time)
    h.click("page-modules")
    h.edit(Edit.Screen(right))
    val gear = h.bounds("customize-Clock")
    h.sheet.move(Point(gear.cx, gear.cy))
    h.screen.rail.advance(h.time)
    other.rail.advance(h.time)
    sync()
    assert(!h.screen.rail.needsFrame)
    assert(other.rail.needsFrame)
    assertEquals(SettingsPanel.modulePreview(h.sheet, h.editor, h.time), Some(Module.Clock))
    other.rail.advance(h.time)
    h.sheet.leave()
    sync()
    assert(other.rail.needsFrame)
    h.edit(Edit.MoveModule(Module.Clock, Some(Group.Start)))
    assertEquals(SettingsPanel.modulePreview(h.sheet, h.editor, h.time), Some(Module.Clock))
    assertEquals(SettingsPanel.modulePreview(h.sheet, h.editor, h.time + 1000000000L), None)
    h.edit(Edit.Screen(left))
    assert(h.editor.moved.isEmpty)
  }

  test("dragging a module across groups is atomic and reordering favorites never launches an app") {
    val pins = Vector("termi.desktop", "firefox.desktop", "org.gnome.Nautilus.desktop")
    val h = new Harness(full, base.copy(favorites = pins))
    h.click("page-modules")
    h.drag("drag-module-Launcher", "module-Clock")
    assertEquals(h.editor.values.bar(left).center, Vector(Module.Clock, Module.Launcher))
    assertEquals(h.editor.undo.size, 1)
    h.click("page-favorites")
    h.drag("drag-app-termi.desktop", "favorite-org.gnome.Nautilus.desktop")
    assertEquals(h.editor.values.settings.favorites, pins.tail :+ pins.head)
    assertEquals(h.editor.undo.size, 2)
    assert(h.effects.isEmpty)
    h.key(Key.Undo)
    assertEquals(h.editor.values.settings.favorites, pins)
  }

  test(
    "GUI commits preserve a running timer even when notification handling is disabled"
  ) {
    val h = new Harness()
    val playing = h.state.copy(time = ClockTools(timer = Countdown(90).toggle(1L)))
    val favorites = Vector("termi.desktop")
    val changed = Fields.favorites.set(Fields.osd.set(playing.preferences, false), favorites)
    val next = playing.committed(changed, server = true)
    assertEquals(next.inbox, playing.inbox)
    assertEquals(next.time, playing.time)
    assertEquals(next.apps.head.id, "termi.desktop")
    assertEquals(next.desktop, playing.desktop)
    assertEquals(next.info, playing.info)
    assert(next.popup.isEmpty)
    val off = Fields.notifications.set(changed, false)
    val stopped = next.committed(off, server = false)
    assert(stopped.inbox.entries.isEmpty)
    assertEquals(stopped.time, playing.time)
  }

  test("the rail still opens settings if launcher and status are both absent") {
    val cfg =
      base.copy(bar = Bar(start = Vector.empty, center = Vector(Module.Clock), end = Vector.empty))
    val h = new Harness(full, cfg)
    h.key(Key.Escape)
    h.screen.rail.move(Point(32, 96))
    val b = PointerButton.Secondary
    h.screen.rail.press(b)
    assertEquals(h.screen.rail.release(b), Some(Message.Toggle(Panel.Settings)))
  }

  test("wallpaper grid follows the chosen display, Esc steps back and a selection is undoable") {
    val h = new Harness()
    h.click("page-wallpaper")
    h.click("browse-wallpapers")
    assert(h.editor.browsing)
    assertEquals(h.sheet.focused, Some("background-0"))
    h.key(Key.Escape)
    assert(h.editor.isPage(Page.Wallpaper))
    assertEquals(h.sheet.focused, Some("browse-wallpapers"))
    h.key(Key.Enter)
    h.click("output-" + right)
    h.click("background-2")
    assertEquals(h.state.wallpaper(right), Background.Aurora)
    assertEquals(h.state.wallpaper(left), Background.External)
    assertEquals(h.editor.overrides.map(_.output), Vector(Some(right)))
    assert(h.editor.isPage(Page.Wallpaper))
    assertEquals(h.sheet.focused, Some("browse-wallpapers"))
    h.key(Key.Undo)
    assert(h.editor.overrides.isEmpty)
  }

  test("wallpaper search opens the picker even without a playlist and restores preview focus") {
    for (size <- List(full, Size(410, 525))) {
      val h = new Harness(size, base.copy(bar = Bar(wallpaperPlaylist = Playlist(Vector.empty))))
      h.find("wallpaper.source")
      assert(h.editor.isPage(Page.Wallpaper))
      assertEquals(h.sheet.focused, Some("browse-wallpapers"))
      h.click("wallpaper-next")
      assert(h.editor.isPage(Page.Wallpaper))
      h.sheet.requestFocus("browse-wallpapers")
      h.key(Key.Enter)
      assert(h.editor.browsing)
      h.sheet.requestFocus("custom-source")
      h.key(Key.Enter)
      h.key(Key.SelectAll)
      h.key(Key.Text("#184c71"))
      h.key(Key.Enter)
      assert(h.editor.isPage(Page.Wallpaper))
      assertEquals(h.state.wallpaper(left), Background.Solid(0x184c71))
      assertEquals(h.sheet.focused, Some("browse-wallpapers"))
      assert(h.state.bar(left).wallpaperPlaylist.items.isEmpty)
    }
  }

  test("search arrows keep the input caret and reveal the selected control on a compact layout") {
    val h = new Harness(Size(430, 535))
    h.key(Key.Find)
    h.key(Key.Text("services."))
    h.key(Key.Down)
    assertEquals(h.editor.highlighted, Some("match-services.audio"))
    h.key(Key.PageDown)
    val row = h.editor.highlighted.get
    assert(h.bounds(row).bottom <= h.screen.panelBounds.h)
    assertEquals(h.sheet.focused, Some("settings-filter"))
    h.key(Key.Enter)
    assert(h.editor.isPage(Page.Services))
    assertEquals(h.sheet.focused, Some("edit-" + row.stripPrefix("match-")))
    h.find("bar.modules")
    assertEquals(h.sheet.focused, Some("move-module-Launcher"))
    assert(h.bounds("move-module-Launcher").bottom <= h.screen.panelBounds.h)
    h.find("theme.preset")
    assertEquals(h.sheet.focused, Some("color-midnight"))
  }

  test(
    "a preset search selects the configured swatch and keyboard navigation can pin search results"
  ) {
    val cfg = base.copy(theme = Theme(preset = "fjord"))
    val h = new Harness(full, cfg)
    h.find("theme.preset")
    assertEquals(h.sheet.focused, Some("color-fjord"))
    h.click("page-favorites")
    assertEquals(h.sheet.focused, Some("app-filter"))
    h.key(Key.Text("fi"))
    h.key(Key.Down)
    val selected = h.editor.highlighted.get.stripPrefix("favorite-")
    h.key(Key.Enter)
    assertEquals(h.editor.values.settings.favorites, Vector(selected))
    assert(h.effects.isEmpty)
  }

  test("switch labels activate the entire row and the nested reset button takes priority") {
    val h = new Harness()
    h.click("theme.motion")
    assert(!h.editor.values.settings.theme.motion)
    h.click("reset-theme.motion")
    assert(h.editor.overrides.isEmpty)
    h.find("services.network")
    assertEquals(h.sheet.focused, Some("edit-services.network"))
    h.key(Key.Enter)
    assert(!h.editor.values.settings.services.network)
  }

  test(
    "a pause during a slider drag stays in the same undo step, a second immediate drag is separate"
  ) {
    val h = new Harness()
    val track = h.bounds("edit-theme.radius")
    def move(x: Float) = h.sheet.move(Point(x, track.cy)).foreach(h.emit)
    def press() = h.sheet.press(PointerButton.Primary).foreach(h.emit)
    def release() = h.sheet.release(PointerButton.Primary).foreach(h.emit)
    move(track.x + 25)
    press()
    h.time += 2000000000L
    move(track.x + 54)
    release()
    val first = h.editor.values
    assertEquals(h.editor.undo.size, 1)
    move(track.right - 18)
    press()
    release()
    assertEquals(h.editor.undo.size, 2)
    h.key(Key.Undo)
    assertEquals(h.editor.values, first)
    h.key(Key.Undo)
    assert(h.editor.overrides.isEmpty)
  }

  test("clearing either settings search restores the caret without a second click") {
    val h = new Harness()
    h.key(Key.Find)
    h.key(Key.Text("theme"))
    h.click("clear-settings-filter")
    assertEquals(h.sheet.focused, Some("settings-filter"))
    h.key(Key.Text("favorites"))
    h.key(Key.Enter)
    assertEquals(h.sheet.focused, Some("app-filter"))
    h.key(Key.Text("term"))
    h.click("clear-app-filter")
    assertEquals(h.sheet.focused, Some("app-filter"))
    assertEquals(h.editor.appFilter, "")
  }

  test("playlist controls edit and play independently of the other screen") {
    val h = new Harness()
    h.click("page-wallpaper")
    h.click("add-color")
    h.key(Key.SelectAll)
    h.key(Key.Text("#185F94"))
    h.key(Key.Enter)
    assertEquals(h.state.wallpaper(left), Background.Solid(0x185f94))
    assertEquals(h.state.wallpaper(right), Background.External)
    h.click("edit-wallpaper.playing")
    assert(h.state.bar(left).wallpaperPlaying)
    h.click("wallpaper-next")
    assertEquals(h.state.wallpaper(left), Background.Landscape)
    h.click("wallpaper.order-Shuffle")
    assertEquals(h.state.bar(left).wallpaperOrder, PlayOrder.Shuffle)
    h.click("edit-wallpaper.transitions")
    h.click("transition-Silver")
    assertEquals(
      h.state.bar(left).wallpaperTransitions,
      Transitions(Set(Transition.Ink, Transition.Silver)),
    )
    assertEquals(h.state.bar(right).wallpaperTransitions, Transitions.default)
    assertEquals(h.editor.previewStyle, Some(Transition.Silver))
    h.click("replay-transition")
    assertEquals(h.editor.previewStyle, Some(Transition.Ink))
    h.click("transition-Ink")
    h.click("replay-transition")
    assertEquals(h.editor.previewStyle, Some(Transition.Silver))
    h.click("transitions-none")
    assertEquals(h.editor.previewStyle, None)
    h.key(Key.Undo)
    assertEquals(h.editor.previewStyle, Some(Transition.Silver))
    h.key(Key.AltLeft)
    h.click("edit-wallpaper.playing")
    assert(!h.state.bar(left).wallpaperPlaying)
    assertEquals(h.state.wallpaper(left), Background.Landscape)
  }

  test("starting playback preserves a static source outside the list and supports an empty list") {
    val h = new Harness()
    h.click("page-wallpaper")
    h.click("edit-wallpaper.playing")
    assertEquals(h.state.wallpaper(left), Background.Landscape)
    assertEquals(h.state.bar(left).wallpaper, Background.External)
    assertEquals(h.editor.overrides.map(_.key), Vector("wallpaper.playing"))
    h.click("edit-wallpaper.playing")
    assertEquals(h.state.bar(left).wallpaper, Background.Landscape)
    val empty = new Harness(full, base.copy(bar = Bar(wallpaperPlaylist = Playlist(Vector.empty))))
    empty.click("page-wallpaper")
    empty.click("edit-wallpaper.playing")
    assert(empty.state.bar(left).wallpaperPlaying)
    assertEquals(empty.state.wallpaper(left), Background.External)
    empty.click("add-path")
    empty.key(Key.Text("/offline/风景.png"))
    empty.key(Key.Enter)
    assertEquals(empty.state.bar(left).wallpaperPlaylist.sources, Vector("/offline/风景.png"))
  }

  test("search opens duration in the effect picker and random replays pick another shader") {
    val h = new Harness()
    h.find("wallpaper.duration_ms")
    assertEquals(h.sheet.focused, Some("edit-wallpaper.duration_ms"))
    h.key(Key.Right)
    assertEquals(h.state.bar(left).wallpaperDuration, 1500)
    h.click("transitions-all")
    val first = h.editor.previewStyle
    assert(first.nonEmpty)
    assertEquals(h.state.bar(left).wallpaperTransitions, Transitions.all)
    h.click("replay-transition")
    assertNotEquals(h.editor.previewStyle, first)
    h.key(Key.Escape)
    assert(h.state.popup.isEmpty)
  }

  test("a delayed photo starts the full transition preview without changing the chosen pattern") {
    val a = Background.Image(java.nio.file.Paths.get("/a"))
    val b = Background.Image(java.nio.file.Paths.get("/b"))
    val list = Playlist(Vector(a, b, Background.Landscape))
    val h = new Harness(full, base.copy(bar = base.bar.copy(wallpaperPlaylist = list)))
    h.click("page-wallpaper")
    assertEquals(h.editor.resumePreview(a, b.source, 1L), None)
    h.click("edit-wallpaper.transitions")
    val editor = h.editor
    val loadedAt = editor.transitionEnd + 1000000000L
    assertEquals(editor.previewPair(a), Vector(a, b))
    assertEquals(editor.resumePreview(a, "/unrelated", loadedAt), None)
    val resumed = editor.resumePreview(a, b.source, loadedAt).get
    assertEquals(resumed.transitionEnd, loadedAt + 1400000000L)
    assertEquals(resumed.previewSeed, editor.previewSeed)
    assertEquals(resumed.previewStyle, editor.previewStyle)
  }

  test("each preview keeps its pattern through redraws and respects reduced motion") {
    val h = new Harness()
    h.click("page-wallpaper")
    h.click("edit-wallpaper.transitions")
    h.click("transitions-none")
    assertEquals(h.editor.transitionEnd, 0L)
    for (style <- Transition.values) {
      h.click("transition-" + style)
      assertEquals(h.editor.previewStyle, Some(style))
      val seed = h.editor.previewSeed
      val start = h.editor.previewAt
      h.layout()
      assertEquals(h.editor.previewSeed, seed)
      assertEquals(h.editor.transitionEnd, start + 1400000000L)
    }
    h.key(Key.AltLeft)
    h.click("page-appearance")
    h.click("edit-theme.motion")
    h.find("wallpaper.transitions")
    h.key(Key.Enter)
    assert(h.editor.previewStyle.nonEmpty)
    assertEquals(h.editor.transitionEnd, 0L)
  }

  test("wallpaper grid selects a paused custom playlist entry directly") {
    val list = Playlist(Vector(Background.Dunes, Background.Solid(0x751948)))
    val h = new Harness(full, base.copy(bar = base.bar.copy(wallpaperPlaylist = list)))
    h.click("page-wallpaper")
    h.click("wallpaper-next")
    assertEquals(h.state.wallpaper(left), Background.Dunes)
    h.emit(Message.Toggle(Panel.Wallpaper))
    h.click("background-1")
    assertEquals(h.state.wallpaper(left), list.items.last)
    h.emit(Message.ChangeWallpaper(1))
    assertEquals(h.state.wallpaper(left), Background.Dunes)
  }

  test("review copies a TOML snapshot by click or Ctrl+C without changing live settings") {
    import waike.shell.preferences.CopyTarget
    for (size <- Vector(Size(340, 460), Size(750, 700), full)) {
      val h = new Harness(size)
      h.edit(Edit.Navigate(Page.Review))
      assertEquals(h.sheet.bounds("copy-toml"), None)
      h.key(Key.Copy)
      assert(h.effects.isEmpty)
      h.edit(Edit.Change(Fields.opacity, 83))
      h.edit(Edit.Change(Fields.output(right).width, 59))
      val editor = h.editor
      h.click("copy-toml")
      val expected = List(Effect.CopyText(CopyTarget.Overrides, Overrides.toml(editor.values)))
      assertEquals(h.effects, expected)
      assertEquals(h.editor, editor)
      h.key(Key.Copy)
      assertEquals(h.effects, expected)
      assertEquals(h.editor, editor)
      h.edit(Edit.Navigate(Page.General))
      h.edit(Edit.Copy(CopyTarget.Overrides))
      assert(h.effects.isEmpty)
    }
  }

  test(
    "review previews the live reset result even when the display was pinned at the file default"
  ) {
    val h = new Harness(cfg = base.copy(language = Language.Chinese))
    val width = Fields.output(left).width
    h.edit(Edit.Inherit(width, false))
    h.edit(Edit.Change(Fields.defaults.width, 61))
    h.click("page-review")
    def tip(id: String) = {
      val r = h.bounds("review-bar.width/" + id)
      h.sheet.move(Point(r.x + 20, r.cy))
      h.sheet.tooltip.get._1
    }
    assertEquals(tip(left).title, "宽度 · 52 px")
    assertEquals(tip(left).gestures, "还原后跟随默认值 · 61 px")
    h.click("reset-bar.width/" + left)
    assertEquals(h.state.bar(left).width, 61)
    assert(width.inherited(h.editor.values))
    h.key(Key.Undo)
    h.edit(Edit.Inherit(Fields.output(right).width, true))
    assertEquals(tip(right).title, "宽度 · 跟随 · 61 px")
    assertEquals(tip(right).gestures, "还原为 47 px")
    h.click("reset-page")
    assert(h.editor.confirmReset)
    h.click("confirm")
    assertEquals(h.state.bar(left).width, 52)
    assertEquals(h.state.bar(right).width, 47)
    assert(h.editor.overrides.isEmpty)
    h.key(Key.Undo)
    assertEquals(h.editor.overrides.size, 3)
  }

  test("bulk reset can be cancelled and never follows a scope or contents change") {
    for (size <- Vector(Size(320, 360), full)) {
      val h = new Harness(size)
      h.edit(Edit.Change(Fields.opacity, 70))
      h.edit(Edit.Change(Fields.output(left).width, 60))
      h.edit(Edit.Section(Page.Review))
      val original = h.editor.values
      h.click("reset-page")
      assertEquals(h.sheet.focused, Some("cancel-reset"))
      h.key(Key.Enter)
      assert(!h.editor.confirmReset)
      assertEquals(h.editor.values, original)
      h.click("reset-page")
      h.key(Key.Escape)
      assert(!h.editor.confirmReset && h.editor.isPage(Page.Review))
      h.click("reset-page")
      h.click("review-scope-")
      assertEquals(h.editor.reviewScope, Some(""))
      assert(!h.editor.confirmReset)
      h.edit(Edit.ResetAll)
      assertEquals(h.editor.values, original)
      h.click("reset-page")
      h.key(Key.Undo)
      assert(!h.editor.confirmReset)
      h.edit(Edit.ResetAll)
      assertEquals(h.state.theme.opacity, .7f)
    }
  }

  test("review hover spans the card while restore and expand keep their own targets") {
    for (size <- List(full, Size(340, 460))) {
      val h = new Harness(size, base.copy(language = Language.Chinese))
      h.edit(Edit.Change(Fields.opacity, 80))
      h.edit(Edit.Change(Fields.favorites, Vector("probe.desktop")))
      h.edit(Edit.Section(Page.Review))
      val id = "review-theme.opacity/"
      val reset = "reset-theme.opacity"
      val r = h.bounds(id)
      assertEquals(r, h.bounds("item-" + id))
      for (x <- List(r.x + 1, h.bounds(reset).x - 4, r.right - 1)) {
        h.sheet.move(Point(x, r.cy))
        assertEquals(h.sheet.hovered, Some(id), s"$size $id at $x")
      }
      h.click(reset)
      assert(h.editor.isPage(Page.Review))
      assert(h.sheet.bounds(id).isEmpty)
      val list = "review-launcher.favorites/"
      h.click("expand-" + list)
      assert(h.bounds("details-" + list).y >= h.bounds(list).bottom)
    }
  }

  test("review summarizes a single moved module without counting shifted neighbours") {
    val h = new Harness(cfg = base.copy(language = Language.Chinese))
    h.click("page-modules")
    h.edit(Edit.MoveModule(Module.Launcher, Some(Group.Center)))
    h.click("page-review")
    val row = "review-bar.modules/" + left
    val r = h.bounds(row)
    h.sheet.move(Point(r.x + 30, r.cy))
    val summary = h.sheet.tooltip.get._1
    assert(summary.title.contains("主菜单") && summary.title.contains("中部 2"))
    assert(summary.gestures.contains("顶部 1"))
    h.sheet.requestFocus("expand-" + row)
    h.key(Key.Enter)
    h.bounds("details-" + row)
    h.key(Key.Enter)
    assertEquals(h.sheet.bounds("details-" + row), None)
  }

  test("review expands structured changes independently, including equal-sized lists") {
    val field = Fields.notificationRules
    val initialRule = NotificationRule("Files")
    val h = new Harness(cfg =
      base.copy(services = base.services.copy(notificationRules = Vector(initialRule)))
    )
    h.edit(Edit.Change(field, Vector(initialRule.copy(sound = false))))
    h.edit(Edit.Change(Fields.output(left).wallpaperPlaylist, Playlist(Vector(Background.Dunes))))
    h.edit(Edit.Change(Fields.output(right).wallpaperPlaylist, Playlist(Vector(Background.Aurora))))
    h.click("page-review")
    val before = h.editor.values
    val rule = "review-notifications.rules/"
    val list = "review-wallpaper.playlist/"
    h.click("expand-" + rule)
    h.bounds("details-" + rule)
    h.click("expand-" + list + left)
    h.bounds("details-" + list + left)
    assertEquals(h.sheet.bounds("details-" + list + right), None)
    h.click("expand-" + rule)
    assertEquals(h.sheet.bounds("details-" + rule), None)
    h.click(list + left)
    assert(h.editor.isPage(Page.Wallpaper))
    h.key(Key.AltLeft)
    h.bounds("details-" + list + left)
    assertEquals(h.editor.values, before)
    h.click("expand-" + list + left)
    assertEquals(h.sheet.bounds("details-" + list + left), None)
  }

  test("review groups defaults with global edits and keeps disabled or offline outputs distinct") {
    val h = new Harness()
    val offline = "HDMI-A-3"
    h.edit(Edit.Change(Fields.opacity, 83))
    h.edit(Edit.Change(Fields.defaults.width, 64))
    h.click("page-review")
    assertEquals(h.editor.reviewGroups.map(_._1), Vector(""))
    assert(h.sheet.bounds("review-scope-").isEmpty)
    assertEquals(h.state.bar(left).width, 64)
    assert(h.sheet.bounds("review-bar.width/" + left).isEmpty)
    h.edit(Edit.Inherit(Fields.output(offline).width, follow = false))
    h.edit(Edit.Change(Fields.output(offline).enabled, false))
    assertEquals(h.editor.reviewGroups.map((n, fs) => n -> fs.size), Vector("" -> 2, offline -> 2))
    val header = h.bounds("review-scope-" + offline)
    h.sheet.move(Point(header.cx, header.cy))
    assert(h.sheet.tooltip.exists(_._1.title.contains("Offline")))
    h.click("review-scope-")
    h.key(Key.Copy)
    val text = h.effects.collectFirst { case Effect.CopyText(_, value) => value }.get
    assert(!text.contains(offline))
    assertEquals(Settings.parse(text).bar.width, 64)
    assertEquals(Settings.parse(text).theme.opacity, .83f)
    h.click("reset-page")
    assert(h.editor.confirmReset)
    assertEquals(h.editor.reviewed.size, 2)
    h.click("confirm")
    assert(h.editor.reviewed.isEmpty)
    assertEquals(h.state.bar(left).width, base.bar.width)
    assertEquals(h.state.bar(offline).width, 64)
    h.key(Key.AltLeft)
    assert(h.editor.isPage(Page.Review))
    assert(h.sheet.bounds("review-scope-" + offline).isEmpty)
    assert(h.sheet.focused.exists(_.endsWith("/" + offline)))
    h.key(Key.Undo)
    assertEquals(h.editor.overrides.size, 4)
  }

  test("a display review restores its row, copies only that display and resets in one step") {
    import waike.shell.preferences.CopyTarget
    for (size <- Vector(Size(340, 460), full)) {
      val h = new Harness(size)
      h.edit(Edit.Change(Fields.output(left).width, 62))
      h.edit(Edit.Change(Fields.output(right).width, 68))
      h.edit(Edit.Change(Fields.output(right).margin, 13))
      h.edit(Edit.Section(Page.Review))
      val header = "review-scope-" + right
      val row = "review-bar.width/" + right
      h.sheet.reveal(header)
      val before = h.bounds(header)
      h.click(header)
      assertEquals(h.editor.reviewScope, Some(right))
      assertEquals(h.editor.output, left)
      assert(h.sheet.bounds("review-bar.width/" + left).isEmpty)
      assert(h.bounds("copy-toml").right <= h.bounds("reset-page").x)
      h.click(row)
      assertEquals(h.editor.output, right)
      h.key(Key.AltLeft)
      assertEquals(h.editor.reviewScope, Some(right))
      assertEquals(h.sheet.focused, Some(row))
      h.click("copy-toml")
      val copy = h.effects
      val text = copy.collectFirst { case Effect.CopyText(CopyTarget.Overrides, value) =>
        value
      }.get
      val parsed = Settings.parse(text)
      assertEquals(parsed.outputs.keySet, Set(right))
      assertEquals(parsed.display(right).width, 68)
      assertEquals(parsed.display(right).margin, 13)
      h.key(Key.Copy)
      assertEquals(h.effects, copy)
      val previous = h.editor.values
      h.click("reset-page")
      assertEquals(h.editor.values, previous)
      assertEquals(h.sheet.focused, Some("cancel-reset"))
      assert(h.bounds("cancel-reset").right <= h.bounds("confirm").x)
      h.click("confirm")
      assertEquals(h.state.bar(right), base.display(right))
      assertEquals(h.state.bar(left).width, 62)
      assertEquals(h.editor.reviewScope, Some(right))
      assert(h.editor.reviewed.isEmpty)
      assert(h.sheet.bounds("copy-toml").isEmpty)
      h.key(Key.Copy)
      assert(h.effects.isEmpty)
      h.edit(Edit.ResetAll)
      assertEquals(h.state.bar(left).width, 62)
      h.key(Key.Undo)
      assertEquals(h.editor.values, previous)
      h.click("back")
      assertEquals(h.sheet.focused, Some(header))
      assertEquals(h.bounds(header), before)
    }
  }

  test("copying a path gives temporary feedback and never offers a session-only state path") {
    import waike.shell.preferences.{CopyFeedback, CopyTarget}
    val h = new Harness(cfg = base.copy(gui = GuiSettings(remember = false)))
    h.state = h.state.copy(configPath = Some("/read only/配置.toml"), statePath = Some("/ignored"))
    h.edit(Edit.Navigate(Page.General))
    assertEquals(h.sheet.bounds("copy-StatePath"), None)
    h.click("copy-ConfigPath")
    assertEquals(h.effects, List(Effect.CopyText(CopyTarget.ConfigPath, "/read only/配置.toml")))
    val done = CopyFeedback(CopyTarget.ConfigPath, true, h.time + 1000L)
    val state = h.state.withEditor(h.editor.copy(feedback = Some(done)))
    assertEquals(Controller.deadline(state), done.until)
    assertEquals(Controller.tick(state, None, done.until).model.editor, Some(h.editor))
    h.edit(Edit.Copy(CopyTarget.StatePath))
    assert(h.effects.isEmpty)
  }

  test("favorites share the index while typing and refresh when installed apps or pins change") {
    val missing = "old.desktop"
    val h = new Harness(cfg = base.copy(favorites = Vector(missing)))
    h.click("page-favorites")
    val initial = h.editor.index
    assertEquals(h.editor.matchingApps.head.id, missing)
    assert(!initial.installed.contains(missing))
    h.key(Key.Text("old"))
    assert(h.editor.index eq initial)
    val installed = waike.desktop.Application(missing, "Reinstalled", "old", None)
    h.state = h.state.withResults(installed +: h.state.apps, h.state.desktop)
    h.layout()
    assert(h.editor.index ne initial)
    assertEquals(h.editor.index.installed(missing), installed)
    assert(h.editor.matchingApps.contains(installed))
    h.key(Key.Enter)
    assert(!h.editor.index.positions.contains(missing))
    h.key(Key.Undo)
    assertEquals(h.editor.index.positions.get(missing), Some(0))
  }

  test("command rows accept hover and clicks all the way to the card edges") {
    for (size <- List(full, Size(420, 480), Size(320, 360))) {
      val h = new Harness(size)
      h.edit(Edit.Section(Page.Actions))
      for (f <- Fields.commands) {
        val id = "edit-" + f.key
        h.sheet.reveal(id)
        val r = h.bounds(f.key)
        assertEquals(h.bounds(id), r)
        for (x <- List(r.x + 1, r.right - 1)) {
          h.sheet.move(Point(x, r.cy))
          assertEquals(h.sheet.hovered, Some(id), s"$size $id at $x")
        }
      }
      h.sheet.press(PointerButton.Primary).foreach(h.emit)
      h.sheet.release(PointerButton.Primary).foreach(h.emit)
      assert(h.editor.pane.isInstanceOf[Pane.Command])
    }
  }

  test("command and shortcut controls own their clicks independently of the row") {
    val items = Vector(Shortcut("One", List("one")), Shortcut("Two", List("two")))
    val h = new Harness(cfg = base.copy(shortcuts = items))
    h.edit(Edit.Section(Page.Actions))
    h.edit(Edit.Change(Fields.lock, List("swaylock")))
    assertEquals(h.bounds("edit-commands.lock"), h.bounds("commands.lock"))
    h.click("reset-commands.lock")
    assertEquals(h.state.settings.commands.lock, base.commands.lock)
    h.click("up-shortcut-0")
    h.click("down-shortcut-1")
    assert(h.editor.isPage(Page.Actions))
    assertEquals(h.state.settings.shortcuts, items)
    h.click("delete-shortcut-0")
    assertEquals(h.state.settings.shortcuts, items.tail)
    assert(h.editor.isPage(Page.Actions))
    h.click("edit-commands.suspend")
    assert(h.editor.pane.isInstanceOf[Pane.Command])
  }

  test("command drafts preserve literal arguments, cancel, clear and undo without execution") {
    val h =
      new Harness(cfg = base.copy(commands = Commands(suspend = Nil, logout = List("quit", "now"))))
    h.find("commands.suspend")
    h.key(Key.Enter)
    h.click("argument-0")
    h.key(Key.SelectAll)
    h.key(Key.Text("my command"))
    h.click("add-argument")
    h.key(Key.Text("a b"))
    h.click("add-argument")
    assertEquals(h.state.settings.commands.suspend, Nil)
    h.click("save-draft")
    assertEquals(h.state.settings.commands.suspend, List("my command", "a b", ""))
    assert(h.effects.isEmpty)
    h.key(Key.Undo)
    assertEquals(h.state.settings.commands.suspend, Nil)
    h.click("edit-commands.logout")
    h.click("remove-argument-1")
    h.click("remove-argument-0")
    h.click("save-draft")
    assert(h.state.settings.commands.logout.isEmpty)
    h.click("edit-commands.lock")
    h.click("remove-argument-0")
    h.key(Key.Escape)
    assertEquals(h.state.settings.commands.lock, base.commands.lock)
  }

  test("create, reorder, edit and delete shortcuts with keywords") {
    val h = new Harness()
    h.click("page-actions")
    for (name <- List("One", "Two")) {
      h.click("edit-launcher.shortcuts")
      h.key(Key.Text(name))
      h.click("save-draft")
      assert(h.editor.pane.isInstanceOf[waike.shell.preferences.Pane.Command])
      h.click("argument-0")
      h.key(Key.Text("open"))
      h.click("add-keyword")
      h.key(Key.Text("a, b"))
      h.click("save-draft")
    }
    h.click("up-shortcut-1")
    assertEquals(h.state.settings.shortcuts.map(_.name), Vector("Two", "One"))
    h.click("shortcut-0")
    h.click("shortcut-icon")
    h.key(Key.Text("files"))
    h.click("save-draft")
    assertEquals(
      h.state.settings.shortcuts.head,
      Shortcut("Two", List("open"), icon = "files", keywords = Vector("a, b")),
    )
    h.click("delete-shortcut-0")
    assertEquals(h.state.settings.shortcuts.map(_.name), Vector("One"))
    assert(h.effects.isEmpty)
  }

  test("type a custom font, precise duration, offline target and desktop ID on compact screens") {
    val h = new Harness(Size(420, 550))
    def typeValue(s: String): Unit = {
      assertEquals(h.sheet.focused, Some("draft-value"))
      h.key(Key.Text(s))
      h.key(Key.Enter)
    }
    h.find("theme.font")
    h.key(Key.Enter)
    typeValue("Source Han Sans")
    assertEquals(h.state.theme.font, "Source Han Sans")
    h.find("osd.duration_ms")
    h.click("value-osd.duration_ms")
    assertEquals(h.editor.pane.asInstanceOf[Pane.Input].text, "1.45")
    typeValue("1.423")
    assertEquals(h.state.settings.services.indicators.durationMs, 1423)
    h.find("osd.output")
    h.click("name-osd-output")
    typeValue("Desk.2")
    assertEquals(h.state.settings.services.indicators.output, "Desk.2")
    h.find("launcher.favorites")
    h.click("pin-id")
    typeValue("future.desktop")
    assertEquals(h.state.settings.favorites, Vector("future.desktop"))
    h.find("notifications.muted_apps")
    h.key(Key.Enter)
    typeValue("未来应用")
    assert(h.state.settings.services.muted("未来应用"))
  }

  test("a toggle owns its label, whitespace and track across a pointer gesture") {
    for (size <- List(full, Size(420, 480), Size(320, 360))) {
      val h = new Harness(size, base.copy(language = Language.Chinese))
      h.edit(Edit.Section(Page.Services))
      val f = Fields.tray
      val id = "edit-" + f.key
      h.sheet.reveal(f.key)
      val r = h.bounds(f.key)
      val label = h.bounds("label-" + f.key)
      assertEquals(h.bounds(id), r)
      val start = Point(label.cx, label.cy)
      val end = Point(r.right - 30, r.cy)
      for (
        point <- List(
          start,
          end,
          Point(r.x + 1, r.cy),
          Point(r.right - 1, r.cy),
          Point(label.right + 3, r.cy),
        )
      ) {
        h.sheet.move(point)
        assertEquals(h.sheet.hovered, Some(id), s"$size $point")
        assert(h.sheet.tooltip.get._1.gestures.contains(f.key))
      }
      val before = f.get(h.editor.values)
      h.sheet.move(start)
      h.sheet.press(PointerButton.Primary).foreach(h.emit)
      h.sheet.move(end)
      h.sheet.release(PointerButton.Primary).foreach(h.emit)
      assertEquals(f.get(h.editor.values), !before)
      assertEquals(h.sheet.focused, Some(id))
      val reset = h.bounds("reset-" + f.key)
      assertEquals(h.bounds("label-" + f.key), label)
      h.sheet.move(start)
      h.sheet.press(PointerButton.Primary).foreach(h.emit)
      h.sheet.move(Point(reset.cx, reset.cy))
      assertEquals(h.sheet.hovered, Some("reset-" + f.key))
      assertEquals(h.sheet.release(PointerButton.Primary), None)
      h.key(Key.Tab(false))
      assertEquals(h.sheet.focused, Some("reset-" + f.key))
      h.key(Key.Enter)
      assertEquals(f.get(h.editor.values), before)
      assertEquals(h.sheet.bounds("reset-" + f.key), None)
      h.sheet.requestFocus(id, showRing = true)
      h.key(Key.Text(" "))
      assertEquals(f.get(h.editor.values), !before)
      h.key(Key.Enter)
      assertEquals(f.get(h.editor.values), before)
    }
  }

  test("compact switch descriptions remain part of the row below the inheritance shortcut") {
    for (size <- List(Size(320, 360), Size(420, 480))) {
      val h = new Harness(size, base.copy(language = Language.Chinese))
      val field = Fields.output(left).previews
      h.find(field.key)
      val id = "edit-" + field.key
      val row = h.bounds(id)
      val icon = h.bounds("inherit-" + field.key)
      val point = Point(icon.cx, row.bottom - 12)
      assert(point.y > icon.bottom)
      h.sheet.move(point)
      assertEquals(h.sheet.hovered, Some(id))
      h.sheet.press(PointerButton.Primary).foreach(h.emit)
      h.sheet.release(PointerButton.Primary).foreach(h.emit)
      assert(!field.get(h.editor.values))
      assert(h.editor.popupMenu.isEmpty)
      assertEquals(h.bounds(id), row)
    }
  }

  test("a display row exposes a separate inheritance shortcut with no extra tab stop") {
    for (size <- List(full, Size(420, 480), Size(320, 360))) {
      val h = new Harness(size, base.copy(language = Language.Chinese))
      h.edit(Edit.Section(Page.Bar))
      val f = Fields.output(left).reserve
      val id = "edit-" + f.key
      val link = "inherit-" + f.key
      h.sheet.reveal(f.key)
      val row = h.bounds(id)
      val icon = h.bounds(link)
      val label = h.bounds("label-" + f.key)
      assertEquals(icon.size, Size(28, 28))
      assert(icon.right < label.right && icon.y >= row.y && icon.bottom <= row.bottom)
      h.sheet.move(Point(icon.cx, icon.cy))
      assertEquals(h.sheet.hovered, Some(link))
      assert(h.sheet.tooltip.get._1.title.contains("跟随默认值"))
      h.sheet.press(PointerButton.Primary)
      h.sheet.move(Point(icon.right + 4, icon.cy))
      assertEquals(h.sheet.hovered, Some(id))
      assertEquals(h.sheet.release(PointerButton.Primary), None)
      h.sheet.requestFocus(id, showRing = true)
      h.key(Key.ContextMenu)
      assertEquals(h.sheet.focused, Some("field-follow"))
      h.key(Key.Escape)
      assertEquals(h.sheet.focused, Some(id))
      h.click(link)
      h.click("field-pin")
      assert(!f.inherited(h.editor.values))
      assertEquals(f.get(h.editor.values), base.bar.reserve)
      assertEquals(h.bounds(link), icon)
      assertEquals(h.bounds("label-" + f.key), label)
      h.sheet.requestFocus(id, showRing = true)
      h.key(Key.Tab(false))
      assertEquals(h.sheet.focused, Some("reset-" + f.key))
      h.click("reset-" + f.key, PointerButton.Secondary)
      assertEquals(h.sheet.focused, Some("field-pin"))
      h.click("field-follow")
      assert(f.inherited(h.editor.values))
      assert(h.editor.overrides.isEmpty)
      h.edit(Edit.Screen(""))
      h.sheet.reveal(f.key)
      assert(h.sheet.bounds(link).isEmpty)
      val name = h.bounds("label-" + f.key)
      h.sheet.move(Point(name.cx, name.cy))
      assertEquals(h.sheet.hovered, Some(id))
      assert(h.sheet.tooltip.get._1.gestures.contains("影响"))
    }
  }

  test("display labels open a contextual menu without stealing switch clicks") {
    val h = new Harness()
    h.click("page-bar")
    val field = Fields.output(left).reserve
    val label = h.bounds("label-bar.reserve")
    h.sheet.move(Point(label.x + 8, label.cy))
    h.sheet.press(PointerButton.Primary)
    h.sheet.release(PointerButton.Primary).foreach(h.emit)
    assertEquals(
      h.editor.popupMenu.collect { case preferences.SettingsMenu.Inheritance(f, _) => f.key },
      Some(field.key),
    )
    assert(h.editor.overrides.isEmpty)
    h.click("field-pin")
    assert(!field.inherited(h.editor.values))
    assertEquals(field.get(h.editor.values), base.bar.reserve)
    h.click("label-bar.reserve")
    assertEquals(field.get(h.editor.values), !base.bar.reserve)
    h.click("label-bar.reserve", PointerButton.Secondary)
    assertEquals(h.sheet.focused, Some("field-pin"))
    assert(h.sheet.bounds("field-restore").isEmpty)
    h.click("page-general")
    assert(h.editor.isPage(Page.Bar) && h.editor.popupMenu.isEmpty)
    h.click("label-bar.reserve", PointerButton.Secondary)
    h.click("field-follow")
    assert(h.editor.overrides.isEmpty)
    h.key(Key.Undo)
    assertEquals(field.get(h.editor.values), !base.bar.reserve)
  }

  test("context key works from slider children, confines focus, clamps to the sheet and returns") {
    for (size <- Vector(full, Size(320, 360))) {
      val h = new Harness(size)
      h.find("bar.width")
      h.sheet.requestFocus("more-bar.width", showRing = true)
      h.key(Key.ContextMenu)
      assertEquals(h.sheet.focused, Some("field-follow"))
      val r = h.bounds("field-menu")
      assert(
        r.x >= 0 && r.y >= 0 && r.right <= h.screen.panelBounds.w && r.bottom <= h.screen.panelBounds.h
      )
      h.sheet.advance(h.time)
      assertNotEquals(h.sheet.paintedBounds("field-menu"), Some(r))
      h.sheet.advance(h.time + 400000000L)
      assertEquals(h.sheet.paintedBounds("field-menu"), Some(r))
      h.key(Key.Tab(true))
      assertEquals(h.sheet.focused, Some("field-pin"))
      h.key(Key.Enter)
      assertEquals(h.sheet.focused, Some("more-bar.width"))
      assert(!Fields.output(left).width.inherited(h.editor.values))
      h.key(Key.ContextMenu)
      h.key(Key.Escape)
      assertEquals(h.sheet.focused, Some("more-bar.width"))
      assert(h.editor.isPage(Page.Bar))
      h.key(Key.Undo)
      assert(h.editor.overrides.isEmpty)
    }
  }

  test("save indicators update in place and retry leaves the editor and temporary values intact") {
    val h = new Harness(full, base.copy(language = Language.Chinese))
    val display = Fields.output(left)
    h.click("page-bar")
    val saved = h.editor.values
    h.edit(Edit.Change(display.width, 68))
    h.edit(Edit.Change(Fields.remember, false))
    val pending = h.editor.values
    h.edit(Edit.Change(display.margin, 12))
    val current = h.editor.values
    def hint(id: String) = {
      val r = h.bounds(id)
      h.sheet.move(Point(r.cx, r.cy))
      h.sheet.tooltip.get._1.gestures
    }
    val saving = SaveState(Some(saved), Some(pending))
    h.state = h.state.copy(saves = saving)
    h.layout()
    assertEquals(hint("reset-bar.width"), "")
    assert(hint("reset-bar.margin").contains("仅本次会话"))
    h.state = h.state.copy(saves = saving.copy(slow = true))
    h.layout()
    assert(hint("reset-bar.width").contains("正在保存"))
    h.state = h.state.copy(saves = saving.completed(pending, Some("full")))
    h.layout()
    assert(hint("label-bar.width").contains("未能保存"))
    assert(hint("label-bar.margin").contains("仅本次会话"))
    h.click("retry")
    assertEquals(h.effects, List(Effect.RetrySave))
    assertEquals(h.editor.values, current)
    h.state = h.state.copy(saves = saving.completed(pending, None))
    h.layout()
    assertEquals(h.sheet.bounds("retry"), None)
    assertEquals(hint("reset-bar.width"), "")
    assert(hint("reset-bar.margin").contains("仅本次会话"))
  }

  test("temporary changes compare with the frozen snapshot, including resets and display pins") {
    val h =
      new Harness(cfg = base.copy(gui = GuiSettings(remember = false), language = Language.English))
    val initial = h.editor.values
    val saved = Fields.refresh.set(initial, 90)
    val frozen = Fields.opacity.set(initial, 82)
    h.state = h.state.copy(saves = SaveState(Some(saved), Some(frozen)))
    h.edit(Edit.Section(Page.General))
    assert(h.editor.overrides.isEmpty)
    h.click("temporary-changes")
    assertEquals(h.editor.pane, Pane.Temporary)
    val opacity = h.bounds("review-theme.opacity/")
    h.sheet.move(Point(opacity.cx, opacity.cy))
    assert(h.sheet.tooltip.exists(_._1.gestures.contains("82%")))
    assert(h.sheet.bounds("review-general.refresh_seconds/").isEmpty)
    assert(h.sheet.bounds("reset-page").isEmpty)
    h.click("review-theme.opacity/")
    assert(h.editor.isPage(Page.Appearance))
    h.key(Key.AltLeft)
    assertEquals(h.editor.pane, Pane.Temporary)
    h.key(Key.AltLeft)
    assert(h.editor.isPage(Page.General))
    h.state = h.state.copy(saves = h.state.saves.completed(frozen, None))
    h.edit(Edit.Change(Fields.opacity, 82))
    assert(h.sheet.bounds("temporary-changes").isEmpty)
    h.edit(Edit.Change(Fields.favorites, Vector("example.desktop")))
    assert(Fields.output(left).width.inherited(h.editor.values))
    h.edit(Edit.Inherit(Fields.output(left).width, false))
    h.click("temporary-changes")
    assert(h.bounds("review-bar.width/" + left).h > 0)
    assert(h.sheet.bounds("reset-bar.width/" + left).isEmpty)
    h.click("expand-review-launcher.favorites/")
    assert(h.bounds("details-review-launcher.favorites/").h > 0)
    h.key(Key.AltLeft)
    h.click("edit-gui.remember")
    assert(h.state.settings.gui.remember)
    assert(h.sheet.bounds("temporary-changes").isEmpty)
  }

  test("General only exposes current settings and handles reload on its main page") {
    val h = new Harness()
    h.edit(Edit.Reload)
    assertEquals(h.effects, Nil)
    h.click("page-general")
    h.click("reload-config")
    assertEquals(h.effects, List(Effect.Reload))
    assert(h.editor.isPage(Page.General))
    assertEquals(h.sheet.bounds("edit-gui.fixed"), None)
    assertEquals(h.sheet.bounds("edit-gui.outputs"), None)
    h.click("edit-gui.remember")
    h.edit(Edit.ShowTemporary)
    assertEquals(h.editor.pane, Pane.Temporary)
    h.edit(Edit.Reload)
    assertEquals(h.effects, Nil)
  }

  test("the last reload error stays with the config path across panel reopen") {
    val h = new Harness()
    h.edit(Edit.Section(Page.General))
    assertEquals(h.sheet.bounds("reload-error"), None)
    h.state = h.state.copy(reloadError = Some("invalid bar.width"))
    h.layout()
    assert(h.bounds("reload-error").h > 0)
    h.key(Key.Escape)
    h.emit(Message.Toggle(Panel.Settings))
    h.edit(Edit.Section(Page.General))
    val r = h.bounds("reload-error")
    h.sheet.move(Point(r.cx, r.cy))
    assert(h.sheet.tooltip.exists(_._1.title.contains("bar.width")))
    val reloaded = h.state.reloaded(h.state.preferences)
    assertEquals(reloaded.reloadError, None)
    assertEquals(reloaded.popup, None)
  }

  test("display restore follows the live default or restores an explicit TOML override") {
    val h = new Harness(full, base.copy(language = Language.Chinese))
    h.click("page-bar")
    h.edit(Edit.Change(Fields.defaults.width, 64))
    h.edit(Edit.Change(Fields.output(left).width, 72))
    def restoreHint = {
      val r = h.bounds("reset-bar.width")
      h.sheet.move(Point(r.cx, r.cy))
      h.sheet.tooltip.get._1.title
    }
    assert(restoreHint.contains("64 px"))
    h.click("reset-bar.width")
    assertEquals(h.state.bar(left).width, 64)
    assert(Fields.output(left).width.inherited(h.editor.values))
    h.click("output-" + right)
    h.click("label-bar.width", PointerButton.Secondary)
    h.click("field-follow")
    assertEquals(h.state.bar(right).width, 64)
    assert(restoreHint.contains("47 px"))
    h.click("label-bar.width", PointerButton.Secondary)
    h.click("field-restore")
    assertEquals(h.state.bar(right).width, 47)
    assert(!Fields.output(right).width.inherited(h.editor.values))
  }

  test("settings dwell reveals the source and available inheritance gestures") {
    val cfg = base.copy(language = Language.Chinese)
    val h = new Harness(full, cfg, declared = Set("bar.width"))
    h.click("page-bar")
    val b = h.bounds("label-bar.width")
    val s = h.screen
    s.pointer(h.sheet, Point(b.cx, b.cy), h.time)
    val tip = h.sheet.tooltip.get._1
    assertEquals(tip.title, "宽度 · 跟随默认值")
    assert(
      tip.gestures.contains("bar.width") && tip.gestures.contains("TOML") && tip.gestures.contains(
        "右键"
      )
    )
    s.showHint(s.hintDeadline)
    assertEquals(s.hintDetail, 0f)
    val expand = s.hintDeadline
    assert(expand < Long.MaxValue)
    s.showHint(expand)
    s.showHint(expand + 500000000L)
    assertEquals(s.hintDetail, 1f)
    h.click("label-bar.side", PointerButton.Secondary)
    assert(h.editor.popupMenu.nonEmpty)
    h.key(Key.Escape)
    assert(h.editor.overrides.isEmpty)
    h.edit(Edit.Screen(""))
    h.click("label-bar.width", PointerButton.Secondary)
    assert(h.editor.popupMenu.isEmpty)
  }

  test("default impact counts connected followers per field, even for equal pins") {
    val h = new Harness(cfg = base.copy(language = Language.Chinese))
    def tip(id: String) = {
      val r = h.bounds(id)
      h.sheet.move(Point(r.cx, r.cy))
      h.sheet.tooltip.get._1
    }
    h.click("page-bar")
    h.click("more-bar.width")
    h.click("less-bar.width")
    assertEquals(h.state.bar(left).width, base.bar.width)
    h.click("output-")
    assert(tip("label-bar.width").gestures.contains("影响 0 块屏幕"))
    h.click("more-bar.width")
    assertEquals(tip("default-impact").title, "影响 0 块屏幕 · 宽度")
    h.click("more-bar.margin")
    assert(tip("default-impact").title.startsWith("影响 2 块屏幕"))
    assert(tip("default-impact").gestures.contains(right))
    h.state = h.state.copy(connected = Vector(left))
    h.layout()
    assert(tip("default-impact").title.startsWith("影响 1 块屏幕"))
    assertEquals(tip("default-impact").gestures, left)
    h.click("output-" + left)
    assertEquals(h.sheet.bounds("default-impact"), None)
    h.click("output-")
    h.click("reset-page")
    assertEquals(h.editor.defaultChanges.toSet, Set("bar.margin", "bar.width"))
    assert(tip("default-impact").title.startsWith("影响 1 块屏幕"))
    h.key(Key.Undo)
    assert(tip("default-impact").title.startsWith("影响 1 块屏幕"))
  }

  test("profiles show only independent settings and open the correct display and subpage") {
    val h = new Harness()
    h.click("page-bar")
    h.edit(Edit.Inherit(Fields.output(left).width, false))
    h.edit(Edit.Inherit(Fields.output(right).trayLimit, false))
    h.state = h.state.copy(connected = Vector(left))
    h.layout()
    h.click("display-more")
    h.click("display-profiles")
    assertEquals(h.editor.pane, Pane.Profiles)
    h.bounds("profile-bar.width/" + left)
    h.bounds("follow-bar.side/" + right)
    assertEquals(h.sheet.bounds("profile-bar.margin/" + left), None)
    h.click("profile-modules.tray_limit/" + right)
    assertEquals(h.editor.output, right)
    assertEquals(h.editor.pane, Pane.Customize(Module.Tray))
    assertEquals(h.sheet.focused, Some("edit-modules.tray_limit"))
    h.key(Key.AltLeft)
    assertEquals(h.editor.pane, Pane.Profiles)
    h.click("follow-bar.width/" + right)
    assert(Fields.output(right).width.inherited(h.editor.values))
    assertEquals(h.sheet.bounds("profile-bar.width/" + right), None)
    h.click("undo")
    assertEquals(h.editor.values.bar(right).width, 47)
    h.click("follow-bar.width/" + left)
    assert(Fields.output(left).width.inherited(h.editor.values))
    h.click("choose-display-")
    assertEquals(h.editor.output, "")
  }

  test("copying a layout from the display menu changes only other connected displays") {
    val h = new Harness(cfg = base.copy(outputs = base.outputs.updated("offline", Bar(width = 45))))
    h.state = h.state.copy(connected = Vector(left, right))
    h.edit(Edit.Section(Page.Bar))
    h.click("display-more")
    h.click("copy-outputs")
    assertEquals(h.state.bar(right).width, base.bar.width)
    assertEquals(h.state.bar("offline").width, 45)
    assert(h.editor.popupMenu.isEmpty)
    h.key(Key.Undo)
    assertEquals(h.state.bar(right), base.display(right))
    h.click("page-wallpaper")
    h.click("display-more")
    assertEquals(h.sheet.bounds("copy-outputs"), None)
  }

  test("wallpaper player and playlist pins open the same inheritance menu as setting rows") {
    val h = new Harness()
    h.click("page-wallpaper")
    val screen = Fields.output(left)
    for (field <- Vector(screen.wallpaper, screen.wallpaperPlaying, screen.wallpaperPlaylist)) {
      h.edit(Edit.Inherit(field, false))
      h.click("pin-" + field.key)
      assertEquals(h.sheet.focused, Some("field-pin"))
      h.click("field-follow")
      assert(field.inherited(h.editor.values))
      assertEquals(h.sheet.bounds("pin-" + field.key), None)
    }
    h.click("edit-wallpaper.transitions")
    h.click("transitions-none")
    assertEquals(h.editor.previewStyle, None)
    h.click("output-")
    assertEquals(h.editor.previewStyle, Some(Transition.Ink))
    h.click("transition-Silver")
    assertEquals(h.editor.defaultChanges, Vector("wallpaper.transitions"))
    assertEquals(h.state.bar(left).wallpaperTransitions, Transitions.none)
    h.click("output-" + left)
    assertEquals(h.editor.previewStyle, None)
  }

  test("the display picker keeps defaults in reach and scrolls to the selected connector") {
    val h = new Harness(Size(350, 475))
    val outputs = Vector.tabulate(20)(i => s"HDMI-A-$i")
    h.state = h.state.copy(connected = h.state.connected ++ outputs)
    h.edit(Edit.Section(Page.Bar))
    h.click("output-")
    h.sheet.requestFocus("select-display", showRing = true)
    h.key(Key.Enter)
    assertEquals(h.sheet.focused, Some("pick-display-" + left))
    val item = "pick-display-" + outputs.last
    h.sheet.requestFocus(item, showRing = true)
    h.key(Key.Enter)
    assertEquals(h.editor.output, outputs.last)
    assertEquals(h.sheet.focused, Some("select-display"))
    h.key(Key.Enter)
    assertEquals(h.sheet.focused, Some(item))
    assert(h.bounds(item).bottom <= h.screen.panelBounds.h)
    h.key(Key.Escape)
    h.click("output-")
    assertEquals(h.editor.output, "")
    h.click("display-more")
    h.key(Key.Escape)
    assert(h.editor.isPage(Page.Bar))
  }

  test("offline display, inherited defaults and full export are available in the panel") {
    val h = new Harness()
    h.click("page-bar")
    h.click("display-more")
    h.click("add-display")
    h.key(Key.Text("future.1"))
    h.key(Key.Enter)
    h.click("more-bar.width")
    assertEquals(h.state.bar("future.1").width, 53)
    h.click("output-")
    h.click("more-bar.width")
    h.click("more-bar.width")
    assertEquals(h.state.bar(left).width, 54)
    assertEquals(h.state.bar("future.1").width, 53)
    h.click("page-general")
    h.click("copy-full")
    val text = h.effects.collectFirst { case Effect.CopyText(_, text) => text }.get
    val exported = Settings.parse(text)
    assertEquals(exported.bar.width, 54)
    assertEquals(exported.display("future.1").width, 53)
  }

  test("review restores the matching display when two overrides use the same key") {
    val h = new Harness()
    h.click("page-bar")
    h.click("more-bar.width")
    h.click("output-" + right)
    h.click("more-bar.width")
    h.click("page-review")
    h.click("reset-bar.width/" + left)
    assertEquals(h.state.bar(left).width, base.display(left).width)
    assertEquals(h.state.bar(right).width, base.display(right).width + 1)
    h.click("reset-bar.width/" + right)
    assert(h.editor.overrides.isEmpty)
  }

  test("dismissal drops input immediately and slides surviving banners toward either edge") {
    for (position <- Vector(ToastPosition.TopLeft, ToastPosition.BottomRight)) {
      val h = new Harness(full, base.copy(services = Services(toastPosition = position)))
      h.emit(Message.Close)
      val s = h.screen
      val bottom = position == ToastPosition.BottomRight
      def draw(now: Long): Unit = {
        h.time = now
        s.advanceToast(now)
        s.toast.advance(now)
      }
      def relative(r: Rect) = if (bottom) r.bottom - s.bannerHeight else r.y
      val a = Toast(left, "A", "One", Long.MaxValue, Some(41))
      val b = a.copy(title = "B", notice = Some(42))
      h.state = h.state.copy(toasts = ToastQueue(Vector(a, b)))
      h.layout()
      draw(600000000)
      val old = s.toastRegions(if (bottom) 0 else 1)
      val y = relative(old)
      val removed = s.toastRegions(if (bottom) 1 else 0)
      val start = s.bannerHeight
      h.state = h.state.copy(toasts = ToastQueue(Vector(b)))
      h.layout()
      draw(h.time)
      assertEquals(s.toastAt(Point(removed.cx, removed.cy)), None)
      assertEquals(relative(s.toastRegions.head), y)
      draw(640000000)
      val r = s.toastRegions.head
      assertEquals(s.toast.paintedBounds(b.key).get.inset(10), r)
      assertEquals(s.toastAt(Point(r.cx, r.cy)), Some(42))
      assert(relative(r).abs < y.abs && relative(r).abs > 10)
      draw(1200000000)
      assertEquals(relative(s.toastRegions.head).abs, 10f)
      assert(s.bannerHeight < start)
      assert(!s.toast.needsFrame)
    }
  }

  test("a live reading expands once, scroll returns to the reading until the pointer leaves") {
    val s = new Screen(left, base.display(left), base.theme, Fixed)
    val model = Preview.sample(base, left, None)
    s.update(model, full, full, Size(376, 100), 0)
    val b = s.rail.bounds("volume").get
    s.pointer(s.rail, Point(b.cx, b.cy), 0)
    val first = s.hintDeadline
    s.showHint(first)
    val second = s.hintDeadline
    assert(second > first && second < 2000000000L)
    s.showHint(first + 400000000L)
    assertEquals(s.hintAmount, 1f)
    assertEquals(s.hintDetail, 0f)
    assert(!s.hintMoving)
    val initial = s.railHint.get._1
    assert(initial.gestures.nonEmpty)
    val updated = model.copy(info = model.info.preview(waike.desktop.Control.Volume(61)))
    s.update(updated, full, full, Size(376, 100), second - 1)
    s.pointer(s.rail, Point(b.cx + 1, b.cy), second - 1)
    s.showHint(second - 1)
    assert(s.railHint.exists(_._1.title.contains("61%")))
    assertEquals(s.hintDeadline, second)
    assertEquals(s.hintDetail, 0f)
    s.showHint(second)
    s.showHint(second + 60000000L)
    assert(s.hintDetail > 0 && s.hintDetail < 1)
    s.showHint(second + 500000000L)
    assertEquals(s.hintDetail, 1f)
    assertEquals(s.hintDeadline, Long.MaxValue)
    assert(!s.hintMoving)
    s.wheel(10)
    s.showHint(second + 500000000L)
    s.showHint(second + 900000000L)
    assertEquals(s.hintDetail, 0f)
    assertEquals(s.hintAmount, 1f)
    assertEquals(s.hintDeadline, Long.MaxValue)
    s.leave()
    s.showHint(second + 900000000L)
    s.pointer(s.rail, Point(b.cx, b.cy), second + 1000000000L)
    s.showHint(s.hintDeadline)
    assert(s.hintDeadline < Long.MaxValue)
  }

  test("plain rail hints stay compact and a panel on another output cancels the dwell") {
    val cfg = base.copy(theme = base.theme.copy(motion = false))
    val s = new Screen(left, cfg.display(left), cfg.theme, Fixed)
    val model = Preview.sample(cfg, left, None)
    s.update(model, full, full, Size(376, 100), 0)
    def hover(id: String, now: Long): Unit = {
      val r = s.rail.bounds(id).get
      s.pointer(s.rail, Point(r.cx, r.cy), now)
      s.showHint(s.hintDeadline)
    }
    hover("battery", 0)
    assert(s.railHint.nonEmpty)
    assertEquals(s.hintDeadline, Long.MaxValue)
    hover("volume", 1000000000L)
    assertEquals(s.hintDetail, 0f)
    s.showHint(s.hintDeadline)
    assertEquals(s.hintDetail, 1f)
    assert(!s.hintMoving)
    val remote = model.copy(popup = Some(Popup(right, Panel.Home)))
    s.update(remote, full, full, Size(376, 100), 3000000000L)
    s.showHint(3000000000L)
    assertEquals(s.railHint, None)
    assertEquals(s.hintDeadline, Long.MaxValue)
    assertEquals(s.hintDetail, 0f)
  }

  test("a new rail target starts compact even if frames were skipped during dismissal") {
    val s = new Screen(left, base.display(left), base.theme, Fixed)
    s.update(Preview.sample(base, left, None), full, full, Size(376, 100), 0)
    def enter(id: String, now: Long): Unit = {
      val b = s.rail.bounds(id).get
      s.pointer(s.rail, Point(b.cx, b.cy), now)
      s.showHint(now)
      s.showHint(s.hintDeadline)
    }
    enter("clock", 0)
    s.showHint(s.hintDeadline)
    s.showHint(2000000000L)
    assertEquals(s.hintDetail, 1f)
    enter("volume", 2100000000L)
    assertEquals(s.hintDetail, 0f)
    assert(s.hintDeadline > 3000000000L && s.hintDeadline < Long.MaxValue)
    s.button(PointerButton.Secondary, true)
    assertEquals(s.hintDeadline, Long.MaxValue)
  }

  test("rail hints respect dwell time, animate out, and end without input") {
    val s = new Screen(left, base.display(left), base.theme, Fixed)
    s.update(Preview.sample(base, left, None), full, full, Size(376, 100), 0)
    val b = s.rail.bounds("launcher").get
    s.pointer(s.rail, Point(b.cx, b.cy), 100000000)
    val due = s.hintDeadline
    assert(due > 100000000 && due < 1000000000)
    s.showHint(due - 1)
    assertEquals(s.railHint, None)
    s.showHint(due)
    s.showHint(due + 60000000)
    val amount = s.hintAmount
    assert(s.railHint.nonEmpty && amount > 0 && amount < 1)
    s.leave()
    s.showHint(due + 60000000)
    assertEquals(s.hintAmount, amount)
    s.showHint(due + 500000000)
    assertEquals(s.railHint, None)
    assert(!s.hintMoving)
  }
}
