//| extends: mill.script.ScalaModule.Raw
//| scalaVersion: 3.10.1
//| moduleDeps: [Services.scala]

package integration

import Session.*
import Support.*
import scala.util.Using

final class Notifications(session: Session) {
  import session.*
  private val api = Services.notifications
  private val path = "/org/freedesktop/Notifications"

  def toasts(before: java.awt.image.BufferedImage): Unit = {
    move(34, 450)
    pause(100)
    def toast = frame().near(1076, 55, background)
    def gone = frame().near(1076, 55, before.rgb(1076, 55))
    val id = run("notify-send", "-p", "-t", "0", "你好", "A private message")
    eventually("notification toast")(toast)
    assert(
      run(
        "notify-send",
        "-p",
        "-r",
        id,
        "-t",
        "0",
        "-h",
        "int:value:50",
        "-h",
        "string:desktop-entry:probe",
        "Updated",
        "Halfway",
      ) == id
    )
    eventually("toast progress") {
      val image = frame()
      (73 to 83).exists(y => image.near(1140, y, lavender))
    }
    run(
      "dbus-send",
      "--session",
      "--print-reply",
      s"--dest=$api",
      path,
      s"$api.CloseNotification",
      s"uint32:$id",
    )
    eventually("notification withdrawal")(gone)
    action("default", "Take action", "Test") {
      eventually("notification action")(toast)
      click(1200, 67)
    }
    move(700, 450)
    action("done", "-A", "done=Mark read", "Team chat", "Mina sent you a message.") {
      eventually("two action toast")(toast)
      pause(350)
      snapshot("toast")
      def remaining = {
        val image = frame()
        (123 to 133).map(y => (1080 until 1405 by 2).count(x => image.near(x, y, accent, 22))).sum
      }
      move(1320, 104)
      pause(150)
      val held = remaining
      assert(held > 150, "countdown missing")
      pause(350)
      assert(math.abs(remaining - held) < 6, "countdown advanced during hover")
      move(770, 470)
      eventually("countdown resumes", 2)(remaining < held - 15)
      click(1320, 104)
    }
    move(700, 450)
    run("notify-send", "-t", "950", "Hold", "Read at your own pace")
    eventually("hover test toast")(toast)
    move(1200, 62)
    pause(1150)
    assert(!gone)
    move(700, 450)
    eventually("expiry after pointer leave", 3)(gone)
    println("PASS  notification replacement, withdrawal, action and hover pause")
  }

  def stack(openInbox: => Unit): Unit = Using.resource(Bus.open(session)) { bus =>
    import Bus.{number, uint, bool, str, fields, strings, bytes, struct, Value}
    def call[A](method: String, args: Value*)(read: Bus.Message => A) =
      bus.call(api, path, api, method, args*)(read)
    val xml = bus.call(api, path, "org.freedesktop.DBus.Introspectable", "Introspect")(_.text())
    for (
      name <- List(
        "Notify",
        "CloseNotification",
        "ActivationToken",
        "ActionInvoked",
        "NotificationClosed",
      )
    )
      assert(xml.contains(s"name=\"$name\""), s"missing $name in notification interface")
    val caps = call("GetCapabilities")(m => m.list(m.text()).toSet)
    assert(Set("icon-static", "sound").subsetOf(caps))
    assert(call("GetServerInformation")(m => List.fill(4)(m.text()).last) == "1.3")
    bus.subscribe(api)
    def expect(name: String, id: Int)(check: Bus.Message => Boolean): Unit = {
      var received = false
      eventually(name, 3) {
        bus.dispatch { m =>
          if (m.api == api) {
            assert(
              m.member == name && m.int('u') == id && check(m),
              s"unexpected ${m.member} for $id",
            )
            received = true
          }
        }
        received
      }
    }
    def post(
        title: String,
        hints: Value = fields(),
        actions: Value = strings(),
        timeout: Int = 0,
        previous: Int = 0,
    ) =
      call(
        "Notify",
        str("Probe"),
        uint(previous),
        str(""),
        str(title),
        str("Body"),
        actions,
        hints,
        number(timeout),
      )(_.int('u'))
    def image(pixel: Int*) = struct(
      number(8),
      number(8),
      number(8 * pixel.size),
      bool(pixel.size == 4),
      number(8),
      number(pixel.size),
      bytes(Array.fill(64)(pixel).flatten.map(_.toByte)),
    )
    def resident(pixels: Value, previous: Int = 0) = post(
      "Message",
      fields("image-data" -> pixels, "resident" -> bool(true)),
      strings("default", "Open", "reply", "Reply"),
      -1,
      previous,
    )
    def withdraw(id: Int): Unit = {
      call("CloseNotification", uint(id))(_ => ())
      expect("NotificationClosed", id)(_.int('u') == 3)
    }
    move(650, 420)
    val first = resident(image(240, 56, 162, 255))
    val second = post("Upload")
    assert(post("Progress", previous = second) == second)
    val third = post("Meeting")
    val fourth = post("Queued", fields("image-data" -> image(42, 210, 64)))
    eventually("three notification cards") {
      val shown = frame()
      shown.near(1101, 48, 0xf038a2) && shown.near(1078, 295, background)
    }
    assert(resident(image(52, 170, 219, 255), first) == first)
    eventually("same ID with new pixels")(frame().near(1101, 48, 0x34aadb))
    click(1320, 104)
    expect("ActivationToken", first)(_.text().nonEmpty)
    expect("ActionInvoked", first)(_.text() == "reply")
    move(650, 420)
    withdraw(second)
    eventually("queued card promoted")(frame().near(1102, 281, 0x2ad240))
    List(first, third, fourth).foreach(withdraw)
    val info = post("Status", timeout = -1)
    assert(post("Updated", timeout = -1, previous = info) == info)
    openInbox
    expect("NotificationClosed", info)(_.int('u') == 1)
    val silent = post("In the inbox", timeout = -1)
    expect("NotificationClosed", silent)(_.int('u') == 1)
    val actions = strings("default", "Open")
    val burst = Vector.tabulate(65)(i => post(s"Item $i", actions = actions, timeout = -1))
    expect("NotificationClosed", burst.head)(_.int('u') == 1)
    burst.tail.foreach(withdraw)
    bus.dispatch(m => assert(m.api != api, s"unexpected ${m.member}"))
    println("PASS  notification stack, RGB/RGBA, queued promotion and activation before action")
    println("PASS  informational notices and source overflow emit one expiry signal each")
  }
}
