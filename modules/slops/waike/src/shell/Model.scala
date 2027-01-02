package waike.shell

import java.util.Locale
import waike.config.{Background, Bar, Field, Playlist, PlayOrder, Preferences, Settings, Theme}
import waike.desktop.*
import waike.shell.preferences.{Edit, Editor}
import waike.desktop.bus.*

enum Panel {
  case Home, Launcher, Windows, Tools, Controls, Audio, Network, Calendar, Notifications, Session,
    Media,
    Performance, Wallpaper, Settings, Tray
  def inHub: Boolean = Panel.tabs.contains(this)
  def nextTab: Panel = Panel.tabs((Panel.tabs.indexOf(this) + 1) % Panel.tabs.size)
}
object Panel {
  val tabs = Vector(Home, Launcher, Windows, Tools)
  def parse(s: String): Option[Panel] =
    if (s.equalsIgnoreCase("appearance")) Some(Wallpaper)
    else values.find(p => p.toString.equalsIgnoreCase(s))
  def names = values.map(_.toString.toLowerCase(Locale.ROOT)).mkString(", ")
}

enum Message {
  case Toggle(panel: Panel)
  case Show(panel: Panel)
  case Close, Overview
  case Workspace(id: Long)
  case StepWorkspace(delta: Float)
  case Window(id: Long)
  case Query(text: String)
  case Select(index: Int)
  case SortProcesses(byMemory: Boolean)
  case ToggleWindows(group: String)
  case Launch(id: String)
  case ToggleFavorite(id: String)
  case Run(args: List[String])
  case Perform(power: Power)
  case Confirm(action: Option[Power])
  case ChangeWallpaper(step: Int)
  case SelectWallpaper(image: Background)
  case ResetWallpaper, WallpaperSettings
  case Configure(action: Edit)
  case Month(delta: Int)
  case OpenClock(page: ClockPage)
  case Time(action: ClockAction)
  case Adjust(control: Control)
  case Network(edit: NetworkEdit)
  case CopyNetwork(id: String, value: String)
  case CopyPrimaryIPv4
  case Playback(transport: Transport)
  case DoNotDisturb, Clear, LatestNotifications, NotificationSettings
  case ToggleGroup(group: String)
  case ClearGroup(group: String)
  case NoticeMenu(id: Int)
  case MuteApp(id: Int)
  case NoticeRule(id: Int)
  case DismissPreview
  case Dismiss(id: Int)
  case ExpandToast(id: Int)
  case Expand(id: Int)
  case Invoke(id: Int, key: String)
  case TrayOverflow, TrayBack, TraySettings
  case TrayClick(item: TrayItem, secondary: Boolean)
  case TrayMenu(item: TrayItem, fromList: Boolean = false)
  case TrayChoose(id: Int)
}

enum Power(val label: String) {
  case Lock extends Power("Lock screen")
  case Suspend extends Power("Suspend")
  case Hibernate extends Power("Hibernate")
  case Logout extends Power("Sign out")
  case Restart extends Power("Restart")
  case Shutdown extends Power("Power off")

  def sleep: Boolean = this == Suspend || this == Hibernate
  def confirm: Boolean = this == Logout || this == Restart || this == Shutdown
  def available(state: Model): Boolean =
    command(state.settings).nonEmpty && !(viaLogind(state.settings) && state.unavailable(this))
  def method: String = this match {
    case Restart => "Reboot"
    case Shutdown => "PowerOff"
    case _ => toString
  }
  def viaLogind(s: Settings): Boolean =
    this != Lock && this != Logout && command(s) == List("logind")
  def command(s: Settings): List[String] = this match {
    case Lock => s.commands.lock
    case Suspend => s.commands.suspend
    case Hibernate => s.commands.hibernate
    case Logout => s.commands.logout
    case Restart => s.commands.reboot
    case Shutdown => s.commands.poweroff
  }
}

