package waike.shell

import waike.config.{Preferences, Fields, Module, Overrides}
import waike.shell.preferences.{CopyTarget, Edit, Editor, NoticeTab, Page, RuleList}
import waike.desktop.{
  Action,
  AudioDevice,
  Control,
  Desktop,
  KeyboardBacklight,
  PowerManager,
  SystemInfo,
  NetworkCommand,
}
import waike.desktop.bus.{BusAction, BusEvent, CloseReason}

private[waike] enum Effect {
  case SessionAction(power: Power)
  case Niri(action: Action)
  case Activate(id: String)
  case Change(control: Control)
  case NetworkRequest(token: Long, command: NetworkCommand)
  case Send(action: BusAction)
  case PlaySound(sound: waike.desktop.NotificationSound)
  case RetrySave, Reload
  case CopyAddress(output: String, id: String, value: String)
  case CopyText(target: CopyTarget, text: String)
  case Diagnose(token: Long)
  case ScanFolder(path: String, token: Long)
  case RefreshApps
}

private[waike] final case class Update(model: Model, effects: List[Effect] = Nil)

private[waike] object Controller {
  import Message.*
  import Effect.*

  def output(
      outputs: Vector[String],
      desktop: Desktop,
      pointer: Option[String],
      requested: String,
  ): Option[String] =
    if (requested.nonEmpty) outputs.find(_ == requested)
    else
      desktop.focusedOutput
        .filter(outputs.contains)
        .orElse(pointer.filter(outputs.contains))
        .orElse(outputs.headOption)

  def notificationOutput(
      outputs: Vector[String],
      state: Model,
      pointer: Option[String],
  ): Option[String] = {
    val requested = state.settings.services.notificationOutput
    outputs
      .find(name => requested != "focused" && name == requested)
      .orElse(output(outputs, state.desktop, pointer, ""))
  }

  def desktop(state: Model, next: Desktop, output: Option[String], now: Long): Model = {
    val previous = state.desktop
    val updated = state.withResults(state.apps, next)
    next.touchpad.filter(on => previous.touchpad.contains(!on)) match {
      case Some(on) =>
        val source = ToggleSource.Touchpad
        updated.showBuiltin(output, source, source.reading(state.labels, on), now)
      case None =>
        next.layouts.switchedFrom(previous.layouts).fold(updated) { name =>
          val source = ChoiceSource.KeyboardLayout
          updated.showBuiltin(output, source, source.reading(state.labels, name), now)
        }
    }
  }

  def keyboardBacklight(
      state: Model,
      event: KeyboardBacklight.Event,
      output: Option[String],
      now: Long,
  ): Model = {
    val source = LevelSource.KeyboardBacklight
    if (!source.enabled(state.preferences)) state
    else
      event match {
        case KeyboardBacklight.Event.Devices(available) =>
          state.copy(keyboardBacklightAvailable = available)
        case KeyboardBacklight.Event.Changed(level) =>
          state.showBuiltin(output, source, source.reading(state.labels, level), now)
      }
  }

  def readings(
      state: Model,
      info: SystemInfo,
      output: Option[String],
      now: Long,
      local: Boolean = false,
  ): Model = {
    val old = state.info
    val sink = old.sound.map(_.name).orElse(state.missingSink)
    val mic = old.microphone.map(_.name).orElse(state.missingSource)
    val popup =
      if (info.network == old.network) state.popup
      else
        state.popup.map { p =>
          if (p.panel == Panel.Network) {
            val picker = p.network.reconcile(info.network)
            val changed = info.network.map(_.radio) != old.network.map(_.radio)
            p.copy(network = if (changed) picker.copy(error = None) else picker)
          } else p
        }
    // An empty graph marks a monitor restart. Its next snapshot is a new baseline.
    val live = info.audio != waike.desktop.Audio()
    val next = state.copy(
      info = info,
      popup = popup,
      missingSink = sink.filter(_ => live && info.sound.isEmpty),
      missingSource = mic.filter(_ => live && info.microphone.isEmpty),
    )
    if (!state.settings.services.osd) return next
    output
      .flatMap { origin =>
        val target = next.osdOutput(origin)
        // Only an actual panel adjustment has an originating control. Focus alone is not one.
        val from = Option.when(local)(origin)
        def switched(source: ChoiceSource, before: Option[String], after: Option[AudioDevice]) =
          after.filter(d => before.exists(_ != d.name)).flatMap { device =>
            next.offerOsd(
              target,
              source,
              source.reading(next.labels, device.label),
              now,
              from = from,
            )
          }

        def level(source: LevelSource, before: Option[AudioDevice], after: Option[AudioDevice]) =
          for {
            a <- before
            b <- after
            if a.name == b.name && (a.muted != b.muted || a.level != b.level)
            shown <- next.offerOsd(
              target,
              source,
              source.reading(next.labels, b.level, b.muted),
              now,
              muteOnly = a.level == b.level,
              from = from,
            )
          } yield shown

        switched(ChoiceSource.AudioOutput, sink, info.sound)
          .orElse(switched(ChoiceSource.AudioInput, mic, info.microphone))
          .orElse(level(LevelSource.Speaker, old.sound, info.sound))
          .orElse(level(LevelSource.Microphone, old.microphone, info.microphone))
          .orElse(for {
            a <- old.machine.light
            b <- info.machine.light if state.settings.services.brightness && a != b
            source = LevelSource.Light
            shown <- next.offerOsd(target, source, source.reading(next.labels, b), now, from = from)
          } yield shown)
      }
      .getOrElse(next)
  }

  private def openSettings(state: Model, editor: Editor): Update = {
    val popup = Popup(editor.output, Panel.Settings, editor = Some(editor))
    Update(state.withPopup(popup), List(RefreshApps))
  }

  private def open(state: Model, output: String, panel: Panel): Update = {
    if (panel == Panel.Settings) return openSettings(state, Editor.start(state.preferences, output))
    val popup = Popup(
      output,
      panel,
      focus = Option.when(panel.inHub)(WindowFocus.capture(state.desktop)),
    )
    Update(state.withPopup(popup), Option.when(panel.inHub)(RefreshApps).toList)
  }

  def update(state: Model, output: String, message: Message, now: Long): Update = {
    val closed = state.copy(popup = None)
    def change(f: Popup => Popup): Update =
      Update(state.popup.fold(state)(p => state.withPopup(f(p))))
    def wallpaperPanel = state.popup.exists(p => p.panel == Panel.Wallpaper && p.output == output)
    def wallpaper(next: Preferences, slides: Map[String, Slide]): Update =
      Update(state.copy(settings = next.settings, baseConfig = Some(next.base), slides = slides))
    def send(action: BusAction): Update = Update(closed, List(Send(action)))
    def act(action: Action): Update = Update(closed, List(Niri(action)))
    def clear(ids: Set[Int]): Update = {
      val (removed, kept) = state.inbox.entries.partition(e => ids(e.notice.id))
      val inbox = state.inbox.copy(entries = kept)
      lazy val groups = inbox.groups.collect { case (id, entries) if entries.size > 1 => id }.toSet
      val signals =
        removed.filter(_.active).map(e => Send(BusAction.Close(e.notice.id, CloseReason.Dismissed)))
      val popup = state.popup.map(p =>
        p.copy(
          noticeMenu = p.noticeMenu.filterNot(ids),
          expanded = p.expanded.filterNot(ids),
          expandedGroups = p.expandedGroups.filter(id => groups(id)),
        )
      )
      Update(
        state.copy(
          popup = popup,
          inbox = inbox,
          toasts = state.toasts.filter(t => !ids(t.id)),
        ),
        signals.toList,
      )
    }
    def forNotice(id: Int)(f: waike.desktop.bus.Notice => Update): Update =
      state.inbox.entries.find(_.notice.id == id).fold(Update(state))(e => f(e.notice))
    def configure(editor: Editor, edit: Edit): Update = {
      edit match {
        case Edit.AcceptRuleQuery if editor.showingRules =>
          RuleList.accept(state, editor).fold(Update(state))(configure(editor, _))
        case Edit.PreviewNotification
            if editor.showingNotifications && state.canPreviewNotification =>
          val target = state.notificationTarget
          val trial = Banner.sample(state, target, now)
          Update(state.withEditor(editor.copy(trial = Some(trial), previewAt = now)))
        case Edit.PreviewOsd(source) if editor.isPage(Page.Osd) =>
          Update(state.showBuiltin(Some(output), source, source.sample(state.labels), now))
        case Edit.PreviewCustomOsd if editor.composingOsd =>
          val draft = editor.osdDraft
          val preview = for {
            request <- draft.request.toOption
            target <- draft.destination(state)
          } yield state.showOsd(target, request.source, request.osd(editor.osdIcon), now)
          Update(preview.getOrElse(state))
        case Edit.Copy(target) =>
          val text = target match {
            case CopyTarget.OsdCommand if editor.composingOsd => editor.osdDraft.command
            case CopyTarget.Report => editor.report.map(_.text)
            case CopyTarget.Overrides if editor.reviewing && editor.reviewed.nonEmpty =>
              Some(Overrides.render(editor.values, editor.reviewed))
            case CopyTarget.Full if editor.isPage(Page.General) =>
              Some(Overrides.toml(editor.values, full = true))
            case CopyTarget.ConfigPath if editor.isPage(Page.General) => state.configPath
            case CopyTarget.StatePath
                if editor.isPage(Page.General) && state.settings.gui.remember =>
              state.statePath
            case _ => None
          }
          Update(state, text.filter(_.nonEmpty).map(CopyText(target, _)).toList)
        case Edit.Retry if state.saves.error.nonEmpty => Update(state, List(RetrySave))
        case Edit.Reload if editor.isPage(Page.General) => Update(state, List(Reload))
        case Edit.Close => Update(closed)
        case _ =>
          val current = if (editor.feedback.isDefined) editor.copy(feedback = None) else editor
          val name = editor.output
          val step = edit match {
            case Edit.Step(delta)
                if current.isPage(Page.Wallpaper) && state.canStepWallpaper(name) =>
              Some(state.player(name, now).step(delta, now))
            case _ => None
          }
          val action = step.fold(edit)(s => Edit.Change(Fields.output(name).wallpaper, s.image))
          val next = current.update(action, state.connected, now, Some(state.wallpaper(name)))
          val live =
            if (next.values == editor.values) state
            else state.committed(next.values, state.notificationServer).copy(popup = state.popup)
          val scan = next.folderPending
            .filterNot(current.folderPending.contains)
            .map(ScanFolder(next.folderText, _))
          val changed = edit match {
            case Edit.Change(field, _) if field.key == "wallpaper.source" => true
            case Edit.PickWallpaper(_) => current.browsing && next.isPage(Page.Wallpaper)
            case _ => false
          }
          val model = step match {
            case Some(s) => live.copy(slides = live.slides.updated(name, s.copy(initial = s.image)))
            case None if changed => live.copy(slides = live.slides - name)
            case None => live
          }
          val diagnose =
            next.diagnosis.pending.filterNot(current.diagnosis.pending.contains).map(Diagnose(_))
          Update(model.withEditor(next), scan.toList ++ diagnose.toList)
      }
    }
    message match {
      case Configure(edit) =>
        state.editor
          .filter(_ => state.popup.exists(_.output == output))
          .fold(Update(state))(configure(_, edit))
      case Close => Update(closed)
      case Show(panel) if state.popup.exists(p => p.output == output && p.panel == panel) =>
        Update(state)
      case Show(panel)
          if panel.inHub && state.popup.exists(p => p.output == output && p.panel.inHub) =>
        change(_.copy(panel = panel, selected = 0, openGroup = None))
      case Toggle(panel) if state.popup.exists(p => p.output == output && p.toggledBy(panel)) =>
        Update(closed)
      case Show(panel) => open(state, output, panel)
      case Toggle(panel) => open(state, output, panel)
      case SortProcesses(byMemory) =>
        change(p => if (p.panel == Panel.Performance) p.copy(sortByMemory = byMemory) else p)
      case Overview => act(Action.Overview)
      case Workspace(id) => act(Action.FocusWorkspace(id))
      case Window(id) if state.popup.exists(_.focus.exists(_.current.contains(id))) =>
        Update(closed)
      case Window(id) => act(Action.FocusWindow(id))
      case StepWorkspace(delta) =>
        val spaces = state.workspaces(output)
        val i = spaces.indexWhere(_.active)
        spaces
          .lift(i + delta.sign.toInt)
          .filter(_ => i >= 0 && delta != 0)
          .fold(Update(state))(s => act(Action.FocusWorkspace(s.id)))
      case Query(s) =>
        change(_.copy(query = s, selected = 0, openGroup = None))
      case ToggleWindows(group) =>
        change { p =>
          val folded = p.copy(openGroup = None)
          val i = folded.results(state).indexWhere(r => r.id == group && r.expandable)
          if (i < 0) p
          else if (p.openGroup.contains(group)) folded.copy(selected = i)
          else p.copy(openGroup = Some(group), selected = i + 1)
        }
      case Select(i) =>
        change { p =>
          val count = p.results(state).size
          p.copy(selected = if (count == 0) 0 else Math.floorMod(i, count))
        }
      case Launch(id) => Update(closed, List(Activate(id)))
      case ToggleFavorite(id) =>
        state.popup.filter(p => p.output == output && p.appList).fold(Update(state)) { p =>
          val prefs = state.preferences
          val updated = Fields.favorites.set(prefs, state.settings.toggledFavorite(id))
          if (updated == prefs || !state.apps.exists(_.id == id)) Update(state)
          else {
            val next = state.committed(updated, state.notificationServer)
            val selected = p.results(next).indexWhere(_.id == id)
            if (selected < 0) Update(state)
            else Update(next.withPopup(p.copy(selected = selected)))
          }
        }
      case Run(Nil) => Update(state)
      case Run(args) => act(Action.Spawn(PowerManager.expanded(args)))
      case Perform(power) =>
        val allowed = state.popup.exists(p =>
          p.panel == Panel.Session && p.output == output &&
            (if (power.confirm) p.confirm.contains(power) else p.confirm.isEmpty)
        )
        if (allowed && power.available(state))
          Update(closed, List(SessionAction(power)))
        else Update(state)
      case Confirm(value) =>
        change { p =>
          if (
            p.panel == Panel.Session && p.output == output &&
            value.forall(power => power.confirm && power.available(state))
          )
            p.copy(confirm = value)
          else p
        }
      case ChangeWallpaper(step) =>
        val allowed = state.popup.exists(p =>
          p.output == output && (p.panel == Panel.Wallpaper || p.panel == Panel.Controls)
        )
        if (!allowed || !state.canStepWallpaper(output)) Update(state)
        else {
          val s = state.player(output, now).step(step, now)
          val next = Fields.output(output).wallpaper.set(state.preferences, s.image)
          wallpaper(next, state.slides.updated(output, s.copy(initial = s.image)))
        }
      case SelectWallpaper(image) =>
        val field = Fields.output(output).wallpaper
        if (
          !wallpaperPanel || field.locked(state.preferences) ||
          !state.bar(output).wallpaperPlaylist.items.contains(image)
        ) Update(state)
        else wallpaper(field.set(state.preferences, image), state.slides - output)
      case ResetWallpaper =>
        val field = Fields.output(output).wallpaper
        if (!wallpaperPanel || field.locked(state.preferences) || !field.changed(state.preferences))
          Update(state)
        else wallpaper(field.reset(state.preferences), state.slides - output)
      case WallpaperSettings =>
        openSettings(state, Editor.start(state.preferences, output, Page.Wallpaper))
      case Month(n) =>
        change(p => p.copy(month = if (n == 0) 0 else (p.month + n).max(-1200).min(1200)))
      case OpenClock(page) =>
        val popup = state.popup
          .filter(p => p.output == output && p.panel == Panel.Calendar)
          .getOrElse(Popup(output, Panel.Calendar))
        val next = state.withPopup(popup.copy(clockView = ClockView(page)))
        Update(
          next.copy(
            time = state.time.copy(sampled = now),
            toasts = next.toasts.filter(!_.clockPage.contains(page)),
          )
        )
      case Time(action) => Update(ClockController.edit(state, output, action, now))
      case Playback(transport) =>
        Update(
          state,
          state.info.track
            .filter(_.supports(transport))
            .map(track => Send(BusAction.Playback(track, transport)))
            .toList,
        )
      case CopyPrimaryIPv4 =>
        Update(
          state,
          state.info.network.flatMap(_.primaryIPv4).map(CopyAddress(output, "network", _)).toList,
        )
      case CopyNetwork(id, value) =>
        val visible = state.popup.exists(p => p.output == output && p.panel == Panel.Network)
        Update(state, List(CopyAddress(output, id, value)).filter(_ => visible && value.nonEmpty))
      case Network(edit) =>
        val action = for {
          p <- state.popup if p.panel == Panel.Network && p.output == output
          n <- state.info.network
        } yield {
          val (picker, effects) = p.network.update(edit, n, now)
          Update(state.copy(popup = Some(p.copy(network = picker))), effects)
        }
        action.getOrElse(Update(state))
      case Adjust(Control.Wifi(enabled))
          if !state.popup.exists(p =>
            p.panel == Panel.Network && p.output == output
          ) || !state.info.network.exists(n => !n.blocked && n.radio != enabled) =>
        Update(state)
      case Adjust(control) =>
        val updated = state.info.preview(control)
        Update(readings(state, updated, Some(output), now, local = true), List(Change(control)))
      case DoNotDisturb =>
        val quiet = !state.inbox.quiet
        val next = state.copy(
          inbox = state.inbox.copy(quiet = quiet),
          toasts = state.toasts.filter(t => !quiet || t.notice.isEmpty || t.priority),
        )
        val source = ToggleSource.DoNotDisturb
        Update(next.showBuiltin(Some(output), source, source.reading(state.labels, quiet), now))
      case Clear => clear(state.inbox.entries.map(_.notice.id).toSet)
      case LatestNotifications =>
        change(p => p.copy(inboxJump = p.inboxJump + 1, noticeMenu = None))
      case NotificationSettings =>
        openSettings(state, Editor.start(state.preferences, output, Page.Notifications))
      case DismissPreview =>
        Update(state.editor.fold(state)(e => state.withEditor(e.copy(trial = None))))
      case ClearGroup(group) =>
        clear(state.inbox.entries.iterator.filter(_.notice.groupId == group).map(_.notice.id).toSet)
      case Dismiss(id) => clear(Set(id))
      case ToggleGroup(group) =>
        change { p =>
          val expanded = p.expandedGroups
          p.copy(
            expandedGroups = if (expanded(group)) expanded - group else expanded + group,
            noticeMenu = None,
          )
        }
      case NoticeMenu(id)
          if state.popup.exists(p => p.output == output && p.panel == Panel.Notifications) =>
        change(p => p.copy(noticeMenu = Option.unless(p.noticeMenu.contains(id))(id)))
      case NoticeMenu(id) =>
        val show = state.toasts.on(output).exists(t => t.notice.contains(id) && !t.menu)
        Update(state.copy(toasts = state.toasts.menu(Option.when(show)(id))))
      case MuteApp(id) =>
        forNotice(id) { n =>
          val options = state.settings.services
          val current = options.mutedApps
          val apps =
            if (options.muted(n.source))
              current.filterNot(app => waike.config.NotificationRule.appKey(app) == n.groupId)
            else current :+ n.source
          val field = Fields.mutedApps
          if (!n.configurable || field.locked(state.preferences)) Update(state)
          else
            state.editor match {
              case Some(editor) => configure(editor, Edit.Change(field, apps))
              case None =>
                val next =
                  state.committed(field.set(state.preferences, apps), state.notificationServer)
                Update(next.copy(popup = state.popup.map(_.copy(noticeMenu = None))))
            }
        }
      case NoticeRule(id) =>
        forNotice(id) { n =>
          val editor = Editor
            .start(state.preferences, output, Page.Notifications)
            .copy(noticeTab = NoticeTab.Rules)
          val rules = state.settings.services.notificationRules
          val i = rules.indexWhere(r =>
            r.app != "*" && r.matches(n.app, n.desktopEntry, n.category, n.urgency)
          )
          val next =
            if (i >= 0) editor.openRule(Right(i), Some(n.source))
            else if (n.configurable && !Fields.notificationRules.locked(state.preferences)) {
              val draft = Notifications.rule(n, state.settings.services).copy(app = n.source)
              editor.openRule(Left(draft), Some(n.source))
            } else editor.copy(reveal = Some(Fields.notificationRules.key))
          openSettings(state.copy(toasts = state.toasts.remove(id).menu(None)), next)
        }
      case ExpandToast(id) =>
        Update(
          state.copy(toasts =
            state.toasts.copy(visible =
              state.toasts.visible.map(t =>
                if (t.notice.contains(id)) t.copy(expanded = !t.expanded) else t
              )
            )
          )
        )
      case Expand(id) => change(p => p.copy(expanded = Option.unless(p.expanded.contains(id))(id)))
      case Invoke(id, key) =>
        state.inbox.entries.find(e =>
          e.active && e.notice.id == id && e.notice.actions.exists(_._1 == key)
        ) match {
          case Some(entry) =>
            val result =
              if (entry.notice.resident) Update(state) else clear(Set(id))
            Update(
              result.model.copy(popup = None),
              Send(BusAction.Invoke(id, key)) :: result.effects,
            )
          case None => update(state, output, Toggle(Panel.Notifications), now)
        }
      case TraySettings =>
        val editor = Editor.start(state.preferences, output, Page.Modules)
        openSettings(state, editor.update(Edit.Customize(Module.Tray), state.connected, now))
      case TrayOverflow =>
        if (state.popup.exists(p => p.output == output && p.trayOverflow)) Update(closed)
        else Update(state.withPopup(Popup(output, Panel.Tray, trayOverflow = true)))
      case TrayClick(item, other) => send(BusAction.Activate(item, other))
      case TrayMenu(item, fromList) =>
        if (item.menu.isEmpty) send(BusAction.Menu(item, 0))
        else TrayNavigation(item, fromList).show(state, output)
      case TrayBack =>
        state.popup.flatMap(_.tray) match {
          case Some(menu) => menu.back(state, output)
          case None => Update(closed)
        }
      case TrayChoose(id) =>
        state.popup.flatMap(_.tray).fold(Update(state))(_.choose(state, output, id))
    }
  }

  def receive(state: Model, output: Option[String], event: BusEvent, now: Long): Update =
    event match {
      case BusEvent.Disconnected =>
        // Unique names and action targets belong to the old broker. Retain only read-only history.
        val active = state.inbox.entries.iterator.filter(_.active).map(_.notice.id).toSet
        Update(
          state.copy(
            notificationServer = false,
            inbox = state.inbox.expire(active, state.settings.services.historyLimit),
            toasts = state.toasts.filter(_.notice.isEmpty),
            items = Vector.empty,
            info = state.info.copy(track = None),
            popup = state.popup.filter(_.tray.isEmpty).map(_.copy(noticeMenu = None)),
          )
        )
      case BusEvent.NotificationServer => Update(state.copy(notificationServer = true))
      case BusEvent.ShowOsd(request, requested, themed) =>
        Update(output.fold(state) { name =>
          val target = if (requested.isDefined) name else state.osdOutput(name)
          state.showOsd(target, request.source, request.osd(themed), now)
        })
      case BusEvent.Post(n) => Notifications.post(state, output, n, now)
      case BusEvent.Withdraw(id) =>
        Update(
          state.copy(
            inbox = state.inbox.remove(id),
            toasts = state.toasts.remove(id),
          )
        )
      case BusEvent.Playing(track) => Update(state.copy(info = state.info.copy(track = track)))
      case BusEvent.Items(items) =>
        val popup = state.popup.flatMap { p =>
          p.tray match {
            case None => Some(p)
            case Some(t) =>
              items
                .find(i => i.id == t.item.id && i.owner == t.item.owner && i.menu == t.item.menu)
                .map(i => p.copy(tray = Some(t.copy(item = i))))
          }
        }
        val next = state.copy(items = items, popup = popup)
        val changed = for {
          item <- items.iterator
          name <- item.inputMethod
          previous <- state.items.find(t => t.id == item.id && t.owner == item.owner)
          if previous.inputMethod.exists(_ != name)
        } yield name
        Update(changed.nextOption().fold(next) { name =>
          val source = ChoiceSource.InputMethod
          next.showBuiltin(output, source, source.reading(state.labels, name), now)
        })
      case BusEvent.Menu(id, parent, rows) =>
        (for {
          p <- state.popup
          menu <- p.tray if menu.item.id == id && menu.page.parent == parent
          next = menu.copy(page = menu.page.copy(rows = Some(rows)))
        } yield Update(state.withPopup(p.copy(tray = Some(next))))).getOrElse(Update(state))
      case BusEvent.MenuChanged(id) =>
        val active = state.popup.flatMap(_.tray).filter(_.item.id == id)
        Update(state, active.map(_.refresh).toList)
      case BusEvent.Command("close", _) => update(state, output.getOrElse(""), Close, now)
      case BusEvent.Command(command, _) =>
        (for {
          name <- output
          panel <- Panel.parse(command)
        } yield update(state, name, Toggle(panel), now)).getOrElse(Update(state))
    }

  def hoverToast(state: Model, over: Option[Int], now: Long): Model = {
    val visible = state.toasts.visible
    if (visible.isEmpty || visible.forall(t => t.pausedAt.isDefined == over.contains(t.id))) state
    else {
      var inbox = state.inbox
      val updated = visible.map { t =>
        t.pausedAt match {
          case None if over.contains(t.id) && now < t.until => t.copy(pausedAt = Some(now))
          case Some(start) if !over.contains(t.id) =>
            val elapsed = now - start
            inbox = inbox.copy(entries = inbox.entries.map { e =>
              if (t.notice.contains(e.notice.id) && e.expires != Long.MaxValue)
                e.copy(expires = e.expires + elapsed)
              else e
            })
            t.copy(until = if (t.sticky) Long.MaxValue else t.until + elapsed, pausedAt = None)
          case _ => t
        }
      }
      state.copy(inbox = inbox, toasts = state.toasts.copy(visible = updated))
    }
  }

  def tick(state: Model, output: Option[String], now: Long): Update = {
    val held = state.heldNotice
    val expired = state.inbox.entries.collect {
      case e if e.active && e.expires <= now && !held.contains(e.notice.id) => e.notice.id
    }
    val current = state.toasts
    val live =
      if (expired.isEmpty) current
      else {
        val ids = expired.toSet
        current.filter(t => !ids(t.id))
      }
    val remaining =
      if (live.visible.exists(_.deadline <= now))
        live.copy(visible = live.visible.filter(_.deadline > now))
      else live
    val timed = ClockController.tick(
      if (remaining eq current) state else state.copy(toasts = remaining),
      output,
      now,
    )
    val delivered = Notifications.present(timed.model, timed.model.toasts, now, expired)
    val playhead = state.player.fold(0L)(_.elapsed(now))
    val indicator = state.indicator.filter(_.until > now)
    val next =
      if (playhead == state.playhead && indicator == state.indicator)
        delivered.model
      else
        delivered.model.copy(
          playhead = playhead,
          indicator = indicator,
        )
    val copied = next.networkCopy.filter(_.until > now)
    val refreshed = next.editor
      .filter(e => e.feedback.exists(_.until <= now) || e.trial.exists(_.until <= now))
      .fold(next) { e =>
        next.withEditor(
          e.copy(feedback = e.feedback.filter(_.until > now), trial = e.trial.filter(_.until > now))
        )
      }
    val result = if (copied == next.networkCopy) refreshed else refreshed.copy(networkCopy = copied)
    delivered.copy(model = result.rotate(now), effects = delivered.effects ++ timed.effects)
  }

  def deadline(state: Model): Long = {
    val timer = state.time.deadline(state.popup)
    val toast =
      state.toasts.visible
        .foldLeft(Long.MaxValue)((d, t) => d.min(t.deadline))
        .min(state.trial.fold(Long.MaxValue)(_.until))
        .min(state.indicator.fold(Long.MaxValue)(_.until))
    val slide = state.slides.valuesIterator.foldLeft(Long.MaxValue)((t, s) => t.min(s.next))
    val position = state.player.fold(Long.MaxValue)(_.deadline(state.playhead))
    val feedback = state.editor
      .flatMap(_.feedback)
      .fold(Long.MaxValue)(_.until)
      .min(state.networkCopy.fold(Long.MaxValue)(_.until))
    val held = state.heldNotice
    state.inbox.entries.iterator
      .filter(e => e.active && !held.contains(e.notice.id))
      .foldLeft(slide.min(timer).min(toast).min(position).min(feedback))((n, e) => n.min(e.expires))
  }
}
