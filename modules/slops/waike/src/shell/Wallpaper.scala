package waike.shell

import waike.graphics.*
import waike.ui.Palette
import waike.config.{Background, Side}

object Wallpaper {
  def paint(
      c: Canvas,
      screen: Size,
      source: Background,
      palette: Palette,
      side: Side,
      preview: Boolean = false,
  ): Unit = {
    def generated(draw: => Unit): Unit = c.saved {
      if (side == Side.Right) {
        c.translate(screen.w, 0)
        c.scale(-1, 1)
      }
      draw
    }
    source match {
      case Background.External => ()
      case Background.Landscape => generated(landscape(c, screen, palette))
      case Background.Aurora => generated(Scenery.aurora(c, screen, palette))
      case Background.Dunes => generated(Scenery.dunes(c, screen, palette))
      case Background.Solid(rgb) => c.rect(screen.bounds, Color.rgb(rgb))
      case Background.Image(file) =>
        val available =
          if (preview) c.photo(file.toString, screen.bounds) == PhotoStatus.Ready
          else c.wallpaper(file.toString, screen.bounds)
        if (!available) generated(landscape(c, screen, palette))
    }
  }

  private def landscape(c: Canvas, screen: Size, p: Palette): Unit = c.saved {
    val s = screen.h / 1000
    val w = screen.w / s
    c.scale(s, s)
    val rng = new scala.util.Random(43)
    def rand() = rng.nextFloat()
    val morning = p.base.luminance > .4
    val sky =
      if (morning) Color.rgb(0x8ab7dc).mix(p.accent, .1f) else Color.rgb(0x1b274b).mix(p.base, .38f)
    val upper = if (morning) Color.rgb(0xc1d5ec) else Color.rgb(0x555f8e)
    val haze = if (morning) Color.rgb(0xe3cadd) else Color.rgb(0x7880ac).mix(p.secondary, .32f)
    val glow = if (morning) Color.rgb(0xffcfa9) else Color.rgb(0xf3ac9a).mix(p.warm, .32f)
    val light = Color.rgb(if (morning) 0xfff8e4 else 0xffefd6)
    val lake = if (morning) Color.rgb(0x81b6d7) else Color.rgb(0x46738a).mix(p.accent, .18f)
    val dark =
      if (morning) Color.rgb(0x203757).mix(p.accent, .26f) else Color.rgb(0x101b32).mix(p.base, .4f)
    val sun = w * .695f

    def wash(y: Float, height: Float, stops: Color*): Unit =
      c.gradient(Point(0, y), Point(0, y + height), stops*) {
        c.rect(Rect(0, y, w, height), Color.White)
      }
    wash(0, 640, sky, upper, haze, glow, light)
    for (_ <- 0 until (w * .11f).toInt) {
      val x = rand() * w
      val y = rand() * 400
      val radius = .35f + rand() * 1.2f
      val intensity = (.2f + rand() * .6f) * (1 - y / 430)
      if (!morning) c.circle(x, y, radius, light.opacity(intensity))
    }
    for (i <- 1 to 8) {
      c.circle(sun, 364, 113 + i * i * 2.4f, light.opacity(.025f))
    }
    c.circle(sun, 364, 113, light)
    c.circle(sun, 364, 133, light.opacity(.35f), 1.1f)

    for (_ <- 0 until 45) {
      val x = rand() * w
      val y = 261 + rand() * 275
      val len = rand() * 280 + 12
      c.line(x, y, x + len, y, light.opacity(.04f + rand() * .12f), .5f + rand() * 4)
    }

    // Successive midpoint displacement keeps the ridge line continuous and
    // independent of the native display scale.
    def ridge(y: Float, amplitude: Float, top: Color, bottom: Color, floor: Float): Unit = {
      val heights = new Array[Float](1025)
      heights(0) = y - amplitude * .4f
      heights(1024) = y - amplitude * .75f
      def split(a: Int, b: Int, delta: Float): Unit = if (b - a > 1) {
        val mid = (a + b) / 2
        heights(mid) = (heights(a) + heights(b)) * .5f + (2 * rand() - 1) * delta
        split(a, mid, delta * .58f)
        split(mid, b, delta * .58f)
      }
      split(0, 1024, amplitude)
      c.gradient(Point(0, y - amplitude), Point(0, floor), top, bottom) {
        c.path(Color.White) { path =>
          path.move(0, floor)
          heights.indices.foreach(i => path.line(w * i / 1024, heights(i).min(floor)))
          path.line(w, floor)
          path.close()
        }
      }
    }
    if (morning) {
      ridge(516, 105, Color.rgb(0xb4a3ca), Color.rgb(0xffc9bd), 655)
      ridge(535, 96, Color.rgb(0x8e88b1), Color.rgb(0xe5b5bd), 655)
      ridge(597, 80, Color.rgb(0x666c9f), Color.rgb(0xb5a7c2), 655)
      ridge(631, 53, Color.rgb(0x415b87), Color.rgb(0x8192b7), 655)
      wash(654, 348, Color.rgb(0xffdbbe), Color.rgb(0xbcb8da), lake, Color.rgb(0x517ca0))
    } else {
      ridge(516, 105, Color.rgb(0x8a7aa5), Color.rgb(0xd0a0ae), 655)
      ridge(535, 96, Color.rgb(0x565b89), Color.rgb(0xbb92a8), 655)
      ridge(597, 80, Color.rgb(0x404f7a), Color.rgb(0x81769b), 655)
      ridge(631, 53, Color.rgb(0x2c4567), Color.rgb(0x5b6889), 655)
      wash(654, 348, Color.rgb(0xf7cbbb), haze, lake, dark)
    }
    for (_ <- 0 until 580) {
      val y = 657 + rand() * 335
      val len = 1 + rand() * (y - 610) * .45f
      val x = rand() * w
      c.line(
        x,
        y,
        x + len,
        y,
        (if (rand() < .6f) light else sky).opacity(.04f + rand() * .14f),
        .5f + rand() * 1.4f,
      )
    }
    for (_ <- 0 until 140) {
      val y = 656 + rand() * rand() * 270
      val x = sun + (rand() - .5f) * (160 + (y - 660) * .5f)
      val len = 2 + rand() * 38
      c.line(x - len / 2, y, x + len / 2, y, light.opacity(.12f + rand() * .5f), 1 + rand() * 2)
    }
    def bank(left: Boolean, length: Float, height: Float, color: Color): Unit = c.saved {
      if (!left) { c.translate(w, 0); c.scale(-1, 1) }
      c.path(color) { a =>
        a.move(0, 1001)
        a.line(0, 1000 - height)
        a.cubic(length * .36f, 1020 - height, length * .56f, 982, length, 1001)
        a.close()
      }
      for (i <- 0 until 140) {
        val frac = i / 140f
        val x = length * frac
        val y = 1002 - height * (1 - frac * frac) * (1 - frac)
        val h = (20 + rand() * 132) * (1 - frac)
        c.path(color) { a =>
          a.move(x, y - h)
          for (k <- 1 to 7) {
            a.line(x + h * k * .024f, y - h + h * k * .14f)
            a.line(x + h * k * .011f, y - h + h * k * .14f)
          }
          a.line(x, y + 30)
          for (k <- 7 to 1 by -1) {
            a.line(x - h * k * .024f, y - h + h * k * .14f)
            a.line(x - h * k * .012f, y - h + h * k * .12f)
          }
          a.close()
        }
      }
    }
    bank(false, w * .33f, 140, dark.mix(lake, .08f))
    bank(true, w * .65f, 235, dark)
    for (i <- 0 until 5) {
      val x = sun - 250 + i * 32
      val y = 280 + rand() * 66
      val span = 6 + rand() * 9
      c.path(dark.opacity(.8f), 2) { a =>
        a.move(x - span, y - 3)
        a.cubic(x - span * .4f, y - 4, x - 2, y + 1, x, y + 4)
        a.cubic(x + 2, y, x + span * .5f, y - 6, x + span, y - 6)
      }
    }
  }
}
