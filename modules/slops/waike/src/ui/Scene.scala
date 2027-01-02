package waike.ui

import waike.graphics.*

enum PointerButton { case Primary, Secondary, Middle }

final case class ViewPosition(focus: Option[String], keyboard: Boolean, offsets: Map[String, Float])

/** Update and dispatch on the UI thread. Input handlers return messages to the host. */
final class Scene[A](
    metrics: Metrics,
    motion: => Boolean = true,
    scrollColor: => Color = Color.White.opacity(.25f),
) {
  private var root = new Node[A](View.stack(), metrics)
  private var hot = Option.empty[Node[A]]
  private var held = Option.empty[(Node[A], PointerButton)]
  private var drag = Option.empty[(Node[A], Float)]
  private var gesture = new SliderGesture
  private var focus = Option.empty[Node[A]]
  private var reorder = Option.empty[Reorder[A]]
  private var point = Option.empty[Point]
  private var keyboard = false
  private var preedit = Preedit.empty
  private var lastFrame = 0L
  private var scroller = Option.empty[Node[A]]
  private var wheelTravel = 0f
  private var lastWheel = 0L
  private var dirty = true

  /** Drop retained state when a window is reopened with the same root key. */
  def reset(): Unit = {
    leave()
    root = new Node(View.stack(), metrics)
    focus = None
    keyboard = false
    preedit = Preedit.empty
    lastFrame = 0
    dirty = false
  }

  def needsFrame: Boolean = dirty
  def invalidate(): Unit = dirty = true
  def overEditor: Boolean = hot.exists(_.events.editor.nonEmpty)
  def focused: Option[String] = focus.map(_.id)
  def hovered: Option[String] = hot.map(_.id)

  /** Include row padding and child controls, but respect clipping and modal overlays. */
  def pointed(matches: String => Boolean): Option[String] =
    if (reordering || drag.nonEmpty) None
    else point.flatMap(p => root.hit(p, n => matches(n.id))).map(_.id)
  def pointerPosition: Option[Point] = point
  def overButton: Boolean = hot.exists(n =>
    n.events.click.nonEmpty || n.events.range.nonEmpty ||
      n.events.pointerClick.exists(click => point.exists(p => click(n.shown, p).isDefined))
  )
  def overHandle: Boolean = hot.exists(_.events.source.nonEmpty)
  def overWheel: Boolean = hot.exists(_.events.number.nonEmpty)
  def draggingWheel: Boolean = held.exists(_._1.wheel.isDefined)
  def editingNumber: Boolean = keyboard && focus.exists(_.events.number.nonEmpty)
  def reordering: Boolean = reorder.exists(_.active)
  def capturing: Boolean = held.isDefined || drag.isDefined || reordering
  def cancelReorder(): Unit = if (reorder.isDefined) {
    held = None
    reorder = None
    refreshHover()
    dirty = true
  }
  def composing: Boolean = preedit.nonEmpty
  def editing: Boolean = focus.exists(_.events.editor.nonEmpty)
  def compose(text: String): Unit = compose(Preedit.atEnd(text))

  def compose(next: Preedit): Unit = if (
    next != preedit && !focus.exists(_.events.editor.exists(_.secret))
  ) {
    preedit = next
    dirty = true
  }
  def selectedText: Option[String] = focus.flatMap { n =>
    n.events.editor
      .filter(e => !e.secret && !n.selection.empty)
      .map(e => e.value.substring(n.selection.start, n.selection.end))
  }

  def editor: Option[TextInput] = focus.flatMap { n =>
    n.events.editor.filterNot(_.secret).map { field =>
      val r = n.view.geometry.padding.inside(n.shown)
      val s = n.selection
      def bytes(end: Int) =
        field.value.take(end).getBytes(java.nio.charset.StandardCharsets.UTF_8).length
      val prefix = field.value.take(if (preedit.nonEmpty) s.start else s.caret)
      val caret = metrics.width(prefix + preedit.prefix, field.font)
      val x = r.x + caret.min((r.w - 2).max(0))
      TextInput(field.value, bytes(s.caret), bytes(s.anchor), Rect(x, r.y, 2, r.h))
    }
  }
  def tooltip: Option[(Tooltip, Rect)] =
    hot.filter(_ => held.isEmpty).flatMap(n => n.events.tip.map(_ -> n.shown))
  def childBounds: Vector[(String, Rect)] = root.children.map(n => n.id -> n.bounds)
  private[waike] def paintedBounds(id: String): Option[Rect] =
    root.all.find(_.id == id).map(_.shown)
  def bounds(id: String): Option[Rect] = root.all.find(_.id == id).map(_.bounds)

  def scrollOffset(id: String): Float = root.all.find(_.id == id).fold(0f)(_.scrollOffset)

  def scrollTo(id: String, offset: Float): Unit = root.all.find(_.id == id).foreach { n =>
    if (n.scrollBy(offset - n.scrollOffset)) refreshTree()
  }

  /** Visible keyed items, including the partially clipped one at the top of a viewport. */
  def visibleItems(id: String)(matches: String => Boolean): Vector[(String, Rect)] =
    root.all
      .find(_.id == id)
      .iterator
      .flatMap { viewport =>
        viewport.all.collect {
          case n if matches(n.id) && n.bounds.intersects(viewport.bounds) => n.id -> n.bounds
        }
      }
      .toVector

  def restoreAnchor(id: String, items: Vector[(String, Rect)]): Unit = {
    val movement =
      items.iterator.flatMap { (key, old) => bounds(key).map(_.y - old.y) }.nextOption()
    movement.foreach(dy => scrollTo(id, scrollOffset(id) + dy))
  }

  /** Keep only control IDs and offsets when a page is unmounted. */
  def position(page: String): ViewPosition = {
    val nodes = root.all.find(_.id == page).iterator.flatMap(_.all)
    val offsets = nodes.filter(n => n.scrollable && n.id.nonEmpty).map(n => n.id -> n.scrollOffset)
    ViewPosition(focused, keyboard, offsets.toMap)
  }

  def restore(position: ViewPosition): Unit = {
    position.offsets.foreach { (id, offset) =>
      root.all.find(_.id == id).foreach(n => n.scrollBy(offset - n.scrollOffset))
    }
    refreshTree()
    position.focus.foreach(id => requestFocus(id, position.keyboard))
  }

  def update(view: View[A], size: Size): Unit = update(view)(_ => size)

  /** Measure before choosing a popup edge or allocating its render target. */
  def update(view: View[A])(constrain: Size => Size): Unit = {
    if (view.key != root.id) root = new Node(view, metrics)
    root.reconcile(view)
    root.arrange(constrain(root.preferred).bounds)
    if (reorder.exists(r => r.handle.events.source.isEmpty || !root.all.contains(r.handle)))
      cancelReorder()
    refreshTree()
  }

  def reveal(id: String): Unit = root.locate(id).foreach { n =>
    root.reveal(n)
    refreshTree()
  }

  def requestFocus(id: String, showRing: Boolean = false): Unit =
    root.locate(id).filter(_.events.focusable).foreach(takeFocus(_, showRing))

  private def setFocus(next: Option[Node[A]]): Unit = if (next != focus) {
    if (draggingWheel) held = None
    focus.foreach(_.wheel = None)
    preedit = Preedit.empty
    focus = next
  }

  private def takeFocus(node: Node[A], showRing: Boolean): Unit = {
    setFocus(Some(node))
    keyboard = showRing
    root.reveal(node)
    refreshHover()
    dirty = true
  }

  private def refreshTree(): Unit = {
    setFocus(focus.filter(n => n.events.focusable && root.visible(n)))
    focus.foreach { n =>
      n.wheel = n.wheel.filter(w =>
        n.events.number.exists(_.limit == w.limit) && w.selected == n.view.target.toInt
      )
    }
    held = held.filter((n, _) => n.events.interactive && root.all.contains(n))
    drag = drag.filter((n, _) => n.scrollable && root.all.contains(n))
    if (!editing) preedit = Preedit.empty
    refreshHover()
    dirty = true
  }

  private def refreshHover(): Unit = {
    val next =
      if (reordering) None
      else
        drag
          .map(_._1)
          .orElse(point.flatMap { p =>
            root.hit(p, _.onScrollBar(p)).orElse(root.hit(p, _.events.interactive))
          })
    if (next != hot) {
      dirty = true
      hot = next
    }
  }

  private def slide(n: Node[A], p: Point): Option[A] = n.events.range.flatMap { range =>
    val span = (n.shown.w - 2 * range.inset).max(1)
    val value = ((p.x - n.shown.x - range.inset) / span).max(0).min(1)
    n.value = value
    dirty = true
    Option.when(range.continuous)(range.change(value, Some(gesture)))
  }

  private def select(n: Node[A], p: Point, extend: Boolean): Unit =
    n.events.editor.foreach { editor =>
      val area = n.view.geometry.padding.inside(n.shown)
      val at = Editing.boundary(
        editor.value,
        Editing.locate(metrics, editor.display, editor.font, area, n.selection.caret, p),
      )
      n.selection = Selection(at, if (extend) n.selection.anchor else at)
      dirty = true
    }

  private def adjust(node: Node[A])(f: NumberWheel => Unit): Option[A] =
    node.events.number.flatMap { input =>
      val value = node.view.target.toInt
      val wheel = node.wheel.getOrElse(new NumberWheel(value, input.limit))
      node.wheel = Some(wheel)
      f(wheel)
      dirty = true
      Option.when(wheel.selected != value)(input.change(wheel.selected))
    }

  /** Dispatch crossed ticks before painting, using the latest action after reconciliation. */
  def advanceWheel(now: Long): Option[A] =
    focus.filter(_.wheel.exists(_.moving)).flatMap(n => adjust(n)(_.advance(now, motion)))

  def move(p: Point, now: Long = System.nanoTime()): Option[A] = {
    point = Some(p)
    if (reorder.exists(_.move(p))) {
      held = None
      dirty = true
    }
    refreshHover()
    drag.foreach { (node, offset) =>
      if (node.drag(p.y, offset)) refreshTree()
    }
    held.filter(_._2 == PointerButton.Primary).flatMap { (n, _) =>
      select(n, p, extend = true)
      if (n.wheel.isDefined) adjust(n)(_.drag(p.y, now))
      else slide(n, p)
    }
  }

  def leave(): Unit = {
    if (draggingWheel) focus.foreach(_.wheel = None)
    point = None
    scroller = None
    drag = None
    reorder = None
    hot = None
    held = None
    dirty = true
  }

  def press(button: PointerButton, now: Long = System.nanoTime()): Option[A] = {
    keyboard = false
    val target = button match {
      case PointerButton.Primary => hot
      case PointerButton.Secondary =>
        point.flatMap(p =>
          root.hit(p, n => n.events.secondary.nonEmpty || n.events.context.nonEmpty)
        )
      case PointerButton.Middle => point.flatMap(p => root.hit(p, _.events.middle.nonEmpty))
    }
    if (button == PointerButton.Primary)
      drag = for {
        node <- target
        p <- point if node.onScrollBar(p)
      } yield (node, node.grab(p.y))
    held = target.filter(_ => drag.isEmpty).map(_ -> button)
    reorder = for {
      (node, btn) <- held if btn == PointerButton.Primary
      if node.events.source.isDefined
      at <- point
    } yield new Reorder(node, at)
    dirty = true
    drag.foreach { (node, offset) =>
      if (point.exists(p => node.drag(p.y, offset))) refreshTree()
    }
    held.map(_._1).flatMap { node =>
      if (motion) node.press()
      if (node.events.focusable) setFocus(Some(node))
      if (button != PointerButton.Primary) None
      else
        point.flatMap { p =>
          if (node.events.range.isDefined) gesture = new SliderGesture
          select(node, p, extend = false)
          if (node.events.number.isDefined) adjust(node)(_.press(p.y, now))
          else slide(node, p)
        }
    }
  }

  def release(button: PointerButton, now: Long = System.nanoTime()): Option[A] = {
    if (button == PointerButton.Primary && draggingWheel) {
      val n = held.get._1
      held = None
      return adjust(n) { w =>
        keyboard = w.release(point.fold(0f)(_.y - n.shown.cy), now, motion)
      }
    }
    if (button == PointerButton.Primary && reordering) {
      val result = reorder.flatMap(_.drop(root))
      cancelReorder()
      return result
    }
    if (button == PointerButton.Primary) reorder = None
    if (button == PointerButton.Primary && drag.nonEmpty) {
      drag = None
      refreshHover()
    }
    val commit = held.filter(_._2 == button && button == PointerButton.Primary).flatMap { (n, _) =>
      n.events.range.filterNot(_.continuous).map(_.change(n.value, Some(gesture)))
    }
    val clicked = held.collect {
      case (n, `button`)
          if (if (button == PointerButton.Primary) hot.contains(n)
              else point.exists(n.shown.contains)) =>
        n
    }
    if (held.exists(_._2 == button)) held = None
    dirty = true
    commit.orElse(clicked.flatMap { n =>
      button match {
        case PointerButton.Primary =>
          activate(n, fromKey = false).orElse(
            n.events.pointerClick.flatMap(click => point.flatMap(click(n.shown, _)))
          )
        case PointerButton.Secondary =>
          n.events.secondary.orElse(
            n.events.context.flatMap(open => point.map(p => open(MenuAnchor(p))))
          )
        case PointerButton.Middle => n.events.middle
      }
    })
  }

  def wheel(delta: Float, now: Long = System.nanoTime()): Option[A] = point.flatMap { p =>
    // A number wheel is itself a scrolling surface. Other adjustments such as
    // volume or month must yield to the viewport when the panel overflows.
    root
      .hit(p, _.events.number.nonEmpty)
      .orElse(root.hit(p, _.scrollable))
      .orElse {
        root.hit(
          p,
          n => n.events.wheel.nonEmpty || n.events.steps.nonEmpty || n.events.range.nonEmpty,
        )
      }
      .flatMap { n =>
        val e = n.events
        if (e.number.nonEmpty || e.steps.nonEmpty || e.range.nonEmpty) {
          if (!scroller.contains(n) || now - lastWheel > 250000000L || wheelTravel * delta < 0)
            wheelTravel = 0
          lastWheel = now
          scroller = Some(n)
          wheelTravel += delta
          if (math.abs(wheelTravel) < 8) None
          else {
            val direction = wheelTravel.sign.toInt
            wheelTravel = 0
            if (e.number.nonEmpty) {
              if (draggingWheel) None
              else {
                setFocus(Some(n))
                keyboard = false
                adjust(n)(_.step(-direction, now, motion))
              }
            } else
              e.steps
                .map(_(direction))
                .orElse(e.range.map { r =>
                  r.change((n.view.target - direction * r.step).max(0).min(1), None)
                })
          }
        } else
          e.wheel.map(_(delta)).orElse {
            if (n.scrollBy(delta * 3.5f)) refreshTree()
            None
          }
      }
  }

  private def cycle(back: Boolean): Unit = {
    val order = root.all.filter(_.events.focusable).toVector
    if (order.nonEmpty) {
      val i = focus.fold(if (back) 0 else -1)(order.indexOf(_))
      val next = order((i + (if (back) -1 else 1) + order.size) % order.size)
      takeFocus(next, showRing = true)
    }
  }

  /** Prefer adjacent controls in the same row or column. A full-width button can be directly below
   *  either of two narrower controls.
   */
  private def navigate(key: Key): Unit = {
    val vertical = key == Key.Up || key == Key.Down
    val forward = key == Key.Right || key == Key.Down
    val controls = root.all.filter(_.events.focusable)
    val target = focus match {
      case None =>
        val visible = controls.filter(root.visible)
        if (forward) visible.nextOption() else visible.toVector.lastOption
      case Some(origin) =>
        def axis(r: Rect) = if (vertical) r.cy else r.cx
        def cross(r: Rect) = if (vertical) r.cx else r.cy
        def breadth(r: Rect) = if (vertical) r.w else r.h
        val from = origin.bounds
        def depth(r: Rect) = if (vertical) r.h else r.w
        controls
          .flatMap { n =>
            val to = n.bounds
            val advance = (axis(to) - axis(from)) * (if (forward) 1 else -1)
            Option.when(advance > 0 && advance + .01f >= (depth(from) + depth(to)) / 2) {
              val offset = (cross(to) - cross(from)).abs
              val gap = (offset - (breadth(from) + breadth(to)) / 2).max(0)
              (n, advance + offset * .1f + gap * 2)
            }
          }
          .minByOption(_._2)
          .map(_._1)
    }
    target.foreach(takeFocus(_, showRing = true))
  }

  private def numberKey(node: Node[A], key: Key): Option[A] = {
    var next = false
    val result = adjust(node) { w =>
      keyboard = true
      key match {
        case Key.Up | Key.Down => w.step(if (key == Key.Up) 1 else -1, System.nanoTime(), motion)
        case Key.Text(s) if s.length == 1 && s.head >= '0' && s.head <= '9' =>
          next = w.digit(s.head - '0')
        case Key.Backspace | Key.Clear | Key.Delete => w.set(0)
        case Key.Escape => w.cancel()
        case _ => ()
      }
    }
    if (key == Key.Enter || key == Key.Escape) setFocus(None)
    else if (next)
      root.all
        .filter(_.events.focusable)
        .dropWhile(_ != node)
        .drop(1)
        .nextOption()
        .filter(_.events.number.isDefined)
        .foreach(takeFocus(_, showRing = true))
    result
  }

  private def activate(n: Node[A], fromKey: Boolean): Option[A] =
    n.events.click.map(_(MenuAnchor(Point(n.shown.x, n.shown.bottom), Option.when(fromKey)(n.id))))

  def key(key: Key): Option[A] = key match {
    case Key.ContextMenu =>
      focus.flatMap { n =>
        root.all
          .filter(_.events.context.nonEmpty)
          .filter(_.all.contains(n))
          .flatMap(_.events.context)
          .toVector
          .lastOption
          .map { open =>
            open(MenuAnchor(Point(n.shown.x, n.shown.bottom), Some(n.id)))
          }
      }
    case Key.Escape if reorder.nonEmpty =>
      cancelReorder()
      None
    case Key.PageUp | Key.PageDown =>
      val regions = root.all.filter(_.scrollable).toVector
      val region = focus
        .flatMap(n => regions.reverseIterator.find(_.all.contains(n)))
        .orElse(regions.headOption)
      region.foreach { n =>
        val direction = if (key == Key.PageDown) 1 else -1
        if (n.scrollBy(n.bounds.h * .9f * direction)) refreshTree()
      }
      None
    case Key.Tab(back) =>
      cycle(back)
      None
    case _ if draggingWheel => None
    case _ if focus.exists(_.events.number.isDefined) && key != Key.Left && key != Key.Right =>
      numberKey(focus.get, key)
    case Key.Up | Key.Down | Key.Left | Key.Right
        if !editing && focus.forall(_.events.range.isEmpty) =>
      navigate(key)
      None
    case _ =>
      focus.flatMap { n =>
        val e = n.events
        key match {
          case Key.Enter => activate(n, fromKey = true)
          case Key.Text(" ") if e.editor.isEmpty => activate(n, fromKey = true)
          case _ if e.editor.nonEmpty =>
            e.editor.flatMap { editor =>
              val (text, selection) = Editing.edit(editor.value, n.selection, key, editor.maxLength)
              n.selection = selection
              dirty = true
              Option.when(text != editor.value)(editor.change(text))
            }
          case _ =>
            e.range.flatMap { r =>
              val change = key match {
                case Key.Left | Key.Down => Some(n.view.target - r.step)
                case Key.Right | Key.Up => Some(n.view.target + r.step)
                case Key.Home => Some(0f)
                case Key.End => Some(1f)
                case _ => None
              }
              change.map(v => r.change(v.max(0).min(1), None))
            }
        }
      }
  }

  /** Pass monotonic nanoseconds. Stop scheduling frames when needsFrame becomes false. */
  def advance(now: Long): Unit = {
    val elapsed = if (lastFrame == 0) 16f else ((now - lastFrame) / 1000000f).max(0).min(32)
    dirty = false
    if (reorder.exists(_.scroll(root, elapsed))) refreshTree()
    if (root.advance(now, hot, held.map(_._1), motion)) dirty = true
    if (focus.exists(_.wheel.exists(_.moving))) dirty = true
    refreshHover()
    lastFrame = if (dirty) now else 0
  }

  def paint(c: Canvas): Unit = {
    root.paint(c, preedit, held.map(_._1), focus, keyboard, scrollColor)
    reorder.foreach(_.paint(c, root))
  }
}
