package waike.shell

import munit.FunSuite
import waike.config.*
import waike.desktop.bus.*

class NotificationSuite extends FunSuite {
  private val output = "DP-1"
  private val second = "DP-2"
  private val sec = 1000000000L
  private def start(services: Services = Services()) =
    Preview.sample(Settings(services = services), output, None).copy(inbox = Inbox())
  private def note(id: Int) = Notice(id, "Chat", s"From $id", "Hi", Vector("reply" -> "Reply"))
  private def post(state: Model, n: Notice, time: Long = 0L, name: String = output): Model =
    Controller.receive(state, Some(name), BusEvent.Post(n), time).model
  private def tick(state: Model, time: Long) = Controller.tick(state, Some(output), time)
  private def close(id: Int, reason: CloseReason) = Effect.Send(BusAction.Close(id, reason))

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
