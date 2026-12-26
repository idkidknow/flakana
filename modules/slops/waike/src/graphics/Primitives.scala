package waike.graphics

/** Immutable pixels supplied by the desktop. Keep only an identity token in the renderer so
 *  evicting or replacing a notification can immediately drop its Scala pixel array.
 */
private[waike] trait Bitmap {
  def width: Int
  def height: Int
  def argb: Array[Int]
  private[graphics] val key: AnyRef = new Object
}

final case class Point(x: Float, y: Float) {
  def -(p: Point): Point = Point(x - p.x, y - p.y)
}

final case class Size(w: Float, h: Float) {
  def bounds: Rect = Rect(0, 0, w, h)
}

final case class Rect(x: Float, y: Float, w: Float, h: Float) {
  def right: Float = x + w
  def bottom: Float = y + h
  def cx: Float = x + w / 2
  def cy: Float = y + h / 2
  def size: Size = Size(w, h)
  def origin: Point = Point(x, y)
  def contains(p: Point): Boolean = p.x >= x && p.y >= y && p.x < right && p.y < bottom
  def intersects(other: Rect): Boolean =
    right > other.x && other.right > x && bottom > other.y && other.bottom > y
  def intersection(other: Rect): Rect = {
    val left = x.max(other.x)
    val top = y.max(other.y)
    Rect(left, top, (right.min(other.right) - left).max(0), (bottom.min(other.bottom) - top).max(0))
  }
  def inset(n: Float): Rect = Rect(x + n, y + n, (w - 2 * n).max(0), (h - 2 * n).max(0))
  def offset(dx: Float, dy: Float): Rect = copy(x = x + dx, y = y + dy)
  def center(width: Float, height: Float): Rect =
    Rect(cx - width / 2, cy - height / 2, width, height)
}

opaque type Color = Int
object Color {
  val Transparent: Color = 0
  val White: Color = 0xffffffff
  val Black: Color = 0xff000000
  def rgb(value: Int): Color = value | 0xff000000
  def parse(hex: String): Option[Color] =
    Option.when(hex.matches("#[a-fA-F0-9]{6}"))(rgb(Integer.parseInt(hex.tail, 16)))
  extension (c: Color) {
    def hex: String = f"#${c & 0xffffff}%06X"
    def contrast(other: Color): Double = {
      val a = luminance
      val b = other.luminance
      (a.max(b) + .05) / (a.min(b) + .05)
    }
    def argb: Int = c
    def alpha: Float = (c >>> 24) / 255f

    /** Relative luminance of an opaque sRGB color. */
    def luminance: Double = {
      def linear(shift: Int): Double = {
        val x = ((c >>> shift) & 255) / 255.0
        if (x <= .04045) x / 12.92 else math.pow((x + .055) / 1.055, 2.4)
      }
      .2126 * linear(16) + .7152 * linear(8) + .0722 * linear(0)
    }
    def foreground: Color = {
      val y = luminance
      if (1.05 / (y + .05) >= 4.5) White
      else if (y >= .27) rgb(0x12272b)
      else Black
    }
    def opacity(value: Float): Color =
      (c & 0xffffff) | ((255 * value.max(0).min(1)).round << 24)
    def fade(fraction: Float): Color = c.opacity(c.alpha * fraction)
    def mix(to: Color, progress: Float): Color = {
      def channel(shift: Int): Int = {
        val a = (c >>> shift) & 255
        val b = (to >>> shift) & 255
        (a + (b - a) * progress).round << shift
      }
      if (progress <= 0) c
      else if (progress >= 1) to
      else channel(0) | channel(8) | channel(16) | channel(24)
    }
  }
}

final case class Font(size: Float = 14f, weight: Int = 400, mono: Boolean = false)
enum Align { case Start, Center, End }

/** Measurements in logical pixels. A fake implementation suffices for layout tests. */
trait Metrics {
  def width(text: String, font: Font): Float

  /** Prefer whitespace breaks, falling back to a code-point boundary for long tokens and scripts
   *  without spaces. Preserve explicit newlines.
   */
  final def wrap(text: String, font: Font, available: Float, lines: Int): Vector[String] = {
    val out = Vector.newBuilder[String]
    var remaining = text.replace("\r", "").trim
    var count = 0
    while (remaining.nonEmpty && count < lines && available > 0) {
      val end = remaining.indexOf('\n')
      val line = if (end < 0) remaining else remaining.take(end)
      if (count == lines - 1) {
        out += fit(if (end < 0) line else line + "…", font, available)
        remaining = ""
      } else if (width(line, font) <= available) {
        out += line
        remaining = remaining.drop(line.length + 1)
      } else {
        var low = 1
        var high = line.codePointCount(0, line.length)
        while (low + 1 < high) {
          val mid = (low + high) / 2
          if (width(line.take(line.offsetByCodePoints(0, mid)), font) <= available) low = mid
          else high = mid
        }
        val max = line.offsetByCodePoints(0, low)
        val space = line.lastIndexWhere(_.isWhitespace, max)
        val i = if (space > max / 2) space else max
        out += line.take(i).trim
        remaining = remaining.drop(i).dropWhile(c => c != '\n' && c.isWhitespace)
      }
      count += 1
    }
    out.result()
  }

  /** Connector names and paths often differ only in their last few characters. */
  final def fit(text: String, font: Font, available: Float, keepEnd: Boolean = false): String =
    if (available <= 0) ""
    else if (width(text, font) <= available) text
    else if (width("…", font) > available) ""
    else {
      var low = 0
      var high = text.codePointCount(0, text.length)
      def candidate(n: Int) =
        if (keepEnd) "…" + text.substring(text.offsetByCodePoints(text.length, -n))
        else text.substring(0, text.offsetByCodePoints(0, n)) + "…"
      while (low + 1 < high) {
        val mid = (low + high) / 2
        if (width(candidate(mid), font) <= available) low = mid else high = mid
      }
      candidate(low)
    }
}
