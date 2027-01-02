package waike.config

import cats.effect.IO
import java.nio.file.{Files, Path, Paths}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.ByteBuffer
import scala.util.Using
import scala.util.control.NonFatal
import waike.ui.Palette

enum Language {
  case Auto, English, Chinese

  lazy val chinese: Boolean = this match {
    case Chinese => true
    case English => false
    case Auto =>
      List("LC_ALL", "LC_MESSAGES", "LANG")
        .flatMap(sys.env.get)
        .find(_.nonEmpty)
        .exists(_.toLowerCase(java.util.Locale.ROOT).startsWith("zh"))
  }
}
enum Side { case Left, Right }
enum WorkspaceStyle { case Numbers, Icons, Dots }
enum MenuTab { case Home, Launcher, Windows, Tools }
enum Urgency { case Low, Normal, Critical }
enum Delivery { case Standard, Quiet, Priority, Block }
final case class NotificationRule(
    app: String,
    delivery: Delivery = Delivery.Standard,
    preview: Boolean = true,
    seconds: Int = 0,
    archive: Boolean = true,
    category: String = "",
    urgency: Option[Urgency] = None,
    sound: Boolean = true,
) {
  def valid: Boolean = app.nonEmpty && app == app.trim && (0 to 30).contains(seconds) &&
    List(app, category).forall(s => s.length <= 256 && !s.exists(Character.isISOControl(_)))
  def matches(name: String, desktop: String, kind: String, level: Urgency): Boolean =
    (app == "*" || app.equalsIgnoreCase(name) ||
      app.stripSuffix(".desktop").equalsIgnoreCase(desktop.stripSuffix(".desktop"))) &&
      (category.isEmpty || category == kind) && urgency.forall(_ == level)
}
object NotificationRule {
  def appKey(id: String): String =
    id.trim.toLowerCase(java.util.Locale.ROOT).stripSuffix(".desktop")
  def validSource(id: String): Boolean =
    id != "*" && appKey(id).nonEmpty && NotificationRule(id).valid
}
enum ToastPosition { case Auto, TopLeft, TopRight, BottomLeft, BottomRight }
enum OsdPosition { case Top, Center, Bottom }
enum GaugeStyle { case Value, Card, Capsule }
enum ClockDate { case Day, MonthDay, None }
enum Module {
  case Launcher, Workspaces, Windows, Clock, Media, Stats, Tray, Notifications, Status,
    Session
}

final case class Bar(
    enabled: Boolean = true,
    side: Side = Side.Left,
    width: Int = 52,
    margin: Int = 8,
    reserve: Boolean = true,
    showEmpty: Boolean = true,
    start: Vector[Module] = Vector(Module.Launcher, Module.Workspaces, Module.Windows),
    center: Vector[Module] = Vector(Module.Clock),
    end: Vector[Module] = Vector(
      Module.Media,
      Module.Stats,
      Module.Tray,
      Module.Notifications,
      Module.Status,
      Module.Session,
    ),
    wallpaper: Background = Background.External,
    workspaceStyle: WorkspaceStyle = WorkspaceStyle.Numbers,
    workspacePreviews: Boolean = true,
    showLight: Boolean = true,
    hideFullBattery: Boolean = false,
    clockDate: ClockDate = ClockDate.Day,
    menuTab: MenuTab = MenuTab.Home,
    windowIcon: Boolean = false,
    clock12H: Boolean = false,
    mediaCover: Boolean = true,
    statsNumbers: Boolean = false,
    trayLimit: Int = 4,
    traySize: Int = 18,
    unreadCount: Boolean = false,
    showNetwork: Boolean = true,
    networkAddress: Boolean = false,
    showVolume: Boolean = true,
    wallpaperPlaylist: Playlist = Playlist.default,
    wallpaperOrder: PlayOrder = PlayOrder.Sequential,
    wallpaperPlaying: Boolean = false,
    wallpaperMinutes: Int = 15,
    wallpaperDuration: Int = 1400,
    wallpaperTransitions: Transitions = Transitions.default,
) {
  def zone: Int = width + 2 * margin
}

final case class Theme(
    preset: String = "midnight",
    font: String = "sans-serif",
    mono: String = "monospace",
    radius: Int = 22,
    opacity: Float = .97f,
    motion: Boolean = true,
    iconTheme: String = "hicolor",
    palettes: Vector[Scheme] = Vector.empty,
) {
  lazy val schemes = Scheme.values ++ palettes
  lazy val selected: Scheme = schemes.find(_.id == preset).getOrElse(Scheme.Midnight)
  def colors: Palette = selected.colors
  def custom: Option[Scheme] = palettes.find(_.id == preset)
}

final case class OsdSettings(
    speaker: Boolean = true,
    microphone: Boolean = true,
    audioOutput: Boolean = true,
    audioInput: Boolean = true,
    brightness: Boolean = true,
    keyboardBacklight: Boolean = true,
    touchpad: Boolean = true,
    doNotDisturb: Boolean = true,
    keyboardLayout: Boolean = true,
    inputMethod: Boolean = true,
    output: String = "focused",
    position: OsdPosition = OsdPosition.Bottom,
    margin: Int = 32,
    width: Int = 304,
    durationMs: Int = 1450,
    percentage: Boolean = true,
    gaugeStyle: GaugeStyle = GaugeStyle.Value,
)

final case class IdleSettings(
    lockSeconds: Int = 300,
    offSeconds: Int = 600,
    suspendSeconds: Int = 0,
    lockBeforeSleep: Boolean = true,
)

