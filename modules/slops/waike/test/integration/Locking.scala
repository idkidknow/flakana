//| extends: mill.script.ScalaModule.Raw
//| scalaVersion: 3.10.1
//| moduleDeps: [Bus.scala, VirtualInput.scala]

package integration

import Session.*
import Support.*
import Bus.*
import java.util.concurrent.ConcurrentLinkedQueue
import scala.util.Using
import com.sun.jna.{Library, Native}

private trait Pipes extends Library {
  def pipe2(fds: Array[Int], flags: Int): Int
  def read(fd: Int, data: Array[Byte], size: Long): Long
  def close(fd: Int): Int
}

/** No real system bus, PAM configuration or display is used. A pipe observes the lifetime of the
 *  duplicated sleep inhibitor, including across shell reloads.
 */
final class Locking(s: Session) {
  import s.*
  private val fixture = root / "pam-fixture.so"
  private val privateEnv = env ++ Map(
    "LD_PRELOAD" -> fixture.toString,
    "DBUS_SYSTEM_BUS_ADDRESS" -> address,
    "XDG_SESSION_ID" -> "test",
  )
  private val logind = "org.freedesktop.login1"
  private val service = "/org/freedesktop/login1"
  private val own = service + "/session/test"
  private val pipes = Native.load("c", classOf[Pipes])
  private val signal = new ConcurrentLinkedQueue[String]
  @volatile private var readEnd = -1
  @volatile private var leases = 0
  @volatile private var suspends = 0
  @volatile private var challenges = 0
  @volatile private var challenge = false
  @volatile private var denyDelay = false
  @volatile private var denied = 0
  @volatile private var running = true
  private def released = readEnd >= 0 && pipes.read(readEnd, new Array[Byte](1), 1) == 0

  private def serve(bus: Bus): Unit = while (running) {
    Option(signal.poll()).foreach {
      case "lock" => bus.signal(own, logind + ".Session", "Lock")
      case "other" => bus.signal(service + "/session/other", logind + ".Session", "Lock")
      case event =>
        bus.signal(service, logind + ".Manager", "PrepareForSleep", bool(event == "sleep"))
    }
    bus.dispatch { m =>
      if (m.kind == 1) m.member match {
        case "GetSession" => assert(m.text() == "test"); bus.reply(m, path(own))
        case "Inhibit" if denyDelay =>
          denied += 1
          bus.error(m, 13)
        case "Inhibit" =>
          assert(m.text() == "sleep" && m.text() == "Waike")
          m.text()
          assert(m.text() == "delay")
          val pair = new Array[Int](2)
          require(pipes.pipe2(pair, 0x80800) == 0)
          bus.reply(m, number(pair(1), 'h'))
          pipes.close(pair(1))
          if (readEnd >= 0) pipes.close(readEnd)
          readEnd = pair(0)
          leases += 1
        case "CanSuspend" if challenge =>
          challenges += 1
          bus.reply(m, str("challenge"))
        case "CanSuspend" => bus.reply(m, str("yes"))
        case "Suspend" =>
          assert(m.int('b') == 0, "automatic sleep must not pop up a polkit dialog")
          suspends += 1
          bus.reply(m)
        case _ => bus.error(m, 95)
      }
    }
  }

  private def policy(name: String, token: String): Unit =
    os.write.over(root / name, s"auth required $fixture $token\n")
  private def locked(output: String = primary): Boolean = {
    val image = frame(output)
    image.near(image.getWidth / 2, image.getHeight / 2 + 60, background, 8)
  }
  // Wait for the one-letter "A" challenge. The password and checking labels
  // are both wider. The PAM worker can take several frames on a busy builder.
  private def secondPrompt(): Unit = eventually("second PAM prompt") {
    val f = frame()
    val x = f.getWidth / 2
    val y = f.getHeight / 2 + 78
    def ink(left: Int, right: Int) =
      (left to right).exists(dx => (-10 to 10).exists(dy => !f.near(x + dx, y + dy, background)))
    f.near(x, y - 18, background) && ink(-177, -159) && !ink(-154, -95)
  }
  private def typeText(input: String): Unit = {
    run("wtype", "-s", "80", "-d", "25", input, "-k", "Return")
    pause(230)
  }
  private def unlock(first: String): Unit = {
    typeText(first)
    secondPrompt()
    typeText("two")
    eventually("unlock")(!locked())
    pause(200)
  }
  private def runLocker(args: String*) = os
    .proc(bin, "--lock", args)
    .call(
      cwd = root,
      env = privateEnv,
      propagateEnv = false,
      timeout = 6500,
      check = false,
      stderr = os.Pipe,
    )