final case class Popup(
    output: String,
    panel: Panel,
    query: String = "",
    selected: Int = 0,
    month: Int = 0,
    clockView: ClockView = ClockView(),
    confirm: Option[Power] = None,
    tray: Option[TrayNavigation] = None,
    trayOverflow: Boolean = false,
    expanded: Option[Int] = None,
    expandedGroups: Set[String] = Set.empty,
    inboxJump: Int = 0,
    noticeMenu: Option[Int] = None,
    editor: Option[Editor] = None,
    network: NetworkPicker = NetworkPicker(),
    focus: Option[WindowFocus] = None,
    openGroup: Option[String] = None,
    processes: Option[Processes.Ranking] = None,
    sortByMemory: Boolean = false,
) {
  def searchable: Boolean = panel.inHub
  def toggledBy(entry: Panel): Boolean =
    (panel == entry && !trayOverflow) || (entry == Panel.Home && panel.inHub) ||
      (entry == Panel.Controls && (panel == Panel.Audio || panel == Panel.Network || panel == Panel.Wallpaper))

  def homeCards: Boolean = panel == Panel.Home && query.isBlank
  def appList: Boolean = panel == Panel.Launcher && !query.trim.startsWith(">")
  def groupedActions: Boolean = panel == Panel.Tools && query.isBlank
  def results(state: Model): Vector[Result] = Search.results(state, this)

  /** Does this panel already show the change? Use the same test on arrival and on navigation. */
  private[shell] def shows(state: Model, i: Indicator): Boolean = i.source match {
    case LevelSource.Speaker =>
      (panel == Panel.Controls || panel == Panel.Audio) && state.info.sound.isDefined
    case LevelSource.Microphone =>
      (panel == Panel.Audio || (panel == Panel.Controls && i.muteOnly)) && state.info.microphone.isDefined
    case LevelSource.Light => panel == Panel.Controls && state.controlLight(output).isDefined
    case ChoiceSource.AudioOutput =>
      panel == Panel.Audio || (panel == Panel.Controls && state.info.sound.isDefined)
    case ChoiceSource.AudioInput =>
      panel == Panel.Audio || (panel == Panel.Controls && state.controlInput.isDefined)
    case ToggleSource.DoNotDisturb =>
      panel == Panel.Notifications || homeCards ||
      ((panel == Panel.Tools || panel == Panel.Home) && results(state).exists(
        _.action == Message.DoNotDisturb
      )) ||
      (panel == Panel.Controls && state.notificationServer)
    case _ => false
  }
}

/** History and the unplayed part of a shuffle stay on the output and never enter preferences. */
final case class Slide(
    initial: Background,
    playlist: Playlist,
    order: PlayOrder,
    minutes: Int,
    image: Background,
    next: Long,
    direction: Int = 1,
    past: List[Background] = Nil,
    ahead: List[Background] = Nil,
) {
  def matches(b: Bar, selected: Background): Boolean =
    b.wallpaperPlaylist == playlist && selected == initial &&
      (if (b.wallpaperPlaying && playlist.items.nonEmpty) playlist.items.contains(image)
       else image == selected)

  def step(delta: Int, now: Long): Slide = {
    val items = playlist.items
    if (items.isEmpty) return this
    val index = items.indexOf(image)
    val backward = delta < 0
    val sign = if (backward) -1 else 1
    val armed = copy(next = Slide.deadline(now, minutes))
    order match {
      case PlayOrder.Shuffle =>
        val history = if (index < 0) past else (image :: past).take(128)
        if (backward && past.nonEmpty)
          armed.copy(image = past.head, past = past.tail, ahead = image :: ahead)
        else {
          val bag =
            if (ahead.nonEmpty) ahead
            else if (past.isEmpty) scala.util.Random.shuffle(items.filterNot(_ == image)).toList
            else {
              val shuffled = scala.util.Random.shuffle(items).toList
              if (shuffled.head == image) shuffled.tail :+ image else shuffled
            }
          bag match {
            case head :: tail => armed.copy(image = head, past = history, ahead = tail)
            case Nil => armed
          }
        }
      case PlayOrder.PingPong if items.size > 1 && index >= 0 =>
        val dir = if (items.indices.contains(index + sign * direction)) direction else -direction
        armed.copy(image = items(index + sign * dir), direction = dir)
      case _ =>
        val i = if (index < 0 && backward) 0 else index
        armed.copy(image = items(Math.floorMod(i + sign, items.size)))
    }
  }
}
object Slide {
  def deadline(now: Long, minutes: Int): Long =
    if (minutes == 0) Long.MaxValue else now + minutes * 60000000000L

