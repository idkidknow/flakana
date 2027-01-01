package waike.shell

import munit.FunSuite
import waike.config.*
import waike.desktop.bus.*
import waike.graphics.*
import waike.shell.preferences.Page
import waike.ui.{Key, PointerButton}

class NotificationSuite extends FunSuite {
  private val output = "DP-1"
  private val second = "DP-2"
  private val sec = 1000000000L
  private def start(services: Services = Services()) =
    Preview.sample(Settings(services = services), output, None).copy(inbox = Inbox())
  private def note(id: Int) = Notice(id, "Chat", s"From $id", "Hi", Vector("reply" -> "Reply"))
  private def info(id: Int) = note(id).copy(actions = Vector.empty, sound = None)
  private def post(state: Model, n: Notice, time: Long = 0L, name: String = output): Model =
    Controller.receive(state, Some(name), BusEvent.Post(n), time).model
  private def tick(state: Model, time: Long) = Controller.tick(state, Some(output), time)
  private def close(id: Int, reason: CloseReason) = Effect.Send(BusAction.Close(id, reason))

  private class Center(size: Size = Size(736, 768)) {
    private val metrics = new Metrics {
      def width(text: String, font: Font): Float = text.length * font.size * .6f
    }
    var state = start()
    val screen = new Screen(output, state.bar(output), state.theme, metrics)
    val sheet = screen.sheet
    def layout(): Unit = screen.update(state, size, size, Size(376, 100), sec)
    def receive(n: Notice): Unit = {
      state = post(state, n)
      layout()
    }
    def emit(action: Message): Unit = {
      state = Controller.update(state, output, action, sec).model
      layout()
    }
    def open(): Unit = emit(Message.Show(Panel.Notifications))
    def rect(id: String): Rect = sheet.bounds(id).getOrElse(fail("missing " + id))
    def click(id: String): Unit = {
      val r = rect(id)
      sheet.move(Point(r.cx, r.cy))
      sheet.press(PointerButton.Primary).foreach(emit)
      sheet.release(PointerButton.Primary).foreach(emit)
    }
  }

  test("opening measures visible cards and repeated clicks only dismiss individual notices") {
    val c = new Center()
    (1 to 3).foreach(i => c.receive(info(i)))
    c.receive(note(4).copy(app = "Calendar"))
    c.open()
    val frame = c.screen.panelBounds
    assertEquals(frame.h, 444f)
    assertEquals(c.sheet.bounds("calendar"), None)
    val target = c.rect("dismiss")
    for (id <- 4 to 1 by -1) {
      assertEquals(c.state.inbox.entries.head.notice.id, id)
      assertEquals(c.rect("dismiss"), target)
      assertEquals(c.sheet.bounds("clear-group-chat"), None)
      c.click("dismiss")
      assertEquals(c.state.inbox.entries.size, id - 1)
      assertEquals(c.screen.panelBounds, frame)
    }
    c.emit(Message.Close)
    c.open()
    assertEquals(c.screen.panelBounds.h, 304f)
  }

  test("the fixed footer opens global notification settings without editing an app rule") {
    for (size <- List(Size(736, 768), Size(320, 360))) {
      val c = new Center(size)
      (1 to 10).foreach(i => c.receive(info(i).copy(app = s"App $i")))
      c.open()
      val view = c.rect("inbox")
      val card = c.rect("notice-10")
      val footer = c.rect("notification-settings")
      assertEquals(footer.x, card.x)
      assertEquals(footer.right, card.right)
      assertEquals(footer.y, view.bottom + 14)
      assertEquals(footer.h, 42f)
      c.sheet.move(Point(view.cx, view.cy))
      c.sheet.wheel(70)
      assert(c.rect("notice-10").y < card.y)
      c.receive(info(11))
      assertEquals(c.rect("notification-settings"), footer)
      val inbox = c.state.inbox
      c.click("notification-settings")
      val editor = c.state.editor.getOrElse(fail("settings did not open"))
      assert(editor.isPage(Page.Notifications))
      assertEquals(editor.output, output)
      assertEquals(editor.selectedRule, None)
      assertEquals(editor.draftRule, None)
      assertEquals(c.state.inbox, inbox)
    }
  }

  test("notification settings remain accessible with an empty inbox or no notification server") {
    for (enabled <- List(true, false)) {
      val c = new Center()
      c.state = start(Services(notifications = enabled))
      c.open()
      c.click("notification-settings")
      assert(c.state.editor.exists(_.isPage(Page.Notifications)))
    }
  }

