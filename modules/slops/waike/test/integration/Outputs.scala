//| extends: mill.script.ScalaModule.Raw
//| scalaVersion: 3.10.1
//| moduleDeps: [VirtualInput.scala, Notifications.scala]

package integration

import java.net.{StandardProtocolFamily, UnixDomainSocketAddress}
import java.nio.channels.{Channels, ClosedChannelException, ServerSocketChannel, SocketChannel}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.{LinkedBlockingQueue, TimeUnit}
import scala.util.Using
import ujson.{Arr, Obj, Value}
import Session.*
import Support.*

final class Outputs(session: Session) {
  import session.*

  // A controllable niri event stream lets the active workspace differ from the focused one.
  private class Feed(name: String = "outputs.sock") extends AutoCloseable {
    val socket = root / name
    private val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
    server.bind(UnixDomainSocketAddress.of(socket.toNIO))
    private val commands = new LinkedBlockingQueue[Value]
    private val events = new LinkedBlockingQueue[Value]
    def publish(name: String, fields: Obj): Unit = events.put(Obj(name -> fields))
    def expect(action: Obj): Unit = {
      val actual = commands.poll(4, TimeUnit.SECONDS)
      assert(actual == Obj("Action" -> action), s"expected $action, received $actual")
    }
    private def space(
        id: Int,
        output: String,
        index: Int,
        window: Value,
        focused: Boolean = false,
    ) =
      Obj(
        "id" -> id,
        "idx" -> index,
        "output" -> output,
        "name" -> s"Studio $index",
        "is_active" -> (window != ujson.Null),
        "is_focused" -> focused,
        "active_window_id" -> window,
      )
    private def window(
        id: Int,
        workspace: Int,
        app: String,
        title: String,
        col: Int,
        row: Int = 1,
        width: Int = 640,
    ) = Obj(
      "id" -> id,
      "title" -> title,
      "app_id" -> app,
      "workspace_id" -> workspace,
      "is_focused" -> (id == 11),
      "layout" -> Obj("pos_in_scrolling_layout" -> Arr(col, row), "tile_size" -> Arr(width, 480)),
    )
    publish(
      "WorkspacesChanged",
      Obj(
        "workspaces" -> Arr(
          space(403, primary, 1, ujson.Null),
          space(404, primary, 2, ujson.Null),
          space(401, primary, 3, 11, true),
          space(405, primary, 4, ujson.Null),
          space(402, primary, 5, ujson.Null),
          space(901, secondary, 1, ujson.Null),
          space(902, secondary, 2, 22),
        )
      ),
    )
    publish(
      "WindowsChanged",
      Obj(
        "windows" -> Arr(
          window(11, 401, "termi", "Window 11", 3, width = 880),
          window(22, 902, "termi", "Window 22", 1),
          window(12, 401, "notes", "Logs", 2, 2, 480),
          window(13, 401, "browser", "GitHub", 1, width = 720),
          window(14, 401, "notes", "Waike", 2, 1, 480),
          window(15, 404, "files", "Projects", 1),
          window(16, 404, "notes", "Outline", 2),
          window(17, 405, "browser", "Mail", 1),
          window(18, 405, "files", "Pictures", 2),
          window(19, 403, "browser", "Reading", 1),
        )
      ),
    )

    private val workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()
    private def serve(conn: SocketChannel): Unit = Using.resource(conn) { channel =>
      val line = Channels.newReader(channel, UTF_8)
      val request = ujson.read(new java.io.BufferedReader(line).readLine())
      val out = Channels.newWriter(channel, UTF_8)
      def send(v: Value): Unit = { out.write(ujson.write(v) + "\n"); out.flush() }
      send(Obj("Ok" -> "Handled"))
      if (request == ujson.Str("EventStream")) {
        var event = events.take()
        while (event != ujson.Null) {
          send(event)
          event = events.take()
        }
      } else commands.put(request)
    }
    private val listener = Thread.startVirtualThread(() => {
      try
        while (server.isOpen) {
          val conn = server.accept()
          workers.execute(() => serve(conn))
        }
      catch { case _: ClosedChannelException => () }
    })
    def close(): Unit = {
      server.close()
      listener.join()
      events.put(ujson.Null)
      workers.close()
    }
  }

  def idle(): Unit = {
    os.write.over(settings, config + "\n[idle]\noff_seconds = 1\n")
    try {
      Using.Manager { use =>
        val feed = use(new Feed("idle.sock"))
        use(startWith(env.updated("NIRI_SOCKET", feed.socket.toString), "idle", bin))
        feed.expect(Obj("PowerOffMonitors" -> Obj()))
        run("wtype", "-k", "Escape")
        feed.expect(Obj("PowerOnMonitors" -> Obj()))
      }.get
    } finally os.write.over(settings, config)
    println("PASS  display power on idle and activity")
  }

