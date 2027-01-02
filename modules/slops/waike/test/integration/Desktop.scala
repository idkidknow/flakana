//| extends: mill.script.ScalaModule.Raw
//| scalaVersion: 3.10.1
//| moduleDeps: [Notifications.scala, VirtualInput.scala]

package integration

import Session.*
import Support.*
import scala.util.Using
import java.awt.image.BufferedImage

final class Desktop(session: Session) {
  import session.*
  private def tray = {
    val image = frame()
    val ys = (390 until 880).filter(y => image.near(34, y, 0x20e24c))
    Option.when(ys.nonEmpty)((ys.head + ys.last) / 2)
  }
  private def colors(tint: Int) =
    frame().near(34, 21, tint) && frame(secondary).near(1117, 28, tint)
  private val custom = """
[theme]
motion=false
preset="custom"
[theme.palettes.custom]
accent="#ffa077"
"""

  def swayShell(): Unit = Using.resource(start("shell", bin)) { _ =>
    eventually("left rail")(frame().near(34, 21, accent))
    eventually("fractional right rail")(frame(secondary).near(1117, 28, accent))
    val duplicate = attempt(bin)
    assert(duplicate.exitCode != 0 && duplicate.err.text().contains("already running"))
    val before = frame()
    move(34, 34)
    eventually("hover label")(frame().near(70, 62, background))
    click(34, 34)
    def hub = frame().near(180, 45, surface)
    eventually("home tab via logo")(hub)
    pause(250)
    click(34, 34)
    eventually("second logo click closes hub")(!hub)
    click(34, 34)
    eventually("reopen hub")(hub)
    pause(300)
    val sample = "WaylandTest 画室🍵"
    copy(sample)
    // The one-shot owner must disappear before the shell offers its own copy.
    def types = attempt("wl-paste", "-l").out.lines()
    eventually("clipboard owner")(types.contains(mime))
    run("wtype", "-s", "150", "replace me", "-M", "ctrl", "-k", "a", "-k", "v", "-m", "ctrl")
    eventually("clipboard consumed")(types.isEmpty)
    run("wtype", "-s", "150", "-M", "ctrl", "-k", "a", "-k", "c", "-m", "ctrl")
    eventually("new clipboard owner")(types.contains("UTF8_STRING"))
    val pasted = run("wl-paste", "-n")
    assert(pasted == sample, s"Unicode clipboard round trip returned '$pasted'")
    run(
      "wtype",
      "-s",
      "150",
      "-M",
      "ctrl",
      "-k",
      "x",
      "-m",
      "ctrl",
      "-d",
      "1",
      "waylandtest",
      "-k",
      "Return",
    )
    eventually("launch desktop entry")(os.exists(root / "activated"))
    eventually("focus returned after activation")(frame().near(420, 45, before.rgb(420, 45)))
    toggle("calendar", secondary)
    eventually("calendar on secondary")(frame(secondary).near(742, 450, surface))
    key("Escape")
    eventually("Escape on secondary")(!frame(secondary).near(742, 450, surface))
    click(34, 450)
    eventually("calendar via mouse")(frame().near(90, 450, surface))
    click(700, 300)
    eventually("outside dismiss")(frame().near(90, 450, before.rgb(90, 450)))
    println("PASS  activation, keyboard, Unicode clipboard, input regions and mirrored panels")
    VirtualInput.checkIme(session)
    players()
    new Notifications(session).toasts(before)
    sway(s"output $secondary disable")
    pause(400)
    assert(frame().near(34, 21, accent))
    sway(s"output $secondary enable")
    pause(500)
    eventually("output restored")(frame(secondary).near(1117, 28, accent))
    sway(s"output $primary scale 1.25")
    pause(500)
    eventually("scale changed")(frame().size == (1152, 720))
    os.write.over(settings, config + s"\n[notifications]\noutput = \"$secondary\"\n" + custom)
    run(bin, "--reload")
    eventually("reload")(frame().near(34, 21, 0xffa077))
    move(34, 340)
    pause(200)
    val baseline = frame().rgb(820, 40)
    run("notify-send", "-t", "1800", "Pinned")
    eventually("notification pinned to right monitor")(frame(secondary).near(260, 40, background))
    assert(frame().near(820, 40, baseline), "toast duplicated on both monitors")
    os.write.over(settings, "[bar]\nwidth=0")
    val invalid = attempt(bin, "--reload")
    assert(invalid.exitCode != 0 && invalid.err.text().contains("bar.width"))
    val unknown = attempt(bin, "--toggle", "calendar", "--output", "missing")
    assert(unknown.exitCode != 0 && unknown.err.text().contains("missing"))
    pause(450)
    assert(frame().near(34, 21, 0xffa077))
    os.write.over(settings, config)
    println("PASS  hotplug, live scaling, pinned notification and last good configuration")
  }