  test("inbox actions fit their labels, wrap in order and keep the default action explicit") {
    val long = "Open the containing folder in the file manager"
    val actions = Vector(
      "default" -> "Open",
      "archive" -> "Archive",
      "read" -> "Mark read",
      "folder" -> long,
      "archive" -> "Duplicate",
    )
    for (width <- List(736f, 320f)) {
      val c = new Center(Size(width, 636))
      c.receive(note(1).copy(actions = actions))
      c.open()
      val card = c.rect("notice-1")
      val open = c.rect("action-default")
      val archive = c.rect("action-archive")
      val read = c.rect("action-read")
      val folder = c.rect("action-folder")
      assertEquals(open.x, card.x + 13)
      assert(open.w < archive.w && archive.w < read.w)
      assertEquals(archive.x, open.right + 6)
      assertEquals(archive.y, open.y)
      if (width == 320) {
        assertEquals(read.x, open.x)
        assertEquals(read.y, open.bottom + 6)
      } else assertEquals(read.x, archive.right + 6)
      assertEquals(folder.x, open.x)
      assertEquals(folder.y, read.bottom + 6)
      assertEquals(folder.right, card.right - 13)
      assertEquals(folder.bottom, card.bottom - 10)
      for (key <- List("default", "archive", "read", "folder")) {
        val target = c.rect("action-" + key)
        c.sheet.move(Point(target.cx, target.cy))
        if (key == "folder") assertEquals(c.sheet.tooltip.map(_._1.title), Some(long))
        c.sheet.press(PointerButton.Primary)
        assertEquals(c.sheet.release(PointerButton.Primary), Some(Message.Invoke(1, key)))
      }
    }
  }

  test("a single action keeps its full width in banners and stays compact in the inbox") {
    val c = new Center()
    c.receive(note(1))
    val banner = c.screen.toast.bounds("action-reply").get
    assertEquals(banner.w, c.screen.toast.bounds("toast-details").get.w)
    c.open()
    val reply = c.rect("action-reply")
    assertEquals(reply.x, c.rect("notice-1").x + 13)
    assert(reply.w < c.rect("notice-1").w / 2)
  }

  test("expansion may grow the sheet, collapse and arrivals keep it still until reopening") {
    val c = new Center()
    (1 to 3).foreach(i => c.receive(info(i)))
    c.open()
    val initial = c.screen.panelBounds
    assertEquals(initial.h, 304f)
    assertEquals(c.sheet.bounds("notice-2"), None)
    c.click("toggle-group-chat")
    val expanded = c.screen.panelBounds
    assert(expanded.h > initial.h && expanded.h < 620)
    assert(c.rect("clear-group-chat").y >= c.rect("notice-1").bottom)
    c.click("toggle-group-chat")
    assertEquals(c.screen.panelBounds, expanded)
    assertEquals(c.sheet.bounds("clear-group-chat"), None)
    val target = c.rect("dismiss")
    (4 to 8).foreach(i => c.receive(info(i).copy(app = s"App $i")))
    assertEquals(c.screen.panelBounds, expanded)
    assertEquals(c.rect("dismiss"), target)
    assertEquals(c.sheet.bounds("inbox-latest"), None)
    c.emit(Message.Close)
    c.open()
    assertEquals(c.screen.panelBounds.h, 620f)
    c.click("clear-all")
    assertEquals(c.screen.panelBounds.h, 620f)
    assert(c.state.inbox.entries.isEmpty)
  }

  test("long notifications may expand to the cap and stay there after collapsing") {
    val c = new Center()
    c.receive(info(1).copy(body = "Many lines of text. " * 100))
    c.open()
    assert(c.screen.panelBounds.h < 620)
    c.click("expand")
    assertEquals(c.screen.panelBounds.h, 620f)
    c.click("expand")
    assertEquals(c.screen.panelBounds.h, 620f)
  }