  private def osdRouting(): Unit = {
    // Check the padding above the label on each display, in logical pixels.
    def visible(output: String): Boolean = {
      val image = frame(output)
      image.near(image.getWidth / 2, image.getHeight / 2 - 22, background)
    }
    def only(name: String): Boolean =
      visible(primary) == (name == primary) && visible(secondary) == (name == secondary)

    assert(!visible(primary) && !visible(secondary))
    val sample = Seq(bin, "--osd", "gauge", "--label", "Volume", "--value", "72", "--id", "test")
    run(sample*)
    eventually("OSD follows pin despite focus on primary")(only(secondary))
    run((sample ++ Seq("--output", primary))*)
    eventually("one-shot OSD output takes precedence over pin")(only(primary))
    val missing = attempt((sample ++ Seq("--output", "missing"))*)
    assert(missing.exitCode != 0 && missing.err.text().contains("missing"))
    assert(only(primary))
    // All requests below update the same gauge. Compare just the icon on the unscaled output.
    def glyph() = {
      val image = frame()
      image.getRGB(image.getWidth / 2 - 124, image.getHeight / 2 - 11, 23, 22, null, 0, 23).toVector
    }
    def icon(name: String): Unit = {
      run((sample ++ Seq("--output", primary, "--icon", name))*)
      ()
    }
    val info = glyph()
    run((sample ++ Seq("--output", primary, "--icon", "org.waike.Test", "--color", "secondary"))*)
    eventually("palette color on the meter, original colors on the theme icon") {
      glyph().exists(p => (p & 0xffffff) == 0xe423af) && frame().near(663, 462, lavender)
    }
    snapshot("osd-themed")
    icon("speaker")
    eventually("built-in shadows a theme icon of the same name") {
      val pixels = glyph()
      pixels != info && !pixels.exists(p => (p & 0xffffff) == 0xe423af) &&
      pixels.exists(p => (p & 0xffffff) == accent)
    }
    icon("waike-missing")
    eventually("unknown icon falls back to info")(glyph() == info)
    icon("org.waike.Test")
    eventually("theme icon reappears")(glyph() != info)
    icon("waike-broken")
    eventually("unreadable icon falls back to info")(glyph() == info)
    println("PASS  named theme icon, built-in precedence and fallback to info")
    run(
      bin,
      "--osd",
      "gauge",
      "--label",
      "Volume",
      "--value",
      "125",
      "--id",
      "test",
      "--output",
      primary,
      "--icon",
      "speaker",
      "--color",
      "#73B3FF",
    )
    eventually("custom overdrive keeps the fixed color on icon, meter and value") {
      val image = frame()
      def contains(x: Int, y: Int, w: Int, h: Int, color: Int): Boolean =
        image.getRGB(x, y, w, h, null, 0, w).exists(p => (p & 0xffffff) == color)
      image.near(663, 462, 0x73b3ff) && contains(596, 438, 23, 23, 0x73b3ff) &&
      contains(770, 434, 75, 32, 0x73b3ff) && contains(630, 433, 90, 21, 0xeff3fa)
    }
    snapshot("osd-fixed-color")
    run(sample*)
    eventually("same OSD returns to the pinned display on the next call")(only(secondary))
    val rpm = Seq(
      bin,
      "--osd",
      "gauge",
      "--label",
      "Fan",
      "--value",
      "1800",
      "--max",
      "2400",
      "--unit",
      " RPM",
      "--output",
      primary,
      "--id",
      "fan",
    )
    run(rpm*)
    eventually("custom maximum and unit leave part of the track unfilled") {
      val image = frame()
      image.near(690, 462, accent) && !image.near(744, 462, accent)
    }
    snapshot("osd-rpm")
    run((rpm ++ Seq("--muted", "--duration-ms", "600"))*)
    eventually("muted gauge")(frame().near(670, 462, 0xa9b4c7))
    eventually("single-call duration", 1)(!visible(primary))
    Using.resource(Bus.open(session)) { client =>
      import Bus.{bool, fields, str, uint}
      val api = "org.waike.Shell"
      val dest = api + ".d" + env("WAYLAND_DISPLAY").replace('-', '_')
      val path = "/org/waike/Shell"
      val xml =
        client.call(dest, path, "org.freedesktop.DBus.Introspectable", "Introspect")(_.text())
      assert(xml.contains("ShowOsd") && xml.contains("a{sv}"))
      def gauge(options: (String, Bus.Value)*): Unit =
        client.call(dest, path, api, "ShowOsd", str("gauge"), str("Fan"), fields(options*))(_ => ())
      val value = "value" -> uint(1800)
      for (
        invalid <- Seq(
          value,
          "max" -> uint(0),
          "unit" -> uint(1),
          "state" -> bool(false),
          "duration_ms" -> uint(299),
        )
      ) {
        assert(scala.util.Try(gauge(value, invalid)).isFailure)
      }
      assert(!visible(primary) && !visible(secondary))
      gauge(value, "max" -> uint(2400), "unit" -> str(" RPM"), "muted" -> bool(false))
      eventually("D-Bus gauge follows the global pin")(only(secondary))
    }
    println("PASS  gauge options, per-call duration and D-Bus validation")
    run(bin, "--osd", "text", "--label", "Copied", "--output", primary)
    eventually("text OSD on primary")(only(primary))
    def status(output: String, color: Int): Boolean = {
      val image = frame(output)
      val x = image.getWidth / 2
      val y = image.getHeight / 2
      (x until x + 80).exists(i => (y - 9 to y + 14).exists(j => image.near(i, j, color, 16)))
    }
    run(bin, "--osd", "toggle", "--label", "Touchpad", "--state", "off", "--color", "danger")
    eventually("off state honors the requested color")(
      only(secondary) && status(secondary, 0xff9ba8)
    )
    run(
      bin,
      "--output",
      primary,
      "--osd",
      "choice",
      "--label",
      "Layout",
      "--value",
      "US",
      "--color",
      "warm",
    )
    eventually("colored choice with leading output flag")(
      only(primary) && status(primary, 0xffc3a4)
    )
    eventually("OSD expiry on both displays", 4)(!visible(primary) && !visible(secondary))
    run((sample ++ Seq("--output", primary, "--duration-ms", "3500"))*)
    eventually("script gauge on primary")(frame().near(663, 462, accent))
    run(bin, "--toggle", "settings", "--output", primary)
    eventually("settings opened over the center of the display")(frame().near(106, 137, accent))
    pause(300)
    assert(frame().near(663, 462, accent), "opening settings covered the existing script OSD")
    snapshot("settings-existing-osd")
    run(bin, "--close")
    eventually("settings and gauge expire")(!visible(primary) && !frame().near(106, 137, accent))
    println("PASS  custom OSD pin, one-shot routing, invalid target and expiry")
  }

