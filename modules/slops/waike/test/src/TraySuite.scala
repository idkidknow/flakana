package waike.shell

import munit.FunSuite
import waike.config.{Bar, Module, Settings, Side, TrayApps}
import waike.desktop.Application
import waike.shell.preferences.Pane
import waike.desktop.bus.*
import waike.graphics.*
import waike.ui.{Key, PointerButton}

class TraySuite extends FunSuite {
  private val output = "DP-1"
  private val item = TrayItem("test", "/tray", ":1.2", "Sync", menu = Some("/Menu"))
  private val off = MenuEntry(3, "Metered", MenuKind.Checkmark, checked = Some(false))
  private val radio = MenuEntry(4, "Daily", MenuKind.Radio, checked = Some(true))
  private val recent = MenuEntry(5, "Recent", MenuKind.Submenu)
  private def separator(id: Int) = MenuEntry(id, "", MenuKind.Separator)
  private val rows = Vector(
    MenuEntry(1, "Status", enabled = false),
    MenuEntry(2, "Open"),
    separator(9),
    off,
    radio,
    recent,
  )

  private class Menu(var size: Size = Size(736, 768), settings: Settings = Settings()) {
    private val metrics = new Metrics {
      def width(text: String, font: Font): Float = text.length * font.size * .6f
    }
    var state = Preview.sample(settings, output, None).copy(items = Vector(item))
    val screen = new Screen(output, state.bar(output), state.theme, metrics)
    val sheet = screen.sheet
    def popup = state.popup.getOrElse(fail("no popup"))
    def page = popup.tray.getOrElse(fail("no menu")).page
    def rect(id: String) = sheet.bounds(id).getOrElse(fail(s"missing $id"))
    private def applyUpdate(update: Update): List[Effect] = {
      state = update.model
      screen.update(state, size, size, Size(376, 100), 1000L)
      update.effects
    }
    def receive(event: BusEvent) = applyUpdate(
      Controller.receive(state, Some(output), event, 1000L)
    )
    def layout(parent: Int, rows: Vector[MenuEntry]) = receive(BusEvent.Menu(item.id, parent, rows))
    def emit(msg: Message) = applyUpdate(Controller.update(state, output, msg, 1000L))
    def key(k: Key): List[Effect] = screen.trayKey(popup, k).toList.flatMap(emit)
    def more(button: PointerButton = PointerButton.Primary): Unit = {
      val rail = screen.rail
      val r = rail.bounds("tray-more").getOrElse(fail("no tray overflow"))
      rail.move(Point(r.cx, r.cy))
      rail.press(button)
      emit(rail.release(button).getOrElse(fail("inactive overflow")))
    }
    def listed: Vector[String] = state.items
      .flatMap { i =>
        sheet.bounds("item-" + i.id).map(r => r.cy -> i.title)
      }
      .sortBy(_._1)
      .map(_._2)
    def click(id: String): List[Effect] = {
      val r = rect(id)
      sheet.move(Point(r.cx, r.cy))
      sheet.press(PointerButton.Primary)
      sheet.release(PointerButton.Primary).toList.flatMap(emit)
    }
    def open(entries: Vector[MenuEntry] = rows): Unit = {
      emit(Message.TrayMenu(item))
      layout(0, entries)
    }
  }

  private val apps = Vector("Sync", "Chat", "Input", "Music", "Notes").map { name =>
    item.copy(service = name, title = name, menuOnly = name == "Input", appId = Some(name))
  }
  private def centered(limit: Int) = Bar(
    start = Vector.empty,
    center = Vector(Module.Tray),
    end = Vector.empty,
    trayLimit = limit,
  )