  private def recovery(): Unit = {
    sway(s"output $secondary disable")
    sway(s"focus output $primary")
    val kdl = root / "lock.kdl"
    os.write(kdl, "hotkey-overlay { skip-at-startup; }\nanimations { off; }\n")
    try
      Using.resource(start("lock-niri", "niri", "-c", kdl.toString)) { compositor =>
        val ipc = root / s"niri.wayland-2.${compositor.pid}.sock"
        eventually("nested niri for recovery")(os.exists(ipc) && os.exists(root / "wayland-2"))
        val nested = privateEnv.updated("WAYLAND_DISPLAY", "wayland-2")
        Using.resource(startWith(nested, "recovery-shell", bin)) { _ =>
          eventually("unlocked desktop")(frame().near(34, 21, accent))
          VirtualInput.keyboard(s) { tap =>
            Using.resource(startWith(nested, "interrupted", bin, "--lock")) { _ =>
              eventually("niri lock")(locked())
            }
            eventually("locker disconnected")(!locked())
            val blank = frame()
            assert(
              !blank.near(34, 21, accent) && blank.rgb(100, 100) == blank.rgb(600, 600),
              "niri must conceal the desktop",
            )
            call(nested, bin, "--lock", "--wait-ready")
            eventually("replacement locker")(locked())
            tap(Seq(24, 49, 18, 28), 80)
            secondPrompt()
            tap(Seq(20, 17, 24, 28), 80)
            eventually("unlock after recovery")(frame().near(34, 21, accent))
          }
        }
      }
    finally sway(s"output $secondary enable")
  }

  def check(): Unit = {
    require(env("XDG_RUNTIME_DIR") == root.toString && env("WAYLAND_DISPLAY") == "wayland-1")
    val source = os.pwd / "test/integration/pam-fixture.c"
    os.proc("cc", "-shared", "-fPIC", "-o", fixture, source, "-lpam").call()
    val missing = runLocker()
    assert(
      missing.exitCode != 0 && missing.err.text().contains("PAM unavailable"),
      missing.err.text(),
    )
    policy("swaylock", "fallback")
    val fallback = runLocker("--wait-ready")
    assert(fallback.exitCode == 0, fallback.err.text())
    eventually("both outputs locked")(locked() && locked(secondary))
    snapshot("locker")
    assert(runLocker().exitCode != 0, "duplicate locker acquired")
    sway(s"output $secondary disable")
    pause(200)
    sway(s"output $secondary enable")
    eventually("hot-plugged lock screen")(locked(secondary))
    unlock("fallback")
    policy("waike", "one")
    val base = config
      .replace("lock = []", """lock = ["waike", "--lock"]""")
      .replace("suspend = []", """suspend = ["logind"]""")
    os.write.over(settings, base)
    Using.resource(Bus.open(s)) { bus =>
      bus.own(logind)
      val task = java.util.concurrent.CompletableFuture.runAsync(() => serve(bus))
      try
        Using.resource(startWith(privateEnv, "power-shell", bin)) { _ =>
          eventually("logind delay lease")(leases == 1 && !released)
          signal.add("other")
          pause(400)
          assert(!locked())
          signal.add("sleep")
          eventually("inhibitor release after locking")(released && locked())
          signal.add("resume")
          eventually("inhibitor renewed")(leases == 2 && !released)
          run(bin, "--reload")
          pause(400)
          assert(locked() && leases == 2 && !released)
          typeText("fallback")
          pause(1300)
          assert(locked())
          unlock("one")
          signal.add("lock")
          eventually("logind session lock")(locked())
          run("wtype", "discard", "-k", "Escape")
          unlock("one")
          challenge = true
          os.write.over(settings, base + "\n[idle]\nlock_seconds=0\nsuspend_seconds=1\n")
          run(bin, "--reload")
          eventually("automatic suspend checks permission")(challenges == 1)
          pause(350)
          assert(!locked() && suspends == 0, "automatic sleep must skip interactive authorization")
          challenge = false
          os.write.over(settings, base + "\n[idle]\nlock_seconds=2\nsuspend_seconds=3\n")
          run(bin, "--reload")
          eventually("idle lock")(locked())
          eventually("guarded idle suspend")(suspends == 1)
          os.write.over(settings, base)
          run(bin, "--reload")
          unlock("one")
          os.write.over(
            settings,
            base.replace("""lock = ["waike", "--lock"]""", """lock = ["false"]""") +
              "\n[idle]\nlock_seconds=0\nsuspend_seconds=1\n",
          )
          run(bin, "--reload")
          pause(2000)
          assert(suspends == 1, "unverified locker must prevent suspend")
          signal.add("sleep")
          pause(400)
          assert(!released, "failed lock must not release the sleep inhibitor")
          denyDelay = true
          signal.add("resume")
          eventually("denied delay")(denied == 1 && released)
          os.write.over(settings, base)
          run(bin, "--reload")
          pause(400)
          signal.add("lock")
          eventually("Lock without permission to inhibit")(locked())
          unlock("one")
        }
      finally {
        running = false
        task.join()
        if (readEnd >= 0) pipes.close(readEnd)
        os.write.over(settings, config)
      }
    }
    recovery()
    println("PASS  lock protocol, multi-output, PAM, logind, reload, idle sleep and niri recovery")
  }
}