  def overlayLifecycle(): Unit = {
    layout()
    sway(s"focus output $primary")
    move(975, 440)
    val profile = root / "overlay.toml"
    os.write(
      profile,
      config + s"""
[osd]
position = "center"
duration_ms = 5000
[notifications]
output = "$primary"
""",
    )
    // A screenshot after a remap cannot detect the missing frame. Inspect the isolated
    // client's protocol requests as well, without enabling tracing for the rest of the session.
    Using.resource(
      startWith(env.updated("WAYLAND_DEBUG", "client"), "overlay", bin, "-c", profile.toString)
    ) { _ =>
      def trace = os.read(root / "overlay.log").linesIterator.toVector
      def creations = trace.count(_.contains(".get_subsurface("))
      def destroyed = trace.count(l => l.contains("wl_subsurface#") && l.contains(".destroy()"))
      def roots = trace.count(l => l.contains(".get_layer_surface(") && l.contains("waike-overlay"))
      def raises = trace.count(_.contains(".set_layer(3)"))
      def lowers = trace.count(_.contains(".set_layer(2)"))
      def both = {
        val im = frame()
        im.near(663, 462, accent) && im.near(1076, 55, background)
      }
      eventually("overlay test rail")(frame().near(34, 21, accent))
      run("notify-send", "-t", "0", "Overlay continuity")
      eventually("banner before OSD")(frame().near(1076, 55, background))
      assert(raises == 0)
      // Sway only sends text_input.enter when an input method is bound to this seat.
      VirtualInput.checkIme(session, switchPanel = true)
      eventually("launcher detached while the banner remains")(destroyed == 1)
      val ime = trace.filter(_.contains("zwp_text_input_v3#"))
      assert(
        ime.exists(_.contains(".enable(")) && ime.exists(_.contains(".disable(")),
        ime.takeRight(8).mkString("\n"),
      )
      assert(roots == 1 && creations == 2)
      run(bin, "--osd", "gauge", "--label", "Volume", "--value", "72", "--output", primary)
      eventually("two independent children")(both)
      assert(roots == 1 && creations == 3, s"$roots roots, $creations children")
      val previous = raises
      assert(previous > 0 && lowers == previous)
      run(bin, "--toggle", "settings", "--output", primary)
      eventually("settings while both overlays are visible")(frame().near(106, 137, accent))
      for (panel <- List("launcher", "settings", "calendar")) {
        run(bin, "--toggle", panel, "--output", primary)
        assert(both, s"missing overlay switching to $panel")
      }
      pause(250)
      assert(
        roots == 1 && creations == 4 && destroyed == 1,
        "changing panels recreated an existing overlay",
      )
      assert(both)
      assert(raises == previous + 1 && lowers == previous, "rail flickered between panels")
      val releases = trace.count(_.contains(".set_keyboard_interactivity(0)"))
      click(720, 450)
      eventually("click through OSD dismisses the panel") {
        trace.count(_.contains(".set_keyboard_interactivity(0)")) > releases
      }
      assert(both && roots == 1)
      eventually("calendar detached")(destroyed == 2)
      assert(lowers == raises, "rail still raised by passive overlays")
      run(bin, "--toggle", "controls", "--output", primary)
      eventually("only the new panel is allocated")(roots == 1 && creations == 5 && both)
      click(1395, 51)
      eventually("dismiss banner with OSD still present") {
        val im = frame()
        !im.near(1076, 55, background) && im.near(663, 462, accent)
      }
      closePanel()
      eventually("all children released after OSD expiry", 6)(destroyed == creations)
      assert(roots == 1 && creations == 5)
      captures.foreach { dir =>
        val protocol = trace.filter(s =>
          s.contains("zwp_text_input") || s.contains("wl_subsurface") ||
            s.contains("keyboard_interactivity") || s.contains("waike-overlay") || s.contains(
              ".set_layer("
            )
        )
        os.write.over(dir / "overlay-protocol.log", protocol.mkString("\n"))
      }
    }
    println(
      "PASS  one root, stable OSD and toast surfaces across panel changes, click-through and focus release"
    )
    toastAvoidance()
    overlayShadows()
  }

