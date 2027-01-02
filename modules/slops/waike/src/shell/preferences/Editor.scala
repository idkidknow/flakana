package waike.shell.preferences

import java.util.Locale
import waike.ui.{MenuAnchor, SliderGesture}
import waike.shell.{BuiltinSource, Doctor, Labels, LevelSource, Osd, Toast}
import waike.desktop.{Application, Applications}
import waike.config.{
  Background,
  Field,
  Fields,
  LockRule,
  FolderListing,
  Group,
  Module,
  NotificationRule,
  Playlist,
  Preferences,
  Transition,
}

enum Page {
  case Appearance, Wallpaper, Bar, Modules, Favorites, Actions, Notifications, Osd, Services,
    General, Review

  def fields(name: String): Vector[Field[?]] = {
    import Fields.*
    this match {
      case Appearance => appearanceFields
      case Wallpaper =>
        val display = Fields.output(name)
        display.wallpaper +: display.slideshow
      case Bar => Fields.output(name).layout
      case Modules =>
        val display = Fields.output(name)
        display.groups +: Module.values.toVector.flatMap(Page.moduleFields(display, _))
      case Notifications => notificationFields
      case Favorites => Vector(favorites)
      case Services => serviceFields
      case Osd => osdFields
      case General => generalFields
      case Actions => actionFields
      case Review => Vector.empty
    }
  }
  def scoped: Boolean = this == Wallpaper || this == Bar || this == Modules
  def id: String = toString.toLowerCase(Locale.ROOT)
}

object Page {
  def moduleFields(display: Fields.Output, module: Module): Vector[Field[?]] = {
    val options = display.options(module)
    if (module == Module.Tray) options :+ Fields.trayApps else options
  }

  private lazy val modules = Module.values.iterator.flatMap { module =>
    moduleFields(Fields.defaults, module).map(_.key -> module)
  }.toMap
  def moduleFor(key: String): Option[Module] = modules.get(key)

  private lazy val index = values.iterator.flatMap(page => page.fields("").map(_.key -> page)).toMap
  def containing(field: Field[?]): Page = index(field.key)
  def parse(value: String): Option[Page] = values.find(_.id.equalsIgnoreCase(value))
}

enum Pane {
  case Details, Outline, Search, Wallpapers, Folders, Colors, Scenes, Effects, Diagnostics
  case Profiles, Temporary
  case IdleTime(field: Field[Int], seconds: Int)
  case Rule(target: Either[NotificationRule, Int], source: Option[String])
  case Changes(scope: String)
  case Locks(display: Option[String])
  case Input(target: InputTarget, text: String)
  case Command(draft: CommandDraft)
  case Customize(module: Module)
  case Palette(draft: PaletteDraft)

  def isDraft: Boolean = this match {
    case Input(_, _) | IdleTime(_, _) | Command(_) | Palette(_) | Colors | Scenes | Folders => true
    case _ => false
  }
}

// Two visits to the same page can have different scroll offsets and focus.
final class Visit
enum NoticeTab { case General, Rules }
object NoticeTab {
  val ruleKeys = Set(Fields.notificationRules.key, Fields.mutedApps.key)
}
enum ServiceTab { case Integrations, Idle }
object ServiceTab {
  val timers = Vector(Fields.idleLock, Fields.idleOff, Fields.idleSuspend)
  val idleKeys = timers.map(_.key).toSet + Fields.lockBeforeSleep.key
}
enum OsdTab { case Display, Sources, Custom }

final case class Location(
    visit: Visit,
    page: Page,
    pane: Pane,
    output: String,
    filter: String = "",
    highlighted: Option[String] = None,
    appFilter: String = "",
    ruleQuery: String = "",
    noticeTab: NoticeTab = NoticeTab.General,
    pickingRule: Boolean = false,
    serviceTab: ServiceTab = ServiceTab.Integrations,
    osdTab: OsdTab = OsdTab.Display,
)

enum CopyTarget {
  case Overrides, Full, ConfigPath, StatePath, Report, OsdCommand
}

enum Diagnosis {
  case Idle, Failed
  case Running(token: Long)
  case Complete(report: Doctor.Report, expanded: Set[Doctor.Status])

  def pending: Option[Long] = this match {
    case Running(token) => Some(token)
    case _ => None
  }
}

final case class CopyFeedback(target: CopyTarget, ok: Boolean, until: Long)
enum SettingsMenu(val anchor: MenuAnchor) {
  case IdleTime(field: Field[Int], at: MenuAnchor) extends SettingsMenu(at)
  case Inheritance(field: Field[?], at: MenuAnchor) extends SettingsMenu(at)
  case Placement(module: Module, at: MenuAnchor) extends SettingsMenu(at)
  case Displays(at: MenuAnchor) extends SettingsMenu(at)
  case More(at: MenuAnchor) extends SettingsMenu(at)
}

