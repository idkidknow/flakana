//| extends: mill.script.ScalaModule.Raw
//| scalaVersion: 3.10.1
//| moduleDeps: [Support.scala]

package integration

import integration.Support.*
import java.awt.image.BufferedImage
import java.util.concurrent.{CountDownLatch, TimeUnit}
import scala.jdk.CollectionConverters.*
import scala.util.Using

object Session {
  val primary = "HEADLESS-1"
  val secondary = "HEADLESS-2"
  val mime = "text/plain;charset=utf-8"
  val config = """[bar]
[wallpaper]
source = "landscape"
[outputs.HEADLESS-2.bar]
side = "right"
width = 48
margin = 0
[general]
refresh_seconds = 30
[services]
brightness = false
network = false
[commands]
terminal = []
files = []
lock = []
suspend = []
hibernate = []
logout = []
reboot = []
poweroff = []
"""
  def pause(ms: Long): Unit = Thread.sleep(ms)
  def eventually(reason: String, seconds: Int = 10)(check: => Boolean): Unit = {
    val end = System.nanoTime() + seconds * 1000000000L
    while (!check) {
      assert(System.nanoTime() < end, s"Timed out waiting for $reason")
      pause(50)
    }
  }

  def apply(root: os.Path, base: Map[String, String], timeoutSeconds: Long)(
      test: Session => Unit
  ): Unit = {
    val bus = root / "bus"
    val address = s"unix:path=$bus"
    val env = base ++ Map(
      "WLR_BACKENDS" -> "headless",
      "WLR_RENDERER" -> "pixman",
      "WLR_LIBINPUT_NO_DEVICES" -> "1",
      "WLR_HEADLESS_OUTPUTS" -> "2",
      "PIPEWIRE_RUNTIME_DIR" -> root.toString,
      "PIPEWIRE_REMOTE" -> "pipewire-0",
      "DBUS_SESSION_BUS_ADDRESS" -> address,
      "LIBGL_ALWAYS_SOFTWARE" -> "1",
      "WAIKE_DEBUG" -> "1",
    )
    val setup = new Session(root, env)
    val dbus = env.get("WAIKE_DBUS_CONFIG").fold("--session")(c => s"--config-file=$c")
    os.write(root / "isolated-waike-test", "")
    os.write(setup.settings, config, createFolders = true)
    val touch = setup.run("which", "touch")
    os.write(
      setup.apps / "probe.desktop",
      s"""[Desktop Entry]
Type=Application
Name=WaylandTest Probe
Exec=$touch $root/activated
""",
      createFolders = true,
    )
    val swayrc = root / "sway.conf"
    os.write(
      swayrc,
      """xwayland disable
default_border none
focus_follows_mouse no
output HEADLESS-1 mode 1440x900 pos 0 0
output HEADLESS-2 mode 1440x900 pos 1440 0 scale 1.25
seat seat0 fallback true
""",
    )
    Using.Manager { use =>
      use(setup.start("dbus", "dbus-daemon", dbus, "--nofork", s"--address=$address"))
      eventually("private D-Bus")(os.exists(bus))
      val server = use(setup.start("sway", "sway", "--unsupported-gpu", "-c", swayrc.toString))
      val sock = root / s"sway-ipc.${setup.run("id", "-u")}.${server.pid}.sock"
      eventually("private Sway")(os.exists(sock) && os.exists(root / "wayland-1"))
      val session =
        new Session(root, env ++ Map("SWAYSOCK" -> sock.toString, "WAYLAND_DISPLAY" -> "wayland-1"))
      use(session.start("keyboard", "wtype", "-s", "600000"))
      val runner = Thread.currentThread()
      val finished = new CountDownLatch(1)
      Thread.startVirtualThread(() => {
        if (!finished.await(timeoutSeconds, TimeUnit.SECONDS)) runner.interrupt()
      })
      try test(session)
      catch {
        case e: InterruptedException =>
          throw new AssertionError(s"Smoke test interrupted (timeout $timeoutSeconds s)", e)
      } finally finished.countDown()
    }.get
  }
}

final class Session private (val root: os.Path, val env: Map[String, String]) {
  import Session.*
  val apps = root / "share/applications"
  val settings = root / "config/waike/config.toml"
  val bin = binary.toString
  val address = env("DBUS_SESSION_BUS_ADDRESS")
  val captures = sys.env.get("WAIKE_CAPTURES").map(dir => os.Path(dir, os.pwd))
  captures.foreach(os.makeDir.all(_))
  def stateFiles: Set[os.Path] = jsonFiles(root / "state/waike")
  def jsonFiles(dir: os.Path): Set[os.Path] =
    if (os.isDir(dir)) os.list(dir).filter(_.ext == "json").toSet else Set.empty
  def newFile(before: Set[os.Path], dir: os.Path = root / "state/waike"): os.Path = {
    eventually("saved preferences")((jsonFiles(dir) -- before).nonEmpty)
    val added = jsonFiles(dir) -- before
    assert(added.size == 1, added)
    added.head
  }
  def run(args: String*): String = call(env, args*)
  def call(environment: Map[String, String], args: String*): String =
    os.proc(args)
      .call(cwd = root, env = environment, propagateEnv = false, timeout = 8000, stderr = os.Pipe)
      .out
      .trim()
  def attempt(args: String*): os.CommandResult = os
    .proc(args)
    .call(
      cwd = root,
      env = env,
      propagateEnv = false,
      timeout = 4000,
      check = false,
      stderr = os.Pipe,
    )
  def copy(text: String): Unit = {
    // wl-copy forks a selection owner that would otherwise hold our stdout pipe open.
    os.proc("wl-copy", "-o", "-t", mime)
      .call(
        cwd = root,
        env = env,
        propagateEnv = false,
        stdin = text.getBytes(java.nio.charset.StandardCharsets.UTF_8),
        timeout = 4000,
        stdout = os.Inherit,
        stderr = os.Inherit,
      )
  }

