package imgv

import cats.effect.IO
import scala.collection.mutable.ArrayBuffer
import Palette.*

private object DialogPanel {
  def create(viewer: Viewer, request: Dialog): DialogPanel = request match {
    case Dialog.Open => new Chooser(viewer)
    case Dialog.Settings => new Preferences(viewer)
    case Dialog.Details => new Details(viewer, viewer.picture.get)
  }
}

private abstract class DialogPanel(
    protected val viewer: Viewer,
    val title: String,
    val preferredWidth: Int,
    val preferredHeight: Int,
) {
  private case class Item(
      id: String,
      box: Box,
      run: () => IO[Unit],
      slide: Option[Point => Unit],
      step: Option[Int => Unit],
  )
  private val items = ArrayBuffer.empty[Item]
  private var focus = Option.empty[String]
  private var pressed = Option.empty[Item]
  private var area = Box(0, 0, preferredWidth, preferredHeight)
  private var drag = Option.empty[Point]
  private var screen = Option.empty[(Int, Int)]
  private var paintedScale = 0.0
  private var clip = Option.empty[Box]
  protected var mouse = Point(-1, -1)
  protected var notice = ""
  protected var failed = false
  protected var scroll = 0.0
  private var limit = 0.0
  var closed = false
  protected def width = area.w
  protected def height = area.h
  protected def footer = height - 72
  protected def dirty(): Unit = {
    paintedScale = 0
    viewer.dirty = true
  }

  def bounds: Box = area
  def hovered: Boolean = Box(0, 0, width, height).contains(mouse)
  def captures(p: Point): Boolean =
    pressed.nonEmpty || drag.nonEmpty || area.contains(p)

  def refreshTexture(scale: Double)(upload: => Unit): Unit =
    if (scale != paintedScale) {
      upload
      paintedScale = scale
    }
  def close(): Unit = closed = true

  private def besideImage(w: Int, h: Int, sw: Int, sh: Int): Box = {
    val frame = viewer.view.window.expand(viewer.style.border)
    val gap = 16.0
    def candidate(x: Double, y: Double): Box = {
      def position(n: Double, space: Int): Double = {
        val inset = gap.min(space / 2.0)
        clamp(n, inset, space - inset).round.toDouble
      }
      Box(position(x, w - sw), position(y, h - sh), sw, sh)
    }
    val x = frame.center.x - sw / 2.0
    val y = frame.center.y - sh / 2.0
    List(
      candidate(frame.right + gap, y),
      candidate(frame.x - sw - gap, y),
      candidate(x, frame.bottom + gap),
      candidate(x, frame.y - sh - gap),
    ).minBy { b =>
      val overlapX = (b.right.min(frame.right) - b.x.max(frame.x)).max(0)
      val overlapY = (b.bottom.min(frame.bottom) - b.y.max(frame.y)).max(0)
      overlapX * overlapY
    }
  }

  def place(w: Int, h: Int, layer: Boolean): Box = {
    val sw = if (layer) w.min(preferredWidth) else w
    val sh = if (layer) h.min(preferredHeight) else h
    if (!screen.contains((w, h))) {
      screen = Some((w, h))
      area =
        if (layer && !viewer.empty) besideImage(w, h, sw, sh)
        else Box((w - sw) / 2.0, (h - sh) / 2.0, sw, sh)
      paintedScale = 0
    }
    area
  }

  protected def message(value: String, problem: Boolean = false): Unit = {
    notice = value
    failed = problem
    dirty()
  }

  protected def attempt(action: IO[Unit]): IO[Unit] =
    action.handleErrorWith(e =>
      IO(message(Option(e.getMessage).getOrElse(e.toString), true))
    )

  protected def hit(
      id: String,
      b: Box,
      slide: Option[Point => Unit] = None,
      step: Option[Int => Unit] = None,
  )(action: => IO[Unit]): Unit = {
    val box = clip.fold(b) { visible =>
      val y = b.y.max(visible.y)
      Box(b.x, y, b.w, b.bottom.min(visible.bottom) - y)
    }
    if (box.h > 0) items += Item(id, box, () => action, slide, step)
  }

  protected def hot(b: Box) =
    b.contains(mouse) && clip.forall(_.contains(mouse))
  protected def button(
      c: Canvas,
      b: Box,
      name: String,
      primary: Boolean = false,
      active: Boolean = false,
      flat: Boolean = false,
      enabled: Boolean = true,
      id: String = "",
  )(action: => IO[Unit]): Unit = {
    val key = if (id.isEmpty) name else id
    val over = enabled && hot(b)
    if (enabled) hit(key, b)(action)
    val bg =
      if (!enabled) card
      else if (primary) {
        if (over) 0xa5f3e3 else accent
      } else if (over) hover
      else if (active) selected
      else control
    if (!flat || over || active) c.rect(b, bg, 8)
    val fg =
      if (!enabled) muted
      else if (primary) ink
      else if (active) accent
      else text
    c.label(b.expand(-3), name, fg, 14, true, true)
  }

  protected def done(c: Canvas): Unit =
    button(c, Box(width - 122, footer + 16, 98, 40), "Close", primary = true)(
      IO(close())
    )

  protected def status(c: Canvas, b: Box, fallback: String): Unit =
    c.label(
      b,
      if (notice.isEmpty) fallback else notice,
      if (failed) error else if (notice.nonEmpty) accent else muted,
      13,
    )

  protected def scrollable(c: Canvas, b: Box)(paint: Double => Double): Unit = {
    clip = Some(b)
    c.clip(b) {
      limit = (paint(b.y - scroll) - b.h).max(0)
    }
    clip = None
    scroll = scroll.min(limit)
    if (limit > 0) {
      val size = (b.h * b.h / (limit + b.h)).max(24)
      val track = Box(b.right - 13, b.y, 12, b.h)
      c.rect(
        Box(track.x + 4, track.y + (b.h - size) * scroll / limit, 4, size),
        if (hot(track)) accent else hover,
        2,
      )
      hit(
        "scroll",
        track,
        Some(p =>
          scroll = clamp(
            (p.y - track.y - size / 2) / (b.h - size).max(1),
            0,
            1,
          ) * limit
        ),
      )(IO.unit)
    }
  }

  protected def body(c: Canvas): Unit

  def paint(c: Canvas): Unit = {
    items.clear()
    val b = Box(0, 0, width, height)
    val radius = if (viewer.view.layer) 14 else 0
    c.rect(b, edge, radius)
    c.rect(b.expand(-1), base, (radius - 1).max(0))
    c.label(Box(24, 0, width - 90, 64), title, text, 20, true)
    button(c, Box(width - 54, 15, 34, 34), "✕", flat = true)(IO(close()))
    c.rect(Box(1, 63, width - 2, 1), edge)
    c.rect(Box(1, footer, width - 2, 1), edge)
    body(c)
    items.find(i => focus.contains(i.id)).foreach { i =>
      c.rect(Box(i.box.x + 3, i.box.bottom - 2, i.box.w - 6, 2), accent, 1)
    }
  }

  private def item = items.reverseIterator.find(_.box.contains(mouse))
  def onHeader = hovered && mouse.y < 63 && item.isEmpty

  def motion(p: Point): Unit = {
    drag.foreach { grab =>
      screen.foreach { (w, h) =>
        area = area.copy(
          x = clamp(p.x - grab.x, 0, w - width),
          y = clamp(p.y - grab.y, 0, h - height),
        )
      }
    }
    mouse = p - area.origin
    pressed.flatMap(_.slide).foreach(_(mouse))
    dirty()
  }

  def leave(): Unit = {
    pressed = None
    drag = None
    mouse = Point(-1, -1)
    dirty()
  }

  protected def clicked(id: String, time: Int): Unit = ()
  def button(down: Boolean, time: Int): IO[Unit] = IO.defer {
    dirty()
    if (down) {
      focus = None
      pressed = item
      if (onHeader) drag = Some(mouse)
      pressed.flatMap(_.slide).foreach(_(mouse))
      IO.unit
    } else {
      val selected = pressed.filter(i => item.exists(_.id == i.id))
      pressed = None
      drag = None
      selected.fold(IO.unit) { i =>
        clicked(i.id, time)
        i.run()
      }
    }
  }

  def wheel(delta: Double): Unit = {
    scroll = clamp(scroll + delta * 4, 0, limit)
    dirty()
  }
  protected def accept: IO[Unit] = IO(close())
  protected def shortcut(code: Int, ch: Int): IO[Unit] = IO {
    code match {
      case 0xff52 => wheel(-10)
      case 0xff54 => wheel(10)
      case 0xff55 => wheel(-height / 6)
      case 0xff56 => wheel(height / 6)
      case 0xff50 => scroll = 0
      case 0xff57 => scroll = limit
      case _ => ()
    }
  }
  def key(code: Int, ch: Int): IO[Unit] = IO.defer {
    dirty()
    val index = items.indexWhere(i => focus.contains(i.id))
    val current = items.lift(index)
    code match {
      case 0xff1b => IO(close())
      case 0xff09 | 0xfe20 if items.nonEmpty =>
        IO {
          val next =
            if (code == 0xff09) index + 1
            else if (index < 0) items.size - 1
            else index - 1
          focus = Some(items(Math.floorMod(next, items.size)).id)
        }
      case 0xff0d | 0xff8d => current.fold(accept)(_.run())
      case 32 if current.isDefined => current.fold(IO.unit)(_.run())
      case 0xff51 | 0xff53 if current.exists(_.step.nonEmpty) =>
        IO(current.flatMap(_.step).foreach(_(if (code == 0xff51) -1 else 1)))
      case _ => shortcut(code, ch)
    }
  }
}
