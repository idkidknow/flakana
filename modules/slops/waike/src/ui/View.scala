package waike.ui

import waike.graphics.*

enum Key {
  case Tab(back: Boolean)
  case Enter, Escape, SwitchTab, Left, Right, Up, Down, Home, End, Backspace, Delete, Clear,
    DeleteWord
  case SelectAll, Copy, Cut, Paste, PageUp, PageDown, Preferences, Find, Undo, Redo
  case ShiftEnter, AltLeft, AltUp, AltDown, ContextMenu
  case Move(to: Motion, extend: Boolean)
  case Text(value: String)
  case DeleteAround(beforeBytes: Int, afterBytes: Int)
}

final case class Insets(left: Float, top: Float, right: Float, bottom: Float) {
  def horizontal = left + right
  def vertical = top + bottom
  def inside(r: Rect): Rect =
    Rect(r.x + left, r.y + top, (r.w - horizontal).max(0), (r.h - vertical).max(0))
}

private[ui] sealed trait Layout[+A] {
  def map[B](f: A => B): Layout[B] = this match {
    case static: Layout.Static => static
    case Layout.Rows(keys, h, gap, render) => Layout.Rows(keys, h, gap, i => render(i).map(f))
  }
}

private[ui] object Layout {
  sealed trait Static extends Layout[Nothing]
  final case class Leaf(measure: Metrics => Size) extends Static
  final case class Flow(vertical: Boolean, gap: Float, align: Align) extends Static
  case object Stack extends Static
  case object Scroll extends Static
  final case class Rows[+A](keys: Vector[String], height: Float, gap: Float, render: Int => View[A])
      extends Layout[A] {
    val stride = height + gap
    val extent = (keys.size * stride - gap).max(0)
  }
}

private[ui] final case class Page(depth: Int, order: Int, vertical: Boolean, enterY: Float = 0)
private[ui] final case class Cursor(index: Int, color: Color)

private[ui] final case class Geometry(
    width: Option[Float] = None,
    height: Option[Float] = None,
    maxHeight: Float = Float.MaxValue,
    grow: Float = 0,
    wrapWidth: Boolean = false,
    wrapHeight: Boolean = false,
    padding: Insets = Insets(0, 0, 0, 0),
    position: Option[Point] = None,
    clip: Boolean = false,
    fadeEdges: Boolean = false,
    page: Option[Page] = None,
    cursor: Option[Cursor] = None,
    lift: Option[() => Float] = None,
    pressable: Boolean = false,
    hoverGroup: Boolean = false,
)

private[ui] final case class Editor[+A](
    value: String,
    font: Font,
    change: String => A,
    secret: Boolean,
    maxLength: Int,
) {
  // Retain UTF-16 offsets for hit testing without feeding the secret to the glyph cache.
  val display: String = if (secret) "•" * value.length else value
  override def toString: String = s"Editor($display)"
}

/** Stable identity for one pointer drag, including pauses and view updates. */
final class SliderGesture private[ui] ()

private[ui] final case class RangeInput[+A](
    inset: Float,
    step: Float,
    continuous: Boolean,
    change: (Float, Option[SliderGesture]) => A,
)

final case class Tooltip(title: String, gestures: String = "")
final case class MenuAnchor(point: Point, keyboardFocus: Option[String] = None)

private[ui] final case class WheelInput[+A](limit: Int, change: Int => A)

private[ui] final case class Events[+A](
    click: Option[MenuAnchor => A] = None,
    secondary: Option[A] = None,
    middle: Option[A] = None,
    wheel: Option[Float => A] = None,
    steps: Option[Int => A] = None,
    range: Option[RangeInput[A]] = None,
    number: Option[WheelInput[A]] = None,
    editor: Option[Editor[A]] = None,
    tip: Option[Tooltip] = None,
    source: Option[DragSource[A]] = None,
    destination: Option[DropTarget] = None,
    context: Option[MenuAnchor => A] = None,
    pointerClick: Option[(Rect, Point) => Option[A]] = None,
) {
  def map[B](f: A => B): Events[B] = Events(
    click.map(_.andThen(f)),
    secondary.map(f),
    middle.map(f),
    wheel.map(_.andThen(f)),
    steps.map(_.andThen(f)),
    range.map(r => r.copy(change = (v, gesture) => f(r.change(v, gesture)))),
    number.map(n => n.copy(change = n.change.andThen(f))),
    editor.map(e => e.copy(change = e.change.andThen(f))),
    tip,
    source.map(s => s.copy(onDrop = (id, pos) => s.onDrop(id, pos).map(f))),
    destination,
    context.map(_.andThen(f)),
    pointerClick.map(click => (r, p) => click(r, p).map(f)),
  )

  def focusable = click.isDefined || range.isDefined || number.isDefined || editor.isDefined
  def interactive =
    focusable || secondary.isDefined || middle.isDefined || tip.nonEmpty || source.nonEmpty ||
      context.nonEmpty || pointerClick.nonEmpty
}