  private def builder(args: Seq[String], environment: Map[String, String]) = {
    val b = new ProcessBuilder(args*).directory(root.toIO)
    b.environment().clear()
    b.environment().putAll(environment.asJava)
    b
  }
  final class Running(name: String, process: Process) extends AutoCloseable {
    val pid = process.pid()
    def close(): Unit = {
      assert(process.isAlive, s"$name exited with ${process.exitValue()}")
      process.destroy()
      if (!process.waitFor(5, TimeUnit.SECONDS)) {
        process.destroyForcibly().waitFor()
        throw new AssertionError(s"$name did not shut down")
      }
    }
  }
  def start(name: String, args: String*): Running = startWith(env, name, args*)
  def startWith(environment: Map[String, String], name: String, args: String*): Running = {
    val b = builder(args, environment)
    new Running(
      name,
      b.redirectErrorStream(true).redirectOutput((root / s"$name.log").toIO).start(),
    )
  }
  def shell(name: String, profile: os.Path)(test: => Unit): Unit =
    Using.resource(start(name, bin, "-c", profile.toString))(_ => test)
  def action(expected: String, args: String*)(interact: => Unit): Unit = {
    val proc = builder(Seq("notify-send", "-t", "0", "-A", "default=Open") ++ args, env).start()
    try {
      interact
      assert(
        proc.waitFor(4, TimeUnit.SECONDS) && proc.exitValue() == 0,
        "notify-send action failed",
      )
      assert(proc.inputReader().readLine() == expected, expected)
    } finally if (proc.isAlive) proc.destroyForcibly().waitFor()
  }

  def sway(command: String): Unit = {
    val result = ujson.read(run("swaymsg", "-r", command))
    assert(result.arr.forall(_("success").bool), s"$command returned $result")
  }
  def layout(): Unit = {
    sway(s"output $primary scale 1 pos 0 0")
    sway(s"output $secondary scale 1.25 pos 1440 0")
  }
  def move(x: Int, y: Int): Unit = sway(s"seat seat0 cursor set $x $y")
  def click(x: Int, y: Int, button: Int = 1): Unit = {
    move(x, y)
    sway(s"seat seat0 cursor press button$button")
    sway(s"seat seat0 cursor release button$button")
  }
  def frame(output: String = primary): BufferedImage = {
    val bytes = os
      .proc("grim", "-s", "1", "-o", output, "-")
      .call(cwd = root, env = env, propagateEnv = false, timeout = 5000)
      .out
      .bytes
    captures.foreach(dir => os.write.over(dir / s"$output.png", bytes))
    png(bytes)
  }
  def snapshot(name: String, output: String = primary): Unit = captures.foreach { dir =>
    pause(300)
    javax.imageio.ImageIO.write(frame(output), "png", (dir / s"$name.png").toIO)
  }
  def selectDawn(): Unit = {
    // Both grids draw an accent disc. Wait until its center stops moving before clicking.
    def center(): Option[(Int, Int)] = {
      val image = frame()
      val points = for {
        x <- 100 until 860 by 3
        y <- 80 until image.getHeight - 36 by 3
        if image.near(x, y, dawn, 3)
      } yield (x, y)
      Option
        .when(points.size >= 12) {
          (points.map(_._1).sum / points.size, points.map(_._2).sum / points.size)
        }
        .filter((x, y) => image.near(x, y, dawn, 3))
    }
    var previous = Option.empty[(Int, Int)]
    eventually("stationary Dawn palette swatch") {
      val current = center()
      val ready = current.nonEmpty && current == previous
      previous = current
      ready
    }
    val (x, y) = previous.get
    click(x, y)
  }
  def toggle(panel: String, output: String = primary): Unit = {
    run(bin, "--toggle", panel, "--output", output)
    pause(400)
  }
  def closePanel(): Unit = { run(bin, "--close"); () }
  def key(name: String): Unit = { run("wtype", "-s", "80", "-k", name); () }
  def ctrl(name: String): Unit = {
    run("wtype", "-s", "90", "-M", "ctrl", "-k", name, "-m", "ctrl"); ()
  }
  def find(text: String): Unit = {
    run(
      "wtype",
      "-s",
      "90",
      "-M",
      "ctrl",
      "-k",
      "f",
      "-m",
      "ctrl",
      "-s",
      "80",
      "-d",
      "4",
      text,
      "-s",
      "50",
      "-k",
      "Return",
    )
    pause(100)
  }
  def visible(output: String = primary): Boolean =
    if (output == primary) frame().near(111, 136, accent, 25)
    else frame(output).near(331, 88, accent, 25)
  def showSettings(output: String = primary): Unit = {
    toggle("settings", output)
    eventually(s"settings ready on $output")(visible(output))
  }
  def service(field: String): Unit = {
    showSettings()
    find(field)
    key("Return")
    key("Escape")
    pause(320)
  }
}
