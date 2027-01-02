package waike

import java.nio.file.Path
import munit.FunSuite
import waike.config.{Commands, Settings}
import waike.desktop.{Action, PowerManager}
import waike.desktop.bus.Logind
import waike.platform.IdleAction
import waike.shell.*

class PowerSuite extends FunSuite {
  private val path = Path.of("/a b/waike.toml")
  private val display = "eDP-1"
  private val menu = Preview.sample(Settings(), display, Some(Panel.Session))

  test("lock command has explicit readiness semantics and rejects ambiguous panel flags") {
    assertEquals(Cli.parse(List("--lock")).operation, Operation.Lock(false, false))
    assertEquals(Cli.parse(List("--lock", "--wait-ready", "-c", path.toString)).config, path)
    for (
      args <- List(
        List("--lock", "--output", display),
        List("--wait-ready"),
        List("--lock", "--close"),
        List("--lock", "--panel", "session"),
      )
    )
      intercept[IllegalArgumentException](Cli.parse(args))
    val (command, verified) = PowerManager.locker(path, Commands().lock)
    assert(verified && command.head == "/proc/self/exe" && command.last == path.toString)
    assertEquals(
      PowerManager.locker(path, List("swaylock", "-F")),
      (List("swaylock", "--ready-fd", "1", "-F"), true),
    )
    assert(!PowerManager.locker(path, List("other-locker"))._2)
    intercept[java.io.IOException](PowerManager.locker(path, Nil))
  }

  test("only the matching confirmation can issue a destructive action") {
    def act(m: Model, p: Power) = Controller.update(m, display, Message.Perform(p), 0)
    for (power <- Power.values) {
      val confirmed = menu.copy(popup = menu.popup.map(_.copy(confirm = Some(power))))
      assertEquals(act(menu, power).effects.isEmpty, power.confirm)
      assertEquals(act(confirmed, power).effects.nonEmpty, power.confirm)
      assertEquals(act(menu.copy(popup = None), power).effects, Nil)
      val invalid = menu.copy(popup = menu.popup.map(_.copy(confirm = Some(Power.Lock))))
      assertEquals(act(invalid, power).effects, Nil)
    }
    val unsupported = menu.copy(unavailable = Set(Power.Hibernate))
    assertEquals(act(unsupported, Power.Hibernate).effects, Nil)
    val overridden =
      unsupported.copy(settings = Settings(commands = Commands(hibernate = List("custom"))))
    assertEquals(
      act(overridden, Power.Hibernate).effects,
      List(Effect.SessionAction(Power.Hibernate)),
    )
  }

  test("idle timeouts round-trip, zero and hidden commands suppress timers") {
    val s = Settings.parse("""[idle]
lock_seconds = 1
off_seconds = 0
suspend_seconds = 359999
lock_before_sleep = false
""")
    assert(!s.services.idle.lockBeforeSleep)
    assertEquals(IdleAction.timers(s), List(IdleAction.Lock -> 1, IdleAction.Suspend -> 359999))
    assertEquals(IdleAction.timers(s.copy(commands = Commands(lock = Nil, suspend = Nil))), Nil)
    for {
      field <- List("lock_seconds", "off_seconds", "suspend_seconds")
      n <- List("-1", "360000", "1.2", "true")
    }
      intercept[IllegalArgumentException](Settings.parse(s"[idle]\n$field = $n"))
    assert(Settings().services.idle.lockBeforeSleep)
    assertEquals(Settings().services.idle.suspendSeconds, 0)
    assertEquals(
      Action.PowerOffMonitors.request("Action").obj.keys.toList,
      List("PowerOffMonitors"),
    )
  }

  test("a retained logind inhibitor is close-on-exec and independently owned") {
    import scala.scalanative.posix.{fcntl, unistd}
    val fd = Logind.retain(1)
    assert(fd >= 3)
    try assertEquals(fcntl.fcntl(fd, fcntl.F_GETFD, 0), fcntl.FD_CLOEXEC)
    finally unistd.close(fd)
  }

  test("logind methods and capabilities respect interactive authorization and inhibitors") {
    assertEquals(Power.Restart.method, "Reboot")
    assertEquals(Power.Shutdown.method, "PowerOff")
    assert(Power.Suspend.sleep && Power.Hibernate.sleep)
    assert(Logind.allowed("yes") && Logind.allowed("challenge"))
    assert(!Logind.allowed("challenge", interactive = false))
    List("na", "no", "inhibited", "inhibitor-blocked", "unknown").foreach(s =>
      assert(!Logind.allowed(s))
    )
  }
}