  private def players(): Unit = {
    Services(session, Service.Player) { peer =>
      eventually("tray pixmap")(tray.isDefined)
      val y = tray.get
      click(34, y)
      peer.expect("activate")
      click(34, y, 3)
      peer.expect("layout 0")
      pause(400)
      key("Down")
      key("Return")
      peer.expect("menu 6 clicked")
      eventually("refresh checkmark")(peer.count("layout 0") >= 2)
      key("Down")
      key("Right")
      peer.expect("layout 9")
      key("Return")
      peer.expect("layout 10")
      key("Escape")
      eventually("return to recent")(peer.count("layout 9") >= 2)
      key("Left")
      eventually("return to root")(peer.count("layout 0") >= 3)
      key("Down")
      key("Return")
      peer.expect("menu 7 clicked")
      pause(300)
      toggle("media")
      click(196, 784)
      click(256, 784)
      peer.expect("status Playing")
      assert(!peer.received("unsupported previous"))
      click(256, 747)
      peer.expect("seek /Tracks/One")
      Services(session, Service.Other) { other =>
        eventually("player picker", 4)(frame().near(362, 459, surface))
        click(370, 462)
        pause(150)
        click(256, 784)
        other.expect("status Playing")
      }
      pause(200)
      click(256, 784)
      peer.expect("status Paused")
      closePanel()
    }
    eventually("tray owner cleanup")(tray.isEmpty)
    pause(300)
    println("PASS  tray registration, ARGB pixmap, menu, playback, seek and switching players")
  }

  def appearance(): Unit = {
    val profile = root / "appearance.toml"
    val plain = config.replace("\"landscape\"", "\"none\"")
    os.write(profile, plain)
    val before = stateFiles
    def lighthouse = {
      val image = frame(secondary)
      image.near(294, 463, 0xfff2c9, 17) && image.near(270, 548, 0x0b172e, 17)
    }
    val left = Using.resource(start("appearance", bin, "-c", profile.toString)) { _ =>
      eventually("appearance rails")(colors(accent))
      val old = frame(secondary).rgb(240, 320)
      val left = frame().rgb(890, 320)
      toggle("appearance", secondary)
      key("Right")
      eventually("preview secondary wallpaper")(!frame(secondary).near(240, 320, old))
      assert(frame().near(890, 320, left))
      key("Escape")
      eventually("keep wallpaper on Escape")(!frame(secondary).near(240, 320, old))
      val saved = newFile(before)
      def data = ujson.read(os.read(saved))
      def wall = data("outputs")(secondary)("wallpaper.source")("value").str
      assert(wall == "landscape")
      toggle("appearance", secondary)
      key("Right")
      eventually("aurora preview")(lighthouse)
      key("Escape")
      eventually("persist aurora")(wall == "aurora")
      assert(frame().near(890, 320, left))
      toggle("appearance")
      selectDawn()
      eventually("palette on both rails")(colors(dawn))
      click(900, 260)
      eventually("outside click preserves palette")(colors(dawn))
      eventually("store palette")(
        data("settings").obj.get("theme.preset").exists(_("value").str == "dawn")
      )
      assert(os.read(profile) == plain)
      left
    }
    shell("appearance-restore", profile) {
      eventually("restore themed rails")(colors(dawn))
      eventually("restore secondary wallpaper")(lighthouse)
      assert(frame().near(890, 320, left))
      os.write.over(
        profile,
        plain + """
[outputs.HEADLESS-2.wallpaper]
source = "dunes"
[theme]
preset = "plum"
""",
      )
      run(bin, "--reload")
      eventually("new TOML palette")(colors(0xffb6c8))
      eventually("updated wallpaper")((frame(secondary).rgb(240, 300) >> 16) > 200)
    }
    println("PASS  per-output wallpaper, global colors, restore and TOML precedence")
  }

