package waike.platform

import cats.effect.{IO, Resource}
import cats.effect.std.NonEmptyHotswap
import cats.syntax.all.*
import waike.config.{Background, Bar, Side, Transitions}
import waike.graphics.*
import waike.shell.panels.PanelView
import waike.shell.preferences.SettingsPanel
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
) {
  val name = output.name
  private def bar = session.model.bar(name)
  val screen = new Screen(name, bar, session.model.theme, platform.graphics)
  private var position = Option.empty[Point]
  private var overSheet = false
  private var overRail = false

  def layers: List[Layer] =
    rail :: List(
      wallpaper.current,
      sheet.current,
      toast.current,
      indicator.current,
      hint.current,
    ).flatten

  def active = session.model.popup.filter(_.output == name)
  def deadline: Long = screen.deadline(System.nanoTime())
  def leave(): Unit = {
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
    if (layer.role == Role.Toast) {
      session.hover(screen.toastAt(point))
      emit(screen.pointer(screen.toast, point, now))
    } else if (screen.sheet.capturing || (overSheet && !screen.rail.capturing))
      emit(screen.pointer(screen.sheet, point - screen.contentOrigin, now))
    else if (overRail || screen.rail.capturing) emit(screen.pointer(screen.rail, local, now))
    else IO(screen.leave())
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
      if (layer.role == Role.Sheet && down && !overRail && !overSheet)
        emit(Some(Message.Close))
      else emit(screen.button(button, down), select, activate)
    }
  }

  def wheel(delta: Float): IO[Unit] = IO.defer(emit(screen.wheel(delta)))

  def key(key: Key): IO[Unit] = keyEvent(key, Session.unavailable)

  def keyEvent(
      key: Key,
      select: Session.Selection,
      activate: Session.Activation = Session.noToken,
  ): IO[Unit] = IO.defer {
    active.traverse_ { popup =>
      val editing = popup.searchable && screen.sheet.editing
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
        case Key.Escape if popup.confirm.isDefined => Some(Message.Confirm(None))
        case Key.Escape => Some(Message.Close)
        case Key.Backspace if popup.panel == Panel.Audio || popup.panel == Panel.Appearance =>
          Some(Message.Show(Panel.Controls))
        case Key.Left | Key.Right
            if popup.panel == Panel.Appearance &&
              screen.sheet.focused.forall(k => k == "wallpaper-prev" || k == "wallpaper-next") =>
          Some(Message.ChangeWallpaper(if (key == Key.Left) -1 else 1))
        case Key.SwitchTab if popup.panel.inHub => Some(Message.Show(popup.panel.nextTab))
        case Key.Find if popup.panel == Panel.Launcher =>
          screen.sheet.requestFocus("query")
          screen.sheet.key(Key.SelectAll)
        case Key.Find if popup.panel.inHub => Some(Message.Show(Panel.Launcher))
        case Key.Text(text) if popup.panel == Panel.Tools => Some(Message.Query(text))
        case Key.Enter if editing && popup.panel == Panel.Home => Some(Message.Show(Panel.Launcher))
        case Key.PageUp | Key.PageDown if editing =>
          val direction = if (key == Key.PageDown) 1 else -1
          val page =
            screen.sheet.bounds("results").fold(1)(r => (r.h / PanelView.resultStride).round.max(1))
          val last = popup.results(session.model).size - 1
          Some(Message.Select((popup.selected + page * direction).min(last).max(0)))
        case Key.Up if editing => Some(Message.Select(popup.selected - 1))
        case Key.Down if editing => Some(Message.Select(popup.selected + 1))
        case Key.Enter if editing => popup.results(session.model).lift(popup.selected).map(_.action)
        case _ => screen.sheet.key(key)
      }
      emit(action, select, activate)
    }
  }

  def draw(now: Long, pictures: WallpaperImages, loaded: Option[String]): IO[Unit] = IO.defer {
    if (loaded.nonEmpty) sheet.current.foreach(_.invalidate())
    val model = session.model
    val osd = model.settings.services.indicators
    val open = active.isDefined
    val notify = model.toasts.visible.exists(t => t.output == name && (!open || t.notice.isEmpty))
    val source = model.wallpaper(name)
    val transition = if (model.theme.motion) bar.wallpaperTransitions else Transitions.none
    val next = Option.when(source != Background.External)(source -> model.theme.colors)
    for {
      _ <- wallpaper.show(next.isDefined)(Layer.open(platform, output, bar, Role.Wallpaper))
      _ <- sheet.show(open || screen.showing)(Layer.open(platform, output, bar, Role.Sheet))
      _ <- toast.show(notify)(Layer.open(platform, output, bar, Role.Toast))
      _ <- indicator.show(model.indicator.exists(_.output == name))(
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
      tip = screen.railHint
      _ <- hint.show(tip.isDefined)(Layer.open(platform, output, bar, Role.Hint))
      _ <- (hint.current, tip).tupled.traverse_ { (layer, message) =>
        val (text, y) = message
        layer.showHint(text, y) *> layer.draw(false)(c =>
          Chrome.hint(c, layer.size, bar.side, model.theme, text)
        )
      }
      _ <- sheet.current.traverse_ { layer =>
        layer.accept(open) *> layer.draw(
          screen.sheet.needsFrame || screen.animating || !screen.showing,
          Some(screen.paintedFrame(now)),
        )(screen.paintSheet(_, now))
      }
      _ <- toast.current.traverse_(t =>
        t.placeToast(
          screen.bannerHeight,
          model.settings.services.toastPosition,
          screen.toastRegions,
        ) *>
          t.draw(screen.toastDirty(now))(screen.paintToast(_, now))
      )
      _ <- indicator.current.traverse_ { layer =>
        model.indicator.traverse_ { data =>
          IO(screen.updateIndicator(data, layer.size, osd)) *>
            IO.defer(layer.draw(screen.indicatorDirty(now))(screen.paintIndicator(_, now)))
        }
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
    )
}
