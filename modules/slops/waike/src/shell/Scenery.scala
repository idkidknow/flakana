package waike.shell

import waike.graphics.*
import waike.graphics.Color.rgb
import waike.ui.Palette

/** Original vector backgrounds. Work in a 1000-unit high view box so details stay sharp at any
 *  buffer scale. The caller mirrors the scene to keep its focal point opposite the rail.
 */
private object Scenery {
  private def stars(c: Canvas, width: Float, depth: Float, count: Int, color: Color): Unit = {
    val rng = new scala.util.Random(817)
    for (i <- 0 until count) {
      val x = rng.nextFloat() * width
      val y = rng.nextFloat() * depth
      val weight = rng.nextFloat()
      val tint = color.opacity((.14f + .8f * weight) * (1 - .66f * y / depth))
      if (i % 23 == 0) {
        val r = 3 + weight * 5
        c.icon(Icons.mark, Rect(x - r, y - r, 2 * r, 2 * r), tint, 0)
      } else c.circle(x, y, .35f + weight * 1.15f, tint)
    }
  }

  // Evaluate the glow once per pixel. Stacking near-transparent paths on
  // an 8-bit surface quantizes their individual alpha and produces bands.
  private val lights = """
    uniform float4 mint;
    uniform float4 violet;

    float curtain(float t, float y, float phase, float base, float height) {
      float u = t * 8.0 + phase;
      float edge = base + 106.0 * sin(u) + 33.0 * cos(2.18 * u) + 64.0 * cos(3.7 * t);
      float h = (edge - y) / height;
      float rise = smoothstep(-0.11, 0.09, h);
      float fade = 1.0 - smoothstep(0.02, 0.96 + 0.2 * sin(t * 12.0), h);
      float ray = sin(t * 320.0 + 0.5 * sin(t * 864.0)) * 0.042
                + sin(t * 135.0 + sin(t * 215.0)) * 0.066
                + sin(t * 37.0) * 0.09;
      float rim = 0.2 * exp(-abs(h - 0.035) * 19.0);
      return rise * fade * (0.64 + ray) + rim;
    }

    half4 main(float2 p) {
      float t = p.x / mint.w;
      float v = t + (t - 0.60) * (430.0 - p.y) / 2800.0;
      float a = 0.56 * curtain(v, p.y, 2.2, 267.0, 408.0);
      float b = 0.87 * curtain(v, p.y, -0.9, 406.0, 460.0);
      float3 first = mix(violet.xyz, float3(0.49,0.78,1.0), 0.5 + 0.46 * cos(v * 13.0));
      float3 second = mix(mint.xyz, float3(0.35,0.53,0.94), 0.42 - 0.42 * cos(v * 9.2));
      return half4(first * a * (1.0-b) + second * b, a + b - a*b);
    }
  """