final case class ModuleMove(module: Module, until: Long) {
  def strength(now: Long, motion: Boolean): Float =
    if (now >= until) 0f else if (!motion) 1f else ((until - now) / 380000000f).min(1f)
}

enum Edit {
  case Diagnose
  case ToggleChecks(status: Doctor.Status)
  case Copy(target: CopyTarget)
  case Change[A](field: Field[A], value: A)
  case Adjust(field: Field[Int], value: Int, gesture: Option[SliderGesture] = None)
  case Restore(field: Field[?])
  case PageReset, RequestReset, CancelReset, ResetAll, Undo, Redo
  case ToggleChange(field: Field[?])
  case Section(page: Page)
  case ReviewScope(scope: String)
  case Navigate(page: Page, reveal: Option[String] = None, display: Option[String] = None)
  case Screen(name: String)
  case Profiles, Submit
  case Locks(display: Option[String])
  case LocateLock(rule: LockRule)
  case OpenMenu(menu: SettingsMenu)
  case DismissMenu
  case Inherit(field: Field[?], follow: Boolean)
  case Input(target: InputTarget)
  case Type(text: String)
  case Command(draft: CommandDraft)
  case Menu, Search, Back, Close, Retry, Reload, ShowTemporary
  case Customize(module: Module)
  case MoveModule(module: Module, group: Option[Group], index: Int = Int.MaxValue)
  case EditPalette, SavePalette, DeletePalette
  case UpdatePalette(draft: PaletteDraft)
  case BrowseFolder(path: String)
  case FolderText(path: String)
  case AddColor, AddScene, Effects, CommitImages, PlayPause
  case ColorText(text: String)
  case SelectImages(images: Vector[Background.Image])
  case Append(images: Vector[Background])
  case MoveTrack(image: Background, index: Int)
  case RemoveTrack(image: Background)
  case Step(delta: Int)
  case ReplayTransition
  case ShowServiceTab(tab: ServiceTab)
  case CustomIdle(field: Field[Int])
  case SetIdleTime(seconds: Int)
  case ShowOsdTab(tab: OsdTab)
  case SelectOsdSample(source: BuiltinSource)
  case PreviewOsd(source: BuiltinSource)
  case ComposeOsd(form: OsdComposer)
  case PreviewCustomOsd
  case BrowseWallpapers
  case PickWallpaper(wallpaper: Background)
  case Highlight(row: String)
  case Filter(text: String)
  case FilterApps(text: String)
  case RuleQuery(text: String)
  case ShowNoticeTab(tab: NoticeTab)
  case ReplayNotification, PreviewNotification
  case PickRuleApp, AcceptRuleQuery
  case EditRule(index: Int)
  case MoveRule(index: Int, by: Int)
  case AddRule(app: String)
  case SetRule(rule: NotificationRule)
  case RemoveRule
  case CopyToOthers
}

final case class FavoriteIndex(apps: Vector[Application], ids: Vector[String]) {
  lazy val installed = apps.iterator.map(a => a.id -> a).toMap
  lazy val positions = ids.iterator.zipWithIndex.toMap
  lazy val entries: Vector[Application] = {
    val pins =
      ids.map(id => installed.getOrElse(id, Application(id, id.stripSuffix(".desktop"), "", None)))
    pins ++ apps.filterNot(a => positions.contains(a.id)).sortBy(_.title)
  }
}

