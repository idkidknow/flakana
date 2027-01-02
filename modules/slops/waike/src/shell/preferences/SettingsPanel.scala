package waike.shell.preferences

import waike.config.{Background, Fields, Module}
import waike.graphics.*
import waike.shell.{Icons, Message, Model}
import waike.ui.{Key, Scene, View, ViewPosition}
import waike.ui.View.*
import waike.shell.preferences.Edit.*

private[waike] object SettingsPanel {
  def modulePreview(sheet: Scene[Message], editor: Editor, now: Long): Option[Module] =
    if (!editor.isPage(Page.Modules) || sheet.reordering) None
    else
      editor.popupMenu match {
        case Some(SettingsMenu.Placement(module, _)) => Some(module)
        case Some(_) => None
        case None =>
          editor.moved
            .filter(_.until > now)
            .map(_.module)
            .orElse(sheet.pointed(ListPages.moduleRows.contains).flatMap(ListPages.moduleRows.get))
      }

  // Rebuilding favorites on every clock tick would scan the installed app list.
  def dataChanged(before: Model, state: Model): Boolean = {
    def sourcesChanged =
      before.desktop.connected != state.desktop.connected ||
        before.desktop.layouts.names.size != state.desktop.layouts.names.size ||
        before.keyboardBacklightAvailable != state.keyboardBacklightAvailable
    val serviceChanged = before.unavailableIntegrations != state.unavailableIntegrations ||
      before.desktop.connected != state.desktop.connected
    (serviceChanged && state.editor.exists(_.isPage(Page.Services))) ||
    before.inbox != state.inbox || before.slides != state.slides ||
    before.connected != state.connected ||
    (state.editor.exists(_.showingNotifications) && (before.toasts != state.toasts ||
      before.toastCapacity != state.toastCapacity || before.desktop.focusedOutput != state.desktop.focusedOutput)) || before.apps != state.apps ||
    before.saves != state.saves || before.reloadError != state.reloadError ||
    (before.items != state.items && state.editor.exists(_.pane == Pane.Customize(Module.Tray))) ||
    (sourcesChanged && state.editor.exists(e => e.isPage(Page.Osd) && e.osdTab == OsdTab.Sources))
  }

  def key(
      editor: Editor,
      key: Key,
      editing: Boolean,
      focused: Option[String] = None,
  ): Option[Edit] = key match {
    case Key.Escape | Key.AltLeft if editor.confirmReset => Some(CancelReset)
    case Key.Escape | Key.AltLeft | Key.ContextMenu if editor.popupMenu.nonEmpty =>
      Some(DismissMenu)
    case _ if editor.popupMenu.nonEmpty && key != Key.Undo && key != Key.Redo => None
    case Key.Enter
        if editor.pane.isInstanceOf[Pane.IdleTime] && focused.exists(ServicesPage.wheels) =>
      Some(Submit)
    case Key.Undo | Key.Redo if editor.pane.isInstanceOf[Pane.IdleTime] => None
    case Key.Enter if editing && editor.pane.isInstanceOf[Pane.Input] => Some(Submit)
    case Key.Undo | Key.Redo
        if editor.pane.isInstanceOf[Pane.Input] || editor.pane.isInstanceOf[Pane.Command] =>
      None
    case Key.Enter if editing && editor.showingRules && editor.ruleQuery.trim.nonEmpty =>
      Some(AcceptRuleQuery)
    case Key.AltUp | Key.AltDown if !editing =>
      val row = Option
        .when(editor.showingRules && editor.ruleQuery.trim.isEmpty)(focused)
        .flatten
        .flatMap(_.stripPrefix("open-rule-").toIntOption)
      editor.selectedRule.orElse(row).map(i => MoveRule(i, if (key == Key.AltUp) -1 else 1))
    case Key.Enter if editing && editor.pane == Pane.Colors =>
      waike.config.Background.solid(editor.colorText).map(c => Append(Vector(c)))
    case Key.Enter if editing && editor.pane == Pane.Folders =>
      Some(BrowseFolder(editor.folderText))
    case Key.Enter if editing && editor.paletteDraft.nonEmpty => Some(SavePalette)
    case Key.Undo | Key.Redo if editor.paletteDraft.nonEmpty => None
    case Key.Escape => Some(if (editor.canCancel) Back else Close)
    case Key.AltLeft => Some(Back)
    case Key.Copy if !editing && editor.composingOsd => Some(Copy(CopyTarget.OsdCommand))
    case Key.Enter if editing && editor.composingOsd => Some(PreviewCustomOsd)
    case Key.Undo | Key.Redo if editing && editor.composingOsd => None
    case Key.Copy if !editing && editor.report.nonEmpty => Some(Copy(CopyTarget.Report))
    case Key.Copy if !editing && editor.reviewing && editor.reviewed.nonEmpty =>
      Some(Copy(CopyTarget.Overrides))
    case Key.Undo => Some(Undo)
    case Key.Redo => Some(Redo)
    case Key.Find => Some(Search)
    case Key.SwitchTab => Some(Section(editor.tab))
    case Key.Enter | Key.Up | Key.Down | Key.PageUp | Key.PageDown if editing && editor.searching =>
      results(editor, key, Catalog.search(editor))(_.id, _.open)
    case Key.Enter | Key.Up | Key.Down | Key.PageUp | Key.PageDown
        if editing && editor.isPage(Page.Favorites) && editor.appFilter.nonEmpty =>
      results(editor, key, editor.matchingApps)(
        ListPages.rowKey,
        a => ListPages.pin(a.id, editor),
      )
    case _ => None
  }

  private def results[A](editor: Editor, key: Key, items: Vector[A])(
      id: A => String,
      choose: A => Edit,
  ): Option[Edit] = {
    val i = editor.highlightedIndex(items)(id)
    def move(by: Int) = items.lift((i + by).max(0).min(items.size - 1)).map(x => Highlight(id(x)))
    key match {
      case Key.Enter => items.lift(i).map(choose)
      case Key.Up => move(-1)
      case Key.Down => move(1)
      case Key.PageUp => move(-6)
      case Key.PageDown => move(6)
      case _ => None
    }
  }

  /** The editor owns the route. Only the mounted scene knows where the user left each page. */
  final class Positions {
    private case class Saved(position: ViewPosition, reviewIndex: Int) {
      def restore(to: Editor): ViewPosition = {
        if (reviewIndex < 0) position
        else {
          val rows = SystemPages.reviewTargets(to)
          val row =
            position.focus.filter(rows.contains).orElse(rows.lift(reviewIndex.min(rows.size - 1)))
          position.copy(focus = row)
        }
      }
    }
    private var saved = Map.empty[Visit, Saved]

    def leaving(
        sheet: Scene[Message],
        previous: Option[Editor],
        current: Option[Editor],
    ): Option[ViewPosition] =
      (previous, current) match {
        case (Some(from), Some(to)) if from.visit eq to.visit => None
        case (Some(from), Some(to)) =>
          val restore = saved.get(to.visit).map(_.restore(to))
          if (to.trail.lastOption.exists(_.visit eq from.visit)) {
            val position = sheet.position("settings-page")
            val index =
              if (from.reviewing)
                SystemPages.reviewTargets(from).indexWhere(position.focus.contains)
              else -1
            saved = saved.updated(from.visit, Saved(position, index))
          }
          val active = to.trail.iterator.map(_.visit).toSet
          saved = saved.filter((id, _) => active(id))
          restore
        case _ =>
          saved = Map.empty
          None
      }
  }

  def focus(
      sheet: Scene[Message],
      editor: Editor,
      previous: Option[Editor],
      wallpaper: Background,
      position: Option[ViewPosition],
  ): Unit = {
    val prefs = editor.values
    if (editor.confirmReset) {
      if (!previous.exists(_.confirmReset)) sheet.requestFocus("cancel-reset", showRing = true)
      return
    }
    if (previous.exists(e => e.confirmReset && e.visit == editor.visit) && sheet.focused.isEmpty)
      sheet.requestFocus(if (editor.reviewed.isEmpty) "undo" else "reset-page", showRing = true)
    editor.popupMenu match {
      case Some(menu) =>
        if (previous.flatMap(_.popupMenu).isEmpty) {
          val active = menu match {
            case SettingsMenu.Placement(module, _) =>
              val zone = Fields.output(editor.output).groups.get(prefs).section(module)
              ListPages.rowKey(module) + "-" + zone.fold("off")(_.toString)
            case SettingsMenu.Inheritance(field, _) =>
              if (field.inherited(prefs)) "field-follow" else "field-pin"
            case SettingsMenu.IdleTime(field, _) =>
              val current = field.get(prefs)
              if (ServicesPage.presets.contains(current)) "idle-option-" + current
              else "idle-custom"
            case SettingsMenu.More(_) => "display-profiles"
            case SettingsMenu.Displays(_) =>
              "pick-display-" + editor.output
          }
          sheet.requestFocus(active, showRing = menu.anchor.keyboardFocus.nonEmpty)
          if (sheet.focused.isEmpty) sheet.key(Key.Tab(false))
        }
        return
      case None =>
        for (menu <- previous.flatMap(_.popupMenu) if previous.exists(_.visit == editor.visit)) {
          menu match {
            case SettingsMenu.Placement(module, _) =>
              sheet.requestFocus(
                "move-" + ListPages.rowKey(module),
                menu.anchor.keyboardFocus.nonEmpty,
              )
            case _ =>
              menu.anchor.keyboardFocus.foreach { id =>
                sheet.requestFocus(id, showRing = true)
                menu match {
                  case SettingsMenu.Inheritance(field, _) if sheet.focused.isEmpty =>
                    sheet.requestFocus("edit-" + field.key, showRing = true)
                  case _ => ()
                }
              }
          }
        }
    }
    previous
      .filter(e =>
        (editor.reviewing || editor.pane == Pane.Temporary) && e.visit == editor.visit &&
          e.expandedChanges != editor.expandedChanges
      )
      .foreach { old =>
        (editor.expandedChanges -- old.expandedChanges).foreach { (key, scope) =>
          sheet.reveal("details-" + SystemPages.reviewId(key, scope))
        }
      }
    if (editor.isPage(Page.Modules) && editor.moved != previous.flatMap(_.moved))
      editor.moved.foreach { moved =>
        val row = ListPages.rowKey(moved.module)
        sheet.reveal(row)
        if (sheet.focused.isEmpty) sheet.requestFocus("move-" + row)
      }
    val previousRule = previous.flatMap(_.selectedRule)
    val previousTimer = previous.map(_.pane).collect { case Pane.IdleTime(field, _) =>
      "edit-" + field.key
    }
    position match {
      case Some(saved) if editor.reveal.isEmpty =>
        if (editor.searching) {
          sheet.restore(saved.copy(focus = Some("settings-filter")))
          editor.highlighted.foreach(sheet.reveal)
        } else if (editor.showingIdle && previousTimer.nonEmpty) {
          sheet.restore(saved.copy(focus = previousTimer))
        } else if (editor.showingRules && previousRule.isDefined) {
          val last = prefs.settings.services.notificationRules.size - 1
          val row = "open-rule-" + previousRule.get.min(last)
          val id = if (sheet.bounds(row).isDefined) row else "rule-search"
          sheet.restore(saved.copy(focus = Some(id)))
        } else {
          sheet.restore(saved)
          saved.focus.filter(_.startsWith("locked-")).foreach { id =>
            if (sheet.bounds(id).isEmpty) reveal(sheet, editor, id.stripPrefix("locked-"))
          }
        }
        return
      case _ => ()
    }
    if (
      editor.isPage(Page.Wallpaper) && sheet.bounds("playlist-" + editor.output).nonEmpty &&
      previous.forall(p =>
        !p.isPage(Page.Wallpaper) || p.output != editor.output || p.values
          .bar(editor.output)
          .wallpaper != prefs.bar(editor.output).wallpaper
      )
    ) {
      val index = prefs.bar(editor.output).wallpaperPlaylist.items.indexOf(wallpaper)
      if (index >= 0) sheet.reveal("track-" + index)
    }
    if (editor.showingRules) {
      if (
        previous.exists(p =>
          p.showingRules && (p.ruleQuery != editor.ruleQuery || p.pickingRule != editor.pickingRule)
        )
      ) {
        sheet.requestFocus("rule-search")
        sheet.scrollTo("scroll-notifications-Details", 0)
      }
    }
    if (editor.pane.isInstanceOf[Pane.IdleTime]) {
      if (previous.forall(!_.pane.isInstanceOf[Pane.IdleTime]))
        sheet.requestFocus("minute", showRing = true)
    } else if (editor.pane.isInstanceOf[Pane.Input]) {
      if (previous.forall(!_.pane.isInstanceOf[Pane.Input])) {
        sheet.requestFocus("draft-value")
        sheet.key(Key.SelectAll)
      }
    } else if (editor.pane.isInstanceOf[Pane.Command]) {
      val d = editor.pane.asInstanceOf[Pane.Command].draft
      val old = previous.map(_.pane).collect { case Pane.Command(v) => v.item }
      if (old.isEmpty) sheet.requestFocus(if (d.launcher) "shortcut-name" else "argument-0")
      else if (old.exists(v => d.item.command.size > v.command.size.max(1)))
        sheet.requestFocus("argument-" + (d.item.command.size - 1))
      else if (old.exists(_.keywords.size < d.item.keywords.size))
        sheet.requestFocus("keyword-" + (d.item.keywords.size - 1))
    } else if (editor.paletteDraft.nonEmpty) {
      if (previous.flatMap(_.paletteDraft).map(_.tone) != editor.paletteDraft.map(_.tone)) {
        sheet.requestFocus("palette-hex")
        sheet.key(Key.SelectAll)
      }
    } else if (editor.pane == Pane.Colors) {
      if (previous.forall(_.pane != Pane.Colors)) sheet.requestFocus("solid-hex")
    } else if (editor.pane == Pane.Folders) {
      if (previous.forall(_.pane != Pane.Folders)) sheet.requestFocus("folder-path")
    } else if (editor.composingOsd) {
      previous.filter(_.composingOsd).foreach { old =>
        if (editor.composer.advanced && !old.composer.advanced) sheet.reveal("next-custom-output")
        if (editor.composer.icons && !old.composer.icons) sheet.reveal("custom-icon-info")
      }
    } else if (editor.searching) {
      if (previous.forall(p => !p.searching || p.filter != editor.filter))
        sheet.requestFocus("settings-filter")
      if (previous.flatMap(_.highlighted) != editor.highlighted)
        editor.highlighted.foreach(sheet.reveal)
    } else if (editor.browsing) {
      val index = prefs.settings.backgrounds(editor.output).indexOf(wallpaper)
      if (
        previous.forall(p => !p.browsing || p.output != editor.output || p.values != editor.values)
      )
        sheet.requestFocus("background-" + index, showRing = true)
    } else if (editor.isPage(Page.Favorites)) {
      if (previous.forall(p => !p.isPage(Page.Favorites) || p.appFilter != editor.appFilter))
        sheet.requestFocus("app-filter")
      editor.highlighted.foreach(sheet.reveal)
    } else if (
      previous.exists(_.paletteDraft.nonEmpty) && editor.isPage(Page.Appearance) &&
      editor.reveal.isEmpty
    ) {
      sheet.requestFocus("customize-palette", showRing = true)
    } else if (editor.reveal != previous.flatMap(_.reveal))
      editor.reveal.foreach(reveal(sheet, editor, _))
  }

  private def reveal(sheet: Scene[Message], editor: Editor, name: String): Unit = {
    val prefs = editor.values
    val focus = name match {
      case key if key.startsWith("lock-") => key
      case "wallpaper.source" => "browse-wallpapers"
      case "theme.palettes" => "customize-palette"
      case "theme.preset" =>
        "color-" + prefs.settings.theme.preset
      case "notifications.output" => "next-notify"
      case "osd.output" => "next-osd-output"
      case "notifications.rules" => "rule-search"
      case "modules.tray_apps" =>
        sheet
          .visibleItems("tray-entries")(_.startsWith("prefer-tray-app-"))
          .headOption
          .fold("more-settings")(_._1)
      case key if key.startsWith("rule-") => "open-" + key
      case "bar.modules" =>
        val groups = Fields.output(editor.output).groups.get(prefs)
        val first = groups.all.headOption.getOrElse(waike.config.Module.Launcher)
        "move-" + ListPages.rowKey(first)
      case _ => "edit-" + name
    }
    sheet.reveal(if (name == "bar.modules" || name == "notifications.rules") focus else name)
    val target = if (sheet.bounds("locked-" + name).nonEmpty) "locked-" + name else focus
    sheet.requestFocus(target, showRing = true)
  }
}

