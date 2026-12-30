package waike.shell

import waike.config.{Bar, Module, OsdPosition, OsdSettings, Side, Theme}
import waike.graphics.*
import waike.shell.panels.PanelView
import waike.ui.*

private[waike] final class Screen(
    val name: String,
    private var bar: Bar,
    initialTheme: Theme,
    metrics: Metrics,
) {
  private var theme = initialTheme
  private var panelTheme = theme
  val rail = new Scene[Message](metrics, theme.motion, theme.colors.muted.opacity(.55f))
  val sheet = new Scene[Message](metrics, theme.motion, theme.colors.muted.opacity(.55f))
  private val settingsPositions = new preferences.SettingsPanel.Positions
  val toast = new Scene[Message](metrics, theme.motion, theme.colors.muted.opacity(.55f))
  val indicator = new Scene[Nothing](metrics, theme.motion)
  private var lastIndicator = Option.empty[(Indicator, Size, OsdSettings)]
  private var last = Option.empty[Popup]
  private var previous = Option.empty[Model]
  private var railSize = Size(0, 0)
  private var sheetSize = Size(0, 0)
  private var toastSize = Size(0, 0)
  private var frame = Rect(0, 0, 0, 0)
  private val geometry = new SpringRect(frame)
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
  private val indicatorMotion = new Appearance[Gauge](theme.motion)
  private var anchorY = Option.empty[Float]
  private val reveal = new Spring()
  private def progress = reveal.value
  private var over = Option.empty[Scene[Message]]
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
        val page = sheet.bounds("results").fold(1)(r => (r.h / PanelView.resultStride).round.max(1))
        Some(Select((popup.selected + page * direction).min(rows.size - 1).max(0)))
      case Key.Up if sheet.editing => Some(Select(popup.selected.max(0) - 1))
      case Key.Down if sheet.editing => Some(Select(popup.selected + 1))
      case _ => sheet.key(key)
    }
  }

  def panelBounds: Rect = frame
  def railBounds: Rect = if (bar.enabled) Chrome.rail(railSize, bar) else Rect(0, 0, 0, 0)
  def advanceToast(now: Long): Boolean = stack.advance(now)
  def indicatorDirty(now: Long): Boolean = indicator.needsFrame || indicatorMotion.needsFrame(now)
  def deadline(now: Long): Long =
    hintDeadline.min(stack.deadline(now)).min(indicatorMotion.deadline(now))
  def showing = reveal.target > 0 || reveal.moving
  def closing = reveal.target == 0 && reveal.moving
  def animating = reveal.moving || geometry.moving || blend.moving ||
    last
      .filter(_.panel == Panel.Settings)
      .flatMap(_.editor)
      .exists(_.transitionEnd > sheetTime)
  def visibleBounds: Rect = {
    val w = drawn.w * progress
    if (bar.side == Side.Right) drawn.copy(x = drawn.right - w, w = w) else drawn.copy(w = w)
  }
  def contentOrigin: Point = origin

  def paintedFrame(now: Long): Rect = geometry.advance(now)

  private def anchor(popup: Popup, screen: Size): Float = {
    val id = popup.panel match {
      case Panel.Home | Panel.Launcher | Panel.Tools => "launcher"
      case Panel.Windows => "windows"
      case Panel.Controls | Panel.Audio | Panel.Network | Panel.Appearance | Panel.Settings =>
        "status"
      case Panel.Calendar => "clock"
      case Panel.Session => "session"
      case Panel.Notifications => "notifications"
      case Panel.Performance => "stats"
      case Panel.Media => "media"
      case Panel.Tray => popup.tray.fold("tray")(i => "item-" + i.id)
    }
    rail.bounds(id).map(_.cy).getOrElse(screen.h / 2)
  }

  private def railChanged(a: Model, b: Model): Boolean = {
    val left = a.info
    val right = b.info
    def popup(m: Model) = m.popup.filter(_.output == name).map(_.panel)
    a.settings != b.settings ||
    a.notificationServer != b.notificationServer || a.clock != b.clock || a.desktop != b.desktop || a.items != b.items || a.inbox != b.inbox ||
    a.apps != b.apps || a.timer.running != b.timer.running || (a.timer != b.timer && rail.hovered
      .contains("clock")) ||
    a.popup.isDefined != b.popup.isDefined || popup(a) != popup(
      b
    ) || left.machine.battery != right.machine.battery || left.network != right.network ||
    left.sound != right.sound || left.track != right.track ||
    (showStats(
      b
    ) && (left.machine.cpu != right.machine.cpu || left.machine.memory != right.machine.memory))
  }

  def update(state: Model, railArea: Size, area: Size, toastArea: Size, now: Long): Unit = {
    val resized = railArea != railSize || area != sheetSize
    val before = previous
    if (
      !resized && before.exists(
        _ eq state
      ) && (state.toasts.visible.isEmpty || toastSize == toastArea)
    )
      return
    bar = state.bar(name)
    val recolor = state.theme != theme
    if (recolor) {
      theme = state.theme
      lastIndicator = None
    }
    val current = state.popup.filter(_.output == name)
    val position =
      settingsPositions.leaving(sheet, last.flatMap(_.editor), current.flatMap(_.editor))
    if (over.contains(rail) && state.popup.nonEmpty) hideHint()
    val changed = current != last
    sheetSize = area
    if (railArea != railSize || recolor || before.forall(railChanged(_, state))) {
      railSize = railArea
      rail.update(new Rail(state, name, railSize).view, railSize)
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
      panelTheme = if (settings) theme.copy(opacity = theme.opacity.max(.96f)) else theme
      if (settings && last.isEmpty) sheet.reset()
      // Rebuilding favorites on every clock tick scans the installed app list.
      val dirty =
        if (settings)
          changed || recolor ||
          before.forall(m =>
            m.inbox != state.inbox || m.slides != state.slides || m.connected != state.connected ||
              m.apps != state.apps || m.saves != state.saves || m.reloadError != state.reloadError
          )
        else before.forall(_ != state)
      if (resized || dirty) {
        val previousFrame = paintedFrame(now)
        val oldSize = frame.size
        val panel = new PanelView(state, popup, area, metrics)
        val sameHub = popup.panel.inHub && last.exists(_.panel.inHub)
        val switchingTab = sameHub && last.exists(_.panel != popup.panel)
        if ((!sameHub && last.forall(_.panel != popup.panel)) || resized || anchorY.isEmpty)
          anchorY = Some(anchor(popup, area))
        sheet.update(panel.view) { preferred =>
          frame = panel.frame(preferred, anchorY.getOrElse(area.h / 2))
          frame.size
        }
        val switching = last.exists(p => p.panel != popup.panel || p.confirm != popup.confirm)
        if (switching || (settings && state.editor.exists(_.fieldMenu.nonEmpty))) hideHint()
        if (!theme.motion || resized || progress != 1) settleFrame()
        else if (switching) {
          val far = (frame.cy - previousFrame.cy).abs > 240
          geometry.to(frame, now, if (far) Spring.Layout else Spring.Resize)
          if (!switchingTab) {
            blend.snap(0)
            blend.to(1, now, Spring.Feedback)
          }
        } else if (popup.searchable && last.exists(_.searchable) && frame.size != oldSize)
          geometry.to(frame, now, Spring.Resize)
        else if (geometry.target != frame) settleFrame()
        if (settings)
          state.editor
            .foreach(e =>
              preferences.SettingsPanel
                .focus(sheet, e, last.flatMap(_.editor), state.wallpaper(e.output), position)
            )
        else if (popup.panel == Panel.Appearance && last.forall(_.panel != Panel.Appearance))
          sheet.reveal("color-" + state.settings.theme.preset)
        else if (popup.panel == Panel.Network) {
          val previous = last.flatMap(_.wifi.focus)
          popup.wifi.focus
            .filter(_ => previous.isEmpty)
            .foreach(id => sheet.requestFocus(id, showRing = id == "cancel" || id == "join"))
        } else if (
          popup.panel == Panel.Notifications && popup.noticeMenu != last.flatMap(_.noticeMenu)
        )
          popup.noticeMenu.foreach(id => sheet.reveal("notice-menu-" + id))
        else if (popup.searchable) {
          if (
            last.forall(p =>
              p.panel != popup.panel || p.query != popup.query || p.openGroup != popup.openGroup ||
                (p.selected >= 0 && popup.selected < 0)
            )
          ) sheet.requestFocus("query")
          if (changed) panel.selectedKey.foreach(sheet.reveal)
        } else if (popup.confirm.nonEmpty && last.flatMap(_.confirm) != popup.confirm)
          sheet.requestFocus("cancel", showRing = true)
      }
    }
    val options = state.settings.services
    val banners = state.toasts.on(name).filter(t => current.isEmpty || t.notice.isEmpty)
    indicatorMotion.update(
      state.indicator.filter(_.output == name).map(i => (i.gauge, i.until)),
      now,
    )
    val moved = before.exists(_.settings.services.toastPosition != options.toastPosition)
    if (
      resized || toastSize != toastArea || recolor || before.forall(m =>
        m.settings.services != options || m.toasts != state.toasts ||
          m.inbox != state.inbox || m.apps != state.apps || m.popup != state.popup
      )
    ) {
      toastSize = toastArea
      stack.update(state, banners, toastArea, railArea.h, now, moved || resized || current.nonEmpty)
    }
    last = current
    previous = Some(state)
  }

  def updateIndicator(data: Indicator, size: Size, osd: OsdSettings): Unit = {
    val key = (data, size, osd)
    if (size.h > 0 && !lastIndicator.contains(key)) {
      lastIndicator = Some(key)
      indicator.update(Banner.indicator(data, theme, osd.percentage), size)
    }
  }

  def paintIndicator(c: Canvas, now: Long): Unit =
    lastIndicator.foreach { (_, area, osd) =>
      val travel = osd.position match {
        case OsdPosition.Top => -10f
        case OsdPosition.Center => 0f
        case OsdPosition.Bottom => 10f
      }
      indicatorMotion.paint(c, area, indicator, now, travel)
    }

  def paintRail(c: Canvas, now: Long): Unit = {
    rail.advance(now)
    if (bar.enabled) rail.paint(c)
  }

  private def railHintsEnabled = bar.enabled && !showing && !previous.exists(_.popup.isDefined)

  def railHint: Option[(Tooltip, Int)] =
    hint.filter(h => h.scene == rail && railHintsEnabled).map { h =>
      val y = (h.anchor.cy - Chrome.hintHeight / 2).min(railSize.h - Chrome.hintHeight).max(0).round
      (h.tip, y)
    }

  def paintSheet(c: Canvas, now: Long): Unit = {
    // A delayed frame callback must still paint the end of a transition preview.
    sheetTime = now
    reveal.advance(now)
    sheet.advance(now)
    val alpha = blend.advance(now)
    drawn = paintedFrame(now)
    val offset = drawn.w * (1 - progress) * (if (bar.side == Side.Right) 1 else -1)
    origin = Point(drawn.x + offset, drawn.y + (1 - alpha) * 5)
    Chrome.attached(c, drawn, bar.side, panelTheme, progress) {
      c.translate(drawn.x, drawn.y + (1 - alpha) * 5)
      c.opacity(frame.size.bounds, alpha)(sheet.paint(c))
    }
    // Release closures retaining the undo history after the exit animation.
    if (!showing) sheet.reset()
    if (progress == 1) hint.filter(_.scene == sheet).foreach { h =>
      val anchor = h.anchor.offset(origin.x, origin.y)
      c.saved {
        c.translate(0, (if (anchor.y >= drawn.y + 52) 4 else -4) * (1 - hintAmount))
        c.opacity(drawn, hintAmount)(Chrome.bubble(c, drawn, panelTheme, h.tip, anchor, hintDetail))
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
    val action = scene.move(point)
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

  def button(button: PointerButton, down: Boolean): Option[Message] = {
    hideHint()
    over.flatMap(s => if (down) s.press(button) else s.release(button))
  }
  def wheel(delta: Float): Option[Message] = {
    // An active adjustment needs the reading only, until the pointer leaves this control.
    if (over.contains(rail)) dwell = dwell.map(_.copy(expandAt = Long.MaxValue))
    over.flatMap(_.wheel(delta))
  }
  def overEditor: Boolean = over.exists(_.overEditor)
  def hovering: Boolean = over.exists(_.overButton)
}