  test("incoming notices keep the reading position through regrouping, updates and jumps") {
    for (size <- List(Size(736, 636), Size(320, 360))) {
      val c = new Center(size)
      (1 to 12).foreach(i => c.receive(info(i).copy(app = s"App $i")))
      c.open()
      val frame = c.screen.panelBounds
      val view = c.rect("inbox")
      c.sheet.move(Point(view.cx, view.cy))
      c.sheet.wheel(70)
      val reading = c.rect("notice-10")
      assert(reading.y < view.y && reading.bottom > view.y)
      c.receive(info(13))
      assertEquals(c.rect("notice-10"), reading)
      assertEquals(c.screen.panelBounds, frame)
      c.receive(info(14).copy(app = "App 3"))
      assertEquals(c.rect("notice-10"), reading)
      c.receive(info(14).copy(app = "App 3", body = "Longer message " * 14))
      assertEquals(c.rect("notice-10"), reading)
      c.click("inbox-latest")
      assertEquals(c.rect("notice-14").y, view.y)
      assertEquals(c.sheet.bounds("inbox-latest"), None)
      c.sheet.key(Key.PageDown)
      c.receive(info(15).copy(app = "Mail"))
      assert(c.sheet.bounds("inbox-latest").isDefined)
      c.sheet.move(Point(view.cx, view.cy))
      c.sheet.wheel(-1000)
      c.layout()
      assertEquals(c.sheet.bounds("inbox-latest"), None)
      assertEquals(c.rect("notice-15").y, view.y)
      c.sheet.key(Key.PageDown)
      c.receive(info(16).copy(app = "Notes"))
      c.emit(Message.Close)
      c.open()
      assertEquals(c.rect("notice-16").y, view.y)
      assertEquals(c.sheet.bounds("inbox-latest"), None)
    }
  }

  test("unrelated panels leave incoming, hovered and queued notifications alone") {
    val first = post(start(Services(toastLimit = 1)), note(1))
    val held = Controller.hoverToast(first, Some(1), sec)
    for (panel <- Panel.values if panel != Panel.Notifications) {
      val open = Controller.update(held, output, Message.Show(panel), 2 * sec).model
      val queued = post(open, note(2), 3 * sec)
      val still = tick(queued, 7 * sec).model
      assertEquals(still.toasts.visible, held.toasts.visible, panel.toString)
      assertEquals(still.toasts.waiting.map(_.id), Vector(2))
      val resumed = Controller.hoverToast(still, None, 7 * sec)
      val promoted = tick(resumed, 12 * sec).model
      assertEquals(promoted.toasts.visible.map(_.id), Vector(2), panel.toString)
      assertEquals(promoted.inbox.unread, 2)
      val closed = Controller.update(promoted, output, Message.Close, 13 * sec).model
      assertEquals(closed.toasts, promoted.toasts)
      assertEquals(tick(closed, 18 * sec).model.toasts, ToastQueue())
    }
  }

  test("opening the shared inbox consumes application banners on every output without replay") {
    val status = Toast(output, "Timer", "Done", 10 * sec)
    val base = start(Services(toastLimit = 1)).copy(toasts = ToastQueue(visible = Vector(status)))
    val pending = post(post(post(base, note(1)), note(2), name = second), note(3), name = second)
    assertEquals(pending.toasts.waiting.map(_.id), Vector(1, 3))
    val open = Controller.update(pending, output, Message.Show(Panel.Notifications), sec).model
    assertEquals(open.toasts, base.toasts)
    val seen = post(open, note(4), 2 * sec, second)
    assertEquals(seen.toasts, base.toasts)
    assertEquals(seen.inbox.unread, 0)
    val closed = Controller.update(seen, output, Message.Close, 3 * sec).model
    assertEquals(tick(closed, 11 * sec).model.toasts, ToastQueue())
    val fresh = post(closed, note(5), 4 * sec, second)
    assertEquals(fresh.toasts.on(second).map(_.id), Vector(5))
  }

  test("a lost session bus retires old action targets without clearing unread history") {
    val live = post(post(start(), note(1)), note(2).copy(transient = true))
      .copy(notificationServer = true)
    val update = Controller.receive(live, Some(output), BusEvent.Disconnected, sec)
    val state = update.model
    assertEquals(update.effects, Nil)
    assertEquals(state.inbox.entries.map(_.notice.id), Vector(1))
    assertEquals(state.inbox.unread, 1)
    assert(state.inbox.live(1).isEmpty && state.inbox.entries.head.notice.actions.isEmpty)
    assertEquals(state.toasts, ToastQueue())
    assert(!state.notificationServer && state.items.isEmpty && state.info.track.isEmpty)
  }