  def start(b: Bar, selected: Background, now: Long): Slide = {
    val items = b.wallpaperPlaylist.items
    val minutes = if (b.wallpaperPlaying && items.size > 1) b.wallpaperMinutes else 0
    val first =
      if (b.wallpaperPlaying && !items.contains(selected)) items.headOption.getOrElse(selected)
      else selected
    Slide(selected, b.wallpaperPlaylist, b.wallpaperOrder, minutes, first, deadline(now, minutes))
  }
}

final case class NetworkCopy(output: String, id: String, ok: Boolean, until: Long)

final case class Model(
    settings: Settings,
    clock: LocalClock,
    time: ClockTools = ClockTools(),
    desktop: Desktop = Desktop(),
    info: SystemInfo = SystemInfo(),
    history: Vector[Machine] = Vector.empty,
    apps: Vector[Application] = Vector.empty,
    inbox: Inbox = Inbox(),
    items: Vector[TrayItem] = Vector.empty,
    popup: Option[Popup] = None,
    toasts: ToastQueue = ToastQueue(),
    lastSound: Option[Long] = None,
    toastCapacity: Map[String, Int] = Map.empty,
    indicator: Option[Indicator] = None,
    networkCopy: Option[NetworkCopy] = None,
    // A PipeWire default can briefly have no matching node during a device switch.
    missingSink: Option[String] = None,
    missingSource: Option[String] = None,
    keyboardBacklightAvailable: Option[Boolean] = None,
    notificationServer: Boolean = false,
    playhead: Long = 0,
    saves: SaveState = SaveState(),
    reloadError: Option[String] = None,
    baseConfig: Option[Settings] = None,
    declared: Set[String] = Set.empty,
    connected: Vector[String] = Vector.empty,
    configPath: Option[String] = None,
    statePath: Option[String] = None,
    unavailable: Set[Power] = Set.empty,
    unavailableIntegrations: Set[Field[Boolean]] = Set.empty,
    slides: Map[String, Slide] = Map.empty,
) {
  lazy val preferences: Preferences =
    Preferences(baseConfig.getOrElse(settings), settings, declared)
  lazy val editor: Option[Editor] = popup.filter(_.panel == Panel.Settings).map { p =>
    p.editor.getOrElse(Editor.start(preferences, p.output)).withApps(apps)
  }
  private[shell] def withEditor(next: Editor): Model =
    copy(popup = popup.map(_.copy(editor = Some(next.withApps(apps)))))
  lazy val theme: Theme =
    settings.theme
  def wallpaper(output: String): Background = {
    val selected = bar(output).wallpaper
    slides
      .get(output)
      .filter(_.matches(bar(output), selected))
      .getOrElse(Slide.start(bar(output), selected, 0L))
      .image
  }

  private[shell] def player(output: String, now: Long): Slide = {
    val b = bar(output)
    val selected = bar(output).wallpaper
    val fresh = Slide.start(b, selected, now)
    slides.get(output).filter(_.matches(b, selected)) match {
      case Some(s) if s.order != fresh.order => fresh.copy(image = s.image)
      case Some(s) if s.minutes != fresh.minutes =>
        s.copy(minutes = fresh.minutes, next = fresh.next)
      case Some(s) => s
      case None => fresh
    }
  }

  private[shell] def rotate(now: Long): Model = {
    val next = connected.foldLeft(slides.filter((n, _) => connected.contains(n))) { (acc, n) =>
      val b = bar(n)
      if (
        b.wallpaperPlaylist.items.isEmpty ||
        (!b.wallpaperPlaying && !acc.contains(n))
      ) acc - n
      else {
        val s = player(n, now)
        acc.updated(n, if (now >= s.next) s.step(1, now) else s)
      }
    }
    if (next == slides) this else copy(slides = next)
  }
  private[waike] lazy val labels = new Labels(settings.language)
  private[shell] lazy val shortcuts = Applications.shortcuts(settings.shortcuts)
  // Apps are already ordered by installed pins. Missing desktop IDs stay in preferences.
  private[shell] lazy val pinnedCount =
    apps.segmentLength(a => settings.favorites.contains(a.id), 0)
  private[shell] lazy val homeEntries =
    if (shortcuts.isEmpty) apps else apps.patch(pinnedCount, shortcuts, 0)
  // A shared executable (e.g. electron) is not enough to choose a desktop entry.
  def appFor(app: String): Option[Application] = {
    var best = 0
    var result = Option.empty[Application]
    apps.foreach { a =>
      val rank = a.windowRank(app)
      if (rank > best) {
        best = rank
        result = Some(a)
      } else if (rank == best && rank > 0) result = None
    }
    result
  }
  def appIcon(app: String): Option[String] = appFor(app).flatMap(_.icon)

  // The list may reorder between selection and Enter.
  private[waike] def withResults(nextApps: Vector[Application], nextDesktop: Desktop): Model = {
    val next = copy(apps = nextApps, desktop = nextDesktop)
    popup.filter(_.panel.inHub).fold(next) { before =>
      val p =
        if (nextDesktop.windows eq desktop.windows) before
        else before.copy(focus = before.focus.map(_.observe(nextDesktop)))
      if (p.panel == Panel.Tools || p.homeCards || (p.panel == Panel.Launcher && nextApps == apps))
        next.copy(popup = Some(p))
      else {
        val selected = before.results(this).lift(before.selected)
        val results = p.results(next)
        // Losing a window must never turn Enter into a launch or a switch to a neighbor.
        val cursor = selected.fold(p.selected)(old => results.indexWhere(_.key == old.key))
        val group = p.openGroup.filter(id => results.exists(r => r.id == id && r.expandable))
        next.copy(popup = Some(p.copy(selected = cursor, openGroup = group)))
      }
    }
  }

  private[waike] def reloaded(loaded: Preferences): Model =
    committed(saves.reload(preferences, loaded), notificationServer)
      .copy(saves = SaveState(Some(loaded)), reloadError = None)

  // Only report a missing device or service after its own monitor has responded.
  private[shell] def integrationSample(field: Field[Boolean], available: Boolean): Model = {
    val missing = !available && field.get(preferences)
    if (missing == unavailableIntegrations(field)) this
    else
      copy(unavailableIntegrations =
        if (missing) unavailableIntegrations + field else unavailableIntegrations - field
      )
  }

  private[waike] def committed(prefs: Preferences, server: Boolean): Model = {
    val options = prefs.settings.services
    val muted =
      if (options.mutedApps == settings.services.mutedApps) Set.empty[Int]
      else inbox.entries.iterator.filter(e => options.muted(e.notice.source)).map(_.notice.id).toSet
    val nextApps =
      if (prefs.settings.favorites == settings.favorites) apps
      else Applications.ordered(apps, prefs.settings.favorites)
    copy(
      settings = prefs.settings,
      baseConfig = Some(prefs.base),
      declared = prefs.declared,
      popup = None,
      apps = nextApps,
      notificationServer = server,
      inbox =
        if (options.notifications) inbox.trim(options.historyLimit)
        else Inbox(quiet = inbox.quiet),
      items = if (options.tray) items else Vector.empty,
      info = info.enabled(options),
      unavailableIntegrations = unavailableIntegrations.filter(_.get(prefs)),
      missingSink = missingSink.filter(_ => options.audio),
      missingSource = missingSource.filter(_ => options.audio),
      keyboardBacklightAvailable =
        keyboardBacklightAvailable.filter(_ => LevelSource.KeyboardBacklight.enabled(prefs)),
      toasts = toasts.filter(t =>
        t.notice.isEmpty || (options.notifications && options.toastEnabled && !muted(t.id))
      ),
      indicator = indicator.filter { i =>
        i.source.enabled(prefs) &&
        options.indicators.output == settings.services.indicators.output
      },
    )
  }

  def bar(output: String): Bar = settings.display(output)

  private[shell] def controlInput: Option[AudioDevice] =
    info.microphone.filter(_ => info.sound.isEmpty || info.track.isEmpty)

  private[shell] def canStepWallpaper(output: String): Boolean = {
    val items = bar(output).wallpaperPlaylist.items
    val current = wallpaper(output)
    items.exists(_ != current) && !settings.gui.locked("wallpaper.source", Some(output))
  }

  private[shell] def controlLight(output: String): Option[Int] =
    info.machine.light.filter(_ => bar(output).showLight)

  private[shell] def readingInbox: Boolean = popup.exists(_.panel == Panel.Notifications)

  private[shell] def withPopup(next: Popup): Model = {
    val opened = copy(
      popup = Some(next),
      indicator = indicator.filterNot(i => next.output == i.output && next.shows(this, i)),
    )
    // One shared inbox consumes notifications on all outputs. Shell messages have no inbox entry.
    if (opened.readingInbox && !readingInbox)
      opened.copy(inbox = inbox.read, toasts = toasts.filter(_.notice.isEmpty))
    else opened
  }

  private[shell] def showBuiltin(
      output: Option[String],
      source: BuiltinSource,
      osd: Osd,
      now: Long,
  ): Model =
    output
      .flatMap(origin => offerOsd(osdOutput(origin), source, osd, now, from = output))
      .getOrElse(this)

  /** One slot for all sources. Every accepted event starts a fresh timeout, even an exact repeat.
   */
  private[shell] def showOsd(output: String, source: OsdSource, osd: Osd, now: Long): Model =
    offerOsd(output, source, osd, now).getOrElse(this)

  /** A skipped candidate leaves the slot untouched and lets the next change in a batch try. */
  private[shell] def offerOsd(
      output: String,
      source: OsdSource,
      osd: => Osd,
      now: Long,
      muteOnly: Boolean = false,
      from: Option[String] = None,
  ): Option[Model] = {
    if (!source.enabled(preferences)) None
    else {
      val content = osd
      val duration = content.durationMs.getOrElse(settings.services.indicators.durationMs)
      val next = Indicator(output, source, content, now + duration * 1000000L, muteOnly)
      val duplicate =
        popup.exists(p => (p.output == output || from.contains(p.output)) && p.shows(this, next))
      Option.unless(duplicate)(copy(indicator = Some(next)))
    }
  }

  private[shell] def notificationTarget: String = {
    val visible = connected.filter(bar(_).enabled)
    val outputs = if (visible.nonEmpty) visible else connected
    val host = popup.map(_.output)
    Controller.notificationOutput(outputs, this, host).orElse(host).getOrElse("")
  }

  private[shell] def toastSlots(output: String): Int =
    settings.services.toastLimit.min(toastCapacity.getOrElse(output, 4))

  // Test cards never compete for a queue slot or acquire a notification ID.
  private[shell] def trial: Option[Toast] = editor.flatMap(_.trial)
  private[shell] def canPreviewNotification: Boolean =
    toasts.on(notificationTarget).size < toastSlots(notificationTarget)
  private[shell] def banners(name: String): Vector[Toast] = {
    val live = toasts.on(name)
    if (live.size >= toastSlots(name)) live else live ++ trial.filter(_.output == name)
  }

  private[shell] def osdOutput(fallback: String): String = {
    val requested = settings.services.indicators.output
    if (requested != "focused" && connected.contains(requested) && bar(requested).enabled)
      requested
    else fallback
  }
  def workspaces(output: String): Vector[Workspace] =
    desktop
      .on(output)
      .filter(s =>
        bar(output).showEmpty || s.active || s.urgent ||
          s.name.nonEmpty || s.window.isDefined || desktop.occupied(s.id)
      )
  def heldNotice: Option[Int] = toasts.held
  def player: Option[Track] = info.track.filter(_ => popup.exists(_.panel == Panel.Media))
}
