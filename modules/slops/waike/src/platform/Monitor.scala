package waike.platform

import cats.effect.{IO, Resource}
import cats.effect.std.NonEmptyHotswap
import cats.syntax.all.*
import waike.config.{Background, Bar, Side, Transitions}
import waike.graphics.*
import waike.shell.preferences.{Edit, SettingsPanel}
import waike.shell.*
import waike.ui.{Key, PointerButton, Tooltip}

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
    top: Slot[LayerRoot],
    overlay: Slot[LayerRoot],
) {
  val name = output.name
  private def bar = session.model.bar(name)
  val screen = new Screen(name, bar, session.model.theme, platform.graphics)
  val workspaceMap = new WorkspaceMap(name, screen.rail, platform.graphics)
  private val osdOverlay = new OsdOverlay(platform.graphics)

  private def mapRoot = top.current.filter(_.layer.role == Role.WorkspaceMap)
  def previews: Iterator[WindowCapture.Request] = mapRoot.iterator.flatMap { root =>
    val height = WorkspaceMap.previewHeight(root.layer.bufferScale)
    workspaceMap.demand.iterator.map(w => WindowCapture.Request(w, height))
  }

  private def roots = top.current.iterator ++ overlay.current.iterator
  def layers: List[Layer] = rail :: (wallpaper.current.toList ++ roots.map(_.layer))
  def buffers: Iterator[SurfaceCanvas] =
    layers.iterator.flatMap(_.canvas) ++ roots.flatMap(_.children)

  def active = session.model.popup.filter(_.output == name)
  def deadline: Long = {
    val now = System.nanoTime()
    screen.deadline(now).min(workspaceMap.deadline).min(osdOverlay.deadline(now))
  }

  private def layout(): Unit = if (rail.size.h > 0) {
    val area = overlay.current.map(_.layer.size).filter(_.h > 0).getOrElse(Size(900, rail.size.h))
    screen.update(session.model, rail.size, area, Size(area.w.min(376), 100), System.nanoTime())
  }

  private def emit(
      action: Option[Message],
      select: Session.Selection = Session.unavailable,
      activate: Session.Activation = Session.noToken,
  ): IO[Unit] =
    action.traverse_(message => session.dispatch(name, message, select, activate) *> IO(layout()))

  private enum Hit {
    case Rail, Sheet, Map, Strip, Toast, Outside, Empty
    def inMap: Boolean = this == Map || this == Strip
  }
  private case class Pointer(hit: Hit, local: Point, notice: Option[Int])
  private var position = Option.empty[Point]
  private var pointer = Option.empty[Pointer]
  private var grab = Option.empty[(PointerButton, Hit)]

  def leave(): Unit = {
    workspaceMap.leave(System.nanoTime())
    position = None
    pointer = None
    grab = None
    screen.leave()
  }

  private def locate(layer: Layer, point: Point): Pointer = {
    val routing = roots.find(_.layer == layer).map(_.routing)
    val strip =
      if (layer == rail) workspaceMap.stripPoint(point, screen.railBounds) else None
    val railOrigin =
      if (bar.side == Side.Right && layer.role == Role.Overlay)
        Point(layer.size.w - rail.size.w, 0)
      else Point(0, 0)
    val hit = grab.map(_._2).getOrElse {
      if (strip.isDefined) Hit.Strip
      else if (layer.role == Role.Rail) Hit.Rail
      else
        routing.flatMap(_.hit(point)) match {
          case Some(Plane.Toast) => Hit.Toast
          case Some(Plane.WorkspaceMap) => Hit.Map
          case _ if routing.exists(_.modal) && active.isDefined =>
            if (screen.railBounds.contains(point - railOrigin)) Hit.Rail
            else if (screen.visibleBounds.contains(point)) Hit.Sheet
            else Hit.Outside
          case _ => Hit.Empty
        }
    }
    val local = hit match {
      case Hit.Strip => strip.getOrElse(point)
      case Hit.Rail => point - railOrigin
      case Hit.Sheet => point - screen.contentOrigin
      case Hit.Toast => point - routing.get.origin(Plane.Toast)
      case _ => point
    }
    Pointer(hit, local, if (hit == Hit.Toast) screen.toastAt(local) else None)
  }

  private def route(at: Pointer, now: Long): IO[Unit] = IO.defer {
    if (pointer.exists(_.hit.inMap) && !at.hit.inMap) workspaceMap.leave(now)
    if (pointer.flatMap(_.notice) != at.notice) session.hover(at.notice)
    pointer = Some(at)
    at.hit match {
      case Hit.Map | Hit.Strip =>
        IO { screen.leave(); workspaceMap.move(at.local, now, strip = at.hit == Hit.Strip) }
      case Hit.Toast => emit(screen.pointer(screen.toast, at.local, now))
      case Hit.Sheet => emit(screen.pointer(screen.sheet, at.local, now))
      case Hit.Rail =>
        val action = screen.pointer(screen.rail, at.local, now)
        workspaceMap.onRail(now)
        emit(action)
      case _ => IO(screen.leave())
    }
  }

  def move(layer: Layer, point: Point): IO[Unit] = IO.defer {
    position = Some(point)
    route(locate(layer, point), System.nanoTime())
  }

  /** A card can move under a still pointer. Never synthesize another slider edit during a grab. */
  def refreshPointer(layer: Layer): IO[Unit] = IO.defer {
    position.filter(_ => grab.isEmpty).traverse_ { point =>
      val next = locate(layer, point)
      if (pointer.contains(next)) IO.unit
      else route(next, System.nanoTime()) *> session.wake
    }
  }

  def button(
      layer: Layer,
      button: PointerButton,
      down: Boolean,
      select: Session.Selection,
      activate: Session.Activation,
  ): IO[Unit] = IO.defer {
    val recheck = if (down) position.traverse_(move(layer, _)) else IO.unit
    recheck *> IO.defer {
      val hit = pointer.fold(Hit.Empty)(_.hit)
      if (down && grab.isEmpty) grab = Some(button -> hit)
      else if (!down && grab.exists(_._1 == button)) grab = None
      hit match {
        case Hit.Map | Hit.Strip => emit(workspaceMap.button(button, down), select, activate)
        case Hit.Rail
            if layer.role == Role.Rail && active.isEmpty && workspaceMap.railButton(
              button,
              down,
              System.nanoTime(),
            ) =>
          IO.unit
        case Hit.Outside if down =>
          if (session.model.editor.exists(_.fieldMenu.nonEmpty))
            emit(Some(Message.Configure(Edit.DismissField)))
          else emit(Some(Message.Close))
        case Hit.Outside | Hit.Empty => IO.unit
        case _ => emit(screen.button(button, down), select, activate)
      }
    }
  }

  def wheel(delta: Float): IO[Unit] = IO.defer {
    if (pointer.exists(_.hit.inMap)) IO(workspaceMap.wheel(delta))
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
        case Key.Escape if screen.sheet.reordering || screen.sheet.editingNumber =>
          screen.sheet.key(Key.Escape)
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
        case _ if popup.panel == Panel.Tray => screen.trayKey(popup, key)
        case Key.Enter
            if popup.panel == Panel.Network && screen.sheet.focused.contains("ssid") &&
              screen.sheet.bounds("password").isDefined =>
          screen.sheet.requestFocus("password")
          None
        case _ if popup.panel == Panel.Network =>
          popup.network
            .key(key, screen.sheet.editing)
            .orElse(key match {
              case Key.Escape => Some(Message.Close)
              case Key.Backspace if !screen.sheet.editing => Some(Message.Show(Panel.Controls))
              case _ => screen.sheet.key(key)
            })
        case Key.SwitchTab if popup.panel == Panel.Calendar =>
          Some(Message.OpenClock(popup.clockView.page.next))
        case Key.Escape if popup.panel == Panel.Calendar && popup.clockView.nested =>
          Some(Message.Time(ClockAction.Cancel))
        case Key.Enter
            if popup.panel == Panel.Calendar && screen.sheet.focused.contains("alarm-name") =>
          Some(Message.Time(ClockAction.SaveAlarm))
        case Key.SwitchTab if popup.panel.inHub => Some(Message.Show(popup.panel.nextTab))
        case _ if popup.searchable => screen.searchKey(session.model, popup, key)
        case Key.Escape if popup.confirm.isDefined => Some(Message.Confirm(None))
        case Key.Escape => Some(Message.Close)
        case Key.Backspace if popup.panel == Panel.Audio || popup.panel == Panel.Appearance =>
          Some(Message.Show(Panel.Controls))
        case Key.Left | Key.Right
            if (popup.panel == Panel.Appearance || popup.panel == Panel.Controls) &&
              screen.sheet.focused.fold(popup.panel == Panel.Appearance)(k =>
                k == "wallpaper-prev" || k == "wallpaper-next" || k == "appearance"
              ) =>
          Some(Message.ChangeWallpaper(if (key == Key.Left) -1 else 1))
        case Key.Find if popup.panel == Panel.Tools => Some(Message.Show(Panel.Launcher))
        case Key.Text(text) if popup.panel == Panel.Tools => Some(Message.Query(text))
        case _ => screen.sheet.key(key)
      }
      emit(action, select, activate)
    }
  }

  private def hintPart(area: Size, model: Model, tip: Tooltip, hint: Chrome.Hint): Part = {
    val r = Placement.hint(area, bar.side, hint.shape.panel)
    Part.attached(Placement(Plane.Hint, r, occupied = Some(hint.shape.panel)), screen.hintDirty) {
      c =>
        c.opacity(r, screen.hintAmount) {
          Chrome.paintHint(c, hint, model.theme, tip, screen.hintDetail, screen.hintAmount)
        }
    }
  }

  /** One Top slot beside the rail. Replacing its role creates a new namespace. Both surfaces draw
   *  from the same layout, each on its own frame clock.
   */
  private def drawBar(model: Model, now: Long, images: Map[Long, WindowImage]): IO[Unit] =
    IO.defer {
      workspaceMap.tick(now, model, model.popup.nonEmpty || screen.showing)
      val sheet = screen.advanceSheet(now)
      screen.showHint(now)
      val hint = screen.railHint.filterNot(_ => workspaceMap.visible)
      val role = if (workspaceMap.visible) Role.WorkspaceMap else Role.Hint
      val replace = top.current.exists(_.layer.role != role)
      for {
        _ <- rail.raiseRail(bar.enabled && screen.showing)
        _ <- top.show(workspaceMap.visible || hint.isDefined, replace)(
          LayerRoot.open(platform, output, bar, role)
        )
        ready = top.current.filter(_.layer.size.w > 0)
        frame = ready.filter(_.layer.role == Role.WorkspaceMap).map { r =>
          val f = workspaceMap.frame(now, model, r.layer.size, images.keySet)
          f -> workspaceMap.attachment(f, model, r.layer.size)
        }
        tooltip = ready.flatMap(r =>
          hint.map { (tip, y) =>
            tip -> Chrome.hint(
              platform.graphics,
              r.layer.size,
              bar,
              model.theme,
              tip,
              y,
              screen.hintDetail,
            )
          }
        )
        shape = sheet.orElse(frame.map(_._2).filter(_.width > 0)).orElse(tooltip.map(_._2.shape))
        _ <- rail.draw(screen.railNeedsFrame(shape) || workspaceMap.railChanged(frame.map(_._1))) {
          c =>
            screen.paintRail(
              c,
              now,
              shape,
              frame.flatMap(f => workspaceMap.covered(f._1, screen.railBounds)),
            )
            workspaceMap.paintRail(c, model, frame.map(_._1), screen.railBounds)
        }
        _ <- ready.traverse_ { r =>
          val area = r.layer.size
          val part = frame
            .map { (f, attachment) =>
              val bounds = Placement.attached(area, workspaceMap.bufferBounds(f), bar.side)
              val at = Placement(Plane.WorkspaceMap, bounds, workspaceMap.input(f))
              Part.attached(at, workspaceMap.changed(model, f))(
                workspaceMap.paint(_, model, f, attachment, images)
              )
            }
            .orElse(tooltip.map((tip, h) => hintPart(area, model, tip, h)))
          r.draw(part.toVector, modal = false)
        }
      } yield ()
    }

  private def overlayParts(
      root: LayerRoot,
      model: Model,
      now: Long,
      toastDirty: Boolean,
  ): Vector[Part] = {
    val area = root.layer.size
    val parts = Vector.newBuilder[Part]
    val indicator = model.indicator.filter(_.output == name).map { data =>
      data -> Placement.indicator(area, model.settings.services.indicators)
    }
    if (screen.showing) {
      val dirty = screen.sheet.needsFrame || screen.animating
      val bounds = Placement.attached(area, screen.paintedFrame(now), bar.side, screen.bufferSize)
      parts += Part.attached(Placement(Plane.Sheet, bounds), dirty)(screen.paintSheet(_, now))
    }
    if (screen.toastVisible) {
      // Reserve the target through reveal and dismissal. The backing buffers include large
      // transparent margins that must not push notifications away from an otherwise free corner.
      val avoid = Vector(
        Option.when(screen.showing)(screen.panelBounds),
        workspaceMap.occupiedBounds,
        top.current.flatMap(_.routing.occupied(Plane.Hint)),
        indicator.map(_._2),
      ).flatten
      // Use the last committed origin, even if the child was waiting for its frame callback.
      val held =
        if (pointer.exists(_.hit == Hit.Toast) || grab.exists(_._2 == Hit.Toast))
          root.routing.bounds(Plane.Toast).map(_.origin)
        else None
      val r = Placement.toast(
        area,
        bar,
        model.settings.services.toastPosition,
        screen.bannerHeight,
        avoid,
        held,
      )
      val regions = screen.toastRegions.map(_.offset(r.x, r.y))
      val at = Placement(Plane.Toast, r, regions).withShadow(area, Chrome.toast.bleed)
      parts += Part(at, toastDirty, screen.paintToast(_, now))
    }
    indicator.foreach { (data, r) =>
      osdOverlay.update(data, r.size, model, now)
      parts += Part(
        Placement(Plane.Indicator, r).withShadow(area, Chrome.osd.bleed),
        osdOverlay.needsFrame(now),
        osdOverlay.paint(_, now),
      )
    }
    parts.result()
  }

  def draw(
      now: Long,
      pictures: WallpaperImages,
      loaded: Option[String],
      images: Map[Long, WindowImage],
  ): IO[Unit] = IO.defer {
    val model = session.model
    val reading = model.indicator.exists(_.output == name)
    if (!reading) osdOverlay.clear(now)
    if (loaded.nonEmpty) screen.sheet.invalidate()
    val source = model.wallpaper(name)
    val transition = if (model.theme.motion) bar.wallpaperTransitions else Transitions.none
    val next = Option.when(source != Background.External)(source -> model.theme.colors)
    for {
      _ <- wallpaper.show(next.isDefined)(Layer.open(platform, output, bar, Role.Wallpaper))
      _ <- layers.traverse_(_.updateLayout(bar))
      _ <- IO { if (rail.size.h > 0) session.capacity(name, rail.size.h); layout() }
      _ <-
        if (active.exists(_.panel == Panel.Calendar)) emit(screen.sheet.advanceWheel(now))
        else IO.unit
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
      _ <- drawBar(model, now, images)
      toastDirty = screen.advanceToast(now)
      needed = active.isDefined || screen.showing || screen.toastVisible || reading
      _ <-
        if (!needed) overlay.current.traverse_ { current =>
          current.draw(Vector.empty, modal = false).whenA(current.layer.size.w > 0) *> overlay.clear
        }
        else overlay.show(true)(LayerRoot.open(platform, output, bar, Role.Overlay))
      _ <- overlay.current.filter(_.layer.size.w > 0).traverse_ { current =>
        current.draw(overlayParts(current, model, now, toastDirty), active.isDefined)
      }
    } yield ()
  }
}

private object Monitor {
  def open(platform: Platform, session: Session, output: Output, bar: Bar): Resource[IO, Monitor] =
    for {
      rail <- Layer.open(platform, output, bar, Role.Rail)
      wallpaper <- Slot.empty[Layer]
      top <- Slot.empty[LayerRoot]
      overlay <- Slot.empty[LayerRoot]
      backdrop <- Resource.make(IO(new WallpaperTransition))(t => IO(t.stop()))
    } yield new Monitor(output, session, platform, backdrop, rail, wallpaper, top, overlay)
}