  test("informational notices keep their ID until the banner leaves, then remain unread") {
    val first = post(start(), info(1))
    val refreshed = post(first, info(1).copy(summary = "Updated"), 3 * sec)
    val held = Controller.hoverToast(refreshed, Some(1), 5 * sec)
    assertEquals(tick(held, 30 * sec).effects, Nil)
    val released = Controller.hoverToast(held, None, 30 * sec)
    assert(tick(released, 33 * sec).model.inbox.live(1).isDefined)
    val done = tick(released, 34 * sec)
    assertEquals(done.effects, List(close(1, CloseReason.Expired)))
    assertEquals(done.model.toasts, ToastQueue())
    assertEquals(done.model.inbox.live(1), None)
    assertEquals(done.model.inbox.entries.map(_.notice.summary), Vector("Updated"))
    assertEquals(done.model.inbox.unread, 1)
    assertEquals(tick(done.model, 60 * sec).effects, Nil)
    val opened = Controller.update(done.model, output, Message.Show(Panel.Notifications), 60 * sec)
    assertEquals(opened.model.inbox.unread, 0)
    assertEquals(Controller.update(opened.model, output, Message.Clear, 61 * sec).effects, Nil)
  }

  test("silent information goes straight to history and respects archive and read policies") {
    val base = start(
      Services(
        historyLimit = 1,
        notificationRules = Vector(NotificationRule("Discard", Delivery.Quiet, archive = false)),
      )
    )
    val quiet = base.copy(inbox = Inbox(quiet = true))
    val one = Controller.receive(quiet, Some(output), BusEvent.Post(info(1)), 0)
    assertEquals(one.effects, List(close(1, CloseReason.Expired)))
    assertEquals(one.model.inbox.unread, 1)
    val next = Controller.receive(one.model, None, BusEvent.Post(info(2)), sec)
    assertEquals(next.model.inbox.entries.map(_.notice.id), Vector(2))
    val discarded = post(next.model, info(3).copy(app = "Discard"))
    assertEquals(discarded.inbox, next.model.inbox)
    val open = Controller.update(base, output, Message.Show(Panel.Notifications), 0).model
    val read = post(open, info(4))
    assertEquals(read.inbox.unread, 0)
    assert(!read.inbox.entries.head.active)
    val default = note(5).copy(actions = Vector("default" -> "Open"))
    val silent = post(start(Services(toastEnabled = false)), default)
    val later = tick(silent, 86400 * sec)
    assertEquals(later.effects, Nil)
    assert(later.model.inbox.live(5).isDefined)
  }

  test("queued information expires only after presentation or removal from the queue") {
    val base = start(Services(toastLimit = 1))
    val queued = post(post(base, info(1)), info(2))
    val promoted = tick(queued, 6 * sec)
    assertEquals(promoted.effects, List(close(1, CloseReason.Expired)))
    assertEquals(promoted.model.toasts.visible.map(_.id), Vector(2))
    assertEquals(tick(promoted.model, 12 * sec).effects, List(close(2, CloseReason.Expired)))
    val full = (3 to 13).foldLeft(queued)((s, id) => post(s, info(id)))
    val burst = Controller.receive(full, Some(output), BusEvent.Post(info(14)), sec)
    assertEquals(burst.effects, List(close(2, CloseReason.Expired)))
    assertEquals(burst.model.inbox.unread, 14)
    val quiet = Controller.update(burst.model, output, Message.DoNotDisturb, sec)
    val hidden = tick(quiet.model, sec)
    assertEquals((quiet.effects ++ hidden.effects).size, 13)
    assertEquals(hidden.model.inbox.entries.count(_.active), 0)
    assertEquals(hidden.model.inbox.unread, 14)
  }

  test("replacements can add or remove actions, explicit and special lifetimes are preserved") {
    val staged = post(post(start(), info(1)), note(2))
    val changed = post(post(staged, note(1), sec), info(2), sec)
    val result = tick(changed, 7 * sec)
    assertEquals(result.effects, List(close(2, CloseReason.Expired)))
    assert(result.model.inbox.live(1).isDefined)
    val muted = start(Services(toastEnabled = false))
    val protectedIds = Vector(
      info(1).copy(timeout = 0),
      info(2).copy(resident = true),
      info(3).copy(urgency = Urgency.Critical),
      info(4).copy(timeout = 5000),
      info(5).copy(transient = true),
    ).foldLeft(muted)((s, n) => post(s, n))
    assertEquals(protectedIds.inbox.entries.count(_.active), 5)
    val later = tick(protectedIds, 60 * sec)
    assertEquals(later.effects, List(close(5, CloseReason.Expired), close(4, CloseReason.Expired)))
    assertEquals(later.model.inbox.entries.map(_.notice.id), Vector(4, 3, 2, 1))
  }

