package waike.shell.preferences

import java.util.Locale
import waike.ui.{MenuAnchor, SliderGesture}
import waike.shell.Gauge
import waike.desktop.{Application, Applications}
import waike.config.{
  Background,
  Field,
  Fields,
  LockRule,
  FolderListing,
  Module,
  NotificationRule,
  Playlist,
  Preferences,
  Transition,
}

enum Page {
  case Appearance, Bar, Modules, Favorites, Actions, Wallpaper, Notifications, Osd, Services,
    General, Review

  def fields(name: String): Vector[Field[?]] = {
    import Fields.*
    this match {
      case Appearance => Fields.output(name).wallpaper +: appearanceFields
      case Bar => Fields.output(name).layout
      case Modules =>
        val display = Fields.output(name)
        display.groups +: display.moduleOptions
      case Wallpaper => Fields.output(name).slideshow
      case Notifications => notificationFields
      case Favorites => Vector(favorites)
      case Services => serviceFields
      case Osd => osdFields
      case General => generalFields
      case Actions => actionFields
      case Review => Vector.empty
    }
  }
  def scoped: Boolean = this == Appearance || this == Bar || this == Modules || this == Wallpaper
  def id: String = toString.toLowerCase(Locale.ROOT)
}

object Page {
  private lazy val index = values.iterator.flatMap(page => page.fields("").map(_.key -> page)).toMap
  def containing(field: Field[?]): Page = index(field.key)
  def parse(value: String): Option[Page] = values.find(_.id.equalsIgnoreCase(value))
}

enum Pane {
  case Details, Outline, Search, Wallpapers, Folders, Colors, Scenes, Effects
  case Profiles
  case Locks(display: Option[String])
  case Input(target: InputTarget, text: String, previous: Pane)
  case Command(draft: CommandDraft)
  case Customize(module: Module)
  case Palette(draft: PaletteDraft)
}

enum CopyTarget {
  case Overrides, Full, ConfigPath, StatePath
}

final case class CopyFeedback(target: CopyTarget, ok: Boolean, until: Long)
final case class FieldMenu(field: Field[?], anchor: MenuAnchor)

