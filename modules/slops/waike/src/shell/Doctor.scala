package waike.shell

import cats.effect.IO
import cats.syntax.all.*
import java.nio.file.{Files, Path}
import scala.concurrent.duration.*
import scala.util.Try
import waike.config.{Field, Fields, Preferences, Settings}
import waike.desktop.{Niri, PowerManager, SystemInfo}
import waike.desktop.bus.ServiceProbe
import waike.desktop.bus.ServiceProbe.{NotificationsOwner, SystemServices}
import waike.graphics.{Font, Graphics}
import waike.platform.{IdleAction, Wayland}
import waike.shell.preferences.{Catalog, Page}

/** One read-only snapshot. Only fixed labels and explanations cross into the copyable report. */
object Doctor {
  enum Status(val code: String) {
    case Warning extends Status("WARN")
    case Unknown extends Status("UNKNOWN")
    case Ok extends Status("OK")
    case Disabled extends Status("OFF")
    case Skipped extends Status("N/A")
    def attention: Boolean = this == Warning || this == Unknown
  }
  import Status.*

  final case class Check(
      status: Status,
      title: String,
      detail: String,
      target: Option[Field[?] | Page] = None,
  )
  final case class Report(checks: Vector[Check]) {
    val groups =
      Status.values.toVector.map(s => s -> checks.filter(_.status == s)).filter(_._2.nonEmpty)
    def text: String = groups
      .flatMap(_._2)
      .map { check =>
        s"[${check.status.code}] ${check.title} — ${check.detail}"
      }
      .mkString("\n")
  }

  final case class Live(interfaces: Set[String], reloadFailed: Boolean)
  private[shell] enum Source { case Disk, Current, ReloadFailed }
  private[shell] final case class Facts(
      source: Source,
      wayland: Option[Set[String]],
      niri: Option[Boolean],
      notifications: Option[NotificationsOwner],
      system: Option[SystemServices],
      backlight: Option[Boolean],
      fonts: Boolean,
      pam: Boolean,
      displayFailed: Boolean = false,
  )

  private def probe[A](enabled: Boolean)(read: => IO[A]): IO[Option[A]] =
    if (enabled) IO.defer(read).timeout(1500.millis).attempt.map(_.toOption)
    else IO.pure(None)

  private def needsLogind(s: Settings) =
    s.commands.lock.nonEmpty || Power.values.exists(_.viaLogind(s))

  def run(s: Settings, path: Path, live: Option[Live] = None): IO[Report] = {
    val services = s.services
    // WAYLAND_SOCKET is a one-shot inherited descriptor. Don't consume it.
    val connect =
      sys.env.get("WAYLAND_DISPLAY").exists(_.nonEmpty) && !sys.env.contains("WAYLAND_SOCKET")
    val display = live match {
      case Some(session) => IO.pure(Some(session.interfaces))
      case None => probe(connect)(Wayland.probe)
    }
    val niri = sys.env.get("NIRI_SOCKET").filter(_.nonEmpty).traverse { socket =>
      Niri.probe(socket).timeout(1.second).handleError(_ => false)
    }
    val fonts = Graphics
      .open(s.theme.font, s.theme.mono)
      .use { g =>
        IO.blocking(g.width("Waike", Font()) > 0 && g.width("09", Font(mono = true)) > 0)
      }
      .handleError(_ => false)
    (
      display,
      niri,
      probe(services.notifications)(ServiceProbe.notifications),
      probe(services.network || needsLogind(s))(ServiceProbe.system),
      probe(services.brightness)(SystemInfo.brightness.map(_.isDefined)),
      fonts,
    ).parTupled.flatMap { (protocols, ipc, owner, system, backlight, rendered) =>
      IO.blocking {
        val pam = s.commands.lock == List("waike", "--lock") &&
          List("waike", "swaylock").exists(name => Files.isRegularFile(Path.of("/etc/pam.d", name)))
        val source =
          live.fold(Source.Disk)(s => if (s.reloadFailed) Source.ReloadFailed else Source.Current)
        val facts = Facts(
          source,
          protocols,
          ipc,
          owner,
          system,
          backlight,
          rendered,
          pam,
          displayFailed = connect && protocols.isEmpty,
        )
        val search = sys.env.getOrElse("PATH", "")
        evaluate(
          s,
          path,
          facts,
          program => Try(Niri.executable(program, search)).toOption.flatten.isDefined,
        )
      }
    }
  }

  private[shell] def evaluate(
      s: Settings,
      path: Path,
      facts: Facts,
      available: String => Boolean,
  ): Report =
    new Inspection(s, path, facts, available).report()