  test("source pressure prefers read entries and renews replacements without reordering") {
    val base = start(Services(toastEnabled = false, notificationSound = false))
    val full = (1 to 64).foldLeft(base)((s, id) => post(s, note(id), id * sec))
    val read = full.copy(inbox = full.inbox.copy(entries = full.inbox.entries.map { e =>
      if (e.notice.id == 12 || e.notice.id == 15) e.copy(unread = false) else e
    }))
    def add(s: Model, n: Notice, time: Long) =
      Controller.receive(s, Some(output), BusEvent.Post(n), time)
    val extra = note(65).copy(app = "Other label", desktopEntry = "CHAT.desktop")
    val next = add(read, extra, 65 * sec)
    assertEquals(next.effects, List(close(12, CloseReason.Expired)))
    assertEquals(next.model.inbox.entries.count(_.active), 64)
    assertEquals(next.model.inbox.unread, 63)
    val refreshed = add(next.model, note(1), 66 * sec)
    assertEquals(refreshed.effects, Nil)
    assertEquals(refreshed.model.inbox.entries.last.notice.id, 1)
    val again = add(refreshed.model, note(66), 67 * sec)
    assertEquals(again.effects, List(close(15, CloseReason.Expired)))
    val last = add(again.model, note(67), 68 * sec)
    assertEquals(last.effects, List(close(2, CloseReason.Expired)))
    assert(
      last.model.inbox.entries
        .find(_.notice.id == 2)
        .exists(e => !e.active && e.unread && e.notice.actions.isEmpty)
    )
  }

  test("evicting a visible card promotes the first waiting one before trimming the queue") {
    val base = start(Services(toastLimit = 1, notificationSound = false))
    val full = (2 to 64).foldLeft(post(base, info(1)))((s, id) => post(s, note(id), id))
    assertEquals(full.toasts.waiting.size, 12)
    val next = Controller.receive(full, Some(output), BusEvent.Post(note(65)), 65)
    assertEquals(next.effects, List(close(1, CloseReason.Expired)))
    assertEquals(next.model.toasts.visible.map(_.id), Vector(full.toasts.waiting.head.id))
    assertEquals(next.model.toasts.waiting.size, 12)
  }

  test("a burst skips held, expanded and menu cards and retires each victim exactly once") {
    val base = start(Services(historyLimit = 4, notificationSound = false))
    val full = (1 to 64).foldLeft(base)((s, id) => post(s, note(id), id))
    val hovered = Controller.hoverToast(full, Some(1), 70)
    val expanded = Controller.update(hovered, output, Message.ExpandToast(2), 71).model
    val menu = Controller.update(expanded, output, Message.NoticeMenu(3), 72).model
    val burst = (65 to 1000).foldLeft(menu) { (s, id) =>
      val next = Controller.receive(s, Some(output), BusEvent.Post(note(id)), id)
      val retired = id - 64 + 3
      assertEquals(next.effects, List(close(retired, CloseReason.Expired)))
      assert(!next.model.toasts.contains(retired))
      next.model
    }
    assertEquals(burst.inbox.entries.size, 68)
    assertEquals(burst.toasts.visible.map(_.id), Vector(1, 2, 3))
    assertEquals(tick(burst, 86400 * sec).effects, Nil)
    val opened = Controller.update(burst, output, Message.Show(Panel.Notifications), sec).model
    val card = Controller.update(opened, output, Message.Expand(1), sec).model
    val reading = Controller.update(card, output, Message.NoticeMenu(2), sec).model
    val next = Controller.receive(reading, Some(output), BusEvent.Post(note(1001)), sec)
    assertEquals(next.effects, List(close(3, CloseReason.Expired)))
  }

  test("global and per-source limits are independent of history and special IDs") {
    val base = start(Services(historyLimit = 1, toastEnabled = false, notificationSound = false))
    val reserved = post(post(base, note(501).copy(timeout = 0)), note(502).copy(resident = true))
    val full = (1 to 256).foldLeft(reserved) { (s, id) =>
      post(s, note(id).copy(app = "App" + (id % 4)), id)
    }
    val overflow = Controller.receive(full, None, BusEvent.Post(note(257).copy(app = "App0")), 257)
    assertEquals(overflow.effects, List(close(4, CloseReason.Expired)))
    val global = Controller.receive(overflow.model, None, BusEvent.Post(note(258)), 258)
    assertEquals(global.effects, List(close(1, CloseReason.Expired)))
    assertEquals(global.model.inbox.entries.size, 259)
    assertEquals(global.model.inbox.entries.count(_.active), 258)
    assertEquals(global.model.inbox.entries.count(!_.active), 1)
  }