final case class Services(
    idle: IdleSettings = IdleSettings(),
    notifications: Boolean = true,
    tray: Boolean = true,
    audio: Boolean = true,
    media: Boolean = true,
    network: Boolean = true,
    brightness: Boolean = true,
    refresh: Int = 5,
    osd: Boolean = true,
    notificationOutput: String = "focused",
    toastEnabled: Boolean = true,
    toastSeconds: Int = 6,
    toastCountdown: Boolean = true,
    toastBody: Boolean = true,
    toastPosition: ToastPosition = ToastPosition.Auto,
    historyLimit: Int = 50,
    toastLimit: Int = 3,
    notificationRules: Vector[NotificationRule] = Vector.empty,
    notificationSound: Boolean = true,
    mutedApps: Vector[String] = Vector.empty,
    indicators: OsdSettings = OsdSettings(),
) {
  private lazy val mutedKeys = mutedApps.iterator.map(NotificationRule.appKey).toSet
  def muted(source: String): Boolean = mutedKeys(NotificationRule.appKey(source))
}

final case class Shortcut(
    name: String,
    command: List[String],
    description: String = "",
    icon: String = "",
    keywords: Vector[String] = Vector.empty,
)

final case class Commands(
    lock: List[String] = List("waike", "--lock"),
    suspend: List[String] = List("logind"),
    hibernate: List[String] = List("logind"),
    logout: List[String] = List("niri", "msg", "action", "quit", "--skip-confirmation"),
    reboot: List[String] = List("logind"),
    poweroff: List[String] = List("logind"),
)

/** A tray app can have only one policy. Automatic apps need no saved entry. */
final case class TrayApps(
    priority: Vector[String] = Vector.empty,
    hidden: Vector[String] = Vector.empty,
) {
  lazy val positions = priority.zipWithIndex.toMap
  lazy val isHidden = hidden.toSet

  def automatic(id: String): TrayApps =
    TrayApps(priority.filterNot(_ == id), hidden.filterNot(_ == id))
  def prefer(id: String, index: Int = Int.MaxValue): TrayApps = {
    val rest = automatic(id)
    rest.copy(priority = rest.priority.patch(index.min(rest.priority.size), Vector(id), 0))
  }
  def hide(id: String): TrayApps = {
    val rest = automatic(id)
    rest.copy(hidden = rest.hidden :+ id)
  }
}

final case class Settings(
    theme: Theme = Theme(),
    bar: Bar = Bar(),
    outputs: Map[String, Bar] = Map.empty,
    services: Services = Services(),
    commands: Commands = Commands(),
    favorites: Vector[String] = Vector.empty,
    trayApps: TrayApps = TrayApps(),
    language: Language = Language.Auto,
    shortcuts: Vector[Shortcut] = Vector.empty,
    // A declared connector key stays independent even if its value equals the default.
    profileKeys: Map[String, Set[String]] = Map.empty,
    gui: GuiSettings = GuiSettings(),
) {
  def backgrounds(name: String): Vector[Background] =
    (Background.defaults ++ display(name).wallpaperPlaylist.items :+ display(
      name
    ).wallpaper).distinct
  def toggledFavorite(id: String): Vector[String] =
    if (favorites.contains(id)) favorites.filterNot(_ == id) else favorites :+ id
  def display(name: String): Bar = outputs.getOrElse(name, bar)
}

/** One range per setting for TOML, saved values and slider stops. */
private[waike] object Limits {
  val radius = 0 to 32
  val opacity = 40 to 100
  val width = 44 to 84
  val margin = 0 to 40
  val refresh = 2 to 120
  // Idle timeouts and countdowns share a two-digit hour wheel.
  val durationHourCount = 100
  val durationSeconds = 0 to (durationHourCount * 3600 - 1)
  val trayLimit = 0 to 8
  val traySize = 14 to 24
  val wallpaperMinutes = 1 to 180
  val wallpaperDuration = 300 to 2500
  val toastSeconds = 1 to 30
  val historyLimit = 1 to 200
  val toastLimit = 1 to 4
  val osdMargin = 0 to 160
  val osdWidth = 220 to 480
  val osdDurationMs = 300 to 5000
}

object Settings {
  private val maxTomlBytes = 4 * 1024 * 1024

  // Bound the read itself. A profile symlink or the file size can change after a stat.
  private[config] def readUtf8(path: Path, limit: Int): String =
    Using.resource(Files.newInputStream(path)) { input =>
      val bytes = input.readNBytes(limit + 1)
      require(bytes.length <= limit, s"settings file too large (maximum $limit bytes)")
      UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString
    }

  def defaultPath: Path = {
    val dir = sys.env
      .get("XDG_CONFIG_HOME")
      .map(Paths.get(_))
      .filter(_.isAbsolute)
      .getOrElse(Paths.get(sys.env.getOrElse("HOME", "."), ".config"))
    dir.resolve("waike/config.toml")
  }

  def load(path: Path, optional: Boolean): IO[Settings] = loadFile(path, optional).map(_.settings)

  private[config] def loadFile(path: Path, optional: Boolean): IO[Preferences] = IO.blocking {
    if (optional && Files.notExists(path)) Preferences.from(Settings())
    else
      try {
        require(Files.isRegularFile(path), "expected a regular file")
        ConfigFile.parse(readUtf8(path, maxTomlBytes))
      } catch {
        case NonFatal(e) => throw new IllegalArgumentException(s"$path: ${e.getMessage}")
      }
  }

  def parse(input: String): Settings = ConfigFile.parse(input).settings
}
