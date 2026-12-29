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
    private def window(id: Int, workspace: Int, focused: Boolean) =
      Obj(
        "id" -> id,
        "title" -> s"Window $id",
        "app_id" -> "termi",
        "workspace_id" -> workspace,
        "is_focused" -> focused,
      )
    publish(
      "WorkspacesChanged",
      Obj(
        "workspaces" -> Arr(
          space(401, primary, 1, 11, true),
          space(402, primary, 2, ujson.Null),
          space(901, secondary, 1, ujson.Null),
          space(902, secondary, 2, 22),
        )
      ),
    )
    publish("WindowsChanged", Obj("windows" -> Arr(window(11, 401, true), window(22, 902, false))))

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

  def dual(): Unit = {
    layout()
    os.write.over(
      settings,
      config.replace(
        "[bar]",
        """[bar.modules]
start = ["launcher", "workspaces"]
center = ["dock"]
end = ["notifications", "clock", "session"]""",
      ),
    )
    val marker = root / "new-instance"
    val entry = apps / "termi.desktop"
    os.write(
      entry,
      s"""[Desktop Entry]
Type=Application
Name=Termi
Exec=${run("which", "touch")} $marker
""",
    )
    Using.Manager { use =>
      val feed = use(new Feed())
      use(startWith(env.updated("NIRI_SOCKET", feed.socket.toString), "dual", bin))
      eventually("workspace on primary")(frame().near(27, 80, accent))
      eventually("active but unfocused workspace")(frame(secondary).near(1121, 103, lavender))
      click(34, 450)
      feed.expect(Obj("FocusWindow" -> Obj("id" -> 11)))
      click(1440 + 1128, 360)
      feed.expect(Obj("FocusWindow" -> Obj("id" -> 22)))
      click(1440 + 1128, 103)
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
      eventually("primary stays active")(frame().near(27, 80, lavender))
      move(34, 450)
      val left = frame().rgb(150, 460)
      run(bin, "--toggle", "calendar")
      eventually("niri focus takes precedence over pointer")(
        frame(secondary).near(780, 225, surface)
      )
      assert(frame().near(150, 460, left))
      sway(s"output $secondary disable")
      pause(450)
      run(bin, "--toggle", "calendar")
      eventually("fallback after unplug with open popup")(frame().near(90, 478, surface))
      closePanel()
      sway(s"output $secondary enable")
      eventually("secondary restored")(frame(secondary).near(1121, 103, accent))
    }.get
    os.remove(entry)
    os.write.over(settings, config)
    println("PASS  local dock IDs, cross-screen search, output focus and hot-unplug fallback")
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
workspace "Studio"
workspace "Code"
""",
    )
    Using.Manager { use =>
      val compositor = use(start("niri", "niri", "-c", kdl.toString))
      val ipc = root / s"niri.wayland-2.${compositor.pid}.sock"
      eventually("nested niri")(os.exists(ipc) && os.exists(root / "wayland-2"))
      val nested = env ++ Map("NIRI_SOCKET" -> ipc.toString, "WAYLAND_DISPLAY" -> "wayland-2")
      def msg(command: String) = ujson.read(call(nested, "niri", "msg", "-j", command)).arr
      def layers =
        msg("layers").map(row => row("namespace").str -> row("keyboard_interactivity").str).toMap
      def grabbed = layers.get("waike-panel").contains("Exclusive")
      def released = !layers.contains("waike-panel")
      def open(panel: String): Unit = {
        call(nested, bin, "--toggle", panel)
        eventually(s"$panel keyboard grab")(grabbed)
      }
      use(startWith(nested, "niri-shell", bin))
      eventually("niri layer")(layers.get("waike-bar").contains("None"))
      eventually("workspace capsule")(frame().near(27, 80, accent))
      click(34, 110)
      eventually("niri action")(
        msg("workspaces").exists(w => w("is_focused").bool && w("idx").num == 2)
      )
      eventually("workspace highlight")(frame().near(27, 110, accent))
      open("windows")
      call(nested, bin, "--close")
      eventually("released layer")(released)
      assert(layers("waike-wallpaper") == "None")
      new Notifications(session).stack()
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
        click(386, 94)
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
