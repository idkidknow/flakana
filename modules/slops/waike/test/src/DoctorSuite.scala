package waike.shell

import java.nio.file.Path
import munit.FunSuite
import waike.{Cli, Operation}
import waike.config.*
import waike.desktop.bus.ServiceProbe.{NotificationsOwner, SystemServices}
import waike.shell.Doctor.*
import waike.shell.Doctor.Status.*

class DoctorSuite extends FunSuite {
  private val config = Path.of("/private/config.toml")
  private val defaults = Settings(language = Language.English)
  private val protocols = Set(
    "wl_compositor",
    "zwlr_layer_shell_v1",
    "wl_seat",
    "ext_idle_notifier_v1",
    "ext_session_lock_manager_v1",
  )
  private val healthy = Facts(
    Source.Disk,
    Some(protocols),
    Some(true),
    Some(NotificationsOwner.Waike),
    Some(SystemServices(true, true)),
    Some(false),
    fonts = true,
    pam = true,
  )
  private def check(
      s: Settings = defaults,
      facts: Facts = healthy,
      available: String => Boolean = _ => true,
  ) =
    evaluate(s, config, facts, available)

  test("doctor accepts an explicit config and rejects conflicting operations") {
    val cli = Cli.parse(List("-c", config.toString, "--doctor"))
    assertEquals(cli.operation, Operation.Doctor)
    assertEquals(cli.config, config)
    for (options <- List(List("--check-config"), List("--reload"), List("--output", "DP-1")))
      intercept[IllegalArgumentException](Cli.parse("--doctor" :: options))
  }

  test(
    "an unset terminal, absent backlight, native logind and the built-in locker need no executable lookup"
  ) {
    val report = check(available = Set("xdg-open", "wpctl", "pw-dump", "niri"))
    assertEquals(report.checks.filter(_.status.attention), Vector.empty)
    assertEquals(
      report.checks.filter(_.status == Skipped).flatMap(_.target).toSet,
      Set[Field[?] | preferences.Page](Fields.brightness, Fields.terminal),
    )
    assert(!report.text.contains("private"))
  }

  test("disabled services do not report dependency failures") {
    val s = defaults.copy(
      services = Services(
        audio = false,
        notifications = false,
        brightness = false,
        network = false,
        idle = IdleSettings(0, 0, 0),
      ),
      commands = Commands(lock = Nil, suspend = Nil, hibernate = Nil, reboot = Nil, poweroff = Nil),
    )
    val facts = healthy.copy(
      system = None,
      notifications = None,
      pam = false,
      backlight = Some(true),
      wayland = Some(Set("wl_compositor", "zwlr_layer_shell_v1")),
    )
    val report = check(s, facts, Set("niri", "xdg-open"))
    assertEquals(report.checks.filter(_.status.attention), Vector.empty)
    assert(report.checks.exists(c => c.status == Disabled && c.target.contains(Fields.audio)))
  }

  test(
    "report separates uncertain checks, actionable problems and optional services without leaking commands"
  ) {
    val s =
      defaults.copy(commands = Commands(terminal = List("/private/program", "private argument")))
    val facts = healthy.copy(
      source = Source.ReloadFailed,
      system = None,
      notifications = Some(NotificationsOwner.Other),
      niri = Some(false),
      backlight = Some(true),
    )
    val report = check(s, facts, p => !p.contains("private") && p != "brightnessctl")
    val targets = report.checks.filter(_.status == Warning).flatMap(_.target)
    assert(targets.contains(preferences.Page.General))
    assert(targets.contains(Fields.notifications))
    assert(targets.contains(Fields.brightness))
    assert(targets.contains(Fields.terminal))
    assert(report.text.startsWith("[WARN]"))
    assert(report.text.contains("[UNKNOWN] NetworkManager"))
    assert(!report.text.contains("private"))
  }

  test("free notification name is expected before startup but not in a running shell") {
    val free = healthy.copy(notifications = Some(NotificationsOwner.Free))
    assert(!check(facts = free).checks.exists(_.status.attention))
    assert(
      check(facts = free.copy(source = Source.Current)).checks.exists(c =>
        c.status == Warning && c.target.contains(Fields.notifications)
      )
    )
  }

  test("lock readiness follows the power manager and only the built-in locker needs Waike PAM") {
    def lock(args: String*) = check(
      defaults.copy(commands = Commands(lock = args.toList)),
      healthy.copy(pam = false, wayland = Some(protocols - "ext_session_lock_manager_v1")),
    )
    val builtin = lock("waike", "--lock")
    assert(builtin.text.contains("[WARN] PAM") && builtin.text.contains("[WARN] Wayland lock"))
    assert(!lock("swaylock").checks.exists(_.status.attention))
    assert(lock("swaylock", "-f").text.contains("[WARN] Lock screen"))
    assert(lock("custom-lock").text.contains("[WARN] Lock before sleep"))
    assert(lock().text.contains("[WARN] Lock before sleep"))
  }
}