  test("the history budget is independent of pending actions, including across reload") {
    val active = post(post(start(Services(toastLimit = 4)), note(1)), note(2).copy(timeout = 0))
    val all = post(post(active, note(3).copy(timeout = 100)), note(4).copy(timeout = 200))
    val small = Fields.historyLimit.set(all.preferences, 1)
    val after = tick(all.committed(small, true), 15 * sec)
    assertEquals(after.effects, List(close(4, CloseReason.Expired), close(3, CloseReason.Expired)))
    assertEquals(after.model.inbox.entries.map(_.notice.id), Vector(4, 2, 1))
    assertEquals(after.model.inbox.entries.head.notice.actions, Vector.empty)
    assertEquals(after.model.toasts.visible, Vector.empty)
    assertEquals(
      Controller.update(after.model, output, Message.Invoke(1, "reply"), 16 * sec).effects,
      List(Effect.Send(BusAction.Invoke(1, "reply")), close(1, CloseReason.Dismissed)),
    )
    assertEquals(Controller.update(after.model, output, Message.Dismiss(4), 16 * sec).effects, Nil)
  }

  test("resident actions can be used repeatedly after the popup is gone") {
    val shown = post(start(), note(7).copy(resident = true))
    val op = Message.Invoke(7, "reply")
    val clicked = Controller.update(shown, output, op, sec)
    val later = tick(clicked.model, 30 * sec)
    assertEquals(later.effects, Nil)
    assertEquals(clicked.effects, List(Effect.Send(BusAction.Invoke(7, "reply"))))
    assertEquals(Controller.update(later.model, output, op, 31 * sec).effects, clicked.effects)
    assertEquals(later.model.toasts, ToastQueue())
  }

  test("each output has its own slots and a queued card starts counting on promotion") {
    val initial = start(Services(toastLimit = 2, toastSeconds = 5))
    val burst = (1 to 4).foldLeft(initial)((s, i) => post(s, note(i)))
    val both = post(burst, note(5), name = second)
    assertEquals(both.toasts.on(output).map(_.id), Vector(1, 2))
    assertEquals(both.toasts.on(second).map(_.id), Vector(5))
    val replaced = post(both, note(3).copy(summary = "updated"), 2 * sec)
    assertEquals(replaced.toasts.waiting.map(_.id), Vector(3, 4))
    val hovered = Controller.hoverToast(replaced, Some(2), 3 * sec)
    val promoted = tick(hovered, 6 * sec).model
    assertEquals(promoted.toasts.visible.map(_.id), Vector(2, 3))
    assertEquals(promoted.toasts.visible.last.until, 11 * sec)
    assertEquals(promoted.toasts.visible.last.title, "updated")
    val removed = Controller.receive(promoted, None, BusEvent.Withdraw(4), 7 * sec).model
    assertEquals(removed.toasts.waiting, Vector.empty)
    assertEquals(removed.inbox.live(4), None)
  }

  test("finite and transient notifications get their timeout when first displayed") {
    val first = post(start(Services(toastLimit = 1, toastSeconds = 6)), note(1))
    val queue = post(post(first, note(2).copy(timeout = 800)), note(3).copy(transient = true))
    val promoted = tick(queue, 6 * sec)
    assertEquals(promoted.effects, Nil)
    assertEquals(promoted.model.toasts.visible.map(_.id), Vector(2))
    assertEquals(Controller.deadline(promoted.model), 6 * sec + 800000000L)
    val next = tick(promoted.model, 7 * sec)
    assertEquals(next.effects, List(close(2, CloseReason.Expired)))
    assertEquals(next.model.toasts.visible.map(_.id), Vector(3))
    assertEquals(Controller.deadline(next.model), 13 * sec)
    assertEquals(tick(next.model, 13 * sec).effects, List(close(3, CloseReason.Expired)))
  }

