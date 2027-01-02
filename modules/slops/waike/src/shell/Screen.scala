package waike.shell

import waike.config.{Bar, Fields, Module, Theme}
import waike.graphics.*
import waike.shell.panels.PanelView
import waike.ui.*

private[waike] object Screen {

  /** The settings panel may be editing another monitor, or the defaults for several monitors. */
  def previewModules(state: Model, screens: List[Screen], now: Long): Unit = {
    val preview = for {
      editor <- state.editor
      popup <- state.popup
      owner <- screens.find(_.name == popup.output)
      module <- preferences.SettingsPanel.modulePreview(owner.sheet, editor, now)
    } yield (editor, module)
    screens.foreach { screen =>
      val next = preview.collect {
        case (editor, module)
            if editor.output == screen.name ||
              (editor.output.isEmpty && screen.moduleField.inherited(editor.values)) =>
          module
      }
      if (next != screen.highlightedModule) {
        screen.highlightedModule = next
        screen.rail.invalidate()
      }
    }
  }
}

private[waike] final class Screen(
    val name: String,
    private var bar: Bar,
    initialTheme: Theme,
    metrics: Metrics,
) {
  private var theme = initialTheme
  private lazy val moduleField = Fields.output(name).groups
  private var highlightedModule = Option.empty[Module]
  val rail = new Scene[Message](metrics, theme.motion, theme.colors.muted.opacity(.55f))
  val sheet = new Scene[Message](metrics, theme.motion, theme.colors.muted.opacity(.55f))
  private val settingsPositions = new preferences.SettingsPanel.Positions
  private val trayPositions = new TrayNavigation.Positions
  private var trayLayout = TrayLayout(Vector.empty, Vector.empty)
  def trayKey(popup: Popup, key: Key): Option[Message] =
    TrayNavigation.key(trayLayout, popup, sheet, key)
  private var inboxArrivals = Set.empty[Int]
  private var networkOffset = 0f
  val toast = new Scene[Message](metrics, theme.motion, theme.colors.muted.opacity(.55f))
  private var last = Option.empty[Popup]
  private var previous = Option.empty[Model]
  private var railSize = Size(0, 0)
  private var sheetSize = Size(0, 0)
  private var toastSize = Size(0, 0)
  private var frame = Rect(0, 0, 0, 0)
  private val geometry = new SpringRect(frame)
  private var transitionSize = frame.size
  // Allocate once for the larger endpoint, then shrink only when the transition settles.
  def bufferSize: Size = if (geometry.moving) transitionSize else frame.size
  private def resizeFrom(previous: Rect, now: Long, curve: Spring.Curve): Unit = {
    transitionSize = Size(previous.w.max(frame.w), previous.h.max(frame.h))
    geometry.to(frame, now, curve)
  }
  private val blend = new Spring(1)
  private def settleFrame(): Unit = {
    geometry.snap(frame)
    blend.snap(1)
  }
  private var drawn = frame
  private var origin = frame.origin
  private var sheetTime = 0L
  private val stack = new ToastStack(toast, metrics, theme.motion)
  def bannerHeight: Int = stack.bannerHeight
  def toastVisible: Boolean = stack.visible
  def toastRegions: Vector[Rect] = stack.regions
  def toastAt(p: Point): Option[Int] = stack.at(p)
  private var anchorY = Option.empty[Float]
  private val reveal = new Spring()
  private var sheetShape = Option.empty[Attachment.Shape]
  private var railShape = Option.empty[Attachment.Shape]
  private def progress = reveal.value
  private var over = Option.empty[Scene[Message]]
  private var confirmGuard = Option.empty[(Point, Long)]
  private case class Dwell(key: String, showAt: Long, expandAt: Long)
  private var dwell = Option.empty[Dwell]
  private var hintTime = 0L
  private case class Hint(scene: Scene[Message], tip: Tooltip, anchor: Rect)
  private var hint = Option.empty[Hint]
  private val hintReveal = new Spring()
  private val hintExpand = new Spring()
  def hintAmount: Float = hintReveal.value
  def hintDetail: Float = hintExpand.value
  def hintMoving: Boolean = hintReveal.moving || hintExpand.moving
  private var hintChanged = false
  def hintDirty: Boolean = hintChanged || hintMoving
  private val hintDelay = 340000000L
  private val gestureDelay = 1250000000L
  private def showStats(model: Model): Boolean = {
    val b = model.bar(name)
    b.start.contains(Module.Stats) || b.center.contains(Module.Stats) || b.end.contains(
      Module.Stats
    )
  }

  /** Editing keeps the caret in the query. Tab can also focus a row or its disclosure button. */
  def searchKey(state: Model, popup: Popup, key: Key): Option[Message] = {
    import Message.*
    lazy val rows = popup.results(state)
    def target =
      if (sheet.editing) rows.lift(popup.selected)
      else sheet.focused.flatMap(id => rows.find(r => r.key == id || r.disclosure == id))
    def activate(row: Result, action: Option[Message]): Option[Message] = {
      val visible = for {
        area <- sheet.bounds("results")
        item <- sheet.bounds(row.key)
      } yield item.y >= area.y - .5f && item.bottom <= area.bottom + .5f
      if (visible.contains(true)) action
      else {
        sheet.reveal(row.key)
        None
      }
    }
    key match {
      case Key.Enter | Key.ShiftEnter | Key.Escape | Key.Up | Key.Down if sheet.composing => None
      case Key.Escape => Some(popup.openGroup.fold[Message](Close)(ToggleWindows.apply))
      case Key.AltUp => popup.openGroup.map(ToggleWindows.apply)
      case Key.AltDown =>
        target
          .filter(r => r.expandable && !popup.openGroup.contains(r.id))
          .map(r => ToggleWindows(r.id))
      case Key.Find =>
        sheet.requestFocus("query")
        sheet.key(Key.SelectAll)
      case Key.Enter if sheet.editing && popup.homeCards => Some(Show(Panel.Launcher))
      case Key.Enter | Key.ShiftEnter =>
        target match {
          case Some(r) if key == Key.ShiftEnter => activate(r, r.launch)
          case Some(r) if sheet.focused.contains(r.disclosure) =>
            activate(r, Some(ToggleWindows(r.id)))
          case Some(r) => activate(r, Some(r.action))
          case None if !sheet.editing && key == Key.Enter => sheet.key(key)
          case None => None
        }
      case Key.PageUp | Key.PageDown if sheet.editing =>
        val direction = if (key == Key.PageDown) 1 else -1
        val page =
          sheet.bounds("results").fold(1)(r => (r.h / PanelView.resultStride(popup)).round.max(1))
        Some(Select((popup.selected + page * direction).min(rows.size - 1).max(0)))
      case Key.Up if sheet.editing => Some(Select(popup.selected.max(0) - 1))
      case Key.Down if sheet.editing => Some(Select(popup.selected + 1))
      case _ => sheet.key(key)
    }
  }

  def panelBounds: Rect = frame
  def railBounds: Rect = if (bar.enabled) Chrome.rail(railSize, bar) else Rect(0, 0, 0, 0)
  def advanceToast(now: Long): Boolean = stack.advance(now)
  def deadline(now: Long): Long = hintDeadline.min(stack.deadline(now))
  def showing = reveal.target > 0 || reveal.moving
  def closing = reveal.target == 0 && reveal.moving
  def animating = reveal.moving || geometry.moving || blend.moving ||
    last
      .filter(_.panel == Panel.Settings)
      .flatMap(_.editor)
      .exists(e =>
        e.transitionEnd > sheetTime || e.countdownEnd > sheetTime || e.moved
          .exists(_.until > sheetTime)
      )
  private var visible = Rect(0, 0, 0, 0)
  def visibleBounds: Rect = visible
  def contentOrigin: Point = origin

  def paintedFrame(now: Long): Rect = geometry.advance(now)

  private def anchor(popup: Popup, screen: Size): Float =
    Rail.anchor(popup).flatMap(rail.bounds).map(_.cy).getOrElse(screen.h / 2)

  private def railChanged(a: Model, b: Model): Boolean = {
    val left = a.info
    val right = b.info
    def popup(m: Model) = m.popup.filter(_.output == name).flatMap(Rail.anchor)
    a.settings != b.settings ||
    a.notificationServer != b.notificationServer || a.clock != b.clock || a.desktop != b.desktop || a.items != b.items || a.inbox != b.inbox ||
    a.apps != b.apps || a.time.timer.running != b.time.timer.running ||
    a.popup.isDefined != b.popup.isDefined || popup(a) != popup(
      b
    ) || left.machine.battery != right.machine.battery || left.network != right.network || a.networkCopy != b.networkCopy ||
    left.sound != right.sound || left.track != right.track ||
    (showStats(b) && (left.machine.cpu != right.machine.cpu ||
      left.machine.memory.percent != right.machine.memory.percent))
  }

  /** Track arrivals separately from unread status. An open inbox already marks new entries read. */
  private def inboxAnchors(state: Model, popup: Popup): Vector[(String, Rect)] = {
    if (last.exists(_.inboxJump != popup.inboxJump)) sheet.scrollTo("inbox", 0)
    if (sheet.scrollOffset("inbox") == 0) {
      inboxArrivals = Set.empty
      Vector.empty
    } else
      previous match {
        case Some(old) if old.inbox.entries != state.inbox.entries =>
          val before = old.inbox.entries.iterator.map(_.notice.id).toSet
          val current = state.inbox.entries.iterator.map(_.notice.id).toSet
          inboxArrivals = current.filter(id => inboxArrivals(id) || !before(id))
          // A new group head can hide the previous one. Keep the next visible item as a fallback.
          sheet.visibleItems("inbox")(id =>
            id.startsWith("notice-") && !id.startsWith("notice-menu-")
          )
        case _ => Vector.empty
      }
  }

  def update(state: Model, railArea: Size, area: Size, toastArea: Size, now: Long): Unit = {
    val resized = railArea != railSize || area != sheetSize
    val before = previous
    // Wheel, scrollbar and keyboard scrolling all change the scene without changing the model.
    val caughtUp = inboxArrivals.nonEmpty && sheet.scrollOffset("inbox") == 0
    if (
      !resized && !caughtUp && before.exists(
        _ eq state
      ) && ((state.toasts.visible.isEmpty && state.trial.isEmpty) || toastSize == toastArea)
    )
      return
    bar = state.bar(name)
    val recolor = state.theme != theme
    if (recolor) theme = state.theme
    val current = state.popup.filter(_.output == name)
    if (!current.exists(_.panel == Panel.Notifications)) inboxArrivals = Set.empty
    if (!current.exists(_.panel == Panel.Network)) networkOffset = 0f
    val position =
      settingsPositions.leaving(sheet, last.flatMap(_.editor), current.flatMap(_.editor))
    val trayPosition = trayPositions.leaving(sheet, last, current)
    if (over.contains(rail) && state.popup.nonEmpty) hideHint()
    val changed = current != last
    sheetSize = area
    if (railArea != railSize || recolor || before.forall(railChanged(_, state))) {
      railSize = railArea
      val barView = new Rail(state, name, railSize, highlightedModule)
      trayLayout = barView.trayLayout
      rail.update(barView.view, railSize)
    }
    if (!theme.motion) {
      reveal.snap(reveal.target)
      settleFrame()
    }
    if (current.nonEmpty != last.nonEmpty) {
      settleFrame()
      if (current.isDefined) reveal.to(1, now, Spring.Panel, theme.motion)
      else reveal.to(0, now, Spring.Exit, theme.motion)
      if (!showing) sheet.reset()
      hideHint()
    }
    current.foreach { popup =>
      val settings = popup.panel == Panel.Settings
      val inbox = popup.panel == Panel.Notifications
      if ((settings || inbox || popup.panel == Panel.Tray) && last.isEmpty) sheet.reset()
      val dirty =
        if (settings)
          changed || recolor || before.forall(preferences.SettingsPanel.dataChanged(_, state))
        else before.forall(_ != state)
      if (resized || dirty || caughtUp) {
        val previousFrame = paintedFrame(now)
        val oldSize = frame.size
        val sameHub = popup.panel.inHub && last.exists(_.panel.inHub)
        val prior = Option.when(!resized && (sameHub || last.exists(_.panel == popup.panel)))(frame)
        val network = popup.panel == Panel.Network && popup.network.page == NetworkPage.Overview
        val wasNetworkOverview =
          last.exists(p => p.panel == Panel.Network && p.network.page == NetworkPage.Overview)
        if (wasNetworkOverview && !network && popup.panel == Panel.Network)
          networkOffset = sheet.scrollOffset("networks")
        // Signal strength changes and scans must not move the panel or the first visible row.
        val stable = network && wasNetworkOverview && last.exists(p =>
          p.network.wireless == popup.network.wireless &&
            p.network.interfaces == popup.network.interfaces && p.network.tunnels == popup.network.tunnels
        ) &&
          before
            .flatMap(_.info.network)
            .exists(old =>
              state.info.network.exists(n =>
                old.inventory.isDefined && old.radio == n.radio && old.blocked == n.blocked &&
                  old.primaryPath == n.primaryPath && old.links.map(_.ref) == n.links.map(_.ref) &&
                  old.inventory.map(_.devices.map(_.ref)) == n.inventory.map(_.devices.map(_.ref))
              )
            )
        val anchors =
          if (inbox) inboxAnchors(state, popup)
          else if (stable && sheet.scrollOffset("networks") > 0)
            sheet.visibleItems("networks")(id =>
              id.startsWith("/") || id.startsWith("open-") || id.startsWith("link-")
            )
          else Vector.empty
        val expanding = inbox && last.exists { p =>
          popup.expanded.exists(id => !p.expanded.contains(id)) ||
          !popup.expandedGroups.subsetOf(p.expandedGroups)
        }
        val panel =
          new PanelView(
            state,
            popup,
            area,
            metrics,
            trayLayout,
            prior,
            inboxArrivals.size,
            expanding,
            stable,
          )
        val switchingTab = sameHub && last.exists(_.panel != popup.panel)
        if (
          popup.panel == Panel.Tray || (!sameHub && last.forall(
            _.panel != popup.panel
          )) || resized || anchorY.isEmpty
        )
          anchorY = Some(anchor(popup, area))
        sheet.update(panel.view) { preferred =>
          frame = panel.frame(preferred, anchorY.getOrElse(area.h / 2))
          frame.size
        }
        if (network && !wasNetworkOverview && popup.network.pending.isEmpty)
          sheet.scrollTo("networks", networkOffset)
        if (anchors.nonEmpty) sheet.restoreAnchor(if (network) "networks" else "inbox", anchors)
        val switching = last.exists(_.panel != popup.panel)
        val confirming = popup.panel == Panel.Session && popup.confirm != last.flatMap(_.confirm)
        if (switching || confirming || (settings && state.editor.exists(_.popupMenu.nonEmpty)))
          hideHint()
        if (!theme.motion || resized || progress != 1) settleFrame()
        else if (switching) {
          val far = (frame.cy - previousFrame.cy).abs > 240
          resizeFrom(previousFrame, now, if (far) Spring.Layout else Spring.Resize)
          if (!switchingTab) {
            blend.snap(0)
            blend.to(1, now, Spring.Feedback)
          }
        } else if (popup.searchable && last.exists(_.searchable) && frame.size != oldSize)
          resizeFrom(previousFrame, now, Spring.Resize)
        else if (geometry.target != frame) settleFrame()
        if (settings) {
          state.editor
            .foreach(e =>
              preferences.SettingsPanel
                .focus(sheet, e, last.flatMap(_.editor), state.wallpaper(e.output), position)
            )
          if (state.reloadError.isDefined && before.flatMap(_.reloadError) != state.reloadError)
            sheet.reveal("reload-error")
        } else if (popup.panel == Panel.Tray)
          trayPositions.entered(sheet, popup, last, trayPosition)
        else if (popup.panel == Panel.Calendar) {
          val view = popup.clockView
          if (view.search.nonEmpty) {
            val old = last.flatMap(_.clockView.search)
            if (old.isEmpty) sheet.requestFocus("city-query")
            if (old != view.search) sheet.scrollTo("city-results", 0)
          } else
            before.foreach { old =>
              val book = state.time.book
              if (book.zones.size > old.time.book.zones.size)
                sheet.reveal("world-" + book.zones.last)
              if (book.alarms.size > old.time.book.alarms.size)
                sheet.reveal("edit-alarm-" + (book.alarms.size - 1))
              if (state.time.watch.laps.size > old.time.watch.laps.size)
                sheet.scrollTo("laps", 0)
            }
        } else if (popup.panel == Panel.Wallpaper) {
          val current = state.wallpaper(name)
          if (
            last.forall(_.panel != Panel.Wallpaper) || before.exists(
              _.bar(name).wallpaper != bar.wallpaper
            )
          ) {
            val index = bar.wallpaperPlaylist.items.indexOf(current)
            if (index >= 0) sheet.reveal("background-" + index)
            else sheet.scrollTo("wallpapers", 0)
          }
        } else if (popup.panel == Panel.Network) {
          val previous = last.flatMap(_.network.focus)
          popup.network.focus
            .filter(_ => previous.isEmpty)
            .foreach(id => sheet.requestFocus(id, showRing = id == "cancel" || id == "join"))
        } else if (
          popup.panel == Panel.Notifications && popup.noticeMenu != last.flatMap(_.noticeMenu)
        )
          popup.noticeMenu.foreach(id => sheet.reveal("notice-menu-" + id))
        else if (popup.searchable) {
          val repinned =
            popup.appList && before.exists(_.settings.favorites != state.settings.favorites)
          if (
            repinned || last.forall(p =>
              p.panel != popup.panel || p.query != popup.query || p.openGroup != popup.openGroup ||
                (p.selected >= 0 && popup.selected < 0)
            )
          ) sheet.requestFocus("query")
          if (changed || repinned) {
            if (popup.selected == 0) sheet.scrollTo("results", 0)
            panel.selectedKey.foreach(sheet.reveal)
          }
        } else if (confirming) {
          if (popup.confirm.nonEmpty) sheet.requestFocus("cancel", showRing = true)
          else last.flatMap(_.confirm).foreach(p => sheet.requestFocus(p.toString, showRing = true))
        }
      }
    }
    val options = state.settings.services
    val moved = before.exists(_.settings.services.toastPosition != options.toastPosition)
    if (
      resized || toastSize != toastArea || recolor || before.forall(m =>
        m.settings.services != options || m.toasts != state.toasts || m.trial != state.trial ||
          m.toastCapacity != state.toastCapacity ||
          m.inbox != state.inbox || m.apps != state.apps
      )
    ) {
      toastSize = toastArea
      stack.update(state, state.banners(name), toastArea, railArea.h, now, moved || resized)
    }
    last = current
    previous = Some(state)
  }

  /** Compute both halves before either surface draws. A delayed frame callback still needs the last
   *  change even when the spring has already settled.
   */
  def advanceSheet(now: Long): Option[Attachment.Shape] = {
    val wasShowing = showing
    reveal.advance(now)
    val next = Option.when(showing && progress > 0) {
      Attachment(bar, sheetSize.h, theme.radius.toFloat)
        .shape(sheetSize.w, paintedFrame(now), progress)
    }
    if (next != sheetShape) sheet.invalidate()
    sheetShape = next
    if (wasShowing && !showing) sheet.reset()
    next
  }

  def railNeedsFrame(shape: Option[Attachment.Shape]): Boolean =
    rail.needsFrame || shape != railShape

  def paintRail(
      c: Canvas,
      now: Long,
      shape: Option[Attachment.Shape],
      covered: Option[(Rect, Float)] = None,
  ): Unit = {
    railShape = shape
    rail.advance(now)
    if (bar.enabled) {
      Chrome.background(c, railSize, bar, theme, shape)
      // Fade the covered modules, never paint a rectangular patch over the shared background.
      covered match {
        case None => rail.paint(c)
        case Some((strip, amount)) =>
          c.saved { c.clipOut(strip); rail.paint(c) }
          if (amount < 1) c.saved {
            c.clip(strip)
            c.opacity(strip, 1 - amount)(rail.paint(c))
          }
      }
    }
  }

  private def railHintsEnabled = bar.enabled && !showing && !previous.exists(_.popup.isDefined)

  def railHint: Option[(Tooltip, Float)] =
    hint.filter(h => h.scene == rail && railHintsEnabled).map(h => h.tip -> h.anchor.cy)

  def paintSheet(c: Canvas, now: Long): Unit = {
    // A delayed frame callback must still paint the end of a transition preview.
    sheetTime = now
    sheet.advance(now)
    val alpha = blend.advance(now)
    visible = sheetShape.fold(Rect(0, 0, 0, 0))(_.visible)
    sheetShape.foreach { s =>
      drawn = s.panel
      origin = Point(drawn.x + s.slide, drawn.y + (1 - alpha) * 5)
      Chrome.attached(c, s, theme) {
        c.translate(drawn.x, origin.y)
        c.opacity(frame.size.bounds, alpha)(sheet.paint(c))
      }
    }
    if (progress == 1) hint.filter(_.scene == sheet).foreach { h =>
      val anchor = h.anchor.offset(origin.x, origin.y)
      c.saved {
        c.translate(0, (if (anchor.y >= drawn.y + 52) 4 else -4) * (1 - hintAmount))
        c.opacity(drawn, hintAmount)(Chrome.bubble(c, drawn, theme, h.tip, anchor, hintDetail))
      }
    }
  }

  def paintToast(c: Canvas, now: Long): Unit = {
    toast.advance(now)
    toast.paint(c)
  }

  private def hideHint(): Unit = dwell = None

  // Key the rail by control so live readings and the running timer can change under the pointer.
  private def tipKey(scene: Scene[Message], tip: Tooltip): String =
    if (scene == rail) scene.hovered.filter(_.nonEmpty).getOrElse(tip.title) else tip.title

  def hintDeadline: Long = dwell.fold(Long.MaxValue) { d =>
    if (hintTime < d.showAt) d.showAt
    else if (hintTime < d.expandAt) d.expandAt
    else Long.MaxValue
  }
  def showHint(now: Long): Unit = {
    hintTime = now
    val next = for {
      d <- dwell
      if now >= d.showAt
      scene <- over
      (tip, r) <- scene.tooltip if tipKey(scene, tip) == d.key
    } yield Hint(scene, tip, r)
    if (next.isEmpty && dwell.exists(_.showAt <= now)) hideHint()
    val previous = hint
    val amount = hintAmount
    val detail = hintDetail
    next.foreach { h =>
      // A delayed frame can skip the end of the previous dismissal.
      if (hintReveal.target == 0) hintExpand.snap(0)
      hint = Some(h)
      val showGestures = h.tip.gestures.nonEmpty && dwell.exists(_.expandAt <= now)
      hintExpand.to(if (showGestures) 1 else 0, now, Spring.Control, theme.motion)
    }
    hintExpand.advance(now)
    hintReveal.to(if (next.isDefined) 1 else 0, now, Spring.Feedback, theme.motion)
    hintReveal.advance(now)
    if (next.isEmpty && hintAmount == 0) {
      hint = None
      hintExpand.snap(0)
    }
    // A slow first configure can skip directly to rest. Publish that last frame too.
    hintChanged = previous != hint || amount != hintAmount || detail != hintDetail
    if (hintDirty) {
      if (previous.exists(_.scene == sheet) || hint.exists(_.scene == sheet)) sheet.invalidate()
    }
  }
  def leave(): Unit = {
    hideHint()
    over.foreach(_.leave())
    over = None
  }

  def pointer(scene: Scene[Message], point: Point, now: Long): Option[Message] = {
    if (!over.contains(scene)) {
      leave()
      over = Some(scene)
    }
    val action = scene.move(point, now)
    val eligible = (scene == rail && railHintsEnabled) ||
      (scene == sheet && showing && !closing)
    val next = scene.tooltip.filter(_ => eligible).map(_._1)
    if (next.map(tipKey(scene, _)) != dwell.map(_.key)) {
      dwell = next.map { tip =>
        val expand =
          if (tip.gestures.nonEmpty) now + gestureDelay else Long.MaxValue
        Dwell(tipKey(scene, tip), now + hintDelay, expand)
      }
    }
    action
  }

  def button(
      button: PointerButton,
      down: Boolean,
      now: Long = System.nanoTime(),
  ): Option[Message] = {
    hideHint()
    over.flatMap { scene =>
      // The confirmation button can appear under the pointer that opened it.
      val repeated = down && scene == sheet && sheet.hovered.contains("confirm") &&
        confirmGuard.exists { (origin, until) =>
          now < until && sheet.pointerPosition.exists(p =>
            math.hypot(p.x - origin.x, p.y - origin.y) < 8
          )
        }
      if (repeated) None
      else if (down) scene.press(button, now)
      else {
        val action = scene.release(button, now)
        action match {
          case Some(Message.Confirm(Some(_)) | Message.Configure(preferences.Edit.RequestReset)) =>
            confirmGuard = scene.pointerPosition.map(_ -> (now + 400000000L))
          case _ => ()
        }
        action
      }
    }
  }
  def wheel(delta: Float): Option[Message] = {
    // An active adjustment needs the reading only, until the pointer leaves this control.
    if (over.contains(rail)) dwell = dwell.map(_.copy(expandAt = Long.MaxValue))
    over.flatMap(_.wheel(delta))
  }
  def overEditor: Boolean = over.exists(_.overEditor)
  def hovering: Boolean = over.exists(_.overButton)
}
