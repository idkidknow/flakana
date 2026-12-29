package waike.graphics

/** Pick a dominant hue instead of averaging complementary colors into gray. Ignore transparent
 *  margins, shadows and monochrome glyphs.
 */
private[waike] object IconColor {
  private class Bin {
    var weight, red, green, blue = 0.0
    def add(r: Int, g: Int, b: Int, w: Double): Unit = {
      weight += w
      red += w * r
      green += w * g
      blue += w * b
    }
    def tint: Color = {
      val r = (red / weight).round.toInt
      val g = (green / weight).round.toInt
      val b = (blue / weight).round.toInt
      val gray = (.2126 * r + .7152 * g + .0722 * b).round.toInt
      Color.rgb(r << 16 | g << 8 | b).mix(Color.rgb(gray * 0x010101), .32f)
    }
  }

  def tint(argb: Iterator[Int]): Option[Color] = {
    val bins = Array.fill(12)(new Bin)
    argb.foreach { pixel =>
      val a = pixel >>> 24
      val r = pixel >>> 16 & 255
      val g = pixel >>> 8 & 255
      val b = pixel & 255
      val high = r.max(g).max(b)
      val chroma = high - r.min(g).min(b)
      if (a >= 96 && chroma >= 25) {
        val hue =
          if (high == r) (g - b).toDouble / chroma
          else if (high == g) 2 + (b - r).toDouble / chroma
          else 4 + (r - g).toDouble / chroma
        bins((hue * 2 + 12).round.toInt % 12).add(r, g, b, a * math.sqrt(chroma.toDouble))
      }
    }
    val best = bins.maxBy(_.weight)
    Option.when(best.weight > 0)(best.tint)
  }
}