final case class Editor(
    values: Preferences,
    output: String,
    page: Page = Page.Appearance,
    pane: Pane = Pane.Details,
    visit: Visit = new Visit,
    trail: Vector[Location] = Vector.empty,
    popupMenu: Option[SettingsMenu] = None,
    defaultChanges: Vector[String] = Vector.empty,
    expandedChanges: Set[(String, String)] = Set.empty,
    confirmReset: Boolean = false,
    moved: Option[ModuleMove] = None,
    highlighted: Option[String] = None,
    filter: String = "",
    appFilter: String = "",
    ruleQuery: String = "",
    noticeTab: NoticeTab = NoticeTab.General,
    pickingRule: Boolean = false,
    trial: Option[Toast] = None,
    reveal: Option[String] = None,
    undo: List[Preferences] = Nil,
    redo: List[Preferences] = Nil,
    merging: Option[(Edit.Adjust, Long)] = None,
    feedback: Option[CopyFeedback] = None,
    diagnosis: Diagnosis = Diagnosis.Idle,
    folderText: String = "",
    folderPending: Option[Long] = None,
    listing: Option[FolderListing] = None,
    selectedImages: Vector[Background.Image] = Vector.empty,
    colorText: String = "",
    previewAt: Long = 0L,
    previewStyle: Option[Transition] = None,
    previewSeed: Float = .37f,
    serviceTab: ServiceTab = ServiceTab.Integrations,
    osdTab: OsdTab = OsdTab.Display,
    osdSample: BuiltinSource = LevelSource.Speaker,
    composer: OsdComposer = OsdComposer(),
    osdIcon: Option[Osd.ThemeIcon] = None,
    private[waike] val index: FavoriteIndex = FavoriteIndex(Vector.empty, Vector.empty),
) {
  private[waike] def withApps(apps: Vector[Application]): Editor = {
    val ids = values.settings.favorites
    if (page != Page.Favorites || ((apps eq index.apps) && (ids eq index.ids))) this
    else copy(index = FavoriteIndex(apps, ids))
  }
  private[waike] lazy val matchingApps: Vector[Application] =
    Applications.filter(index.entries, appFilter)

  lazy val overrides = values.differences(values.configured)
  lazy val changedPages: Set[Page] = overrides.iterator.map(Page.containing).toSet
  def reviewScope: Option[String] = pane match {
    case Pane.Changes(scope) => Some(scope)
    case _ => None
  }
  def reviewing: Boolean = page == Page.Review && (pane == Pane.Details || reviewScope.nonEmpty)
  // Global fields and display defaults share the top-level TOML tables.
  private def scopeOf(field: Field[?]): String = field.output.getOrElse("")
  def changeExpanded(field: Field[?]): Boolean = expandedChanges(field.key -> scopeOf(field))
  lazy val reviewed: Vector[Field[?]] =
    reviewScope.fold(overrides)(scope => overrides.filter(f => scopeOf(f) == scope))
  lazy val reviewGroups = reviewed.groupBy(scopeOf).toVector.sortBy(_._1)

  // Restoring a lock also resets the overrides it covers. Check each rule separately so
  // an unrelated lock can still be restored without dropping another display's changes.
  private lazy val conflicts = Vector(Fields.fixed, Fields.fixedOutputs).flatMap { rule =>
    if (!rule.changed(values)) None
    else {
      val next = rule.reset(values)
      val affected = overrides.collect {
        case field if scopeOf(field).nonEmpty && field.locked(next) && !field.locked(values) =>
          scopeOf(field)
      }
      Option.when(affected.nonEmpty)(rule.key -> affected)
    }
  }.toMap
  def blocksRestore(field: Field[?]): Boolean =
    (field == Fields.fixed || field == Fields.fixedOutputs) && conflicts.contains(field.key)
  lazy val affectedDisplays: Vector[String] =
    if (reviewScope.exists(_.nonEmpty)) Vector.empty
    else conflicts.valuesIterator.flatten.toVector.distinct.sorted
  def blocksPageReset: Boolean =
    (isPage(Page.General) || reviewScope.contains("")) && affectedDisplays.nonEmpty

  private[shell] def previewPair(current: Background): Vector[Background] =
    (Iterator(current) ++ values
      .bar(output)
      .wallpaperPlaylist
      .items
      .iterator ++ Background.scenes.iterator)
      .filterNot(_ == Background.External)
      .distinct
      .take(2)
      .toVector

  private[shell] def resumePreview(
      current: => Background,
      file: String,
      now: Long,
  ): Option[Editor] =
    Option.when(transitionEnd != 0L && previewPair(current).exists(_.source == file))(
      copy(previewAt = now)
    )

  def transitionEnd: Long =
    if (pane == Pane.Effects && previewStyle.nonEmpty && values.settings.theme.motion)
      previewAt + values.bar(output).wallpaperDuration * 1000000L
    else 0L
  def paletteDraft: Option[PaletteDraft] = pane match {
    case Pane.Palette(draft) => Some(draft)
    case _ => None
  }
  def menu: Boolean = pane == Pane.Outline
  def searching: Boolean = pane == Pane.Search
  def browsing: Boolean = pane == Pane.Wallpapers
  def composingOsd: Boolean = isPage(Page.Osd) && osdTab == OsdTab.Custom
  lazy val osdDraft: OsdDraft = composer.current(new Labels(values.settings.language))
  private[shell] def themeIconName: Option[String] =
    if (!composingOsd) None
    else osdDraft.request.toOption.filter(_.builtin.isEmpty).flatMap(_.icon)

  def isPage(p: Page): Boolean = pane == Pane.Details && page == p
  def report: Option[Doctor.Report] = diagnosis match {
    case Diagnosis.Complete(result, _) if pane == Pane.Diagnostics => Some(result)
    case _ => None
  }

  def diagnosed(token: Long, result: Option[Doctor.Report]): Editor =
    if (!diagnosis.pending.contains(token)) this
    else
      copy(diagnosis = result.fold[Diagnosis](Diagnosis.Failed)(Diagnosis.Complete(_, Set.empty)))
  def showingIdle: Boolean = isPage(Page.Services) && serviceTab == ServiceTab.Idle
  def showingRules: Boolean = isPage(Page.Notifications) && noticeTab == NoticeTab.Rules
  def showingNotifications: Boolean = isPage(Page.Notifications) && noticeTab == NoticeTab.General
  def selectedRule: Option[Int] = pane match {
    case Pane.Rule(Right(i), _) => Some(i)
    case _ => None
  }
  def draftRule: Option[NotificationRule] = pane match {
    case Pane.Rule(Left(rule), _) => Some(rule)
    case _ => None
  }
  def openRule(target: Either[NotificationRule, Int], source: Option[String] = None): Editor =
    enter(Pane.Rule(target, source))
  def countdownEnd: Long =
    if (showingNotifications && previewAt != 0 && values.settings.services.toastCountdown)
      previewAt + values.settings.services.toastSeconds * 1000000000L
    else 0L
  def canCancel: Boolean =
    (trail.nonEmpty && (pane.isDraft || menu || searching || browsing)) ||
      (isPage(Page.Favorites) && appFilter.nonEmpty) ||
      pane.isInstanceOf[Pane.Rule] || (showingRules && (ruleQuery.nonEmpty || pickingRule))

  // History stores destinations only. Applied values and undo/redo stay live across navigation.
  private def go(to: Location, path: Vector[Location], focus: Option[String]): Editor =
    copy(
      visit = to.visit,
      trail = path,
      page = to.page,
      pane = to.pane,
      output = to.output,
      filter = to.filter,
      highlighted = to.highlighted,
      appFilter = to.appFilter,
      serviceTab =
        if (to.page == Page.Services && focus.exists(ServiceTab.idleKeys)) ServiceTab.Idle
        else to.serviceTab,
      osdTab =
        if (to.page == Page.Osd && Fields.osdSources.exists(f => focus.contains(f.key)))
          OsdTab.Sources
        else to.osdTab,
      ruleQuery = to.ruleQuery,
      noticeTab =
        if (to.page == Page.Notifications && focus.exists(NoticeTab.ruleKeys)) NoticeTab.Rules
        else to.noticeTab,
      pickingRule = to.pickingRule,
      trial = None,
      previewAt = 0L,
      folderPending = None,
      selectedImages = Vector.empty,
      listing = None,
      reveal = focus,
      merging = None,
    )

  private def enter(
      target: Pane,
      section: Page = page,
      display: String = output,
      focus: Option[String] = None,
  ): Editor = {
    val path =
      if (pane.isDraft) trail
      else {
        val selected =
          if (searching) focus.map(Catalog.matchId).orElse(highlighted) else highlighted
        val here =
          Location(
            visit,
            page,
            pane,
            output,
            filter,
            selected,
            appFilter,
            ruleQuery,
            noticeTab,
            pickingRule,
            serviceTab,
            osdTab,
          )
        (trail :+ here).takeRight(64)
      }
    go(Location(new Visit, section, target, display), path, focus)
  }

  private def back: Editor = trail.lastOption.fold(this)(go(_, trail.init, None))

  def highlightedIndex[A](items: Vector[A])(id: A => String): Int =
    highlighted.fold(0)(row => items.indexWhere(a => id(a) == row).max(0))
  def highlightedItem[A](items: Vector[A])(id: A => String): Option[A] =
    items.lift(highlightedIndex(items)(id))
  def names(connected: Vector[String]): Vector[String] = {
    val all = (values.allOutputs ++ values.settings.gui.outputs.keySet + output) - ""
    // wl_registry advertises globals in compositor-specific order.
    (all ++ connected).toVector.sortBy(n => (n.toLowerCase(Locale.ROOT), n))
  }

  def tab: Page = Page.values((page.ordinal + 1) % Page.values.length)
  def resetFields: Vector[Field[?]] = pane match {
    case Pane.Details if page == Page.Services =>
      page.fields(output).filter(f => ServiceTab.idleKeys(f.key) == showingIdle)
    case Pane.Details if page == Page.Notifications =>
      page.fields(output).filter(f => NoticeTab.ruleKeys(f.key) == showingRules)
    case Pane.Customize(m) => Page.moduleFields(Fields.output(output), m)
    case _ => page.fields(output)
  }

  def copied(connected: Vector[String]): Preferences =
    connected.filterNot(_ == output).foldLeft(values)((p, n) => transfer(n)(p))

  private def remember(next: Preferences, adjustment: Option[Edit.Adjust], now: Long): Editor =
    if (values == next) this
    else {
      val merge = undo.nonEmpty && merging.exists { (last, at) =>
        adjustment.exists { a =>
          a.field.matches(
            last.field
          ) && a.gesture == last.gesture && (a.gesture.nonEmpty || now - at < 650000000L)
        }
      }
      val stack = if (merge) undo else (values :: undo).take(64)
      val cancelled = stack.headOption.contains(next)
      val history = if (cancelled) stack.tail else stack
      copy(
        values = next,
        undo = history,
        redo = Nil,
        merging = if (cancelled) None else adjustment.map(_ -> now),
        reveal = None,
      )
    }

  // Navigation history can contain another visit to the same rule. A move keeps the rule
  // object, while an edit replaces just that entry. Drop visits to rules that disappeared.
  private def followRules(updated: Editor): Editor = {
    val old = values.settings.services.notificationRules
    val next = updated.values.settings.services.notificationRules
    if (old eq next) return updated
    def follow(pane: Pane): Option[Pane] = pane match {
      case Pane.Rule(Right(i), source) =>
        val same = next.indexWhere(_ eq old(i))
        if (same >= 0) Some(Pane.Rule(Right(same), source))
        else if (old.size == next.size && old.indices.forall(j => j == i || old(j) == next(j)))
          Some(Pane.Rule(Right(i), source.filter(_ => old(i).app == next(i).app)))
        else None
      case _ => Some(pane)
    }
    val path = updated.trail.flatMap(loc => follow(loc.pane).map(p => loc.copy(pane = p)))
    val ready = updated.copy(trail = path)
    if (draftRule.nonEmpty) ready
    else follow(ready.pane).fold(ready.back)(p => ready.copy(pane = p))
  }

  private def transfer(target: String): Preferences => Preferences = p => {
    val source = p.copy(settings =
      p.settings.copy(outputs = p.settings.outputs.updated(target, values.bar(output)))
    )
    val fields = pane match {
      case Pane.Customize(module) => Fields.output(target).options(module)
      case _ if page == Page.Modules => Vector(Fields.output(target).groups)
      case _ => page.fields(target)
    }
    fields
      .filterNot(_.key == "bar.enabled")
      .foldLeft(p)((a, f) => f.copyFrom(a, source))
  }

  def update(
      event: Edit,
      connected: Vector[String],
      now: Long,
      playing: Option[Background] = None,
  ): Editor = {
    val fields = Fields.output(output)
    val b = values.bar(output)
    val playlist = b.wallpaperPlaylist
    val current = playing.getOrElse(fields.wallpaper.get(values))
    val editable = page == Page.Wallpaper && !fields.wallpaperPlaylist.locked(values)
    def applyList(next: Playlist, selected: Option[Background]): Editor = {
      val changed = fields.wallpaperPlaylist.set(values, next)
      if (changed == values) this
      else {
        val updated = selected.fold(changed)(image => fields.wallpaper.set(changed, image))
        val result =
          if (next.items.isEmpty) fields.wallpaperPlaying.set(updated, false) else updated
        val ready = if (pane.isDraft) back else this
        ready.remember(result, None, now)
      }
    }
    def append(images: Vector[Background]): Editor = {
      val next = playlist.add(images)
      applyList(next, next.items.lift(playlist.items.size))
    }
    def pickWallpaper(browser: Editor, image: Background): Editor =
      if (!browser.browsing || fields.wallpaper.locked(values)) this
      else {
        val picked = fields.wallpaper.set(values, image)
        val next =
          if (playlist.items.contains(image)) picked else fields.wallpaperPlaying.set(picked, false)
        browser.back
          .remember(next, None, now)
          .copy(output = output, reveal = Some(fields.wallpaper.key))
      }
    def preview(editor: Editor): Editor = {
      val pool = editor.values.bar(editor.output).wallpaperTransitions
      val added = pool.selected -- b.wallpaperTransitions.selected
      val style = if (added.size == 1) added.headOption else pool.pick(previewStyle)
      editor.copy(
        previewAt = now,
        previewStyle = style,
        previewSeed = scala.util.Random.nextFloat(),
      )
    }
    import Edit.*
    def commit(next: Preferences) =
      remember(
        if (next.settings.gui != values.settings.gui) next.enforceLocks else next,
        None,
        now,
      )
    def submit(target: InputTarget, text: String): Editor = {
      val ready = back
      target match {
        case InputTarget.Text(f) => ready.remember(f.set(values, text), None, now)
        case InputTarget.Number(f, _) => ready.remember(f.set(values, text.toInt), None, now)
        case InputTarget.Connector =>
          ready.pane match {
            case Pane.Locks(_) => ready.copy(pane = Pane.Locks(Some(text)))
            case Pane.Profiles => ready.back.copy(output = text)
            case _ => ready.copy(output = text)
          }
        case InputTarget.Pin =>
          ready
            .remember(Fields.favorites.set(values, values.settings.favorites :+ text), None, now)
            .copy(appFilter = "")
        case InputTarget.Mute =>
          ready.remember(
            Fields.mutedApps.set(values, values.settings.services.mutedApps :+ text),
            None,
            now,
          )
        case InputTarget.Source => pickWallpaper(ready, Background.parse(text).get)
        case InputTarget.Track =>
          append(Vector(Background.parse(text).get))
        case InputTarget.RuleApp(i) =>
          val list = Fields.notificationRules.get(values)
          ready.remember(
            Fields.notificationRules.set(values, list.updated(i, list(i).copy(app = text))),
            None,
            now,
          )
      }
    }
    def editableTimer(f: Field[Int]) =
      showingIdle && ServiceTab.timers.contains(f) && !f.locked(values)
    val updated = event match {
      case ShowServiceTab(tab) if isPage(Page.Services) && serviceTab != tab =>
        copy(serviceTab = tab, reveal = None, merging = None)
      case CustomIdle(field) if editableTimer(field) =>
        enter(Pane.IdleTime(field, field.get(values)))
      case SetIdleTime(seconds) =>
        pane match {
          case Pane.IdleTime(f, _) if f.accepts(seconds) => copy(pane = Pane.IdleTime(f, seconds))
          case _ => this
        }
      case ShowOsdTab(tab) if isPage(Page.Osd) =>
        copy(osdTab = tab, reveal = None, merging = None)
      case SelectOsdSample(source) if isPage(Page.Osd) => copy(osdSample = source)
      case ComposeOsd(form) if composingOsd => copy(composer = form)
      case Diagnose if isPage(Page.Services) =>
        enter(Pane.Diagnostics).copy(diagnosis = Diagnosis.Running(now))
      case Diagnose if pane == Pane.Diagnostics && diagnosis.pending.isEmpty =>
        copy(diagnosis = Diagnosis.Running(now))
      case ToggleChecks(status) if pane == Pane.Diagnostics && !status.attention =>
        diagnosis match {
          case Diagnosis.Complete(result, open) =>
            val next = if (open(status)) open - status else open + status
            copy(diagnosis = Diagnosis.Complete(result, next))
          case _ => this
        }
      case OpenMenu(menu) =>
        val allowed = menu match {
          case SettingsMenu.IdleTime(field, _) => editableTimer(field)
          case SettingsMenu.Placement(_, _) =>
            isPage(Page.Modules) && !fields.groups.locked(values)
          case SettingsMenu.Inheritance(field, _) =>
            field.output.contains(output) && output.nonEmpty && !field.locked(values)
          case _ => page.scoped
        }
        if (allowed) copy(popupMenu = Some(menu), merging = None) else this
      case LocateLock(rule) =>
        enter(Pane.Locks(rule.output), focus = Some("lock-" + rule.key))
      case Profiles => enter(Pane.Profiles)
      case ShowTemporary if isPage(Page.General) && !values.settings.gui.remember =>
        enter(Pane.Temporary)
      case Locks(n) if pane.isInstanceOf[Pane.Locks] => copy(pane = Pane.Locks(n), reveal = None)
      case Locks(n) => enter(Pane.Locks(n))
      case Inherit(f, follow) =>
        commit(if (follow) f.inherit(values) else f.pin(values))
      case Input(t) => enter(Pane.Input(t, t.initial(values, output)))
      case Type(s) =>
        pane match {
          case Pane.Input(t, _) => copy(pane = Pane.Input(t, s))
          case _ => this
        }
      case Command(d) if pane.isInstanceOf[Pane.Command] => copy(pane = Pane.Command(d))
      case Command(d) if page == Page.Actions => enter(Pane.Command(d))
      case Submit =>
        pane match {
          case Pane.Input(t, s) if t.valid(s, values, output) => submit(t, s)
          case Pane.IdleTime(f, seconds) if !f.locked(values) =>
            back.remember(f.set(values, seconds), None, now)
          case Pane.Command(d) if d.valid => back.remember(d.commit(values), None, now)
          case _ => this
        }
      case adjustment: Adjust =>
        remember(adjustment.field.set(values, adjustment.value), Some(adjustment), now)
      case Change(field, value) => commit(field.set(values, value))
      case Restore(field) if blocksRestore(field) || reviewScope.exists(_ != scopeOf(field)) => this
      case Restore(field) => commit(field.reset(values))
      case PageReset if blocksPageReset => this
      case PageReset => commit(values.restore(resetFields))
      case ToggleChange(field)
          if pane == Pane.Temporary || (reviewing && reviewed.exists(_.matches(field))) =>
        val id = field.key -> scopeOf(field)
        copy(expandedChanges =
          if (changeExpanded(field)) expandedChanges - id else expandedChanges + id
        )
      case RequestReset if reviewing && reviewed.nonEmpty && !blocksPageReset =>
        copy(confirmReset = true, merging = None)
      case ResetAll if reviewing && confirmReset && !blocksPageReset =>
        if (reviewScope.nonEmpty) commit(values.restore(reviewed))
        else remember(values.configured, None, now)
      case CopyToOthers if page == Page.Bar || page == Page.Modules =>
        remember(copied(connected), None, now)
      case Undo if undo.nonEmpty =>
        copy(
          values = undo.head,
          undo = undo.tail,
          redo = values :: redo,
          merging = None,
        )
      case Redo if redo.nonEmpty =>
        copy(
          values = redo.head,
          undo = values :: undo,
          redo = redo.tail,
          merging = None,
        )
      case Customize(Module.Session) if page == Page.Modules =>
        enter(Pane.Details, Page.Actions, focus = Some(Fields.lock.key))
      case Customize(m) if page == Page.Modules =>
        enter(Pane.Customize(m))
      case MoveModule(module, group, index) if isPage(Page.Modules) =>
        val groups = fields.groups.get(values)
        val next = group.fold(groups.remove(module))(g => groups.place(module, g, index))
        val changed = commit(fields.groups.set(values, next))
        if (changed.values == values) this
        else changed.copy(moved = Some(ModuleMove(module, now + 620000000L)))
      case EditPalette
          if isPage(Page.Appearance) && !Fields.scheme
            .locked(values) && !Fields.palettes.locked(values) =>
        enter(Pane.Palette(PaletteDraft.start(values)))
      case UpdatePalette(draft) if paletteDraft.isDefined =>
        copy(pane = Pane.Palette(draft))
      case SavePalette | DeletePalette =>
        paletteDraft.flatMap(_.commit(values, delete = event == DeletePalette)).fold(this) { next =>
          back.remember(next, None, now).copy(reveal = Some(Fields.scheme.key))
        }
      case AddColor if editable =>
        enter(Pane.Colors).copy(colorText = values.settings.theme.colors.base.hex)
      case ColorText(text) if pane == Pane.Colors => copy(colorText = text)
      case AddScene if editable => enter(Pane.Scenes)
      case Effects if page == Page.Wallpaper => enter(Pane.Effects)
      case BrowseFolder(path) if editable =>
        val ready = if (pane == Pane.Folders) this else enter(Pane.Folders)
        ready.copy(folderText = path, folderPending = Some(now), listing = None)
      case FolderText(text) if pane == Pane.Folders => copy(folderText = text, folderPending = None)
      case SelectImages(images) if pane == Pane.Folders => copy(selectedImages = images.distinct)
      case CommitImages if editable && pane == Pane.Folders => append(selectedImages)
      case Append(images) if editable => append(images)
      case MoveTrack(image, index) if editable =>
        applyList(playlist.move(image, index), Some(current))
      case RemoveTrack(image) if editable =>
        val next = playlist.remove(image)
        val i = playlist.items.indexOf(current)
        val selected =
          if (i >= 0 && !next.items.contains(current))
            Some(if (next.items.isEmpty) Background.External else next.items(i % next.items.size))
          else Some(current)
        applyList(next, selected)
      case PlayPause if page == Page.Wallpaper && !fields.wallpaperPlaying.locked(values) =>
        val next = fields.wallpaperPlaying.set(values, !b.wallpaperPlaying)
        remember(if (b.wallpaperPlaying) fields.wallpaper.set(next, current) else next, None, now)
      case Section(to) => go(Location(new Visit, to, Pane.Details, output), Vector.empty, None)
      case ReviewScope(scope)
          if isPage(Page.Review) && reviewGroups.size > 1 && reviewGroups.exists(_._1 == scope) =>
        enter(Pane.Changes(scope))
      case Navigate(to, focus, display) =>
        val module = if (to == Page.Modules) focus.flatMap(Page.moduleFor) else None
        val destination =
          if (focus.contains(Fields.fixed.key)) Pane.Locks(None)
          else if (focus.contains(Fields.fixedOutputs.key))
            Pane.Locks(
              Some(display.getOrElse(output))
                .filter(_.nonEmpty)
                .orElse(names(connected).headOption)
            )
          else if (to == Page.Wallpaper && focus.contains(fields.wallpaperDuration.key))
            Pane.Effects
          else module.fold[Pane](Pane.Details)(Pane.Customize.apply)
        enter(destination, to, display.getOrElse(output), focus)
      case Screen(n) if n.isEmpty || names(connected).contains(n) =>
        val ready = if (pane == Pane.Profiles) back else this
        ready.copy(output = n, reveal = None, merging = None)
      case BrowseWallpapers if isPage(Page.Wallpaper) && !fields.wallpaper.locked(values) =>
        enter(Pane.Wallpapers)
      case PickWallpaper(image) => pickWallpaper(this, image)
      case Menu => if (menu) back else enter(Pane.Outline)
      case Search => if (searching) this else enter(Pane.Search)
      case Highlight(row) => copy(highlighted = Some(row))
      case Filter(text) =>
        val ready = if (searching) this else enter(Pane.Search)
        ready.copy(filter = text, highlighted = None, reveal = None)
      case ShowNoticeTab(tab) if isPage(Page.Notifications) && noticeTab != tab =>
        copy(
          noticeTab = tab,
          reveal = None,
          trial = None,
          pickingRule = false,
          ruleQuery = "",
          previewAt = 0L,
        )
      case ReplayNotification if showingNotifications => copy(previewAt = now)
      case RuleQuery(text) if showingRules =>
        copy(ruleQuery = text.take(256), reveal = None)
      case PickRuleApp if showingRules && !Fields.notificationRules.locked(values) =>
        copy(pickingRule = !pickingRule, reveal = None)
      case EditRule(i)
          if showingRules && values.settings.services.notificationRules.indices.contains(i) =>
        openRule(Right(i))
      case MoveRule(index, by) if showingRules || selectedRule.contains(index) =>
        val field = Fields.notificationRules
        val rules = field.get(values)
        val target = index + by
        if (
          field.locked(values) || !rules.indices.contains(index) || !rules.indices.contains(target)
        ) this
        else {
          val next = rules.patch(index, Nil, 1).patch(target, Vector(rules(index)), 0)
          val moved = commit(field.set(values, next))
          if (showingRules) moved.copy(reveal = Some("rule-" + target)) else moved
        }
      case SetRule(rule) if rule.valid && pane.isInstanceOf[Pane.Rule] =>
        val field = Fields.notificationRules
        val rules = field.get(values)
        val next = selectedRule.fold(rule +: rules)(i => rules.updated(i, rule))
        val saved = commit(field.set(values, next))
        pane match {
          case Pane.Rule(Left(_), source) if saved.values != values =>
            saved.copy(pane = Pane.Rule(Right(0), source))
          case _ => saved
        }
      case RemoveRule if selectedRule.isDefined && !Fields.notificationRules.locked(values) =>
        val field = Fields.notificationRules
        back.remember(
          field.set(values, field.get(values).patch(selectedRule.get, Nil, 1)),
          None,
          now,
        )
      case AddRule(name) if showingRules =>
        val rule = NotificationRule(name.trim)
        if (Fields.notificationRules.locked(values) || !rule.valid) this
        else openRule(Left(rule))
      case Back if showingRules && (ruleQuery.nonEmpty || pickingRule) =>
        copy(ruleQuery = "", pickingRule = false, reveal = None)
      case FilterApps(text) => copy(appFilter = text, highlighted = None)
      case Back if isPage(Page.Favorites) && appFilter.nonEmpty =>
        copy(appFilter = "", highlighted = None)
      case Back => back
      case _ => this
    }
    val checked = followRules(updated)
    // A confirmation is valid only for the next action on this visit and scope.
    val settled =
      if (confirmReset) checked.copy(confirmReset = false)
      else if (moved.nonEmpty && moved == checked.moved) checked.copy(moved = None)
      else if (
        checked.showingNotifications && checked.values.settings.services != values.settings.services
      )
        checked.copy(previewAt = now, trial = None)
      else checked
    // A round trip through a related setting keeps the report until a value changes.
    val valid =
      if (settled.diagnosis != Diagnosis.Idle && settled.values != values)
        settled.copy(diagnosis = Diagnosis.Idle)
      else settled
    val nextEditor =
      if (valid.pane == Pane.Diagnostics && valid.diagnosis == Diagnosis.Idle)
        valid.copy(diagnosis = Diagnosis.Running(now))
      else valid
    val dismissed = if (popupMenu.nonEmpty) nextEditor.copy(popupMenu = None) else nextEditor
    val ready =
      if (
        dismissed.pane == Pane.Effects &&
        (pane != Pane.Effects || dismissed.output != output || dismissed.values != values || event == ReplayTransition)
      ) preview(dismissed)
      else dismissed

    // One action can change several defaults (e.g. pausing also freezes the current image).
    val changed =
      if (ready.output.nonEmpty || !ready.page.scoped) Vector.empty
      else if (ready.values != values)
        Fields.defaults.all.filter(_.differs(values, ready.values)).map(_.key)
      else if (ready.visit != visit) Vector.empty
      else defaultChanges
    if (changed == defaultChanges) ready else ready.copy(defaultChanges = changed)
  }
}

object Editor {
  def start(prefs: Preferences, output: String, page: Page = Page.Appearance): Editor =
    Editor(prefs, output, page)
}
