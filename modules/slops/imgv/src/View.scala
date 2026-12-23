package imgv

final case class Point(x: Double, y: Double) {
  def +(p: Point): Point = Point(x + p.x, y + p.y)
  def -(p: Point): Point = Point(x - p.x, y - p.y)
  def *(s: Double): Point = Point(x * s, y * s)
  def distance(p: Point): Double = math.hypot(x - p.x, y - p.y)
}

final case class Box(x: Double, y: Double, w: Double, h: Double) {
  def origin = Point(x, y)
  def center = Point(x + w / 2, y + h / 2)
  def right = x + w
  def bottom = y + h
  def expand(by: Double): Box = Box(x - by, y - by, w + 2 * by, h + 2 * by)
  def contains(p: Point): Boolean =
    p.x >= x && p.y >= y && p.x < right && p.y < bottom
}

private[imgv] def clamp(x: Double, lo: Double, hi: Double): Double =
  x.min(hi).max(lo)

private[imgv] final case class Size(width: Int, height: Int)

private[imgv] object View {
  val minimum = Size(220, 160)
  val default = Size(900, 600)
}

final case class Scrollbar(
    track: Box,
    thumb: Box,
    vertical: Boolean,
    range: Double,
) {
  def advance(delta: Point): Point =
    if (vertical) Point(0, -delta.y * range / (track.h - thumb.h))
    else Point(-delta.x * range / (track.w - thumb.w), 0)
}

/** All geometry is in logical surface coordinates. The image offset is relative
 *  to the window center, even when the layer window moves.
 */
final class View {
  private val zero = Point(0, 0)
  private var screen = Box(0, 0, View.default.width, View.default.height)
  private var floating = Option.empty[Box]
  private var imageWidth = 1
  private var imageHeight = 1
  private var manual = Option.empty[Double]
  private var offset = zero
  private var turns = 0
  var mirror = false
  var window = screen
  var layer = false
  var pixelRatio = 1.0

  def rotation: Int = turns
  private def width = if (turns % 2 == 0) imageWidth else imageHeight
  private def height = if (turns % 2 == 0) imageHeight else imageWidth
  private def fitScale = (window.w / width).min(window.h / height)
  def scale: Double = manual.getOrElse(fitScale)
  def image: Box = {
    val w = width * scale
    val h = height * scale
    val p = window.center + offset
    Box(p.x - w / 2, p.y - h / 2, w, h)
  }

  def load(w: Int, h: Int): Unit = {
    imageWidth = w
    imageHeight = h
    turns = 0
    mirror = false
    fit()
  }

  private[imgv] def initialSize(bounds: Size, style: Style): Size = {
    val min = View.minimum
    def available(span: Int): Int = {
      val margin = (span / 20).max(style.padding)
      (span - 2 * (margin + style.border)).max(1)
    }
    val maxW = available(bounds.width)
    val maxH = available(bounds.height)
    val smallest =
      (min.width.toDouble / width).max(min.height.toDouble / height)
    val largest = (maxW.toDouble / width).min(maxH.toDouble / height)
    val factor = (1 / pixelRatio).max(smallest).min(largest)
    Size(
      (width * factor).round.toInt.max(min.width).min(maxW),
      (height * factor).round.toInt.max(min.height).min(maxH),
    )
  }

  private[imgv] def centerLayer(size: Size): Unit = {
    val w = screen.w.min(size.width)
    val h = screen.h.min(size.height)
    def snap(n: Double) = (n * pixelRatio).round / pixelRatio
    window =
      Box(snap(screen.center.x - w / 2), snap(screen.center.y - h / 2), w, h)
  }

  def configure(
      w: Int,
      h: Int,
      asLayer: Boolean,
      style: Style = Style(),
  ): Unit = {
    if (layer) floating = Some(window)
    val margin = if (asLayer) 0 else style.padding
    val border = style.border.min((w.min(h) - 1).max(0) / 2)
    screen = Box(margin, margin, w, h).expand(-border)
    layer = asLayer
    window =
      if (!layer) screen
      else {
        val fw = window.w.min(w * 0.75).round.toDouble
        val fh = window.h.min(h * 0.75).round.toDouble
        val box = floating.getOrElse(Box((w - fw) / 2, (h - fh) / 2, fw, fh))
        box.copy(w = box.w.min(screen.w), h = box.h.min(screen.h))
      }
    move(zero)
    pan(zero)
  }