enum Edit {
  case Copy(target: CopyTarget)
  case Change[A](field: Field[A], value: A)
  case Adjust(field: Field[Int], value: Int, gesture: Option[SliderGesture] = None)
  case Restore(field: Field[?])
  case PageReset, ResetAll, Undo, Redo
  case Navigate(page: Page, reveal: Option[String] = None, display: Option[String] = None)
  case Screen(name: String)
  case Profiles, Submit
  case Locks(display: Option[String])
  case LocateLock(rule: LockRule)
  case OpenField(menu: FieldMenu)
  case DismissField
  case Inherit(field: Field[?], follow: Boolean)
  case Input(target: InputTarget)
  case Type(text: String)
  case Command(draft: CommandDraft)
  case Menu, Search, Back, Close, Retry
  case Customize(module: Module)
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
  case PreviewOsd(gauge: Gauge)
  case BrowseWallpapers
  case PickWallpaper(wallpaper: Background)
  case Highlight(row: String)
  case Filter(text: String)
  case FilterApps(text: String)
  case RuleQuery(text: String)
  case EditRule(index: Option[Int])
  case MoveRule(index: Int, by: Int)
  case AddRule(app: String)
  case CreateRule(rule: NotificationRule)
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
    fieldMenu: Option[FieldMenu] = None,
    highlighted: Option[String] = None,
    filter: String = "",
    appFilter: String = "",
    ruleQuery: String = "",
    selectedRule: Option[Int] = None,
    draftRule: Option[NotificationRule] = None,
    reveal: Option[String] = None,
    undo: List[Preferences] = Nil,
    redo: List[Preferences] = Nil,
    merging: Option[(Edit.Adjust, Long)] = None,
    feedback: Option[CopyFeedback] = None,
    folderText: String = "",
    folderPending: Option[Long] = None,
    listing: Option[FolderListing] = None,
    selectedImages: Vector[Background.Image] = Vector.empty,
    colorText: String = "",
    previewAt: Long = 0L,
    previewStyle: Option[Transition] = None,
    previewSeed: Float = .37f,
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
  def temporary(field: Field[?]): Boolean =
    !values.settings.gui.remember && field != Fields.remember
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
  def isPage(p: Page): Boolean = pane == Pane.Details && page == p
  private def editingRules = ruleQuery.nonEmpty || selectedRule.nonEmpty || draftRule.nonEmpty
  def canGoBack: Boolean = pane != Pane.Details ||
    (page == Page.Favorites && appFilter.nonEmpty) || (page == Page.Notifications && editingRules)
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
    case Pane.Customize(m) => Fields.output(output).options(m)
    case _ if page == Page.Wallpaper => page.fields(output) :+ Fields.output(output).wallpaper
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
        remember(result, None, now).copy(
          pane = Pane.Details,
          listing = None,
          selectedImages = Vector.empty,
          folderPending = None,
          reveal = None,
        )
      }
    }
    def append(images: Vector[Background]): Editor = {
      val next = playlist.add(images)
      applyList(next, next.items.lift(playlist.items.size))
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
    def changePolicy(next: Preferences): Preferences = {
      val gui = next.settings.gui
      val locked = next.differences(next.configured).filter(_.locked(next))
      val unlocked = next.copy(settings = next.settings.copy(gui = waike.config.GuiSettings()))
      val restored = unlocked.restore(locked)
      restored.copy(settings = restored.settings.copy(gui = gui))
    }
    def commit(next: Preferences) =
      remember(
        if (next.settings.gui != values.settings.gui) changePolicy(next) else next,
        None,
        now,
      )
    def submit(target: InputTarget, text: String, previous: Pane): Editor = {
      val ready = copy(pane = previous, reveal = None)
      target match {
        case InputTarget.Text(f) => ready.remember(f.set(values, text), None, now)
        case InputTarget.Number(f, _) => ready.remember(f.set(values, text.toInt), None, now)
        case InputTarget.Connector =>
          previous match {
            case Pane.Locks(_) => ready.copy(pane = Pane.Locks(Some(text)))
            case _ => ready.copy(output = text, pane = Pane.Details)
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
        case InputTarget.Source =>
          val selected = Background.parse(text).get
          val pick = fields.wallpaper.set(values, selected)
          val next =
            if (playlist.items.contains(selected)) pick
            else fields.wallpaperPlaying.set(pick, false)
          ready.remember(next, None, now).copy(pane = Pane.Details)
        case InputTarget.Track =>
          append(Vector(Background.parse(text).get)).copy(pane = Pane.Details)
        case InputTarget.RuleApp(i) =>
          val list = Fields.notificationRules.get(values)
          ready.remember(
            Fields.notificationRules.set(values, list.updated(i, list(i).copy(app = text))),
            None,
            now,
          )
      }
    }
    val nextEditor = event match {
      case OpenField(menu)
          if menu.field.output.contains(output) && output.nonEmpty &&
            !menu.field.locked(values) =>
        copy(fieldMenu = Some(menu), merging = None)
      case LocateLock(rule) =>
        copy(pane = Pane.Locks(rule.output), reveal = Some("lock-" + rule.key))
      case Profiles => copy(pane = Pane.Profiles, reveal = None)
      case Locks(n) => copy(pane = Pane.Locks(n), reveal = None)
      case Inherit(f, follow) =>
        commit(if (follow) f.inherit(values) else f.pin(values))
      case Input(t) => copy(pane = Pane.Input(t, t.initial(values, output), pane), reveal = None)
      case Type(s) =>
        pane match {
          case Pane.Input(t, _, prev) => copy(pane = Pane.Input(t, s, prev))
          case _ => this
        }
      case Command(d) if page == Page.Actions => copy(pane = Pane.Command(d), reveal = None)
      case Submit =>
        pane match {
          case Pane.Input(t, s, prev) if t.valid(s, values, output) => submit(t, s, prev)
          case Pane.Command(d) if d.valid => commit(d.commit(values)).copy(pane = Pane.Details)
          case _ => this
        }
      case Back if pane.isInstanceOf[Pane.Input] =>
        copy(pane = pane.asInstanceOf[Pane.Input].previous)
      case adjustment: Adjust =>
        remember(adjustment.field.set(values, adjustment.value), Some(adjustment), now)
      case Change(field, value) =>
        val updated = commit(field.set(values, value))
        if (
          field.matches(Fields.notificationRules) &&
          updated.values.settings.services.notificationRules.size != values.settings.services.notificationRules.size
        )
          updated.copy(selectedRule = None, draftRule = None, reveal = None)
        else updated
      case Restore(field) => commit(field.reset(values))
      case PageReset => commit(values.restore(resetFields))
      case ResetAll => remember(values.configured, None, now)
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
      case Customize(m) if page == Page.Modules =>
        copy(pane = Pane.Customize(m), reveal = None, merging = None)
      case EditPalette
          if isPage(Page.Appearance) && !Fields.scheme
            .locked(values) && !Fields.palettes.locked(values) =>
        copy(pane = Pane.Palette(PaletteDraft.start(values)), reveal = None, merging = None)
      case UpdatePalette(draft) if paletteDraft.isDefined =>
        copy(pane = Pane.Palette(draft))
      case SavePalette | DeletePalette =>
        paletteDraft.flatMap(_.commit(values, delete = event == DeletePalette)).fold(this) { next =>
          remember(next, None, now).copy(pane = Pane.Details, reveal = Some(Fields.scheme.key))
        }
      case AddColor if editable =>
        copy(
          pane = Pane.Colors,
          colorText = values.settings.theme.colors.base.hex,
          reveal = None,
        )
      case ColorText(text) if pane == Pane.Colors => copy(colorText = text)
      case AddScene if editable => copy(pane = Pane.Scenes, reveal = None)
      case Effects if page == Page.Wallpaper => copy(pane = Pane.Effects, reveal = None)
      case BrowseFolder(path) if editable =>
        copy(
          pane = Pane.Folders,
          folderText = path,
          folderPending = Some(now),
          listing = None,
          reveal = None,
          merging = None,
          selectedImages = if (pane == Pane.Folders) selectedImages else Vector.empty,
        )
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
      case Navigate(to, focus, display) =>
        val module =
          if (to != Page.Modules) None
          else
            Module.values.find(m =>
              Fields.output(output).options(m).exists(f => focus.contains(f.key))
            )
        copy(
          page = to,
          draftRule = None,
          output = display.getOrElse(output),
          pane =
            if (focus.contains(Fields.fixed.key)) Pane.Locks(None)
            else if (focus.contains(Fields.fixedOutputs.key))
              Pane.Locks(
                Some(display.getOrElse(output))
                  .filter(_.nonEmpty)
                  .orElse(names(connected).headOption)
              )
            else if (to == Page.Wallpaper && focus.contains(fields.wallpaperDuration.key))
              Pane.Effects
            else module.fold[Pane](Pane.Details)(Pane.Customize.apply),
          filter = "",
          highlighted = None,
          reveal = focus,
          merging = None,
        )
      case Screen(n) if n.isEmpty || names(connected).contains(n) =>
        copy(
          output = n,
          pane = if (pane == Pane.Profiles) Pane.Details else pane,
          reveal = None,
          merging = None,
        )
      case BrowseWallpapers
          if (isPage(Page.Appearance) || isPage(Page.Wallpaper)) && !Fields
            .output(output)
            .wallpaper
            .locked(values) =>
        copy(pane = Pane.Wallpapers, highlighted = None, reveal = None, merging = None)
      case PickWallpaper(image) if browsing =>
        val picked = fields.wallpaper.set(values, image)
        val next =
          if (playlist.items.contains(image)) picked else fields.wallpaperPlaying.set(picked, false)
        remember(next, None, now).copy(pane = Pane.Details, reveal = Some("wallpaper.source"))
      case Menu =>
        copy(
          pane = if (menu) Pane.Details else Pane.Outline,
          filter = "",
          highlighted = None,
          reveal = None,
          merging = None,
        )
      case Search => copy(pane = Pane.Search, highlighted = None, reveal = None, merging = None)
      case Highlight(row) => copy(highlighted = Some(row))
      case Filter(text) =>
        copy(filter = text, pane = Pane.Search, highlighted = None, reveal = None)
      case RuleQuery(text) =>
        copy(ruleQuery = text.take(256), selectedRule = None, draftRule = None, reveal = None)
      case EditRule(index) =>
        copy(
          selectedRule = index,
          draftRule = None,
          ruleQuery = "",
          reveal = index.map(i => "rule-" + i),
        )
      case MoveRule(index, by) if isPage(Page.Notifications) =>
        val field = Fields.notificationRules
        val rules = field.get(values)
        val target = index + by
        if (
          field.locked(values) || !rules.indices.contains(index) || !rules.indices.contains(target)
        ) this
        else {
          val next = rules.patch(index, Nil, 1).patch(target, Vector(rules(index)), 0)
          remember(field.set(values, next), None, now)
            .copy(selectedRule = Some(target), reveal = Some("rule-" + target))
        }
      case CreateRule(rule) if isPage(Page.Notifications) && draftRule.exists(_.app == rule.app) =>
        val field = Fields.notificationRules
        val next = field.set(values, rule +: field.get(values))
        if (next == values) this
        else remember(next, None, now).copy(selectedRule = Some(0), draftRule = None)
      case AddRule(name) if isPage(Page.Notifications) =>
        val field = Fields.notificationRules
        val rules = field.get(values)
        val rule = waike.config.NotificationRule(name.trim)
        if (field.locked(values) || !rule.valid) this
        else
          remember(field.set(values, rule +: rules), None, now)
            .copy(ruleQuery = "", selectedRule = Some(0), reveal = Some("rule-0"))
      case Back if isPage(Page.Notifications) && editingRules =>
        copy(ruleQuery = "", selectedRule = None, draftRule = None, reveal = None)
      case FilterApps(text) => copy(appFilter = text, highlighted = None)
      case Back if pane != Pane.Details =>
        copy(
          pane = Pane.Details,
          filter = "",
          highlighted = None,
          folderPending = None,
          listing = None,
          selectedImages = Vector.empty,
          reveal = None,
        )
      case Back if page == Page.Favorites && appFilter.nonEmpty =>
        copy(appFilter = "", highlighted = None)
      case _ => this
    }
    if (fieldMenu.nonEmpty) nextEditor.copy(fieldMenu = None)
    else if (
      nextEditor.pane == Pane.Effects &&
      (pane != Pane.Effects || nextEditor.values != values || event == ReplayTransition)
    ) preview(nextEditor)
    else nextEditor
  }
}

object Editor {
  def start(prefs: Preferences, output: String, page: Page = Page.Appearance): Editor =
    Editor(prefs, output, page)
}
