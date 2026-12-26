package waike.ui

import waike.graphics.*

/** Mutable layout and input state lives only in the mounted tree. */
private[ui] final class Node[A](var view: View[A], metrics: Metrics) {
  var bounds = Rect(0, 0, 0, 0)
  private var natural = Size(0, 0)
  var children = Vector.empty[Node[A]]
  var hover = 0f
  var value = view.target
  private def last(text: String) = Selection(text.length, text.length)
  var selection = last(view.events.editor.fold("")(_.value))
  private var parentEnabled = true
  private def enabled = parentEnabled && view.isEnabled
  private var scroll = 0f
  private var extent = 0f

  def preferred: Size = natural
  private def width(available: Float) =
    view.geometry.width.getOrElse(if (view.geometry.wrapWidth) natural.w else available)
  private def height(available: Float) =
    view.geometry.height.getOrElse(if (view.geometry.wrapHeight) natural.h else available)
  def id = view.key
  def events = if (enabled) view.events else Events.disabled
  def all: Iterator[Node[A]] = Iterator.single(this) ++ children.iterator.flatMap(_.all)

  private def mount(views: Vector[View[A]]): Unit = {
    val keyed = children.iterator.filter(_.id.nonEmpty).map(n => n.id -> n).toMap
    val seen = scala.collection.mutable.Set.empty[String]
    children = views.zipWithIndex.map { (child, index) =>
      val existing =
        if (child.key.isEmpty) children.lift(index).filter(_.id.isEmpty)
        else {
          require(seen.add(child.key), s"duplicate sibling key '${child.key}'")
          keyed.get(child.key)
        }
      val node = existing.getOrElse(new Node(child, metrics))
      node.reconcile(child, enabled)
      node
    }
  }

  def reconcile(next: View[A], active: Boolean = true): Unit = {
    if (view.events.editor.isEmpty) next.events.editor.foreach(e => selection = last(e.value))
    parentEnabled = active
    view = next
    view.events.editor.foreach(e => selection = selection.clamp(e.value))
    next.layout match {
      case _: Layout.Rows[?] => () // The visible interval is determined during arrangement.
      case _ => mount(next.children)
    }
    val g = view.geometry
    val measured = view.layout match {
      case Layout.Leaf(measure) => measure(metrics)
      case rows: Layout.Rows[?] => Size(0, rows.extent)
      case Layout.Flow(vertical, gap, _) =>
        val spaces = gap * (children.size - 1).max(0)
        children.foldLeft(if (vertical) Size(0, spaces) else Size(spaces, 0)) { (s, n) =>
          if (vertical) Size(s.w.max(n.natural.w), s.h + n.natural.h)
          else Size(s.w + n.natural.w, s.h.max(n.natural.h))
        }
      case Layout.Stack | Layout.Scroll =>
        children.foldLeft(Size(0, 0)) { (s, n) =>
          val pos = n.view.geometry.position.getOrElse(Point(0, 0))
          Size(s.w.max(n.natural.w + pos.x), s.h.max(n.natural.h + pos.y))
        }
    }
    natural = Size(
      g.width.getOrElse(measured.w + g.padding.horizontal),
      g.height.getOrElse(measured.h + g.padding.vertical).min(g.maxHeight),
    )
  }

  def arrange(frame: Rect): Unit = {
    bounds = frame
    extent = 0
    val area = view.geometry.padding.inside(frame)
    view.layout match {
      case Layout.Leaf(_) => ()
      case Layout.Stack =>
        children.foreach { child =>
          val g = child.view.geometry
          val size = child.natural
          g.position match {
            case Some(p) => child.arrange(Rect(area.x + p.x, area.y + p.y, size.w, size.h))
            case None => child.arrange(area.center(child.width(area.w), child.height(area.h)))
          }
        }
      case rows @ Layout.Rows(keys, _, _, _) =>
        extent = (rows.extent - area.h).max(0)
        scroll = scroll.min(extent)
        val first = ((scroll / rows.stride).floor.toInt - 1).max(0)
        val end = (((scroll + area.h) / rows.stride).ceil.toInt + 1).min(keys.size)
        mount(Vector.tabulate(end - first) { offset =>
          val index = first + offset
          rows.render(index).keyed(keys(index))
        })
        children.zipWithIndex.foreach { (child, index) =>
          child.arrange(
            Rect(
              area.x,
              area.y + (first + index) * rows.stride - scroll,
              contentWidth(area),
              rows.height,
            )
          )
        }
      case Layout.Scroll =>
        val child = children.head
        val height = child.natural.h.max(area.h)
        extent = height - area.h
        scroll = scroll.min(extent)
        child.arrange(Rect(area.x, area.y - scroll, contentWidth(area), height))
      case Layout.Flow(vertical, gap, align) =>
        def length(n: Node[A]) = if (vertical) n.natural.h else n.natural.w
        val available = if (vertical) area.h else area.w
        val across = if (vertical) area.w else area.h
        val space = (available - gap * (children.size - 1).max(0)).max(0)
        var fixed = 0f
        var total = 0f
        children.foreach { n =>
          val weight = n.view.geometry.grow
          if (weight > 0) total += weight else fixed += length(n)
        }
        val shrink = if (fixed <= space) 1f else space / fixed
        var offset = 0f
        children.foreach { n =>
          val g = n.view.geometry
          val main = if (g.grow > 0) (space - fixed).max(0) * g.grow / total else length(n) * shrink
          val cross = (if (vertical) n.width(across) else n.height(across)).min(across)
          val diff = across - cross
          val padding = align match {
            case Align.Start => 0f
            case Align.Center => diff / 2
            case Align.End => diff
          }
          n.arrange(
            if (vertical) Rect(area.x + padding, area.y + offset, cross, main)
            else Rect(area.x + offset, area.y + padding, main, cross)
          )
          offset += main + gap
        }
    }
  }

  def scrollBy(delta: Float): Boolean = {
    val target = (scroll + delta).max(0).min(extent)
    if (scroll == target) false
    else {
      scroll = target
      arrange(bounds)
      true
    }
  }

  def scrollable: Boolean = enabled && extent > 0

  // Keep action buttons and focus rings out of the scrollbar's pointer target.
  private def hasThumb = scrollable && bounds.h > 26
  private def contentWidth(area: Rect) =
    if (hasThumb) area.w.min(bounds.right - View.scrollbarWidth - area.x).max(0) else area.w
  private def fadeDepth = if (view.geometry.fade.nonEmpty) (bounds.h * .12f).min(20) else 0f
  private def trackHeight = (bounds.h - 12).max(1)
  private def thumbHeight =
    (trackHeight * bounds.h / (extent + bounds.h).max(1)).max(14).min(trackHeight)
  private def thumbTop = bounds.y + 6 + (trackHeight - thumbHeight) * scroll / extent
  def onScrollBar(point: Point): Boolean =
    hasThumb && point.x >= bounds.right - View.scrollbarWidth && bounds.contains(point)

  /** Clicking the track centers the thumb at the pointer. Pressing the thumb preserves the grab
   *  point even when the pointer leaves the list.
   */
  def grab(y: Float): Float =
    if (y >= thumbTop && y <= thumbTop + thumbHeight) y - thumbTop else thumbHeight / 2

  def drag(y: Float, offset: Float): Boolean = {
    val distance = (trackHeight - thumbHeight).max(1)
    scrollBy((y - offset - bounds.y - 6) / distance * extent - scroll)
  }

  /** Materialize an off-screen row before trying to focus or reveal it. */
  def locate(key: String): Option[Node[A]] =
    if (id == key) Some(this)
    else
      children.iterator.flatMap(_.locate(key)).nextOption().orElse {
        view.layout match {
          case rows: Layout.Rows[?] =>
            val index = rows.keys.indexOf(key)
            if (index >= 0) scrollBy(index * rows.stride - scroll)
            children.find(_.id == key)
          case _ => None
        }
      }

  def reveal(node: Node[A]): Boolean = {
    if (this eq node) true
    else if (children.exists(_.reveal(node))) {
      if (extent > 0) {
        val area = view.geometry.padding.inside(bounds)
        val inset = fadeDepth.min(((area.h - node.bounds.h) / 2).max(0))
        if (node.bounds.y < area.y + inset || node.bounds.h > area.h)
          scrollBy(node.bounds.y - area.y - inset)
        else if (node.bounds.bottom > area.bottom - inset)
          scrollBy(node.bounds.bottom - area.bottom + inset)
      }
      true
    } else false
  }

  /** A mounted row can still be clipped away by a scrolling ancestor. */
  def visible(node: Node[A]): Boolean =
    (this eq node) || (bounds.intersects(node.bounds) && children.exists(_.visible(node)))

  def hit(point: Point, matches: Node[A] => Boolean): Option[Node[A]] =
    if (!enabled || !bounds.contains(point)) None
    else
      children.reverseIterator
        .flatMap(_.hit(point, matches))
        .nextOption()
        .orElse(Option.when(matches(this))(this))

  def paint(
      c: Canvas,
      preedit: Preedit,
      down: Option[Node[A]],
      focus: Option[Node[A]],
      keyboard: Boolean,
      scrollColor: Color,
      clip: Option[Rect] = None,
  ): Unit = {
    def content(): Unit = {
      val current = focus.contains(this)
      view.draw(
        c,
        bounds,
        Visual(
          hover,
          down.contains(this),
          current,
          current && keyboard,
          value,
          selection.caret,
          selection.anchor,
          if (current) preedit else Preedit.empty,
        ),
      )
      val viewport =
        if (view.geometry.clip) Some(clip.fold(bounds)(_.intersection(bounds))) else clip
      children.foreach { n =>
        if (viewport.forall(_.intersects(n.bounds)))
          n.paint(c, preedit, down, focus, keyboard, scrollColor, viewport)
      }
      if (extent > 0 && fadeDepth > 0) view.geometry.fade.foreach { color =>
        val area = view.geometry.padding.inside(bounds)
        def edge(amount: Float, top: Boolean): Unit = if (amount > 0) {
          val size = amount.min(fadeDepth)
          val y = if (top) area.y else area.bottom
          val sign = if (top) 1 else -1
          c.gradient(Point(area.x, y), Point(area.x, y + size * sign), color, color.opacity(0)) {
            c.rect(Rect(area.x, if (top) y else y - size, contentWidth(area), size), Color.White)
          }
        }
        edge(scroll, top = true)
        edge(extent - scroll, top = false)
      }
      if (hasThumb) {
        val w = 2 + hover * 2
        c.rect(Rect(bounds.right - 2 - w / 2, thumbTop, w, thumbHeight), scrollColor, w / 2)
      }
    }
    def draw(): Unit = if (view.geometry.clip) c.saved { c.clip(bounds); content() } else content()
    def composite(): Unit = view.composite match {
      case None => draw()
      case Some(layer) => layer(c, bounds, () => draw())
    }
    if (parentEnabled && !view.isEnabled && view.dimmed) c.opacity(bounds, .38f)(composite())
    else composite()
  }
}
