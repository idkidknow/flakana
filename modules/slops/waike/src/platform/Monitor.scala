package waike.platform

import cats.effect.{IO, Resource}
import cats.effect.std.NonEmptyHotswap
import cats.syntax.all.*
import waike.config.{Background, Bar, Side, Transitions}
import waike.graphics.*
import waike.shell.preferences.{Edit, SettingsPanel}
import waike.shell.*
import waike.ui.{Key, PointerButton}

/** Long-lived layer slots are owned by the output. A hidden panel has no wl_surface, input region,
 *  keyboard focus, callback or EGL buffers.
 */
private final class Slot[A] private (slot: NonEmptyHotswap[IO, Option[A]]) {
  private var value = Option.empty[A]
  def current: Option[A] = value
  def clear: IO[Unit] = slot.clear *> IO { value = None }
  def show(enabled: Boolean, replace: Boolean = false)(open: => Resource[IO, A]): IO[Unit] =
    IO.defer {
      if (enabled == value.isDefined && !(enabled && replace)) IO.unit
      else if (enabled) slot.swap(open.map(Some(_))) *> slot.get.use(a => IO { value = a })
      else clear
    }
}

private object Slot {
  def empty[A]: Resource[IO, Slot[A]] = NonEmptyHotswap.empty[IO, A].map(new Slot(_))
}