private[ui] object Events {
  val disabled: Events[Nothing] = Events()
}

/** State retained by the mounted node, independent of the immutable view. */
final case class Visual(
    hover: Float,
    pressed: Boolean,
    focused: Boolean,
    focusVisible: Boolean,
    value: Float,
    caret: Int,
    anchor: Int,
    padding: Insets,
    preedit: Preedit = Preedit.empty,
    depression: Float = 0f,
    groupHover: Float = 0f,
)

type Draw = (Canvas, Rect, Visual) => Unit

/** Keys identify siblings. Keep them stable across moves to preserve focus and animation state. */
final case class View[+A] private[ui] (
    private[ui] val layout: Layout[A],
    private[ui] val children: Vector[View[A]] = Vector.empty,
    private[ui] val geometry: Geometry = Geometry(),
    private[ui] val events: Events[A] = Events(),
    private[ui] val key: String = "",
    private[ui] val draw: Draw = (_, _, _) => (),
    private[ui] val composite: Option[(Canvas, Rect, () => Unit) => Unit] = None,
    private[ui] val target: Float = 0f,
    private[ui] val animated: Boolean = true,
    private[ui] val elastic: Boolean = false,
    private[ui] val isEnabled: Boolean = true,
    private[ui] val dimmed: Boolean = true,
) {

  /** Dim an unavailable control and exclude the subtree from pointer and keyboard input. */
  def enabled(value: Boolean): View[A] = copy(isEnabled = value, dimmed = true)

  /** Prevent edits while keeping the configured value legible. */
  def readOnly(value: Boolean): View[A] =
    if (value) copy(isEnabled = false, dimmed = false) else this

  def maxHeight(n: Float): View[A] = copy(geometry = geometry.copy(maxHeight = n))
  def layer(f: (Canvas, Rect, () => Unit) => Unit): View[A] = copy(composite = Some(f))

  def keyed(id: String): View[A] = copy(key = id)
  def width(n: Float): View[A] = copy(geometry = geometry.copy(width = Some(n)))
  def height(n: Float): View[A] = copy(geometry = geometry.copy(height = Some(n)))

  /** Wrapping uses the measured child size instead of stretching along the cross axis. */
  def wrapWidth: View[A] = copy(geometry = geometry.copy(width = None, wrapWidth = true))
  def wrapHeight: View[A] = copy(geometry = geometry.copy(height = None, wrapHeight = true))
  def size(w: Float, h: Float): View[A] = width(w).height(h)
  def at(x: Float, y: Float): View[A] = copy(geometry = geometry.copy(position = Some(Point(x, y))))
  def grow(weight: Float = 1): View[A] = copy(geometry = geometry.copy(grow = weight))
  def clip: View[A] = copy(geometry = geometry.copy(clip = true))

  def fadeEdges: View[A] = copy(geometry = geometry.copy(fadeEdges = true))
  def pad(n: Float): View[A] = pad(n, n)
  def pad(x: Float, y: Float): View[A] = pad(Insets(x, y, x, y))
  def pad(insets: Insets): View[A] = copy(geometry = geometry.copy(padding = insets))

  /** Disable interpolation for periodic samples to avoid waking an idle surface for animation. */
  def value(v: Float, animate: Boolean = true): View[A] = copy(target = v, animated = animate)

  /** Only small spatial accents, such as a switch thumb, may overshoot. */
  def elasticValue(v: Float): View[A] = copy(target = v, elastic = true)
  def pressable: View[A] = copy(geometry = geometry.copy(pressable = true))

  /** Share hover feedback with descendants without changing which control owns the pointer. */
  def hoverGroup: View[A] = copy(geometry = geometry.copy(hoverGroup = true))

  def page(depth: Int, order: Int, vertical: Boolean = false): View[A] =
    copy(geometry = geometry.copy(page = Some(Page(depth, order, vertical))))
  def appearFrom(dy: Float): View[A] =
    copy(geometry = geometry.copy(page = Some(Page(0, 0, vertical = false, enterY = dy))))
  def selection(index: Int, color: Color): View[A] =
    copy(geometry = geometry.copy(cursor = Some(Cursor(index, color))))

  /** Transient position supplied by the host, shared by input and painting. */
  private[waike] def lift(dy: => Float): View[A] =
    copy(geometry = geometry.copy(lift = Some(() => dy)))

  def map[B](f: A => B): View[B] =
    copy(layout = layout.map(f), children = children.map(_.map(f)), events = events.map(f))
  def tip(text: String, gestures: String = ""): View[A] =
    copy(events = events.copy(tip = Option.when(text.nonEmpty)(Tooltip(text, gestures))))
  def onClick[B >: A](action: B): View[B] = onActivate(_ => action)
  def onActivate[B >: A](action: MenuAnchor => B): View[B] =
    copy(events = events.copy(click = Some(action)))
  def onSecondary[B >: A](action: B): View[B] = copy(events = events.copy(secondary = Some(action)))

  /** Open at the pointer or at the focused control inside this group. */
  def onContext[B >: A](open: MenuAnchor => B): View[B] =
    copy(events = events.copy(context = Some(open)))

  /** Resolve a pointer shortcut for both cursor feedback and clicks, without an extra tab stop. */
  def pointerAction[B >: A](pick: (Rect, Point) => Option[B]): View[B] =
    copy(events = events.copy(pointerClick = Some(pick)))
  def onMiddle[B >: A](action: B): View[B] = copy(events = events.copy(middle = Some(action)))

  /** Pair a handle with dropTarget rows in this scene. A small movement is still a click. Return
   *  None for unrelated targets and no-op positions.
   */
  def dragHandle[B >: A](caption: String, tint: Color)(
      drop: (String, Insertion) => Option[B]
  ): View[B] = copy(events = events.copy(source = Some(DragSource(caption, tint, drop))))
  def dropTarget(id: String, whole: Boolean = false): View[A] =
    copy(events = events.copy(destination = Some(DropTarget(id, whole))))

  def onWheel[B >: A](action: Float => B): View[B] =
    copy(events = events.copy(wheel = Some(action)))

  /** Accumulate high-resolution trackpad events for discrete controls. */
  def onStep[B >: A](action: Int => B): View[B] = copy(events = events.copy(steps = Some(action)))

  def behind(background: Draw): View[A] = copy(draw = (c, r, state) => {
    background(c, r, state)
    draw(c, r, state)
  })

  def surface(color: Color, radius: Float, border: Color = Color.Transparent): View[A] =
    behind { (c, r, _) =>
      c.rect(r, color, radius)
      if (border.alpha > 0) c.rect(r.inset(0.5f), border, (radius - 0.5f).max(0), 1)
    }

  def scroll(id: String): View[A] =
    View(Layout.Scroll, Vector(this), key = id).clip
}