  private def overlayShadows(): Unit = {
    val profile = root / "shadows.toml"
    os.write(
      profile,
      config.replace("\"landscape\"", "\"#F4EEE9\"") + s"""
[theme]
opacity = 60
motion = false
[osd]
position = "center"
duration_ms = 5000
[notifications]
output = "$primary"
""",
    )
    move(850, 700)
    shell("shadows", profile) {
      // Night at 60% over the light wallpaper. All three surfaces share the same material.
      val base = 0x707176
      eventually("translucent rail")(frame().near(34, 180, base, 2))
      run("notify-send", "-t", "0", "Shadow")
      run(bin, "--osd", "gauge", "--label", "Volume", "--value", "72", "--output", primary)
      eventually("shadows stay outside translucent notifications and OSDs") {
        val im = frame()
        im.near(1290, 55, base, 2) && im.near(720, 450, base, 2)
      }
      // The notification ends at y=99. Its shadow must survive the old 10 px buffer margin.
      val im = frame()
      def red(y: Int) = im.rgb(1290, y) >> 16
      assert(red(104) < red(109) && red(109) < red(125) - 2)
      assert(im.near(1290, 125, 0xf4eee9, 1))
      snapshot("overlay-shadows")
    }
    println("PASS  translucent notifications and OSDs with exterior shadows")
  }

  private def toastAvoidance(): Unit = {
    val profile = root / "avoidance.toml"
    os.write(
      profile,
      config.replace("\"landscape\"", "\"#864020\"") + s"""
[osd]
position = "top"
duration_ms = 5000
[notifications]
output = "$primary"
toast_seconds = 30
""",
    )
    sway(s"output $primary mode 800x900")
    move(250, 400)
    try
      shell("avoidance", profile) {
        eventually("narrow rail")(frame().near(34, 21, accent))
        run("notify-send", "-t", "0", "Avoid")
        def preferred = frame().near(674, 55, background)
        eventually("banner in default corner")(preferred)
        toggle("home")
        eventually("banner below the panel") {
          val image = frame()
          !image.near(674, 55, background) && (160 to 880)
            .exists(y => image.near(674, y, background))
        }
        snapshot("toast-under-panel")
        closePanel()
        eventually("banner returns after the panel exits")(preferred)
        move(660, 55)
        pause(150)
        run(bin, "--osd", "gauge", "--label", "Volume", "--value", "72", "--output", primary)
        eventually("OSD appears beside a held banner") {
          val image = frame()
          (300 to 400).exists(x => image.near(x, 70, background)) && image.near(674, 55, surface)
        }
        move(250, 400)
        eventually("banner avoids OSD after pointer leave") {
          val image = frame()
          !image.near(674, 55, background) && image.near(674, 169, background)
        }
        snapshot("toast-under-osd")
        click(755, 165)
        eventually("close button moved with the banner", 3) {
          val image = frame()
          image.near(674, 169, 0x864020) && image.near(674, 55, 0x864020)
        }
      }
    finally sway(s"output $primary mode 1440x900")
    println("PASS  automatic banner placement, hover stability and relocated input")
  }