  test("priority survives a restart, automatic apps fill vacancies and hidden apps never do") {
    val rules = TrayApps(Vector("Input", "Chat"), Vector("Sync"))
    def layout(items: Vector[TrayItem], limit: Int = 2) = TrayLayout.arrange(items, rules, limit)
    val initial = layout(apps)
    assertEquals(initial.onRail, Vector(apps(2), apps(1)))
    assertEquals(initial.more, Vector(apps(3), apps(4), apps(0)))
    val remaining = apps.filterNot(_.title == "Chat")
    assertEquals(layout(remaining).onRail, Vector(apps(2), apps(3)))
    val restarted = apps(1).copy(service = ":1.98", title = "Busy", owner = ":1.98")
    assertEquals(layout(remaining :+ restarted).onRail, Vector(apps(2), restarted))
    assertEquals(layout(apps, 1).more.head, apps(1))
    assertEquals(layout(apps, 8).more, Vector(apps(0)))
    val unknown = item.copy(title = "Sync", service = ":1.42")
    assertEquals(layout(Vector(apps(0), unknown), 8).onRail, Vector(unknown))
    val repeated = layout(apps :+ restarted, 8)
    assertEquals(repeated.onRail.take(3), Vector(apps(2), apps(1), restarted))
    assertEquals((repeated.onRail ++ repeated.more).distinct.size, apps.size + 1)
  }

  test("the persistent tray key never uses a temporary owner or a PID-based watcher name") {
    assertEquals(TrayItem.appId(" Fcitx5 ", ":1.23"), Some("Fcitx5"))
    assertEquals(TrayItem.appId("", "org.example.Chat"), Some("org.example.Chat"))
    assertEquals(TrayItem.appId("", "org.fcitx.Fcitx5"), Some("org.fcitx.Fcitx5"))
    assertEquals(TrayItem.appId(":1.21", ":1.21"), None)
    assertEquals(TrayItem.appId("", ":1.23"), None)
    assertEquals(TrayItem.appId("", "org.kde.StatusNotifierItem-214-1"), None)
    assertEquals(TrayItem.appId("bad\nname", ":1.23"), None)
  }

  test("Chromium's numbered tray IDs neither leak into titles nor combine unrelated apps") {
    val generic = "chrome_status_icon_1"
    assertEquals(TrayItem.name(":1.11", "", generic), "")
    assertEquals(TrayItem.name(":1.12", generic, "ChatGPT"), "ChatGPT")
    assertEquals(TrayItem.appId(generic, ":1.11"), None)
    assertEquals(TrayItem.appId("chrome_status_icon_27", ":1.12"), None)
    assertEquals(TrayItem.appId("vesktop_status_icon_1", ":1.13"), Some("vesktop_status_icon_1"))
    assertEquals(TrayItem.name(":1.13", "vesktop_status_icon_1"), "vesktop")
    assertEquals(TrayItem.program("electron"), None)
    assertEquals(TrayItem.program(".electron-wrapped"), None)
    val qq = item.copy(service = ":1.11", title = "", appId = TrayItem.program("qq"))
    val chat =
      item.copy(service = ":1.12", title = "ChatGPT", appId = TrayItem.program(".ChatGPT-wrapped"))
    assertEquals(qq.appId, Some("qq"))
    assertEquals(chat.appId, Some("chatgpt"))
    val state = Preview
      .sample(Settings(), output, None)
      .copy(apps =
        Vector(
          Application("qq.desktop", "QQ", "qq", None),
          Application("chatgpt.desktop", "ChatGPT", "chatgpt", None),
        )
      )
    assertEquals(TrayIcon.title(qq, state), "QQ")
    assertEquals(TrayIcon.title(chat, state), "ChatGPT")
    val layout = TrayLayout.arrange(Vector(chat, qq), TrayApps(Vector("qq"), Vector("chatgpt")), 2)
    assertEquals(layout, TrayLayout(Vector(qq), Vector(chat)))
  }

  test("an open menu picks up the delayed app identity without losing the current page") {
    val menu = new Menu()
    menu.open()
    val original = menu.page
    val identified = item.copy(title = "", appId = Some("qq"))
    menu.receive(BusEvent.Items(Vector(identified)))
    assertEquals(menu.popup.tray.map(_.item), Some(identified))
    assertEquals(menu.page, original)
  }