private final class Monitor(
    val output: Output,
    session: Session,
    platform: Platform,
    backdrop: WallpaperTransition,
    rail: Layer,
    wallpaper: Slot[Layer],
    sheet: Slot[Layer],
    toast: Slot[Layer],
    indicator: Slot[Layer],
    hint: Slot[Layer],
    mapLayer: Slot[Layer],
) {
  val name = output.name
  private def bar = session.model.bar(name)
  val screen = new Screen(name, bar, session.model.theme, platform.graphics)
  val workspaceMap = new WorkspaceMap(name, screen.rail, platform.graphics)
  private val osdOverlay = new OsdOverlay(platform.graphics)
  private var overMap = false
  private var position = Option.empty[Point]
  private var overSheet = false
  private var overRail = false

  def previews: Iterator[WindowCapture.Request] = mapLayer.current.iterator.flatMap { layer =>
    val height = WorkspaceMap.previewHeight(layer.bufferScale)
    workspaceMap.demand.iterator.map(w => WindowCapture.Request(w, height))
  }

  def layers: List[Layer] =
    rail :: List(
      wallpaper.current,
      sheet.current,
      toast.current,
      indicator.current,
      hint.current,
      mapLayer.current,
    ).flatten

  def active = session.model.popup.filter(_.output == name)
  def deadline: Long = {
    val now = System.nanoTime()
    screen.deadline(now).min(workspaceMap.deadline).min(osdOverlay.deadline(now))
  }
  def leave(): Unit = {
    workspaceMap.leave(System.nanoTime())
    overMap = false
    position = None
    overSheet = false
    overRail = false
    screen.leave()
  }

  private def layout(): Unit = if (rail.size.h > 0) {
    val area = sheet.current.map(_.size).filter(_.h > 0).getOrElse(Size(900, rail.size.h))
    val toastSize = toast.current.map(_.size).filter(_.w > 0).getOrElse(Size(376, 100))
    screen.update(session.model, rail.size, area, toastSize, System.nanoTime())
  }

  private def emit(
      action: Option[Message],
      select: Session.Selection = Session.unavailable,
      activate: Session.Activation = Session.noToken,
  ): IO[Unit] =
    action.traverse_(message => session.dispatch(name, message, select, activate) *> IO(layout()))

  def move(layer: Layer, point: Point): IO[Unit] = IO.defer {
    position = Some(point)
    val space =
      if (bar.side == Side.Right && layer.role == Role.Sheet) layer.size.w - rail.size.w else 0f
    val local = Point(point.x - space, point.y)
    val frame = screen.visibleBounds
    val now = System.nanoTime()
    overRail =
      layer.role == Role.Rail || (layer.role == Role.Sheet && screen.railBounds.contains(local))
    overSheet = layer.role == Role.Sheet && frame.contains(point)
    overMap = layer.role == Role.WorkspaceMap
    if (overMap) IO(workspaceMap.move(point, now))
    else if (layer.role == Role.Toast) {
      session.hover(screen.toastAt(point))
      emit(screen.pointer(screen.toast, point, now))
    } else if (screen.sheet.capturing || (overSheet && !screen.rail.capturing))
      emit(screen.pointer(screen.sheet, point - screen.contentOrigin, now))
    else if (overRail || screen.rail.capturing) {
      val action = screen.pointer(screen.rail, local, now)
      workspaceMap.onRail(now)
      emit(action)
    } else IO(screen.leave())
  }

  def button(
      layer: Layer,
      button: PointerButton,
      down: Boolean,
      select: Session.Selection,
      activate: Session.Activation,
  ): IO[Unit] = IO.defer {
    // An animation can move the hit target under a stationary pointer.
    val recheck = if (down) position.traverse_(move(layer, _)) else IO.unit
    recheck *> IO.defer {
      if (overMap) emit(workspaceMap.button(button, down), select, activate)
      else if (
        overRail && layer.role == Role.Rail && workspaceMap.railButton(
          button,
          down,
          System.nanoTime(),
        )
      ) IO.unit
      else if (layer.role == Role.Sheet && down && !overRail && !overSheet)
        if (session.model.editor.exists(_.fieldMenu.nonEmpty))
          emit(Some(Message.Configure(Edit.DismissField)))
        else emit(Some(Message.Close))
      else emit(screen.button(button, down), select, activate)
    }
  }

  def wheel(delta: Float): IO[Unit] = IO.defer {
    if (overMap) IO(workspaceMap.wheel(delta))
    else emit(screen.wheel(delta))
  }

  def key(key: Key): IO[Unit] = keyEvent(key, Session.unavailable)

  def keyEvent(
      input: Key,
      select: Session.Selection,
      activate: Session.Activation = Session.noToken,
  ): IO[Unit] = IO.defer {
    active.traverse_ { popup =>
      val key = if (input == Key.ShiftEnter && !popup.searchable) Key.Enter else input
      val action = key match {
        case Key.Escape if screen.sheet.reordering => screen.sheet.key(Key.Escape)
        case _ if popup.panel == Panel.Settings =>
          val model = session.model
          if (key == Key.Find && model.editor.exists(_.searching)) {
            screen.sheet.requestFocus("settings-filter")
            screen.sheet.key(Key.SelectAll)
          }
          model.editor
            .flatMap(e => SettingsPanel.key(e, key, screen.sheet.editing))
            .map(Message.Configure.apply)
            .orElse(screen.sheet.key(key))
        case Key.Preferences => Some(Message.Show(Panel.Settings))
        case Key.Enter
            if popup.panel == Panel.Network && screen.sheet.focused.contains("ssid") &&
              screen.sheet.bounds("password").isDefined =>
          screen.sheet.requestFocus("password")
          None
        case _ if popup.panel == Panel.Network =>
          popup.wifi
            .key(key, screen.sheet.editing)
            .orElse(key match {
              case Key.Escape => Some(Message.Close)
              case Key.Backspace if !screen.sheet.editing => Some(Message.Show(Panel.Controls))
              case _ => screen.sheet.key(key)
            })
        case Key.SwitchTab if popup.panel.inHub => Some(Message.Show(popup.panel.nextTab))
        case _ if popup.searchable => screen.searchKey(session.model, popup, key)
        case Key.Escape if popup.confirm.isDefined => Some(Message.Confirm(None))
        case Key.Escape => Some(Message.Close)
        case Key.Backspace if popup.panel == Panel.Audio || popup.panel == Panel.Appearance =>
          Some(Message.Show(Panel.Controls))
        case Key.Left | Key.Right
            if popup.panel == Panel.Appearance &&
              screen.sheet.focused.forall(k => k == "wallpaper-prev" || k == "wallpaper-next") =>
          Some(Message.ChangeWallpaper(if (key == Key.Left) -1 else 1))
        case Key.Find if popup.panel == Panel.Tools => Some(Message.Show(Panel.Launcher))
        case Key.Text(text) if popup.panel == Panel.Tools => Some(Message.Query(text))
        case _ => screen.sheet.key(key)
      }
      emit(action, select, activate)
    }
  }

  def draw(
      now: Long,
      pictures: WallpaperImages,
      loaded: Option[String],
      images: Map[Long, WindowImage],
  ): IO[Unit] = IO.defer {
    if (loaded.nonEmpty) sheet.current.foreach(_.invalidate())
    val model = session.model
    val osd = model.settings.services.indicators
    val reading = model.indicator.filter(_.output == name)
    val open = active.isDefined
    val notify = model.toasts.visible.exists(t => t.output == name && (!open || t.notice.isEmpty))
    val source = model.wallpaper(name)
    val transition = if (model.theme.motion) bar.wallpaperTransitions else Transitions.none
    val next = Option.when(source != Background.External)(source -> model.theme.colors)
    for {
      _ <- wallpaper.show(next.isDefined)(Layer.open(platform, output, bar, Role.Wallpaper))
      _ <- sheet.show(open || screen.showing)(Layer.open(platform, output, bar, Role.Sheet))
      _ <- toast.show(notify || screen.toastVisible)(Layer.open(platform, output, bar, Role.Toast))
      _ <- indicator.show(reading.isDefined)(
        Layer.open(platform, output, bar, Role.Indicator, osd)
      )
      _ <- layers.traverse_(_.updateLayout(bar, osd))
      _ <- IO { if (rail.size.h > 0) session.capacity(name, rail.size.h); layout() }
      animate = backdrop.update(
        next,
        transition,
        bar.wallpaperDuration,
        file => wallpaper.current.exists(w => pictures.retain(file, w.pixels)),
      )
      _ <- wallpaper.current.traverse_(w =>
        w.draw(animate || loaded.contains(source.source))(c =>
          backdrop.paint(c, w.size, bar.side, now)
        )
      )
      _ <- IO(screen.showHint(now))
      _ <- rail.draw(screen.rail.needsFrame)(screen.paintRail(_, now))
      _ <- IO(workspaceMap.tick(now, model, model.popup.nonEmpty || screen.showing))
      _ <- mapLayer.show(workspaceMap.visible)(Layer.open(platform, output, bar, Role.WorkspaceMap))
      _ <- mapLayer.current.filter(_.size.w > 0).traverse_ { layer =>
        val frame = workspaceMap.frame(now, model, layer.size, images.keySet)
        layer.mapInput(workspaceMap.input(frame)) *> layer.draw(
          workspaceMap.changed(model, frame),
          Some(workspaceMap.bufferBounds(frame)),
        )(
          workspaceMap.paint(_, model, frame, images)
        )
      }
      railHint = screen.railHint
      _ <- hint.show(railHint.isDefined)(Layer.open(platform, output, bar, Role.Hint))
      _ <- (hint.current, railHint).tupled.traverse_ { (layer, message) =>
        val (tip, y) = message
        layer.showHint(tip.title, y) *> layer.draw(screen.hintDirty) { c =>
          val amount = screen.hintAmount
          c.saved {
            c.translate((if (bar.side == Side.Left) -5 else 5) * (1 - amount), 0)
            c.opacity(layer.size.bounds, amount)(
              Chrome.hint(c, layer.size, bar.side, model.theme, tip, screen.hintDetail)
            )
          }
        }
      }
      _ <- sheet.current.traverse_ { layer =>
        layer.accept(open) *> layer.draw(
          screen.sheet.needsFrame || screen.animating || !screen.showing,
          Some(screen.paintedFrame(now)),
        )(screen.paintSheet(_, now))
      }
      toastDirty = screen.advanceToast(now)
      _ <- toast.current.traverse_(t =>
        t.placeToast(
          screen.bannerHeight,
          model.settings.services.toastPosition,
          screen.toastRegions,
        ) *>
          t.draw(toastDirty)(screen.paintToast(_, now))
      )
      _ <- (indicator.current, reading) match {
        case (Some(layer), Some(data)) =>
          IO(osdOverlay.update(data, layer.size, model, now)) *>
            IO.defer(layer.draw(osdOverlay.needsFrame(now))(osdOverlay.paint(_, now)))
        case _ => IO(osdOverlay.clear(now))
      }
    } yield ()
  }
}

private object Monitor {
  def open(platform: Platform, session: Session, output: Output, bar: Bar): Resource[IO, Monitor] =
    for {
      rail <- Layer.open(platform, output, bar, Role.Rail)
      wallpaper <- Slot.empty[Layer]
      sheet <- Slot.empty[Layer]
      toast <- Slot.empty[Layer]
      indicator <- Slot.empty[Layer]
      hint <- Slot.empty[Layer]
      mapLayer <- Slot.empty[Layer]
      backdrop <- Resource.make(IO(new WallpaperTransition))(t => IO(t.stop()))
    } yield new Monitor(
      output,
      session,
      platform,
      backdrop,
      rail,
      wallpaper,
      sheet,
      toast,
      indicator,
      hint,
      mapLayer,
    )
}