  def dual(): Unit = {
    layout()
    os.write.over(
      settings,
      config.replace(
        "[bar]",
        """[bar.modules]
start = ["launcher"]
center = ["workspaces"]
end = ["notifications", "clock", "session"]
[outputs.HEADLESS-2.bar.modules]
start = ["launcher", "workspaces"]
center = []
end = ["notifications", "clock", "session"]
[theme]
icon_theme = "WaikeTest"
[osd]
output = "HEADLESS-2"
position = "center"
""",
      ),
    )
    val theme = root / "share/icons/WaikeTest/scalable/apps"
    for (name <- List("org.waike.Test", "speaker")) {
      os.write(
        theme / s"$name.svg",
        """<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24">
          <circle cx="12" cy="12" r="10" fill="#e423af"/></svg>""",
        createFolders = true,
      )
    }
    os.write(theme / "waike-broken.png", "not an image")
    val marker = root / "new-instance"
    def icon(name: String, color: String, path: String) = {
      val file = root / s"$name.svg"
      os.write(
        file,
        s"""<svg xmlns="http://www.w3.org/2000/svg" width="40" height="40" viewBox="0 0 40 40">
        <rect x="2" y="3" width="36" height="34" rx="9" fill="$color"/>
        <path d="$path" stroke="#ffffff" stroke-width="2.4" stroke-linecap="round" fill="none"/></svg>""",
      )
      file
    }
    val icons = List(
      ("browser", "#ff693a", "M20 10a10 10 0 1 1-.01 0M10 20h20M20 10q-8 10 0 20q8-10 0-20"),
      ("notes", "#966cfa", "M12 13h16M12 20h16M12 27h10"),
      ("files", "#1687ce", "M10 15h9l3 3h8v10H10z"),
    ).map { (id, color, path) =>
      val file = apps / s"$id.desktop"
      os.write(
        file,
        s"""[Desktop Entry]
Type=Application
Name=${id.capitalize}
Icon=${icon(id, color, path)}
Exec=${run("which", "true")}
""",
      )
      file
    }
    val entry = apps / "termi.desktop"
    os.write(
      entry,
      s"""[Desktop Entry]
Type=Application
Name=Termi
Icon=${icon("termi", "#2467aa", "M11 13l7 7-7 7M21 27h8")}
Exec=${run("which", "touch")} $marker
""",
    )
    Using.Manager { use =>
      val feed = use(new Feed())
      use(startWith(env.updated("NIRI_SOCKET", feed.socket.toString), "dual", bin))
      eventually("workspace on primary")(frame().near(27, 450, accent))
      eventually("active but unfocused workspace")(frame(secondary).near(1121, 103, lavender))
      osdRouting()
      val outside = frame().rgb(100, 410)
      move(34, 450)
      eventually("workspace preview keeps the neighboring Files icon legible") {
        val image = frame()
        image.near(100, 410, 0x3e373e, 6) && image.near(204, 324, 0x1687ce, 20)
      }
      snapshot("workspace-preview")
      // Enter the gap directly, before crossing the main row arms dwell-to-expand.
      val rowFill = 0x2c3a43
      val rowEdge = 0x699697
      move(340, 324)
      eventually("the gap between adjacent windows highlights the entire row") {
        val image = frame()
        image.near(340, 324, rowFill, 6) && image.near(125, 302, rowEdge) &&
        image.near(555, 302, rowEdge) && !image.near(340, 576, rowFill, 6)
      }
      snapshot("workspace-neighbor")
      move(200, 440)
      move(200, 324)
      eventually("dwell expands neighboring workspaces")(frame().near(100, 230, 0x3e373e, 6))
      snapshot("workspace-map")
      def activeInSecond(id: Int): Unit =
        feed.publish(
          "WorkspaceActiveWindowChanged",
          Obj("workspace_id" -> 404, "active_window_id" -> id),
        )
      activeInSecond(16)
      move(34, 350)
      eventually("a workspace number highlights only its active window and preserves focus") {
        val image = frame()
        image.near(345, 350, lavender) && !image.near(75, 350, lavender) &&
        image.near(604, 480, accent)
      }
      snapshot("workspace-destination")
      activeInSecond(15)
      eventually("a stationary pointer follows a change of destination") {
        val image = frame()
        image.near(75, 350, lavender) && !image.near(345, 350, lavender)
      }
      move(34, 700)
      eventually("leaving the number clears its window highlight")(!frame().near(75, 350, lavender))
      click(315, 485)
      feed.expect(Obj("FocusWindow" -> Obj("id" -> 12)))
      click(315, 445)
      feed.expect(Obj("FocusWindow" -> Obj("id" -> 14)))
      move(850, 450)
      eventually("map releases pointer on leave")(frame().near(100, 410, outside))
      move(34, 450)
      eventually("workspace preview reopens")(frame().near(100, 410, 0x3e373e, 6))
      click(545, 282)
      eventually("expand button")(frame().near(100, 230, 0x3e373e, 6))
      move(34, 350)
      eventually("preview without selecting a workspace")(frame().near(75, 350, lavender))
      click(550, 154)
      eventually("hover alone preserves the original preview")(frame().near(57, 450, accent))
      move(850, 450)
      eventually("moving away dismisses the preview")(frame().near(100, 410, outside))
      // Enter on a different workspace. The stacked lower tile stays at the same coordinates.
      click(34, 390, 2)
      eventually("middle click opens the full map")(frame().near(100, 230, 0x3e373e, 6))
      click(315, 485)
      feed.expect(Obj("FocusWindow" -> Obj("id" -> 12)))
      click(130, 700)
      feed.expect(Obj("FocusWorkspace" -> Obj("reference" -> Obj("Id" -> 402))))
      click(34, 350)
      feed.expect(Obj("FocusWorkspace" -> Obj("reference" -> Obj("Id" -> 404))))
      click(430, 605)
      feed.expect(Obj("FocusWindow" -> Obj("id" -> 18)))
      // The entry is 1 and the feed still reports 3 as active. Only the last click chose 4.
      move(34, 350)
      click(550, 154)
      // The rail marker alone doesn't tell us whether the Pictures tile is under the click.
      move(430, 480)
      eventually("collapse to the last clicked window's workspace") {
        val image = frame()
        image.near(57, 480, accent) && image.near(470, 457, 0x1687ce)
      }
      snapshot("workspace-collapse")
      click(430, 480)
      feed.expect(Obj("FocusWindow" -> Obj("id" -> 18)))
      move(1440 + 1128, 103)
      eventually("right-hand preview")(frame(secondary).near(670, 155, 0x253549, 12))
      snapshot("workspace-right", secondary)
      move(1440 + 675, 70)
      eventually("an empty neighbor highlights across the right-hand preview") {
        val image = frame(secondary)
        image.near(675, 70, rowFill, 6) && image.near(960, 70, rowFill, 6)
      }
      snapshot("workspace-neighbor-empty", secondary)
      click(1440 + 840, 175)
      feed.expect(Obj("FocusWindow" -> Obj("id" -> 22)))
      click(1440 + 1128, 103)
      feed.expect(Obj("FocusWorkspace" -> Obj("reference" -> Obj("Id" -> 902))))
      click(1440 + 840, 175)
      feed.expect(Obj("FocusWindow" -> Obj("id" -> 22)))
      click(1440 + 1128, 103, 2)
      eventually("right-hand strip at fractional scale")(frame(secondary).near(1121, 152, lavender))
      click(1440 + 1128, 152)
      feed.expect(Obj("FocusWorkspace" -> Obj("reference" -> Obj("Id" -> 902))))
      toggle("home")
      run("wtype", "-s", "100", "termi", "-M", "alt", "-k", "Down", "-m", "alt")
      snapshot("home-expanded")
      key("Escape")
      key("Return")
      feed.expect(Obj("FocusWindow" -> Obj("id" -> 22)))
      assert(!os.exists(marker))
      toggle("home")
      run("wtype", "-s", "100", "termi 22", "-M", "shift", "-k", "Return", "-m", "shift")
      eventually("Shift+Enter on a title match launches the app")(os.exists(marker))
      feed.publish("WorkspaceActivated", Obj("id" -> 902, "focused" -> true))
      feed.publish("WindowFocusChanged", Obj("id" -> 22))
      eventually("secondary focused")(frame(secondary).near(1121, 103, accent))
      eventually("primary stays active")(frame().near(27, 450, lavender))
      move(34, 350)
      val left = frame().rgb(150, 460)
      run(bin, "--toggle", "calendar")
      // Sample the month card's left padding, clear of the clock tabs and date-dependent content.
      eventually("niri focus takes precedence over pointer")(
        frame(secondary).near(742, 450, surface)
      )
      assert(frame().near(150, 460, left))
      sway(s"output $secondary disable")
      pause(450)
      run(bin, "--toggle", "calendar")
      eventually("fallback after unplug with open popup")(frame().near(90, 600, surface))
      closePanel()
      sway(s"output $secondary enable")
      eventually("secondary restored")(frame(secondary).near(1121, 103, accent))
    }.get
    os.remove(entry)
    icons.foreach(os.remove(_))
    os.write.over(settings, config)
    println("PASS  workspace map, cross-screen search, output focus and hot-unplug fallback")
  }