  test("critical cards preempt regular ones but never the one being read") {
    val initial = start(Services(toastLimit = 2))
    val both = post(post(initial, note(1)), note(2))
    val held = Controller.hoverToast(both, Some(2), sec)
    val priority = post(held, note(3).copy(urgency = Urgency.Critical), 2 * sec)
    assertEquals(priority.toasts.visible.map(_.id), Vector(3, 2))
    assertEquals(priority.toasts.waiting.map(_.id), Vector(1))
    val released = Controller.hoverToast(priority, None, 3 * sec)
    val later = tick(released, 20 * sec).model
    assertEquals(later.toasts.visible.map(_.id), Vector(3, 1))
    assertEquals(later.toasts.visible.head.deadline, Long.MaxValue)
    val explicit = post(later, note(3).copy(urgency = Urgency.Critical, timeout = 150), 21 * sec)
    assertEquals(tick(explicit, 22 * sec).effects, List(close(3, CloseReason.Expired)))
  }

  test("burst limits never drop live IDs, lowering visible slots defers excess cards") {
    val all = (1 to 40).foldLeft(start())((s, i) => post(s, note(i)))
    assertEquals(all.toasts.visible.size, 3)
    assertEquals(all.toasts.waiting.size, 12)
    val compact = tick(all.copy(toastCapacity = Map(output -> 1)), sec).model
    assertEquals(compact.toasts.visible.size, 1)
    assertEquals(compact.inbox.entries.size, 40)
    assertEquals(tick(compact, 30 * sec).effects, Nil)
  }

  test("rules honor first match, desktop ID, category, urgency, quiet mode and archiving") {
    val options = Services(notificationRules =
      Vector(
        NotificationRule(
          "org.example.Chat",
          Delivery.Priority,
          preview = false,
          seconds = 8,
          category = "im.received",
          urgency = Some(Urgency.Normal),
        ),
        NotificationRule("chat", Delivery.Quiet, archive = false),
        NotificationRule("*", Delivery.Block),
      )
    )
    val base = start(options).copy(inbox = Inbox(quiet = true))
    val n = note(1).copy(desktopEntry = "org.example.chat.desktop", category = "im.received")
    val one = post(base, n)
    assert(!one.toasts.visible.head.preview)
    assertEquals(one.toasts.visible.head.duration, 8 * sec)
    val low = post(one, n.copy(id = 2, urgency = Urgency.Low, timeout = 300))
    val silent = post(low, n.copy(id = 3, category = "other"))
    assertEquals(silent.toasts.visible.map(_.id), Vector(1))
    val blocked = Controller.receive(silent, None, BusEvent.Post(note(4).copy(app = "Other")), 0)
    assertEquals(blocked.effects, List(close(4, CloseReason.Other)))
    assertEquals(tick(blocked.model, sec).model.inbox.entries.map(_.notice.id), Vector(3, 1))
  }

  test("transient defaults expire, zero survives and low urgency gets a shorter preview") {
    val state = post(
      post(start(), note(1).copy(transient = true, urgency = Urgency.Low)),
      note(2).copy(transient = true, timeout = 0),
    )
    assertEquals(state.toasts.visible.head.duration, 3 * sec)
    val result = tick(state, 10 * sec)
    assertEquals(result.effects, List(close(1, CloseReason.Expired)))
    assertEquals(result.model.inbox.entries.map(_.notice.id), Vector(2))
  }

  test("groups follow the latest post, merge desktop IDs and clear only their live IDs once") {
    val app = "org.example.Chat"
    val one = post(start(Services(toastLimit = 1)), note(1).copy(desktopEntry = app, timeout = 50))
    val two = post(tick(one, sec).model, note(2).copy(app = "Other"))
    val three = post(two, note(3).copy(desktopEntry = app + ".desktop"))
    val all = post(three, note(4).copy(app = "聊天", desktopEntry = app.toLowerCase), name = second)
    val group = app.toLowerCase
    assertEquals(
      all.inbox.groups.map((id, entries) => id -> entries.map(_.notice.id)),
      Vector(group -> Vector(4, 3, 1), "other" -> Vector(2)),
    )
    val cleared = Controller.update(all, output, Message.ClearGroup(group), 2 * sec)
    assertEquals(
      cleared.effects,
      List(close(4, CloseReason.Dismissed), close(3, CloseReason.Dismissed)),
    )
    assertEquals(cleared.model.inbox.entries.map(_.notice.id), Vector(2))
    assertEquals(cleared.model.toasts.visible.map(_.id), Vector(2))
    assertEquals(cleared.model.toasts.waiting, Vector.empty)
    assertEquals(
      Controller.update(cleared.model, output, Message.ClearGroup(group), 3 * sec).effects,
      Nil,
    )
  }