  def aurora(c: Canvas, screen: Size, p: Palette): Unit = {
    val scale = screen.h / 1000
    val w = screen.w / scale
    c.scale(scale, scale)
    val glow = rgb(0x79f7d6).mix(p.accent, .17f)
    val violet = rgb(0xb5a9ff).mix(p.secondary, .2f)
    val ice = rgb(0x9ddde9)
    val depth = rgb(0x0b172e)
    val pearl = rgb(0xfff2c9)
    val rand = new scala.util.Random(11)
    c.gradient(
      Point(0, 0),
      Point(w * .13f, 790),
      rgb(0x07132d),
      rgb(0x19345a),
      rgb(0x366683),
      rgb(0x96cec7),
    ) {
      c.rect(Rect(0, 0, w, 810), Color.White)
    }
    stars(c, w, 640, (w * .22f).toInt, ice)

    def component(c: Color, n: Int) = ((c.argb >>> n) & 255) / 255f
    c.effect(
      lights,
      component(glow, 16),
      component(glow, 8),
      component(glow, 0),
      w,
      component(violet, 16),
      component(violet, 8),
      component(violet, 0),
      0f,
    ) {
      c.rect(Rect(0, 0, w, 730), Color.White)
    }
    val cape = w * .745f

    def crest(base: Float, amp: Float, top: Color, bottom: Color): Unit = {
      c.gradient(Point(0, base - amp), Point(0, 775), top, bottom) {
        c.path(Color.White) { line =>
          line.move(0, 775)
          var jitter = 0f
          for (i <- 0 to 440) {
            val t = i / 440f
            val wave = math.abs(math.sin((t - .75) * 8.3)) * .72 + math.abs(math.sin(t * 23)) * .28
            jitter = jitter * .82f + (rand.nextFloat() - .5f) * 11
            line.line(w * t, base - amp * wave.toFloat + jitter)
          }
          line.line(w, 775)
          line.close()
        }
      }
    }
    crest(710, 182, rgb(0x4b79a0), rgb(0x91c2c6))
    crest(752, 122, rgb(0x2a4e79), rgb(0x5986a2))
    crest(777, 70, rgb(0x203659), rgb(0x33547b))
    c.gradient(Point(0, 767), Point(0, 1000), rgb(0x77acb4), rgb(0x365779), depth) {
      c.rect(Rect(0, 767, w, 234), Color.White)
    }
    for (_ <- 0 until (w * .32f).toInt) {
      val x = rand.nextFloat() * w
      val y = 767 + rand.nextFloat() * 232
      val out = (y - 766) / 234
      val tone =
        if ((x - cape).abs < out * 148 + 10) pearl.opacity(.38f)
        else ice.opacity(.06f + rand.nextFloat() * .19f)
      c.line(x, y, x + rand.nextFloat() * (6 + out * 96), y, tone, 1 + out)
    }

    c.gradient(Point(cape, 643), Point(cape - 335, 643), pearl.opacity(.4f), pearl.opacity(0)) {
      c.path(Color.White) { a =>
        a.move(cape, 639); a.line(cape - 342, 598); a.line(cape - 342, 672)
        a.line(cape, 646); a.close()
      }
    }
    c.path(depth) { a =>
      a.move(cape - 13, 724); a.line(cape - 8, 659); a.line(cape + 8, 659); a.line(cape + 13, 724)
      a.close()
    }
    c.rect(Rect(cape - 8, 643, 16, 22), depth)
    c.rect(Rect(cape - 12, 654, 24, 4), depth, 1)
    c.path(depth) { a =>
      a.move(cape - 12, 638); a.line(cape, 626); a.line(cape + 12, 638); a.close()
    }
    c.rect(Rect(cape - 8, 638, 16, 11), pearl, 1)
    c.rect(Rect(cape - 5, 676, 4, 7), pearl, 1)
    c.rect(Rect(cape - 39, 703, 34, 22), depth)
    c.rect(Rect(cape - 32, 709, 7, 6), pearl)
    c.circle(cape, 643, 24, pearl.opacity(.12f))
    c.circle(cape, 643, 43, pearl.opacity(.06f))
    c.path(depth) { a =>
      a.move(w, 685)
      a.cubic(w * .91f, 705, w * .87f, 662, cape + 42, 702)
      a.line(cape, 717); a.line(cape - 56, 719); a.line(cape - 77, 741)
      a.line(cape - 139, 753); a.line(cape - 158, 770)
      a.cubic(w * .78f, 782, w * .87f, 776, w, 818)
      a.close()
    }
    c.path(depth) { a =>
      a.move(0, 750); a.line(w * .06f, 747); a.line(w * .12f, 775)
      a.line(w * .23f, 797); a.line(w * .37f, 891); a.line(w * .52f, 915)
      a.line(w * .63f, 1001); a.line(0, 1001); a.close()
    }
  }

  def dunes(c: Canvas, screen: Size, p: Palette): Unit = {
    val s = screen.h / 1000
    val w = screen.w / s
    c.scale(s, s)
    val coral = rgb(0xffa285).mix(p.warm, .22f)
    val sand = rgb(0xffdfae)
    val white = rgb(0xfff5d9)
    val plum = rgb(0x553954).mix(p.secondary, .09f)
    val ink = rgb(0x30263f)
    val sun = w * .68f
    c.gradient(Point(0, 0), Point(w * .16f, 675), rgb(0x855a81), coral, sand, white) {
      c.rect(Rect(0, 0, w, 690), Color.White)
    }
    stars(c, w, 376, (w * .05f).toInt, white)
    for (i <- 0 to 5) c.circle(sun, 396, 132f + i * i * 4f, white.opacity(.048f))
    c.circle(sun, 396, 131, white)
    c.circle(sun, 396, 182, white.opacity(.4f), 1)
    c.circle(sun, 396, 237, white.opacity(.25f), 1)
    c.circle(sun - 163, 315, 6, white)

    def dune(y: Float, bend: Float, start: Color, end: Color, rim: Color): Unit = {
      def contour(a: Path, offset: Float): Unit = {
        a.move(0, y + offset)
        a.cubic(
          .31f * w,
          y - bend + offset,
          .67f * w,
          y + bend * .87f + offset,
          w,
          y - bend * .2f + offset,
        )
      }
      c.gradient(Point(0, y - bend.abs * .39f), Point(w * .21f, y + 250), start, end) {
        c.path(Color.White) { a =>
          contour(a, 0); a.line(w, 1001); a.line(0, 1001); a.close()
        }
      }
      c.path(rim.opacity(.44f), 1.8f)(contour(_, 0))
      for (i <- 1 to 4) c.path(rim.opacity(.17f / i), 1)(contour(_, i * 6f + i * i * 2))
    }
    dune(461, 169, rgb(0xf69d80), sand, white)
    dune(516, -219, rgb(0xf39a73), rgb(0xc3536b), white)
    dune(593, 274, rgb(0xc96266), rgb(0x993e5c), coral)
    dune(681, -326, rgb(0xa45468), plum, rgb(0xffb69b))
    dune(756, 357, rgb(0x783956), plum, coral)
    dune(866, -462, plum, ink, rgb(0xfb9b81))
    dune(943, 336, rgb(0x392a49), ink, rgb(0xb66d7c))
  }
}