  def niri(): Unit = {
    sway(s"output $secondary disable")
    sway(s"output $primary scale 1")
    sway(s"focus output $primary")
    val kdl = root / "config.kdl"
    os.write(
      kdl,
      """hotkey-overlay { skip-at-startup; }
animations { off; }
input {
    keyboard {
        xkb { layout "us,de"; }
    }
}
workspace "Studio"
workspace "Code"
window-rule {
    match app-id="^waike[.]test$"
    block-out-from "screencast"
}
window-rule {
    match title="^Waike fullscreen test$"
    open-fullscreen true
}
layer-rule {
    match namespace="^waike-workspace-map$"
    block-out-from "screencast" kind="hide"
}
""",
    )
    Using.Manager { use =>
      val compositor = use(start("niri", "niri", "-c", kdl.toString))
      val ipc = root / s"niri.wayland-2.${compositor.pid}.sock"
      eventually("nested niri")(os.exists(ipc) && os.exists(root / "wayland-2"))
      val nested = env ++ Map("NIRI_SOCKET" -> ipc.toString, "WAYLAND_DISPLAY" -> "wayland-2")
      def msg(command: String) = ujson.read(call(nested, "niri", "msg", "-j", command)).arr
      val overlay = "waike-overlay"
      val map = "waike-workspace-map"
      val hint = "waike-hint"
      def layers = {
        val all = msg("layers").map { row =>
          val ns = row("namespace").str
          if (ns == map || ns == hint) {
            assert(row("layer").str == "Top" && row("keyboard_interactivity").str == "None", row)
          }
          if (ns == "waike-bar") assert(row("keyboard_interactivity").str == "None", row)
          if (ns == overlay) assert(row("layer").str == "Overlay", row)
          ns -> row("keyboard_interactivity").str
        }
        assert(all.count(_._1 == overlay) <= 1, "multiple overlay roots for one output")
        assert(all.count(p => p._1 == map || p._1 == hint) <= 1, "overlapping map and hint")
        all.toMap
      }
      def railAt(z: String) =
        msg("layers").exists(r => r("namespace").str == "waike-bar" && r("layer").str == z)
      def grabbed = layers.get(overlay).contains("Exclusive")
      def released = !grabbed
      def idle = !layers.keys.exists(ns => ns == overlay || ns == map || ns == hint)
      def mapOnly = {
        val current = layers
        current.contains(map) && !current.contains(overlay)
      }
      def osd = frame().near(720, 805, background)
      def passive = layers.get(overlay).contains("None")
      def open(panel: String): Unit = {
        call(nested, bin, "--toggle", panel)
        eventually(s"$panel keyboard grab and raised rail")(grabbed && railAt("Overlay"))
      }
      use(startWith(nested, "niri-shell", bin))
      eventually("niri layer")(layers.get("waike-bar").contains("None"))
      val report = call(nested, bin, "--doctor")
      assert(report.contains("[OK] Niri IPC") && report.contains("[OK] Wayland"))
      eventually("workspace capsule")(frame().near(27, 80, accent))
      assert(!osd, "startup layout triggered an OSD")
      call(nested, "niri", "msg", "action", "switch-layout", "next")
      eventually("layout OSD without a keyboard grab or raised rail")(
        passive && osd && railAt("Top")
      )
      snapshot("osd-layout")
      call(nested, "niri", "msg", "action", "switch-layout", "next")
      eventually("layout OSD expired", 4)(!osd && idle)
      println("PASS  niri keyboard layout changes and quiet initial snapshot")
      call(nested, "niri", "msg", "action", "toggle-touchpad")
      eventually("touchpad OSD without a keyboard grab")(passive && osd)
      snapshot("osd-touchpad")
      call(nested, "niri", "msg", "action", "toggle-touchpad")
      eventually("touchpad OSD expired", 4)(!osd && idle)
      println("PASS  niri touchpad toggle, quiet initial state and keyboard focus")
      // Only a StatusNotifierItem is present. There is no Fcitx controller to query.
      Using.resource(Bus.open(session)) { tray =>
        import Bus.{array, fields, str, struct}
        val watcher = Services.watcher
        val path = "/StatusNotifierItem"
        val api = "org.kde.StatusNotifierItem"
        def respond(label: String): Unit = {
          var answered = false
          eventually("Fcitx5 tray refresh", 4) {
            tray.dispatch { m =>
              if (m.kind == 1) {
                assert(m.location == path && m.member == "GetAll" && m.text() == api)
                tray.reply(
                  m,
                  fields(
                    "Id" -> str("Fcitx"),
                    "Title" -> str("输入法"),
                    "ToolTip" -> struct(str(""), array("(iiay)"), str(label), str("")),
                  ),
                )
                answered = true
              }
            }
            answered
          }
        }
        tray.call(
          watcher,
          "/StatusNotifierWatcher",
          watcher,
          "RegisterStatusNotifierItem",
          str(path),
        )(_ => ())
        respond("键盘 - 英语（美国）")
        pause(200)
        assert(!osd, "initial Fcitx5 tray item triggered an OSD")
        tray.signal(path, api, "NewToolTip")
        respond("中州韵")
        eventually("Fcitx5 OSD without a keyboard grab")(passive && osd)
        snapshot("osd-fcitx5")
        eventually("input method OSD expired", 4)(!osd && idle)
        tray.signal(path, api, "NewIcon")
        respond("中州韵")
        pause(250)
        assert(!osd, "unchanged input method triggered an OSD")
      }
      println("PASS  Fcitx5 tray registration, input method switch and duplicate refresh")
      val sample = 0x15b875
      move(900, 450)
      VirtualInput.window(session, sample, "Waike fullscreen test", 1440, 900) { _ =>
        def covered = railAt("Top") && frame().near(34, 21, sample)
        eventually("fullscreen covers the idle rail")(covered)
        open("settings")
        eventually("rail visible beside settings in fullscreen") {
          val image = frame()
          image.near(34, 21, accent) && image.near(106, 137, accent)
        }
        snapshot("fullscreen-settings")
        click(34, 34)
        move(900, 450)
        eventually("rail switches to the narrower hub while raised") {
          grabbed && railAt("Overlay") && frame().near(700, 400, sample)
        }
        call(nested, bin, "--close")
        eventually("fullscreen covers the rail after the panel exits")(idle && covered)
      }
      eventually("normal rail after fullscreen")(
        msg("windows").isEmpty && frame().near(34, 21, accent)
      )
      println("PASS  fullscreen rail promotion and restoration")
      VirtualInput.window(session, sample, "Studio notes") { notes =>
        eventually("test window")(msg("windows").exists(_("app_id").str == "waike.test"))
        move(34, 34)
        eventually("rail hint on Top")(layers.contains(hint) && railAt("Top"))
        move(34, 80)
        def previewShows(color: Int) = {
          val image = frame()
          // The window itself can occupy the same pixels before the layer has been painted.
          image.near(75, 140, accent) && image.near(160, 140, color)
        }
        eventually("window snapshot inside the map without a keyboard grab")(
          mapOnly && railAt("Top") && previewShows(sample)
        )
        snapshot("workspace-snapshot")
        // The outer Sway captures niri's display. Preview a portal cast without changing
        // the image-copy-capture target Waike uses for thumbnails.
        val desktop = frame().rgb(900, 450)
        val preview = root / "screencast.kdl"
        os.write(preview, os.read(kdl) + """debug { preview-render "screencast"; }""")
        def load(path: os.Path): Unit =
          call(nested, "niri", "msg", "action", "load-config-file", "--path", path.toString)
        call(
          nested,
          bin,
          "--osd",
          "gauge",
          "--label",
          "Cast",
          "--value",
          "62",
          "--duration-ms",
          "3000",
        )
        eventually("map and OSD have separate roots")(layers.contains(map) && passive && osd)
        load(preview)
        eventually("cast hides the map but preserves its rail marker and OSD") {
          val image = frame()
          layers.contains(map) && image.near(57, 80, accent) && image.near(720, 805, background) &&
          image.near(900, 450, desktop) && !image.near(75, 140, accent) && !image.near(
            160,
            140,
            sample,
          )
        }
        snapshot("workspace-screencast")
        val shot = root / "map.png"
        call(nested, "grim", "-s", "1", shot.toString)
        assert(png(os.read.bytes(shot)).near(160, 140, sample), "screenshot lost the snapshot")
        load(kdl)
        eventually("local display still has the original snapshot")(previewShows(sample))
        println("PASS  niri screencast hides only the map while the bar and OSD stay visible")
        val revised = 0xdc7631
        notes.paint(revised, 360, 220)
        pause(350)
        assert(previewShows(sample), "pixel changes alone should leave the snapshot alone")
        notes.rename("Studio draft")
        eventually("title change replaces the snapshot in place")(previewShows(revised))
        snapshot("workspace-refreshed")
        notes.paint(sample, 396, 242)
        eventually("resize at the same aspect ratio refreshes the snapshot")(previewShows(sample))
        click(545, 36)
        eventually("expand in place at the top of the rail") {
          val image = frame()
          image.near(27, 108, accent) && image.near(220, 108, sample)
        }
        // The button stays under the pointer through expansion.
        click(545, 36)
        eventually("collapse without chasing the button") {
          val image = frame()
          image.near(27, 80, accent) && image.near(75, 210, accent)
        }
        move(900, 450)
        eventually("workspace map dismisses on leave")(idle)
        click(34, 110)
        eventually("second workspace")(frame().near(27, 110, accent))
        // The same app owns all three windows. Match each by ID, even off the active workspace.
        val blue = 0x3d76ca
        val violet = 0x9367cc
        // Wider than the output together. Focusing either window pans the same workspace.
        VirtualInput.window(session, blue, "Editor", 920, 440) { _ =>
          eventually("editor mapped")(msg("windows").size == 2)
          VirtualInput.window(session, violet, "Terminal", 920, 440) { _ =>
            eventually("terminal mapped")(msg("windows").size == 3)
            click(34, 110, 2)
            eventually("snapshots stay bright and the viewport covers the right window") {
              val image = frame()
              image.near(220, 108, sample) && image.near(180, 208, blue) &&
              image.near(470, 208, violet) && !image.near(120, 289, accent) &&
              image.near(550, 289, accent)
            }
            snapshot("workspace-snapshots")
            assert(msg("casts").isEmpty, "one-shot previews should not start a screencast")
            click(220, 108)
            eventually("window focus updates in the expanded map") {
              mapOnly && frame().near(27, 108, accent)
            }
            click(180, 208)
            eventually("pan left without reopening the map or moving the snapshots") {
              val image = frame()
              msg("windows").exists(w => w("title").str == "Editor" && w("is_focused").bool) &&
              image.near(27, 228, accent) && image.near(120, 289, accent) &&
              !image.near(550, 289, accent) && image.near(470, 208, violet)
            }
            snapshot("workspace-pan-left")
            click(34, 108)
            eventually("workspace focus updates in the expanded map")(frame().near(27, 108, accent))
            click(545, 36)
            eventually("collapse to the workspace chosen by number")(previewShows(sample))
            move(900, 450)
            eventually("leave after switching focus")(idle)
          }
        }
        move(34, 80)
        eventually("snapshot after reopening the map")(previewShows(sample))
      }
      eventually("closed window drops its snapshot") {
        // The focused tile's border fades out with its image. Check the persistent map
        // marker and the cleared tile in the same frame.
        val image = frame()
        mapOnly && msg("windows").isEmpty && image.near(57, 80, accent) &&
        image.near(160, 140, background) && !image.near(75, 140, accent)
      }
      move(900, 450)
      eventually("map dismissed")(idle)
      click(34, 110)
      eventually("niri action")(
        msg("workspaces").exists(w => w("is_focused").bool && w("idx").num == 2)
      )
      eventually("workspace highlight")(frame().near(27, 110, accent))
      open("windows")
      call(nested, bin, "--close")
      eventually("released layer")(released)
      assert(layers("waike-wallpaper") == "None")
      def banner = frame().near(1076, 55, background)
      def dismissBanner(): Unit = {
        eventually("non-interrupting notification over settings")(banner && grabbed)
        pause(300)
        click(1395, 51)
        eventually("dismiss the banner without closing settings")(!banner && grabbed)
      }
      call(nested, "notify-send", "-t", "0", "Before settings")
      eventually("visible banner before opening a panel")(banner)
      call(
        nested,
        bin,
        "--osd",
        "gauge",
        "--label",
        "Monitor",
        "--value",
        "88",
        "--duration-ms",
        "5000",
      )
      eventually("both overlays before opening settings")(banner && osd && passive)
      open("settings")
      snapshot("settings-existing-notification")
      assert(banner && osd && grabbed)
      dismissBanner()
      call(nested, "notify-send", "-t", "0", "While editing")
      dismissBanner()
      call(nested, bin, "--close")
      eventually("settings release the keyboard while OSD remains")(passive && osd)
      eventually("idle overlay root released", 6)(idle)
      println("PASS  new and existing notifications stay interactive without stealing panel focus")
      new Notifications(session).stack(open("notifications"))
      call(nested, bin, "--close")
      eventually("released notification panel")(released)
      VirtualInput.keyboard(session) { tap =>
        open("settings")
        eventually("settings sheet on niri")(frame().near(106, 137, accent))
        pause(250)
        selectDawn()
        eventually("live palette on niri")(frame().near(34, 21, dawn))
        tap(Seq(1), 25)
        eventually("Esc releases settings")(released)
        assert(frame().near(34, 21, dawn))
        click(34, 34)
        eventually("logo opens hub")(grabbed)
        pause(300)
        click(386, 50)
        pause(150)
        assert(grabbed)
        click(34, 34)
        eventually("logo releases hub")(released)
        click(34, 34)
        eventually("second hub")(grabbed)
        pause(300)
        click(34, 300)
        eventually("blank rail releases hub")(released)
        os.remove(root / "activated")
        open("launcher")
        pause(350)
        tap(Seq(17, 30, 21, 38, 30, 49, 32, 20, 18, 31, 20, 28), 25) // waylandtest + Enter
        eventually("activation via nested XKB keyboard")(os.isFile(root / "activated"))
        eventually("release after launch")(released)
        val target = root / "literal $HOME"
        val marker = root / "confirmed"
        val commands = config.replace("poweroff = []", s"""poweroff = ["touch", "$marker"]""")
        os.write.over(
          settings,
          commands + s"""
[[launcher.shortcuts]]
name = "Project folder"
command = ["touch", "$target"]
keywords = ["project"]
""",
        )
        call(nested, bin, "--reload")
        pause(450)
        eventually("rail after shortcut reload")(layers.get("waike-bar").contains("None"))
        open("launcher")
        pause(400)
        tap(Seq(25, 19, 24, 36, 18, 46, 20, 28), 25) // project + Enter
        eventually("shortcut with literal argument")(os.isFile(target))
        eventually("release after shortcut")(released)
        open("session")
        pause(400)
        tap(Seq(108, 108, 28, 28), 120) // Confirmation defaults to Cancel.
        assert(!os.exists(marker) && !released)
        tap(Seq(108, 108, 28, 106, 28), 120)
        eventually("confirmed marker")(os.isFile(marker))
        eventually("release after confirmation")(released)
      }
    }.get
    println("PASS  nested niri, workspace IPC, XKB, shortcuts, confirmation and layer focus")
  }
}