  def images(): Unit = {
    layout()
    val profile = root / "photos.toml"
    val photo = root / "Large image.jpg"
    val color = 0xd44890
    val still = 0x27649a
    // A misleading suffix exercises format detection on a large shared raster.
    val image = new BufferedImage(4047, 2160, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    try {
      g.setColor(new java.awt.Color(color))
      g.fillRect(0, 0, image.getWidth, image.getHeight)
    } finally g.dispose()
    javax.imageio.ImageIO.write(image, "png", photo.toIO)
    val choices = s"""source = "$photo"
playlist = ["$photo", "#27649A"]
duration_ms = 400"""
    os.write(
      profile,
      config.replace("source = \"landscape\"", choices) + "\n[gui]\nremember = false\n",
    )
    shell("large-wallpapers", profile) {
      def shared = frame(secondary).near(300, 320, color)
      def photoVisible = frame().near(1050, 350, color)
      eventually("shared image across scales")(photoVisible && shared)
      toggle("appearance")
      key("Right")
      eventually("independent background")(frame().near(1050, 350, still))
      pause(450)
      assert(shared)
      key("Left")
      eventually("restore shared background")(photoVisible)
      run("wtype", "-k", "Right", "-s", "130", "-k", "Left")
      pause(600)
      eventually("interrupted transition")(photoVisible)
      assert(shared)
      closePanel()
      toggle("home")
      eventually("home clock shades the entire photo") {
        val view = frame()
        // The clock overlays the image with 56% of #0c1424, including the right edge.
        val shaded = 0x642b54
        view.near(443, 204, shaded) && view.near(110, 160, shaded)
      }
      closePanel()
      showSettings()
      find("wallpaper.duration_ms")
      eventually("final effect preview frame")(frame().near(688, 230, still))
      closePanel()
      toggle("appearance", secondary)
      run("wtype", "-k", "Right", "-s", "130")
      sway(s"output $secondary disable")
      pause(450)
      assert(photoVisible)
      sway(s"output $secondary enable")
      eventually("wallpaper output reconnected")(frame(secondary).near(1117, 28, accent))
    }
    println("PASS  large raster wallpaper, shared displays, interrupted transitions and overview")
  }

  def busRestart(): Unit = {
    val socket = root / "restart-bus"
    val address = s"unix:path=$socket"
    val separate = env.updated("DBUS_SESSION_BUS_ADDRESS", address)
    val configArg = env.get("WAIKE_DBUS_CONFIG").fold("--session")(c => s"--config-file=$c")
    def broker(name: String) =
      start(name, "dbus-daemon", configArg, "--nofork", s"--address=$address")
    def ready = scala.util.Try(call(separate, bin, "--close")).isSuccess
    def notify(title: String) = call(separate, "notify-send", "-p", "-t", "0", title)
    // A socket can exist before its broker is responsive. No one answers authentication here.
    Using.resource(
      java.nio.channels.ServerSocketChannel.open(java.net.StandardProtocolFamily.UNIX)
    ) { stalled =>
      stalled.bind(java.net.UnixDomainSocketAddress.of(socket.toNIO))
      Using.resource(startWith(separate, "stalled-bus-shell", bin)) { _ =>
        eventually("rail while bus handshake stalls", 6)(frame().near(34, 21, accent))
      }
    }
    os.remove(socket)
    Using.resource(startWith(separate, "bus-restart-shell", bin)) { _ =>
      eventually("rail without a session bus")(frame().near(34, 21, accent))
      val id = Using.resource(broker("late-bus")) { _ =>
        eventually("session bus started after Waike")(ready)
        notify("Before restart")
      }
      eventually("broker shut down")(!os.exists(socket))
      pause(300)
      assert(frame().near(34, 21, accent))
      Using.resource(broker("new-bus")) { _ =>
        eventually("shell reconnects to the replacement broker")(ready)
        assert(notify("After restart") != id)
        call(separate, bin, "--reload")
        eventually("reload after bus restart")(ready)
      }
    }
    assert(!os.read(root / "bus-restart-shell.log").contains("Bad file descriptor"))
    println("PASS  late session bus, broker restart and notification ID continuity")
  }

  def coexistence(): Unit = {
    sway(s"output $primary scale 1")
    sway(s"focus output $primary")
    move(34, 450)
    os.write.over(settings, config)
    def owner = {
      val result = attempt(
        "dbus-send",
        "--session",
        "--print-reply",
        "--dest=org.freedesktop.DBus",
        "/org/freedesktop/DBus",
        "org.freedesktop.DBus.GetNameOwner",
        s"string:${Services.notifications}",
      )
      Option.when(result.exitCode == 0)(result.out.text().split('"')(1))
    }
    Using.Manager { use =>
      Services(session, Service.Watcher) { watcher =>
        val previous = Using.resource(Bus.open(session)) { incumbent =>
          incumbent.own(Services.notifications)
          val old = owner
          assert(old.contains(incumbent.unique))
          use(start("coexist", bin))
          watcher.expect("external host")
          eventually("external tray item")(tray.isDefined)
          assert(run(bin, "--doctor").contains("[WARN] Notification server"))
          assert(owner == old)
          old
        }
        eventually("notification service available")(owner.exists(name => !previous.contains(name)))
        run("notify-send", "-t", "0", "First")
        val id = run("notify-send", "-p", "-t", "0", "Second")
        os.write.over(settings, config.replace("[services]", "[services]\nmedia = false") + custom)
        run(bin, "--reload")
        eventually("media disabled")(frame().near(34, 21, 0xffa077))
        assert(run("notify-send", "-p", "-r", id, "-t", "0", "Previous") == id)
        assert(tray.isDefined)
      }
      eventually("old watcher shutdown")(tray.isEmpty)
      Services(session, Service.Player)(_ =>
        eventually("Waike took over watcher duty")(tray.isDefined)
      )
    }.get
    os.write.over(settings, config)
    println("PASS  watcher and notification server handover, notification IDs across reload")
  }
}