  def fit(): Unit = {
    manual = None
    center()
  }

  def center(): Unit = offset = zero

  def rotate(by: Int): Unit = {
    turns = (turns + by + 4) % 4
    offset = Point(-by * offset.y, by * offset.x)
    pan(zero)
  }

  def zoom(factor: Double, anchor: Point): Unit = {
    val old = scale
    manual = Some(
      clamp(old * factor, fitScale.min(1.0) / 16, fitScale.max(1.0) * 64)
    )
    val focus = anchor - window.center
    offset = focus + (offset - focus) * (scale / old)
    pan(zero)
  }

  /** Only actual image motion contributes to the release velocity. */
  def pan(delta: Point): Point = {
    val before = offset
    val requested = offset + delta
    val dx = ((width * scale - window.w) / 2).max(0)
    val dy = ((height * scale - window.h) / 2).max(0)
    offset = Point(clamp(requested.x, -dx, dx), clamp(requested.y, -dy, dy))
    offset - before
  }

  def move(delta: Point): Unit = if (layer) {
    window = window.copy(
      x = clamp(window.x + delta.x, screen.x, screen.right - window.w),
      y = clamp(window.y + delta.y, screen.y, screen.bottom - window.h),
    )
  }

  def movesWindow(direct: Boolean): Boolean =
    layer && (direct || (width * scale <= window.w + 0.001 && height * scale <= window.h + 0.001))

  def drag(delta: Point, direct: Boolean): Point = {
    if (movesWindow(direct)) {
      move(delta)
      zero
    } else pan(delta)
  }

  /** The corner nearest the press follows the pointer. Keep the opposite corner
   *  fixed even when the pointer passes a size limit.
   */
  def resize(start: Box, press: Point, delta: Point): Unit = if (layer) {
    def edges(
        a: Double,
        b: Double,
        d: Double,
        near: Boolean,
        start: Double,
        limit: Double,
        min: Double,
    ) =
      if (near) (clamp(a + d, start, b - min), b)
      else (a, clamp(b + d, (a + min).min(limit), limit))
    val (l, r) = edges(
      start.x,
      start.right,
      delta.x,
      press.x < start.center.x,
      screen.x,
      screen.right,
      View.minimum.width,
    )
    val (t, b) = edges(
      start.y,
      start.bottom,
      delta.y,
      press.y < start.center.y,
      screen.y,
      screen.bottom,
      View.minimum.height,
    )
    window = Box(l, t, r - l, b - t)
    pan(zero)
  }

  def bars: List[Scrollbar] = {
    def bar(vertical: Boolean): Option[Scrollbar] = {
      val span = if (vertical) window.h else window.w
      val full = if (vertical) image.h else image.w
      val range = full - span
      val length = span - 20
      Option.when(range > 0.001 && length > 24) {
        val size = (length * span / full).max(22)
        val shift = if (vertical) offset.y else offset.x
        val pos = (length - size) * (0.5 - shift / range)
        def box(from: Double, len: Double) =
          if (vertical) Box(window.right - 14, window.y + 5 + from, 14, len)
          else Box(window.x + 5 + from, window.bottom - 14, len, 14)
        Scrollbar(box(0, length), box(pos, size), vertical, range)
      }
    }
    List(false, true).flatMap(bar)
  }
}

final class Playback {
  private var delays = Vector(100)
  private var next = Long.MaxValue
  private var index = 0
  var speed = 1.0
  def count = delays.size
  def frame = index
  def playing = next != Long.MaxValue
  def deadline = next

  def load(times: Vector[Int], now: Long): Unit = {
    delays = times
    index = 0
    play(now)
  }

  private def play(now: Long): Unit =
    next =
      if (count > 1) now + (delays(index) * 1000000L / speed).toLong
      else Long.MaxValue

  def toggle(now: Long): Unit =
    if (playing) next = Long.MaxValue else play(now)

  def seek(i: Int): Unit = {
    index = Math.floorMod(i, count)
    next = Long.MaxValue
  }

  def tick(now: Long): Boolean = {
    if (!playing || now < next) false
    else {
      index = (index + 1) % count
      play(next)
      if (next <= now) play(now)
      true
    }
  }
}
