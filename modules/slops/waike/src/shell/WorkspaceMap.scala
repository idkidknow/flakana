package waike.shell

import waike.desktop.Window
import waike.graphics.*
import waike.ui.{PointerButton, Scene}
import WorkspaceLayout.*

private[waike] object WorkspaceMap {
  // The compact row is tallest. Keep the same snapshot while expanding and collapsing.
  def previewHeight(scale: Float): Int = (maxRowHeight * scale).ceil.toInt

  private def enclose(a: Rect, b: Rect): Rect = {
    val x = a.x.min(b.x)
    val y = a.y.min(b.y)
    Rect(x, y, a.right.max(b.right) - x, a.bottom.max(b.bottom) - y)
  }
}

/** Transient, per-output pointer interaction. The map never becomes a keyboard popup. */
private[waike] final class WorkspaceMap(name: String, rail: Scene[Message], metrics: Metrics) {
  private enum Delay {
    case Preview(id: Long)
    case Expand(id: Long)
    case Dismiss
  }
  private var timer = Option.empty[(Delay, Long)]
  // An obscured layer (e.g. behind a lock screen) can stop getting frame callbacks mid-exit.
  private var closeBy = Long.MaxValue
  private var selected = Option.empty[Long]
  private var collapseTo = Option.empty[Long]
  private var full = false
  private var armed = false
  private var motion = new WorkspaceMotion
  private var scroll = Option.empty[Float]
  private var pages = Map.empty[Long, Int]
  private var jump = false
  private var reserved = Option.empty[Rect]
  private var pointer = Option.empty[Point]
  private var onStrip = false
  private var pressed = Option.empty[Hit]
  private var middle = Option.empty[Long]
  private var painted = Option.empty[Frame]
  private var paintedRail = Option.empty[Frame]
  private var railDirty = false
  private var slide = 0f
  private var previous = Option.empty[Model]
  private var dirty = false
  private var requested = Vector.empty[Window]
  def demand: Vector[Window] = requested

  def imageChanged(id: Long): Unit =
    if (requested.exists(_.id == id)) dirty = true

  def deadline: Long = timer.fold(Long.MaxValue)(_._2).min(closeBy)
  def visible: Boolean = selected.isDefined
  def hovering: Boolean = target.nonEmpty
  private def offset(frame: Frame): Float =
    frame.panel.w * (1 - motion.amount) * (if (frame.rail.x < frame.panel.x) -1 else 1)
  private def hit(frame: Frame, dx: Float) = pointer.flatMap { p =>
    // Chrome.attached translates the content while the panel is sliding into view.
    if (onStrip && !frame.strip.contains(p)) None
    else frame.hit(if (frame.panel.contains(p)) Point(p.x - dx, p.y) else p)
  }
  // The rail and map can receive their frame callbacks at different times.
  def stripPoint(local: Point, railBounds: Rect): Option[Point] =
    paintedRail.filter(_ => visible && !motion.closing).flatMap(_.stripPoint(local, railBounds))

  private def target = (if (onStrip) paintedRail else painted).flatMap(hit(_, slide)).filter {
    // A frame callback can still be pending when the desktop reports a closed window.
    case Hit.Tile(id) => motion.geometry.live(id)
    case _ => true
  }
  private def railId = rail.hovered
    .filter(_.startsWith("workspace-"))
    .flatMap(_.stripPrefix("workspace-").toLongOption)

  private def schedule(action: Delay, now: Long, ms: Int): Unit =
    if (!timer.exists(_._1 == action)) timer = Some(action -> (now + ms * 1000000L))

  def leave(now: Long): Unit = {
    // Either direction can move the toggle out from under a stationary pointer.
    val following = pointer.nonEmpty && motion.spread != (if (full) 1f else 0f)
    pointer = None
    pressed = None
    middle = None
    dirty = true
    railDirty = true
    if (visible && !motion.closing) schedule(Delay.Dismiss, now, if (following) 700 else 265)
    else timer = None
  }

  def onRail(now: Long): Unit = railId match {
    case Some(id) if motion.closing => show(id, false, now)
    case Some(id) if !full && !selected.contains(id) =>
      schedule(Delay.Preview(id), now, if (visible) 85 else 235)
    case Some(_) => timer = None
    case None => leave(now)
  }

  def move(p: Point, now: Long, strip: Boolean = false): Unit = {
    val old = target
    onStrip = strip
    pointer = Some(p)
    if (old != target) {
      dirty = true
      railDirty = true
    }
    if (!full && painted.exists(_.rows.exists(r => r.emphasis > .5f && r.rect.contains(p))))
      armed = true
    target match {
      case Some(Hit.Expand(id)) if !full && armed && pressed.isEmpty =>
        schedule(Delay.Expand(id), now, 180)
      case _ => timer = None
    }
  }

  def close(): Unit = {
    if (visible) motion = new WorkspaceMotion
    selected = None
    collapseTo = None
    requested = Vector.empty
    closeBy = Long.MaxValue
    timer = None
    full = false
    armed = false
    pressed = None
    middle = None
    pointer = None
    painted = None
    reserved = None
    jump = false
    previous = None
    pages = Map.empty
    scroll = None
  }

  private def show(id: Long, expanded: Boolean, now: Long): Unit = {
    motion.opening(now, expanded)
    reserved = None
    closeBy = Long.MaxValue
    selected = Some(id)
    collapseTo = None
    full = expanded
    timer = None
    armed = false
    scroll = None
    dirty = true
  }

  private def expand(value: Boolean): Unit = {
    reserved = None
    // Keep the expanded view anchored until collapse. The chosen row may have left the rail.
    if (!value)
      selected = collapseTo.filter(id => rail.bounds(s"workspace-$id").isDefined).orElse(selected)
    collapseTo = None
    full = value
    armed = false
    timer = None
    if (full) scroll = None
    dirty = true
  }

  def railButton(button: PointerButton, down: Boolean, now: Long): Boolean = {
    if (button == PointerButton.Middle && (railId.nonEmpty || middle.nonEmpty)) {
      timer = None
      if (down) middle = railId
      else {
        middle.filter(railId.contains).foreach(id => show(id, true, now))
        middle = None
      }
      true
    } else {
      // A direct click cancels a pending preview. Keep an already visible preview open.
      if (railId.nonEmpty && (!visible || button != PointerButton.Primary)) close()
      false
    }
  }

  def button(button: PointerButton, down: Boolean): Option[Message] = {
    if (button != PointerButton.Primary) return None
    timer = None
    if (down) {
      pressed = target
      None
    } else {
      val hit = pressed.filter(target.contains)
      pressed = None
      hit.flatMap {
        case Hit.Toggle => expand(!full); None
        case Hit.Expand(_) => expand(true); None
        case Hit.Page(id, first) =>
          pages = pages.updated(id, first)
          jump = true
          dirty = true
          None
        case Hit.Tile(id) =>
          if (full) collapseTo = painted.flatMap(_.workspaceOf(id))
          Some(Message.Window(id))
        case Hit.Space(id) =>
          if (full) collapseTo = Some(id)
          Some(Message.Workspace(id))
      }
    }
  }

  def wheel(delta: Float): Unit = painted.filter(f => full && f.overflow > 0).foreach { f =>
    scroll = Some((f.scroll + 4 * delta).max(0).min(f.overflow))
    jump = true
    dirty = true
  }

  def tick(now: Long, state: Model, blocked: Boolean): Unit = {
    if (!visible && timer.isEmpty && middle.isEmpty) return
    if (now >= closeBy || blocked || state.desktop.overview || !state.bar(name).enabled) close()
    else {
      if (now >= deadline) {
        timer.foreach {
          case (Delay.Preview(id), _) => show(id, false, now)
          case (Delay.Expand(id), _) => if (target.contains(Hit.Expand(id))) expand(true)
          case (Delay.Dismiss, _) =>
            motion.dismiss(now)
            closeBy = now + 250000000L
        }
        timer = None
      }
      selected.foreach { id =>
        val spaces = state.workspaces(name)
        def listed(id: Long) = rail.bounds(s"workspace-$id").isDefined
        val entry = spaces.indexWhere(s => s.id == id && listed(id))
        // Switching workspaces can scroll the original entry off a crowded rail.
        val index =
          if (full && entry < 0) spaces.indexWhere(s => s.active && listed(s.id)) else entry
        if (index < 0) close()
        else {
          if (index != entry) selected = Some(spaces(index).id)
          motion.layout(index, full, now, state.theme.motion)
          if (motion.closing && motion.amount == 0) close()
        }
      }
    }
  }

  def frame(now: Long, state: Model, area: Size, ready: Set[Long] = Set.empty): Frame = {
    val id = selected.get
    val bar = state.bar(name)
    val spaces = state.workspaces(name)
    val index = spaces.indexWhere(_.id == id)
    def width(expanded: Boolean) =
      (metrics.width(WorkspaceMapView.toggle(state.labels, expanded), WorkspaceMapView.small) + 44)
        .min(area.w * .4f)
    val modules = rail.childBounds.collect { case (key, r) if key != "rail-background" => r }
    def layout(spread: Float, offset: Float) = WorkspaceLayout.layout(
      area,
      bar,
      spaces,
      state.desktop.windows,
      index,
      rail.bounds(s"workspace-$id").get,
      rail.bounds("workspaces").get,
      spread,
      scroll,
      pages,
      width(false) * (1 - spread) + width(true) * spread,
      modules,
      offset,
      state.theme.radius.toFloat,
    )
    val frame = layout(motion.spread, motion.offset(index))
    val animate = state.theme.motion && !jump && painted.forall(_.rail == frame.rail)
    jump = false
    val placed = motion.reflow(frame, now, animate)
    // Reserve both endpoints once. The input region continues to follow the visible panel.
    if (!motion.resizing) reserved = None
    else {
      val start = reserved.getOrElse(painted.getOrElse(placed).panel)
      val end =
        if (motion.changingMode && reserved.isEmpty) layout(if (full) 1 else 0, 0).panel
        else frame.panel
      reserved = Some(WorkspaceMap.enclose(start, end))
    }
    val eligible = if (bar.workspacePreviews) WorkspacePreview.demand(placed) else Vector.empty
    requested = if (motion.closing) eligible.filter(w => ready(w.id)) else eligible
    val shown = requested.iterator.map(_.id).filter(ready).toSet
    // A shrinking tile may finish fading to its icon. Closed and hidden windows drop immediately.
    if (
      motion.images(
        shown,
        now,
        state.theme.motion,
        id => bar.workspacePreviews && ready(id) && motion.geometry.live(id),
      )
    )
      dirty = true
    if (motion.hasFadingPhotos)
      requested ++= placed.rows.flatMap(_.tiles.collect { case (w, _) if motion.fading(w.id) => w })
    // Track a tile passing under a still pointer. Clicks continue to use the last painted frame.
    motion.feedback(placed, hit(placed, offset(placed)), now, state.theme.motion)
    placed
  }

  def input(frame: Frame): Vector[Rect] = Option.unless(motion.closing)(frame.panel).toVector
  def attachment(frame: Frame, state: Model, area: Size): Attachment.Shape =
    Attachment(state.bar(name), area.h, state.theme.radius.toFloat)
      .shape(area.w, frame.panel, motion.amount)
  def bufferBounds(frame: Frame): Rect = reserved.getOrElse(frame.panel)
  def occupiedBounds: Option[Rect] = reserved.orElse(painted.map(_.panel))

  def railChanged(frame: Option[Frame]): Boolean =
    frame != paintedRail || (frame.isDefined && (motion.moving || railDirty))

  def covered(frame: Frame, railBounds: Rect): Option[(Rect, Float)] = {
    val amount = frame.spread * motion.amount
    Option.when(amount > 0)(frame.strip.copy(x = railBounds.x) -> amount)
  }

  def paintRail(c: Canvas, state: Model, frame: Option[Frame], railBounds: Rect): Unit = {
    paintedRail = frame
    railDirty = motion.moving
    frame.foreach { f =>
      c.saved {
        c.translate(railBounds.x - f.rail.x, 0)
        WorkspaceMapView.paintRail(c, f, state.theme.colors, motion)
      }
    }
  }

  def changed(state: Model, frame: Frame): Boolean =
    dirty || motion.moving || !painted.contains(frame) || previous.forall(m =>
      m.theme != state.theme || m.apps != state.apps || m.settings != state.settings
    )

  def paint(
      c: Canvas,
      state: Model,
      frame: Frame,
      shape: Attachment.Shape,
      images: Map[Long, WindowImage],
  ): Unit = {
    painted = Some(frame)
    previous = Some(state)
    dirty = motion.moving
    slide = shape.slide
    WorkspaceMapView.paint(c, frame, state, shape, motion, images)
  }
}