  test(
    "mute withdraws queued and visible popups on all screens without losing priority rules or actions"
  ) {
    val rule = NotificationRule("Chat", Delivery.Priority)
    val initial = start(Services(toastLimit = 1, notificationRules = Vector(rule)))
    val all = post(post(post(initial, note(1)), note(2)), note(3), name = second)
    val quiet = Controller.update(all, output, Message.MuteApp(1), sec)
    assertEquals(quiet.effects, Nil)
    assertEquals(quiet.model.toasts, ToastQueue())
    val another = Controller.receive(
      quiet.model,
      Some(output),
      BusEvent.Post(note(4).copy(app = "CHAT", urgency = Urgency.Critical)),
      2 * sec,
    )
    assertEquals(another.effects, Nil)
    assertEquals(another.model.toasts, ToastQueue())
    assertEquals(another.model.inbox.entries.filter(_.active).size, 4)
    val restored = Controller.update(another.model, output, Message.MuteApp(4), 3 * sec).model
    assertEquals(restored.settings, initial.settings)
    assert(post(restored, note(5)).toasts.visible.head.priority)
    val locked = initial.settings.copy(gui = GuiSettings(fixed = Set("notifications.muted_apps")))
    val fixed = post(Preview.sample(locked, output, None), note(9))
    assertEquals(Controller.update(fixed, output, Message.MuteApp(9), sec).model, fixed)
  }

  test("only fresh audible posts ring, regardless of display count or popup preference") {
    def receive(s: Model, n: Notice, at: Long = 0L) =
      Controller.receive(s, Some(output), BusEvent.Post(n), at)
    val n = note(1)
    val ring = List(Effect.PlaySound(n.sound.get))
    val first = receive(start(), n)
    assertEquals(first.effects, ring)
    assertEquals(receive(first.model, n.copy(id = 2), sec / 2).effects, Nil)
    assertEquals(receive(first.model, n.copy(progress = Some(30)), 2 * sec).effects, Nil)
    assertEquals(receive(first.model, n.copy(id = 3), 2 * sec).effects, ring)
    assertEquals(receive(start(), n.copy(sound = None)).effects, Nil)
    assertEquals(receive(start(), n.copy(urgency = Urgency.Low)).effects, Nil)
    assertEquals(receive(start(Services(toastEnabled = false)), n).effects, ring)
    assertEquals(receive(start(Services(notificationSound = false)), n).effects, Nil)
    val quiet = start().copy(inbox = Inbox(quiet = true))
    assertEquals(receive(quiet, n).effects, Nil)
    assertEquals(receive(quiet, n.copy(urgency = Urgency.Critical)).effects, ring)
    val rules =
      Vector(NotificationRule("Chat", sound = false), NotificationRule("*", Delivery.Quiet))
    val options = start(Services(notificationRules = rules))
    val silent = receive(options, n)
    assertEquals(silent.effects, Nil)
    assertEquals(silent.model.toasts.visible.size, 1)
    assertEquals(receive(options, n.copy(app = "Files", urgency = Urgency.Critical)).effects, Nil)
    val center = Controller.update(start(), output, Message.Show(Panel.Notifications), 0).model
    assertEquals(receive(center, n).effects, Nil)
  }

  test("read padded RGB and unpremultiplied RGBA, reject bad metadata before touching pixels") {
    val rgb = Array(3, 4, 5, 0, 6, 7, 8)
    val padded = Pixmap.notification(1, 2, 4, false, 8, 3, 7)(rgb.apply).get
    assertEquals(padded.argb.toVector, Vector(0xff030405, 0xff060708))
    val rgba = Array(240, 32, 10, 128)
    assertEquals(Pixmap.notification(1, 1, 4, true, 8, 4, 4)(rgba.apply).get.argb.head, 0x80f0200a)
    def invalid(w: Int = 2, stride: Int = 8, bits: Int = 8, length: Long = 16, channels: Int = 4) =
      assertEquals(
        Pixmap.notification(w, 2, stride, true, bits, channels, length)(_ => fail("pixel read")),
        None,
      )
    invalid(w = Int.MaxValue)
    invalid(stride = Int.MaxValue)
    invalid(stride = 4)
    invalid(bits = 16)
    invalid(length = 15)
    invalid(channels = 3)
    val huge = Pixmap.notification(1000, 500, 3000, false, 8, 3, 1500000)(_ => 127).get
    assertEquals((huge.width, huge.height), (480, 240))
  }
}