  test("right-click on the overflow count and the all-apps button opens tray settings") {
    for (limit <- Vector(2, 0)) {
      val menu = new Menu(settings = Settings(bar = centered(limit)))
      menu.receive(BusEvent.Items(apps))
      menu.more(PointerButton.Secondary)
      assertEquals(menu.state.editor.map(_.pane), Some(Pane.Customize(Module.Tray)))
      assertEquals(menu.state.editor.map(_.output), Some(output))
      menu.rect("modules.tray_apps")
    }
  }

  test("the overflow count, anchor, rows and navigation match each output's actual rail") {
    val bar = centered(4)
    val settings = Settings(bar = centered(1), outputs = Map(output -> bar.copy(side = Side.Right)))
    val menu = new Menu(Size(720, 650), settings)
    menu.receive(BusEvent.Items(apps))
    menu.more()
    assertEquals(menu.listed, Vector("Input", "Music", "Notes"))
    assertEquals(menu.screen.panelBounds.cy, menu.screen.rail.bounds("tray-more").get.cy)
    assertEquals(menu.rect("tray-list").h, 3 * 44f)
    assertEquals(menu.sheet.bounds("menu-" + apps(2).id), None)
    menu.key(Key.Down)
    assertEquals(menu.sheet.focused, Some("item-" + apps(2).id))
    menu.key(Key.Up)
    assertEquals(menu.sheet.focused, Some("item-" + apps.last.id))
    menu.size = Size(720, 900)
    menu.receive(BusEvent.Items(apps))
    assertEquals(menu.listed, Vector("Notes"))
    assertEquals(menu.screen.panelBounds.cy, menu.screen.rail.bounds("tray-more").get.cy)
    assertEquals(menu.rect("tray-list").h, 44f)
    menu.more()
    assertEquals(menu.state.popup, None)
  }

  test("overflow survives menu and submenu visits and never reopens the full list on back") {
    val menu = new Menu(settings = Settings(bar = centered(2)))
    menu.receive(BusEvent.Items(apps))
    menu.more()
    val input = apps(2)
    val id = "item-" + input.id
    assertEquals(menu.click(id), List(Effect.Send(BusAction.Menu(input, 0))))
    menu.receive(BusEvent.Menu(input.id, 0, rows))
    menu.click(recent.key)
    menu.receive(BusEvent.Menu(input.id, recent.id, Vector(off)))
    menu.key(Key.Escape)
    menu.click("back")
    assertEquals(menu.sheet.focused, Some(id))
    assertEquals(menu.listed, apps.drop(2).map(_.title))
    menu.receive(BusEvent.Items(apps.tail))
    assertEquals(menu.listed, Vector("Music", "Notes"))
    menu.key(Key.Down)
    assertEquals(menu.key(Key.Enter), List(Effect.Send(BusAction.Activate(apps(3), false))))
  }

  test("tray menus distinguish a direct icon, the full tray and the overflow button") {
    val menu = new Menu(settings = Settings(bar = centered(2)))
    menu.receive(BusEvent.Items(apps))
    val app = apps.head
    def at(id: String): Unit = {
      assertEquals(Rail.anchor(menu.popup), Some(id))
      assertEquals(menu.screen.panelBounds.cy, menu.screen.rail.bounds(id).get.cy)
    }
    menu.emit(Message.TrayMenu(app))
    at("item-" + app.id)
    menu.emit(Message.TrayBack)
    menu.emit(Message.Show(Panel.Tray))
    at("tray")
    menu.click("menu-" + app.id)
    assertEquals(menu.popup.tray.map(_.item.id), Some(app.id))
    at("tray")
    menu.more()
    at("tray-more")
    menu.click("item-" + apps(2).id)
    assertEquals(menu.popup.tray.map(_.item.id), Some(apps(2).id))
    at("tray-more")
  }

