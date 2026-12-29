package waike.shell

import waike.graphics.*
import waike.ui.{PointerButton, Scene}
import WorkspaceLayout.*

/** Transient, per-output pointer interaction. The map never becomes a keyboard popup. */
private[waike] final class WorkspaceMap(name: String, rail: Scene[Message], metrics: Metrics) {
  private enum Delay {
    case Preview(id: Long)
    case Expand(id: Long)
    case Dismiss
  }
  private var timer = Option.empty[(Delay, Long)]
  private var selected = Option.empty[Long]
  private var full = false
  private var armed = false
  private var start = 0L
  private var from = 0f
  private var opened = 0L
  private var scroll = Option.empty[Float]
  private var pages = Map.empty[Long, Int]
  private var pointer = Option.empty[Point]
  private var pressed = Option.empty[Hit]
  private var middle = Option.empty[Long]
  private var painted = Option.empty[Frame]
  private var slide = 0f
  private var previous = Option.empty[Model]
  private var dirty = false

  def deadline: Long = timer.fold(Long.MaxValue)(_._2)
  def visible: Boolean = selected.isDefined
  def hovering: Boolean = target.nonEmpty
  private def target = for {
    frame <- painted
    p <- pointer
    // Chrome.attached translates the content while the panel is sliding into view.
    local = if (frame.panel.contains(p)) Point(p.x - slide, p.y) else p
    hit <- frame.hit(local)
  } yield hit
  private def railId = rail.hovered
    .filter(_.startsWith("workspace-"))
    .flatMap(_.stripPrefix("workspace-").toLongOption)

  private def schedule(action: Delay, now: Long, ms: Int): Unit =
    if (!timer.exists(_._1 == action)) timer = Some(action -> (now + ms * 1000000L))

  def leave(now: Long): Unit = {
    pointer = None
    pressed = None
    middle = None
    dirty = true
    if (visible) schedule(Delay.Dismiss, now, 265) else timer = None
  }

  def onRail(now: Long): Unit = railId match {
    case Some(id) if !full && !selected.contains(id) =>
      schedule(Delay.Preview(id), now, if (visible) 85 else 235)
    case Some(_) => timer = None
    case None => leave(now)
  }

  def move(p: Point, now: Long): Unit = {
    val old = target
    pointer = Some(p)
    if (old != target) dirty = true
    if (!full && painted.exists(f => f.rows.exists(r => r.space == f.main && r.rect.contains(p))))
      armed = true
    target match {
      case Some(Hit.Expand(id)) if !full && armed && pressed.isEmpty =>
        schedule(Delay.Expand(id), now, 180)
      case _ => timer = None
    }
  }

  def close(): Unit = {
    selected = None
    timer = None
    full = false
    armed = false
    pressed = None
    middle = None
    pointer = None
    painted = None
    previous = None
    pages = Map.empty
    scroll = None
  }

  private def progress(now: Long): Float = {
    val t = ((now - start) / 260000000f).min(1).max(0)
    val end = if (full) 1f else 0f
    if (t >= 1) end else from + (end - from) * t * t * (3 - 2 * t)
  }

  private def show(id: Long, expanded: Boolean, now: Long): Unit = {
    if (!visible) opened = now
    selected = Some(id)
    full = expanded
    from = if (full) 1 else 0
    start = now
    timer = None
    armed = false
    scroll = None
    dirty = true
  }

  private def expand(value: Boolean, now: Long): Unit = {
    from = progress(now)
    start = now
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
      if (railId.nonEmpty) close()
      false
    }
  }

  def button(button: PointerButton, down: Boolean, now: Long): Option[Message] = {
    if (button != PointerButton.Primary) return None
    timer = None
    if (down) {
      pressed = target
      None
    } else {
      val hit = pressed.filter(target.contains)
      pressed = None
      hit.flatMap {
        case Hit.Toggle => expand(!full, now); None
        case Hit.Expand(_) => expand(true, now); None
        case Hit.Page(id, first) => pages = pages.updated(id, first); dirty = true; None
        case Hit.Tile(id) => close(); Some(Message.Window(id))
        case Hit.Space(id) => close(); Some(Message.Workspace(id))
      }
    }
  }

  def wheel(delta: Float): Unit = painted.filter(f => full && f.overflow > 0).foreach { f =>
    scroll = Some((f.scroll + 4 * delta).max(0).min(f.overflow))
    dirty = true
  }

  def tick(now: Long, state: Model, blocked: Boolean): Unit = {
    if (!visible && timer.isEmpty && middle.isEmpty) return
    if (blocked || state.desktop.overview || !state.bar(name).enabled) close()
    else {
      if (now >= deadline) {
        timer.foreach {
          case (Delay.Preview(id), _) => show(id, false, now)
          case (Delay.Expand(id), _) => if (target.contains(Hit.Expand(id))) expand(true, now)
          case (Delay.Dismiss, _) => close()
        }
        timer = None
      }
      selected.foreach { id =>
        if (rail.bounds(s"workspace-$id").isEmpty || !state.workspaces(name).exists(_.id == id))
          close()
      }
    }
  }

  def frame(now: Long, state: Model, area: Size): Frame = {
    val id = selected.get
    val spaces = state.workspaces(name)
    val toggle = WorkspaceMapView.toggle(state.labels, full)
    val spread = if (state.theme.motion) progress(now) else if (full) 1f else 0f
    WorkspaceLayout.layout(
      area,
      state.bar(name),
      spaces,
      state.desktop.windows,
      spaces.indexWhere(_.id == id),
      rail.bounds(s"workspace-$id").get,
      rail.bounds("workspaces").get,
      spread,
      scroll,
      pages,
      (metrics.width(toggle, WorkspaceMapView.small) + 44).min(area.w * .4f),
      rail.childBounds.collect { case (key, r) if key != "rail-background" => r },
    )
  }

  def changed(state: Model, frame: Frame): Boolean =
    dirty || !painted.contains(frame) || previous.forall(m =>
      m.theme != state.theme || m.apps != state.apps || m.settings != state.settings
    )

  def paint(c: Canvas, state: Model, frame: Frame, now: Long): Unit = {
    val t = if (state.theme.motion) ((now - opened) / 150000000f).max(0).min(1) else 1f
    painted = Some(frame)
    previous = Some(state)
    dirty = t < 1
    val reveal = 1 - (1 - t) * (1 - t) * (1 - t)
    slide = frame.panel.w * (1 - reveal) * (if (frame.rail.x < frame.panel.x) -1 else 1)
    WorkspaceMapView.paint(c, frame, state, state.bar(name), full, target, reveal)
  }
}