object View {

  /** Maximum horizontal space reserved by a vertical scrollbar. */
  val scrollbarWidth = 8f

  def row[A](gap: Float = 0, align: Align = Align.Center)(items: View[A]*): View[A] =
    View(Layout.Flow(false, gap, align), items.toVector)
  def column[A](gap: Float = 0, align: Align = Align.Center)(items: View[A]*): View[A] =
    View(Layout.Flow(true, gap, align), items.toVector)

  /** Keys are indexed eagerly. Only visible rows and their neighbors are built and measured. */
  def lazyColumn[T, A](items: IndexedSeq[T], height: Float, gap: Float = 0)(
      key: T => String
  )(row: T => View[A]): View[A] = {
    require(height > 0 && gap >= 0, "invalid row height or gap")
    val keys = items.iterator.map(key).toVector
    require(
      !keys.contains("") && keys.distinct.size == keys.size,
      "rows require distinct nonempty keys",
    )
    View(Layout.Rows(keys, height, gap, i => row(items(i)))).clip
  }

  def stack[A](items: View[A]*): View[A] = View(Layout.Stack, items.toVector)
  def space: View[Nothing] = box(0, 0).grow()
  def box(w: Float, h: Float): View[Nothing] = View(Layout.Leaf(_ => Size(w, h)))
  def paint(w: Float, h: Float)(f: Draw): View[Nothing] = box(w, h).copy(draw = f)

  def label(
      text: String,
      font: Font,
      color: Color,
      align: Align = Align.Start,
      keepEnd: Boolean = false,
  ): View[Nothing] =
    View(
      Layout.Leaf(m => Size(m.width(text, font).ceil, (font.size * 1.4f).ceil)),
      draw = (c, r, _) => c.text(text, r, font, color, align, keepEnd),
    )

  /** Reserve a bounded number of lines and wrap at the final allocated width. When a page already
   *  knows the text width it can reserve just the lines needed.
   */
  def paragraph(
      text: String,
      font: Font,
      color: Color,
      lines: Int = 2,
      align: Align = Align.Start,
      measureAt: Option[Float] = None,
  ): View[Nothing] = {
    require(lines > 0, "a paragraph needs at least one line")
    val step = (font.size * 1.35f).ceil
    View(
      Layout.Leaf { m =>
        val count = measureAt.fold(lines)(w => m.wrap(text, font, w, lines).size.max(1))
        Size(m.width(text, font).ceil, step * count)
      },
      draw = (c, r, _) => {
        val count = (r.h / step).toInt.min(lines).max(1)
        val rows = c.wrap(text, font, r.w, count)
        val y = r.cy - rows.size * step / 2
        rows.zipWithIndex.foreach { (line, i) =>
          c.text(line, Rect(r.x, y + i * step, r.w, step), font, color, align)
        }
      },
    )
  }

  def icon(path: String, size: Float, color: Color, stroke: Float = 1.8f): View[Nothing] =
    paint(size, size) { (c, r, _) => c.icon(path, r.center(size, size), color, stroke) }
      .size(size, size)
}