  test("the command opens all apps in display order, even when overflow was open") {
    val menu = new Menu(settings = Settings(bar = centered(2)))
    menu.receive(BusEvent.Items(apps))
    menu.more()
    val command = BusEvent.Command("tray", output)
    menu.receive(command)
    assertEquals(menu.listed, Vector("Input", "Music", "Notes", "Sync", "Chat"))
    menu.key(Key.End)
    assertEquals(menu.sheet.focused, Some("item-" + apps(1).id))
    menu.key(Key.Down)
    assertEquals(menu.sheet.focused, Some("item-" + apps(2).id))
    menu.receive(command)
    assertEquals(menu.state.popup, None)
  }

  test("a zero limit opens all apps, and the command also works without a tray module") {
    val menu = new Menu(settings = Settings(bar = centered(0)))
    menu.receive(BusEvent.Items(apps))
    menu.more()
    assert(!menu.popup.trayOverflow)
    assertEquals(menu.listed, apps.map(_.title))
    assertEquals(menu.screen.rail.bounds("item-" + apps.head.id), None)
    val hidden = new Menu(settings = Settings(bar = centered(3).copy(center = Vector.empty)))
    hidden.receive(BusEvent.Items(apps))
    hidden.emit(Message.Show(Panel.Tray))
    assertEquals(hidden.listed, apps.map(_.title))
    assertEquals(hidden.screen.rail.bounds("tray-more"), None)
  }

  test("D-Bus labels preserve escaped underscores and only separate nonempty groups") {
    assertEquals(MenuEntry.caption("_Open an__image.png"), "Open an_image.png")
    assertEquals(MenuEntry.caption("文件__2027"), "文件_2027")
    val input = Vector(separator(1), off, separator(2), separator(7), radio, radio, separator(8))
    assertEquals(MenuEntry.normalize(input), Vector(off, separator(7), radio))
    assertEquals(MenuEntry.normalize(Vector(separator(1))), Vector.empty)
  }

  test("single surface has contiguous 36px targets and inset dividers") {
    val menu = new Menu()
    menu.open()
    assertEquals(menu.rect(off.key).h, 36f)
    assertEquals(menu.rect(off.key).bottom, menu.rect(radio.key).y)
    assertEquals(menu.rect(off.key).y - menu.rect("entry-2").bottom, 11f)
    assertEquals(menu.rect(off.key).w, menu.rect("tray-list").w)
    assertEquals(menu.sheet.bounds("back"), None)
    menu.key(Key.Down)
    assertEquals(menu.sheet.focused, Some("entry-2"))
    menu.key(Key.Up)
    assertEquals(menu.sheet.focused, Some(recent.key))
    menu.key(Key.Down)
    assertEquals(menu.key(Key.Right), Nil)
    assertEquals(menu.key(Key.Enter), List(Effect.Send(BusAction.Choose(item, 2))))
    assertEquals(menu.state.popup, None)
  }

  test(
    "checkmarks and radios stay open, using the app's selection and ignoring unrelated changes"
  ) {
    val menu = new Menu()
    menu.open()
    val refresh = Effect.Send(BusAction.Menu(item, 0, opening = false))
    for (entry <- List(off, radio)) {
      assertEquals(
        menu.click(entry.key),
        List(Effect.Send(BusAction.Choose(item, entry.id)), refresh),
      )
      assertEquals(menu.page.entries, rows)
      assertEquals(menu.sheet.focused, Some(entry.key))
    }
    assertEquals(menu.emit(Message.TrayChoose(1)), Nil)
    assertEquals(menu.emit(Message.TrayChoose(9)), Nil)
    assertEquals(menu.receive(BusEvent.MenuChanged("another")), Nil)
    assertEquals(menu.receive(BusEvent.MenuChanged(item.id)), List(refresh))
    menu.layout(0, Vector(off.copy(checked = Some(true)), radio.copy(checked = Some(false))))
    assertEquals(menu.page.entries.map(_.checked), Vector(Some(true), Some(false)))
    assertEquals(menu.sheet.focused, Some(radio.key))
    menu.key(Key.Escape)
    assertEquals(menu.state.popup, None)
    assertEquals(menu.receive(BusEvent.MenuChanged(item.id)), Nil)
  }

