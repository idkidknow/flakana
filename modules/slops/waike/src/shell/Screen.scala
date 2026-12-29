package waike.shell

import waike.config.{Bar, Module, OsdPosition, OsdSettings, Side, Theme, ToastPosition}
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
  val toast = new Scene[Message](metrics, theme.motion, theme.colors.muted.opacity(.55f))
  val indicator = new Scene[Nothing](metrics, theme.motion)
  private var lastIndicator = Option.empty[(Indicator, Size, OsdSettings)]
  private var last = Option.empty[Popup]
  private var previous = Option.empty[Model]
  private var railSize = Size(0, 0)
  private var sheetSize = Size(0, 0)
  private var toastSize = Size(0, 0)
  private var frame = Rect(0, 0, 0, 0)
  private case class Transition(start: Rect, time: Long, fade: Boolean)
  private var glide = Option.empty[Transition]
  private var drawn = frame
  private var origin = frame.origin
  private var requestedHeight = 100
  def bannerHeight: Int = requestedHeight
  private var sheetTime = 0L
  private var paintTime = 0L
  private var countdown = false
  private var nextTick = Long.MaxValue
  private var toastMotion = Map.empty[Int, Appearance[Int]]
  private var cards = Vector.empty[(Int, Rect)]
  def toastRegions: Vector[Rect] = cards.map(_._2)
  def toastAt(p: Point): Option[Int] = cards.collectFirst { case (id, r) if r.contains(p) => id }
  private val indicatorMotion = new Appearance[Gauge](theme.motion)
  private var anchorY = Option.empty[Float]
  private var target = 0f
  private var from = 0f
  private var started = 0L
  private var progress = 0f
  private var over = Option.empty[Scene[Message]]
  private var overSince = 0L
  private var lastTip = Option.empty[String]
  private var hintShown = false
  private val hintDelay = 340000000L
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
  def toastDirty(now: Long): Boolean = {
    val due = countdown && now >= nextTick
    if (due) nextTick = now + 40000000L
    due || toast.needsFrame || toastMotion.valuesIterator.exists(_.needsFrame(now))
  }
  def indicatorDirty(now: Long): Boolean = indicator.needsFrame || indicatorMotion.needsFrame(now)
  def deadline(now: Long): Long =
    toastMotion.valuesIterator.foldLeft(
      hintDeadline.min(nextTick).min(indicatorMotion.deadline(now))
    )((d, m) => d.min(m.deadline(now)))
  def showing = target > 0 || progress > 0
  def closing = target == 0 && progress > 0
  def animating = progress != target || glide.nonEmpty ||
    last
      .filter(_.panel == Panel.Settings)
      .flatMap(_.editor)
      .exists(_.transitionEnd > sheetTime)
  def visibleBounds: Rect = {
    val w = drawn.w * progress
    if (bar.side == Side.Right) drawn.copy(x = drawn.right - w, w = w) else drawn.copy(w = w)
  }
  def contentOrigin: Point = origin

  private def elapsed(now: Long) =
    glide.fold(1f)(g => ((now - g.time) / (if (g.fade) 164000000f else 112000000f)).max(0).min(1))
  def paintedFrame(now: Long): Rect = glide.fold(frame) { g =>
    val start = g.start
    val t = elapsed(now)
    val k = 1 - (1 - t) * (1 - t) * (1 - t)
    def lerp(a: Float, b: Float): Float = a + (b - a) * k
    Rect(
      lerp(start.x, frame.x),
      lerp(start.y, frame.y),
      lerp(start.w, frame.w),
      lerp(start.h, frame.h),
    )
  }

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
    val changed = current != last
    sheetSize = area
    if (railArea != railSize || recolor || before.forall(railChanged(_, state))) {
      railSize = railArea
      rail.update(new Rail(state, name, railSize).view, railSize)
    }
    if (current.nonEmpty != last.nonEmpty) {
      glide = None
      from = progress
      target = if (current.isDefined) 1 else 0
      started = now
      if (!theme.motion) progress = target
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
            m.inbox != state.inbox || m.slides != state.slides || m.connected != state.connected || m.apps != state.apps || m.saveError != state.saveError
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
        if (resized || settings || switchingTab) glide = None
        if (last.exists(p => p.panel != popup.panel || p.confirm != popup.confirm)) {
          hideHint()
          if (theme.motion && !resized && progress == 1 && !switchingTab) {
            val start =
              if (
                (frame.cy - previousFrame.cy).abs <= 240 && !settings && !last.exists(
                  _.panel == Panel.Settings
                )
              ) previousFrame
              else frame.copy(y = frame.y + (previousFrame.cy - frame.cy).sign * 14)
            glide = Some(Transition(start, now, fade = true))
          }
        } else if (
          popup.searchable && progress == 1 && theme.motion && !resized &&
          last.exists(_.searchable) && frame.size != oldSize
        ) {
          glide = Some(Transition(previousFrame, now, fade = false))
        }
        if (settings)
          state.editor
            .foreach(e =>
              preferences.SettingsPanel
                .focus(sheet, e, last.flatMap(_.editor), state.wallpaper(e.output))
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
    countdown = options.toastCountdown && banners.exists(t =>
      t.notice.nonEmpty && !t.sticky && t.pausedAt.isEmpty
    )
    if (!countdown) nextTick = Long.MaxValue
    else if (nextTick == Long.MaxValue) nextTick = now
    if (banners.isEmpty) {
      if (cards.nonEmpty) toast.reset()
      cards = Vector.empty
      toastMotion = Map.empty
    } else if (
      resized || toastSize != toastArea || recolor || cards.isEmpty || before.forall(m =>
        m.settings.services != options || m.toasts != state.toasts ||
          m.inbox != state.inbox || m.apps != state.apps || m.popup != state.popup
      )
    ) {
      toastSize = toastArea
      val bottom = options.toastPosition == ToastPosition.BottomLeft ||
        options.toastPosition == ToastPosition.BottomRight
      val ordered = if (bottom) banners.reverse else banners
      val room = (railArea.h - 32).max(100) + 8 * (ordered.size - 1)
      val expanded = ordered.count(_.expanded)
      val collapsedHeight = (room / ordered.size).min(if (expanded > 0) 184f else room)
      val expandedHeight = (room - collapsedHeight * (ordered.size - expanded)) / expanded.max(1)
      toastMotion = ordered.map { t =>
        val motion = toastMotion.getOrElse(t.id, new Appearance[Int](theme.motion))
        motion.update(Some((t.id, t.deadline)), now)
        t.id -> motion
      }.toMap
      val views = ordered.map { t =>
        val motion = toastMotion(t.id)
        val queued = if (t == banners.last) state.toasts.waiting.count(_.output == name) else 0
        Banner
          .toast(t, state, metrics, toastSize.w, paintTime, queued)
          .maxHeight((if (t.expanded) expandedHeight else collapsedHeight).floor)
          .layer { (c, r, draw) =>
            val a = motion.opacity(paintTime)
            c.saved {
              c.translate(0, (if (bottom) 7 else -7) * (1 - a))
              c.opacity(r, a)(draw())
            }
          }
      }
      toast.update(View.column(-8)(views*).keyed("stack")) { size =>
        requestedHeight = size.h.ceil.toInt.max(1)
        Size(toastSize.w, requestedHeight.toFloat)
      }
      cards = ordered.flatMap(t => toast.bounds(t.key).map(r => t.id -> r.inset(10)))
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

  def railHint: Option[(String, Int)] =
    if (bar.enabled && hintShown && !showing && over.contains(rail))
      rail.tooltip.map { (text, r) =>
        val y = (r.cy - Chrome.hintHeight / 2).min(railSize.h - Chrome.hintHeight).max(0).round
        (text, y)
      }
    else None

  def paintSheet(c: Canvas, now: Long): Unit = {
    // A delayed frame callback must still paint the end of a transition preview.
    sheetTime = now
    if (progress != target) {
      val duration = if (target == 0) 155000000f else 210000000f
      val t = ((now - started) / duration).max(0).min(1)
      val ease = if (target == 0) t * t * (3 - 2 * t) else 1 - (1 - t) * (1 - t) * (1 - t)
      progress = if (t == 1) target else from + (target - from) * ease
    }
    sheet.advance(now)
    val phase = elapsed(now)
    val blend = if (glide.exists(_.fade)) phase else 1f
    drawn = paintedFrame(now)
    val offset = drawn.w * (1 - progress) * (if (bar.side == Side.Right) 1 else -1)
    origin = Point(drawn.x + offset, drawn.y + (1 - blend) * 5)
    if (phase == 1) glide = None
    Chrome.attached(c, drawn, bar.side, panelTheme, progress) {
      c.translate(drawn.x, drawn.y + (1 - blend) * 5)
      c.opacity(frame.size.bounds, (blend * 1.35f).min(1f))(sheet.paint(c))
    }
    // Release closures retaining the undo history after the exit animation.
    if (!showing) sheet.reset()
    if (hintShown && over.contains(sheet) && progress == 1) sheet.tooltip.foreach { (text, r) =>
      Chrome.bubble(c, frame, panelTheme, text, r.offset(frame.x, frame.y))
    }
  }

  def paintToast(c: Canvas, now: Long): Unit = {
    paintTime = now
    toast.advance(now)
    toast.paint(c)
  }

  private def hideHint(): Unit = {
    if (hintShown && over.contains(sheet)) sheet.invalidate()
    lastTip = None
    hintShown = false
  }

  def hintDeadline: Long =
    if (lastTip.nonEmpty && !hintShown && !closing) overSince + hintDelay else Long.MaxValue
  def showHint(now: Long): Unit = if (now >= hintDeadline) {
    hintShown = true
    if (over.contains(sheet)) sheet.invalidate()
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
    val next =
      if ((scene == rail && !showing) || (scene == sheet && showing)) scene.tooltip.map(_._1)
      else None
    if (next != lastTip) {
      if (hintShown) scene.invalidate()
      overSince = now
      lastTip = next
      hintShown = false
    }
    action
  }

  def button(button: PointerButton, down: Boolean): Option[Message] = {
    hideHint()
    over.flatMap(s => if (down) s.press(button) else s.release(button))
  }
  def wheel(delta: Float): Option[Message] = over.flatMap(_.wheel(delta))
  def overEditor: Boolean = over.exists(_.overEditor)
  def hovering: Boolean = over.exists(_.overButton)
}