  private final class Inspection(
      s: Settings,
      path: Path,
      facts: Facts,
      available: String => Boolean,
  ) {
    val l = new Labels(s.language)
    val services = s.services
    val checks = Vector.newBuilder[Check]
    type Target = Field[?] | Page
    def add(title: String, status: Status, detail: String, target: Option[Target] = None): Unit =
      checks += Check(status, title, detail, target)
    def off(title: String, target: Target): Unit =
      add(title, Disabled, l("Disabled in settings", "已在设置中关闭"), Some(target))
    def title(f: Field[?]) = Catalog.title(f)(l)
    val offline = facts.wayland.isEmpty && !facts.displayFailed
    val inSession = l("Run again in your Wayland session", "请在 Wayland 会话中重新检查")

    def protocols(name: String, required: List[String], target: Option[Target] = None): Unit =
      facts.wayland match {
        case None => add(name, Skipped, inSession, target)
        case Some(found) =>
          val missing = required.filterNot(found)
          if (missing.isEmpty) add(name, Ok, required.mkString(", "), target)
          else
            add(
              name,
              Warning,
              l("Check compositor support for ", "请检查合成器是否支持 ") + missing.mkString(", "),
              target,
            )
      }

    def session(): Unit = {
      val config = l("Configuration", "配置")
      if (facts.source == Source.ReloadFailed)
        add(
          config,
          Warning,
          l(
            "Reload failed. Check the configuration file. The last working settings are still active.",
            "上次重载失败，仍在使用原有设置。请检查配置文件。",
          ),
          Some(Page.General),
        )
      else
        add(
          config,
          Ok,
          if (facts.source != Source.Disk) l("Current settings loaded", "当前设置已加载")
          else l("Settings loaded from disk", "已读取本地设置"),
        )

      if (facts.displayFailed)
        add(
          "Wayland",
          Unknown,
          l(
            "Cannot read the registry. Check WAYLAND_DISPLAY and the compositor.",
            "无法读取协议列表，请检查 WAYLAND_DISPLAY 和合成器状态。",
          ),
        )
      else protocols("Wayland", List("wl_compositor", "zwlr_layer_shell_v1"))
      facts.niri match {
        case Some(true) => add("Niri IPC", Ok, l("Version query succeeded", "版本查询成功"))
        case None if offline => add("Niri IPC", Skipped, inSession)
        case None =>
          add(
            "Niri IPC",
            Warning,
            l("NIRI_SOCKET is unset. Start Waike from Niri.", "未设置 NIRI_SOCKET，请从 Niri 启动 Waike。"),
          )
        case _ =>
          add(
            "Niri IPC",
            Warning,
            l(
              "No reply. Check that NIRI_SOCKET points to this session.",
              "未收到有效回复，请确认 NIRI_SOCKET 指向当前会话。",
            ),
          )
      }

    }

    def integrations(): Unit = {
      val notifications = l("Notification server", "通知服务")
      if (!services.notifications) off(notifications, Fields.notifications)
      else {
        val (status, detail) = facts.notifications match {
          case Some(NotificationsOwner.Waike) =>
            Ok -> l("Waike owns the notification service", "由 Waike 接收通知")
          case Some(NotificationsOwner.Free) if facts.source == Source.Disk =>
            Ok -> l("Available to Waike at startup", "服务空闲，Waike 可在启动后接管")
          case Some(NotificationsOwner.Free) =>
            Warning -> l(
              "No server is active. Check the session bus and restart Waike.",
              "没有服务接收通知，请检查会话总线并重启 Waike。",
            )
          case Some(NotificationsOwner.Other) =>
            Warning -> l(
              "Another server owns notifications. Stop it or disable notifications in Waike.",
              "其他服务正在接收通知，可停用该服务或关闭 Waike 通知。",
            )
          case None if offline => Skipped -> inSession
          case None =>
            Unknown -> l(
              "Cannot query the session bus. Check your D-Bus session.",
              "无法查询会话总线，请检查当前会话的 D-Bus。",
            )
        }
        add(notifications, status, detail, Some(Fields.notifications))
      }

      def service(
          name: String,
          enabled: Boolean,
          field: Target,
          active: SystemServices => Boolean,
      ): Unit =
        if (!enabled) off(name, field)
        else
          facts.system match {
            case None =>
              add(
                name,
                Unknown,
                l("Cannot query the system bus. Check D-Bus.", "无法查询系统总线，请检查 D-Bus。"),
                Some(field),
              )
            case Some(bus) if active(bus) =>
              add(name, Ok, l("Present on the system bus", "已在系统总线上注册"), Some(field))
            case _ =>
              add(
                name,
                Warning,
                l("Service unavailable. Check that it is running.", "服务不可用，请确认服务已启动。"),
                Some(field),
              )
          }
      service("NetworkManager", services.network, Fields.network, _.network)
      service("logind", needsLogind(s), Page.Actions, _.logind)

      def tools(field: Field[?], programs: String*): Unit = {
        val missing = programs.filterNot(available)
        if (missing.isEmpty) add(title(field), Ok, programs.mkString(", "), Some(field))
        else
          add(
            title(field),
            Warning,
            l("Install or add to PATH — ", "请安装或加入 PATH — ") + missing.mkString(", "),
            Some(field),
          )
      }
      if (services.audio) tools(Fields.audio, "wpctl", "pw-dump")
      else off(title(Fields.audio), Fields.audio)
      val brightness = title(Fields.brightness)
      if (!services.brightness) off(brightness, Fields.brightness)
      else
        facts.backlight match {
          case Some(false) =>
            add(
              brightness,
              Skipped,
              l("No backlight device detected", "未检测到背光设备"),
              Some(Fields.brightness),
            )
          case Some(true) => tools(Fields.brightness, "brightnessctl")
          case None =>
            add(
              brightness,
              Unknown,
              l("Check access to backlight devices", "请检查背光设备的读取权限"),
              Some(Fields.brightness),
            )
        }

    }

    val lock = s.commands.lock
    val builtin = lock == List("waike", "--lock")
    val locker = Option
      .when(lock.nonEmpty)(lock)
      .flatMap(args => Try(PowerManager.locker(path, args)).toOption)
    def executable(args: List[String]): Boolean = available(PowerManager.expanded(args).head)
    lazy val lockerAvailable = builtin || (locker.nonEmpty && executable(lock))
    def command(field: Field[List[String]], args: List[String]): Unit = {
      val name = title(field)
      if (args.isEmpty && field == Fields.terminal)
        add(
          name,
          Skipped,
          l("Not set. Choose a terminal when needed.", "尚未设置，可在需要时选择终端。"),
          Some(field),
        )
      else if (args.isEmpty) off(name, field)
      else if (field == Fields.lock && locker.isEmpty)
        add(
          name,
          Warning,
          l(
            "Run swaylock in the foreground without --ready-fd.",
            "请让 swaylock 在前台运行，并移除 --ready-fd。",
          ),
          Some(field),
        )
      else if (field == Fields.lock && builtin)
        add(name, Ok, l("Built-in locker selected", "已选择内置锁屏"), Some(field))
      else if (
        (field == Fields.lock && lockerAvailable) || (field != Fields.lock && executable(args))
      )
        add(name, Ok, l("Program found", "可执行文件可用"), Some(field))
      else
        add(
          name,
          Warning,
          l(
            "Program missing or not executable. Check the first argument and PATH.",
            "找不到可执行文件或没有执行权限，请检查命令首项和 PATH。",
          ),
          Some(field),
        )
    }
    def commands(): Unit = {
      val values = Preferences.from(s)
      val native = Map(
        Fields.suspend -> Power.Suspend,
        Fields.hibernate -> Power.Hibernate,
        Fields.reboot -> Power.Restart,
        Fields.poweroff -> Power.Shutdown,
      )
      Fields.commands.foreach { field =>
        // Native power actions share one logind check.
        if (!native.get(field).exists(_.viaLogind(s))) command(field, field.get(values))
      }
    }

    def protection(): Unit = {
      if (builtin) {
        protocols(
          l("Wayland lock", "Wayland 锁屏"),
          List("ext_session_lock_manager_v1", "wl_seat"),
          Some(Fields.lock),
        )
        if (facts.pam) add("PAM", Ok, l("Locker policy found", "已找到锁屏认证配置"))
        else
          add(
            "PAM",
            Warning,
            l(
              "Configure a PAM service for waike or swaylock before locking.",
              "锁屏前请配置 waike 或 swaylock 的 PAM 服务。",
            ),
            Some(Fields.lock),
          )
      }
      val idle = l("Idle detection", "空闲检测")
      if (IdleAction.timers(s).isEmpty) off(idle, Fields.idleLock)
      else protocols(idle, List("ext_idle_notifier_v1", "wl_seat"), Some(Fields.idleLock))
      val guard = title(Fields.lockBeforeSleep)
      val missing = !lockerAvailable || (builtin && (!facts.pam || !facts.wayland
        .exists(w => w("ext_session_lock_manager_v1") && w("wl_seat"))))
      if (!services.idle.lockBeforeSleep) off(guard, Fields.lockBeforeSleep)
      else if (lock.isEmpty && s.commands.suspend.isEmpty && s.commands.hibernate.isEmpty)
        add(guard, Skipped, l("Lock and sleep actions are disabled", "锁屏和睡眠操作均已关闭"))
      else if (!locker.exists(_._2))
        add(
          guard,
          Warning,
          l(
            "Lock readiness cannot be confirmed. Use the built-in locker or foreground swaylock.",
            "无法确认锁屏已就绪，请使用内置锁屏或前台运行的 swaylock。",
          ),
          Some(Fields.lock),
        )
      else if (missing || !facts.system.exists(_.logind))
        add(
          guard,
          Skipped,
          l("Requires a working locker and logind. See their checks.", "依赖锁屏程序和 logind，请先查看相关检查。"),
          Some(Fields.lockBeforeSleep),
        )
      else
        add(
          guard,
          Ok,
          l("Locker supports readiness confirmation", "锁屏程序支持就绪确认"),
          Some(Fields.lockBeforeSleep),
        )

    }

    def report(): Report = {
      session()
      integrations()
      commands()
      protection()
      val fonts = l("Fonts", "字体")
      if (facts.fonts)
        add(
          fonts,
          Ok,
          l("Text and numbers render with available fonts", "可用字体可渲染文字和数字"),
          Some(Fields.font),
        )
      else
        add(
          fonts,
          Warning,
          l(
            "Text rendering failed. Check the configured fonts and fontconfig.",
            "文字渲染失败，请检查字体和 fontconfig。",
          ),
          Some(Fields.font),
        )
      Report(checks.result())
    }
  }
}