  test("nested menus keep the header, ignore stale layouts and restore each scroll and focus") {
    for (size <- List(Size(768, 768), Size(320, 360))) {
      val menu = new Menu(size)
      val files = (10 to 40).map(i => MenuEntry(i, s"File $i")).toVector
      val art = MenuEntry(42, "Artwork", MenuKind.Submenu)
      menu.open(files :+ recent)
      val top = menu.screen.panelBounds.y
      menu.key(Key.End)
      val rootScroll = menu.sheet.scrollOffset("tray-list")
      assert(rootScroll > 0)
      assertEquals(menu.key(Key.Right), List(Effect.Send(BusAction.Menu(item, recent.id))))
      menu.layout(0, rows)
      assertEquals(menu.page.rows, None)
      menu.layout(recent.id, files :+ art)
      assertEquals(menu.page.title, recent.label)
      assertEquals(menu.sheet.focused, Some(files.head.key))
      assertEquals(menu.sheet.scrollOffset("tray-list"), 0f)
      val back = menu.rect("back")
      menu.key(Key.End)
      val childScroll = menu.sheet.scrollOffset("tray-list")
      menu.key(Key.Enter)
      menu.layout(art.id, Vector(MenuEntry(43, "Sketch")))
      assertEquals(menu.rect("back"), back)
      assertEquals(menu.screen.panelBounds.y, top)
      assertEquals(menu.rect("tray-list").h, 36f)
      menu.key(Key.Left)
      assertEquals(menu.page.title, recent.label)
      assertEquals(menu.sheet.focused, Some(art.key))
      assertEquals(menu.sheet.scrollOffset("tray-list"), childScroll)
      menu.layout(art.id, rows)
      assertEquals(menu.page.entries, files :+ art)
      menu.key(Key.Escape)
      assertEquals(menu.sheet.focused, Some(recent.key))
      assertEquals(menu.sheet.scrollOffset("tray-list"), rootScroll)
      menu.key(Key.Escape)
      assertEquals(menu.state.popup, None)
    }
  }

  test("returning to a partially visible row does not move it away from the pointer") {
    val menu = new Menu()
    val entries = (10 to 36).map(i => MenuEntry(i, s"File $i")).toVector
    menu.open(entries.take(5) ++ Vector(recent) ++ entries.drop(5))
    val scroll = 5 * 36f + 7f
    menu.sheet.scrollTo("tray-list", scroll)
    val before = menu.rect(recent.key)
    assert(before.y < menu.rect("tray-list").y)
    menu.click(recent.key)
    menu.layout(recent.id, Vector(off))
    menu.click("back")
    assertEquals(menu.rect(recent.key), before)
    assertEquals(menu.sheet.focused, Some(recent.key))
  }

  test("back follows the actual entry point, including the tray list and its menu button") {
    val menu = new Menu()
    menu.emit(Message.Show(Panel.Tray))
    val target = "menu-" + item.id
    menu.click(target)
    menu.layout(0, rows)
    menu.click(recent.key)
    menu.layout(recent.id, Vector(off))
    menu.click("back")
    assertEquals(menu.page.entries, rows)
    assertEquals(menu.sheet.focused, Some(recent.key))
    menu.click("back")
    assertEquals(menu.popup.tray, None)
    assertEquals(menu.sheet.focused, Some(target))
    menu.key(Key.Right)
    menu.layout(0, rows)
    menu.receive(BusEvent.Items(Vector.empty))
    assertEquals(menu.state.popup, None)
  }
}