private[waike] final class SettingsPanel(
    state: Model,
    width: Float,
    height: Float,
    metrics: Metrics,
) {
  private val editor = state.editor.get
  private val split = width >= 662 && height >= 436
  private val edge = if (width < 450) 13f else 19f
  private val vertical = if (height < 520) 12f else 20f
  private val sidebarWidth = if (width >= 750) 195f else 168f
  private val separation = if (split) 23f else 0f
  private val contentWidth = width - edge * 2 - separation - (if (split) sidebarWidth else 0f)
  private val gapY = if (height < 520) 8f else 14f
  private val titleHeight = if (contentWidth < 437 || height < 480) 37f else 49f
  private val wrapActions =
    if (editor.reviewing) contentWidth < (if (editor.reviewScope.nonEmpty) 405 else 349)
    else
      (editor.pane == Pane.Details || editor.pane == Pane.Profiles || editor.pane
        .isInstanceOf[Pane.Customize]) && contentWidth < 302
  private val headerHeight = titleHeight + (if (wrapActions) 39 else 0)
  private val errorHeight = if (state.saves.error.isDefined) 34 + gapY else 0f
  private val form = new Form(
    state,
    editor,
    metrics,
    contentWidth - 9,
    height - 2 * vertical - headerHeight - gapY - errorHeight,
  )
  import form.{height as _, state as _, *}

  private val review = editor.page == Page.Review

  private def searchLink: View[Edit] = {
    val tone = if (editor.searching) p.accent else p.muted
    val chip = label("Ctrl+F", Font(11, 600), tone, Align.Center)
      .pad(5, 0)
      .height(22)
      .surface(p.text.opacity(.065f), 6)
    widgets
      .button("settings-search", Search, p.base.opacity(.72f), 11)(
        row(8)(
          icon(Icons.search, 16, tone),
          label(words("Search", "搜索设置"), Font(13, 500), tone).grow(),
          chip,
        ).pad(10, 0)
      )
      .height(39)
  }

  private def link(page: Page): View[Edit] = {
    val current = !editor.searching && editor.page == page
    val meta = Catalog.page(page)
    val changed = editor.changedPages.contains(page)
    val badge =
      if (page == Page.Review)
        label(
          (editor.overrides.size).toString,
          small,
          if (current) p.accent else p.muted,
          Align.Center,
        )
          .width(24)
          .height(22)
          .surface(p.base.opacity(.5f), 8)
      else if (changed) paint(7, 7)((c, r, _) => c.circle(r.cx, r.cy, 3.3f, p.warm))
      else box(0, 0)
    widgets
      .button(
        "page-" + page.id,
        Section(page),
        Color.Transparent,
        12,
      )(
        row(11)(
          icon(meta.icon, 18, if (current) p.accent else p.muted),
          label(
            if (page == Page.Review) words("Changes", "本地更改") else meta(words),
            body,
            if (current) p.accent else p.text,
          ).grow(),
          badge,
        ).pad(12, 0)
      )
      .behind((c, r, s) => c.rect(r, p.accent.opacity(.16f * s.value), 12))
      .value(if (current) 1 else 0)
      .height(if (height < 590) 36 else if (height < 737) 40 else 44)
  }

  private def links = {
    val pages = Page.values.toVector.filterNot(_ == Page.Review)
    column(4)(pages.map(link)*)
  }
  private def outline: View[Edit] = {
    val brand = row(11)(
      stack(icon(Icons.mark, 20, p.ink, 0)).size(33, 33).surface(p.accent, 12),
      label("Waike", Font(18, 700), p.text).grow(),
    ).pad(8, 0).height(44)
    val nav =
      if (height >= 680)
        column(13)(
          brand,
          searchLink,
          links,
          space,
          box(0, 1).height(1).surface(p.line, 0),
          link(Page.Review),
        )
      else
        column(9)(brand, searchLink, column(4)(links, link(Page.Review)).scroll("outline").grow())
    nav.pad(11, 13).surface(p.surface.opacity(.64f), 18).width(sidebarWidth)
  }

  private def shortTitle = editor.page match {
    case Page.Appearance => words("Style", "外观")
    case Page.Bar => words("Bar", "侧栏")
    case Page.Modules => words("Modules", "模块")
    case Page.Actions => words("Commands", "命令")
    case Page.Favorites => words("Pins", "常用")
    case Page.Services => words("Services", "服务")
    case Page.General => words("General", "通用")
    case Page.Wallpaper => words("Wallpaper", "壁纸")
    case Page.Notifications => words("Alerts", "通知")
    case Page.Osd => "OSD"
    case Page.Review => words("Changes", "更改")
  }

  private def history: View[Edit] = row(2)(
    symbol("undo", Icons.undo, Undo, words("Undo  ·  Ctrl+Z", "撤销  ·  Ctrl+Z"), titleButton, p.text)
      .enabled(editor.undo.nonEmpty),
    symbol(
      "redo",
      Icons.redo,
      Redo,
      words("Redo  ·  Ctrl+Shift+Z", "重做  ·  Ctrl+Shift+Z"),
      titleButton,
      p.text,
    )
      .enabled(editor.redo.nonEmpty),
  ).height(titleButton).surface(p.surface, 12)

  private def resetConfirmation: Vector[View[Edit]] = {
    val count = editor.reviewed.size
    val caption = editor.reviewScope match {
      case Some("") => words(s"Reset $count in group", s"还原此组 $count 项")
      case Some(_) => words(s"Reset $count on display", s"还原此屏 $count 项")
      case None => words(s"Reset all $count", s"还原全部 $count 项")
    }
    val cancel = action("cancel-reset", words.cancel, CancelReset).height(34)
    val confirm = widgets
      .button("confirm", ResetAll, p.danger, 11)(
        label(caption, Font(13, 650), p.danger.foreground, Align.Center).pad(if (tiny) 7 else 12, 0)
      )
      .height(34)
      .tip(caption)
    Option.when(wrapActions)(space).toVector ++ Vector(cancel, confirm)
  }

  private def actions: Vector[View[Edit]] = {
    if (editor.confirmReset) return resetConfirmation
    val exportChanges = Option.when(review && editor.reviewed.nonEmpty) {
      val caption =
        if (form.width >= (if (editor.reviewScope.isDefined) 640 else 536))
          words("Copy TOML", "复制 TOML")
        else ""
      val target = editor.reviewScope.fold(words("All changes", "全部更改"))(reviewName)
      copyControl(
        "copy-toml",
        CopyTarget.Overrides,
        words(s"Copy TOML · $target · Ctrl+C", s"复制 TOML · $target · Ctrl+C"),
        caption,
      )
    }
    val changed =
      if (review) editor.reviewed.nonEmpty
      else editor.resetFields.exists(_.changed(prefs))
    val name = editor.reviewScope match {
      case Some("") => words("Reset group", "还原此组")
      case Some(_) => words("Reset display", "还原此屏")
      case None if review => words("Reset all", "全部还原")
      case _ => words("Reset page", "还原本页")
    }
    val reset =
      if (review && !narrow) action("reset-page", name, RequestReset).height(34)
      else
        symbol(
          "reset-page",
          Icons.reset,
          if (review) RequestReset else PageReset,
          name,
          titleButton,
          p.muted,
          p.surface,
        )
    Vector(history) ++ Option.when(wrapActions)(space) ++ exportChanges :+ reset.enabled(
      changed && !editor.blocksPageReset
    )
  }

  private def heading: View[Edit] = {
    val name = editor.pane match {
      case _: Pane.Rule =>
        if (editor.draftRule.nonEmpty) words("New rule", "新规则") else words("App rule", "应用规则")
      case Pane.Diagnostics => words("System diagnostics", "系统诊断")
      case Pane.Temporary => words("Temporary changes", "临时更改")
      case Pane.Profiles => words("Display profiles", "屏幕配置")
      case Pane.Changes(scope) => reviewName(scope)
      case Pane.Locks(_) => words("Setting locks", "设置锁定")
      case Pane.IdleTime(field, _) => form.title(field)
      case Pane.Input(t, _) => new ProfilePage(form).caption(t)
      case Pane.Command(d) =>
        d.target match {
          case Destination.Action(f) => form.title(f)
          case Destination.Launcher(_) => words("Shortcut", "快捷方式")
        }
      case Pane.Folders => words("Add images", "添加图片")
      case Pane.Palette(_) => words("Custom palette", "自定义配色")
      case Pane.Colors => words("Solid color", "纯色")
      case Pane.Scenes => words("Built-in scenes", "内置壁纸")
      case Pane.Effects => words("Transitions", "转场效果")
      case Pane.Customize(m) => Catalog.name(m)(words)
      case Pane.Wallpapers => words("Browse wallpapers", "浏览壁纸")
      case Pane.Search => words("Search", "搜索设置")
      case Pane.Outline => words("Settings", "设置")
      case Pane.Details =>
        if (compactTitle || (review && narrow)) shortTitle else Catalog.page(editor.page)(words)
    }
    val leading =
      Vector(
        Option.when(editor.trail.nonEmpty)(
          symbol(
            "back",
            Icons.left,
            Back,
            words("Back  ·  Alt+←", "返回  ·  Alt+←"),
            titleButton,
            p.text,
            p.surface,
          )
        ),
        Option.when(!split && editor.pane == Pane.Details)(
          symbol("menu", Icons.menu, Menu, words("Sections", "分类"), titleButton, p.text, p.surface)
        ),
      ).flatten
    val size = if (compactTitle) 16 else if (narrow) 19 else 22
    val pageName = label(name, Font(size.toFloat, 680), p.text)
      .tip(if (editor.reviewScope.isDefined) name else "")
    val headingText =
      if (
        !prefs.settings.gui.remember && !narrow && !review &&
        !editor.isPage(Page.General) && editor.pane != Pane.Temporary
      )
        row(10)(pageName, label(words("Session only", "仅本次会话"), small, p.muted).grow())
      else pageName
    val title = defaultHint match {
      case Some(hint) =>
        column()(headingText, hint).wrapHeight.grow()
      case None => headingText.grow()
    }
    val close =
      symbol("settings-close", Icons.close, Close, words.close, titleButton, p.text, p.surface)
    val controls = editor.pane match {
      case Pane.Details | Pane.Customize(_) | Pane.Changes(_) => actions
      case Pane.Profiles | _: Pane.Rule => Vector(history)
      case _ => Vector.empty
    }
    val inline = if (wrapActions) Vector.empty else controls
    val top =
      row(if (narrow) 5 else 9)((leading ++ Vector(title) ++ inline :+ close)*).height(titleHeight)
    if (wrapActions) column(5)(top, row(6)(controls*).height(34)) else top
  }

  private def alert: Option[View[Edit]] = state.saves.error.map { detail =>
    val message =
      if (tiny) words("Not saved", "未能保存")
      else words("Changes applied but not saved", "更改已生效，但未能保存")
    row(8)(
      icon(Icons.info, 17, p.danger),
      label(message, small, p.danger).grow(),
      action("retry", words("Retry", "重试"), Retry).width(68),
    ).height(34).tip(detail)
  }

  private def pageContent: View[Edit] =
    editor.pane match {
      case rule: Pane.Rule => new RuleEditor(form, rule).view
      case Pane.IdleTime(field, seconds) => new ServicesPage(form).custom(field, seconds)
      case Pane.Diagnostics => new DiagnosticsPage(form).view
      case Pane.Temporary => new SystemPages(form).temporary
      case Pane.Profiles => new ProfilePage(form).profiles
      case Pane.Input(t, text) => new ProfilePage(form).input(t, text)
      case Pane.Command(d) => new ActionPage(form).command(d)
      case Pane.Locks(n) => new ProfilePage(form).locks(n)
      case _ => pageBody
    }

  private def pageBody: View[Edit] =
    if (editor.searching) new SearchPage(form).view
    else if (editor.browsing) new PlaylistPage(form).wallpapers
    else if (editor.pane == Pane.Folders) new PlaylistPage(form).files
    else if (editor.pane == Pane.Scenes) new PlaylistPage(form).scenes
    else if (editor.pane == Pane.Colors) new PlaylistPage(form).colors
    else if (editor.paletteDraft.nonEmpty) new PaletteEditor(form, editor.paletteDraft.get).view
    else if (editor.pane == Pane.Effects) new PlaylistPage(form).effects
    else if (editor.menu) scroll(column(9)(searchLink, links, link(Page.Review)))
    else
      editor.page match {
        case Page.Appearance => new DisplayPages(form).appearance
        case Page.Bar => new DisplayPages(form).layout
        case Page.Modules =>
          editor.pane match {
            case Pane.Customize(m) => new ListPages(form).customize(m)
            case _ => new ListPages(form).modules
          }
        case Page.Wallpaper => new PlaylistPage(form).view
        case Page.Notifications => new NotificationPage(form).view
        case Page.Osd => new OsdPage(form, metrics).view
        case Page.Favorites => new ListPages(form).favorites
        case Page.Services => new ServicesPage(form).view
        case Page.Actions => new ActionPage(form).view
        case Page.General => new SystemPages(form).general
        case Page.Review => new SystemPages(form).review
      }

  def view: View[Message] = {
    val page = column(gapY)((Vector(heading, pageContent) ++ alert)*)
      .keyed("settings-page")
      .page(
        editor.trail.size,
        if (editor.pane == Pane.Details) editor.page.ordinal else editor.pane.ordinal,
        vertical = true,
      )
      .grow()
    val panes = if (split) row(separation)(outline, page) else row()(page)
    val body = panes.pad(edge, vertical).readOnly(editor.popupMenu.nonEmpty)
    val overlay = editor.popupMenu.map { menu =>
      val close = Rect(
        width - edge - titleButton,
        vertical + (titleHeight - titleButton) / 2,
        titleButton,
        titleButton,
      )
      new SettingsPopup(form, menu).view(Size(width, height), close)
    }
    stack((Vector(body) ++ overlay)*).map(Message.Configure.apply)
  }
}
