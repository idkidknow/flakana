package waike.graphics

import munit.FunSuite

class ColorsSuite extends FunSuite {
  test("ARGB values interpolate independently and clamp opacity") {
    assertEquals(Color.Black.mix(Color.White, .5f).argb, 0xff808080)
    assertEquals(Color.rgb(0xff1234).opacity(.5f).argb, 0x80ff1234)
    assertEquals(Color.White.opacity(2), Color.White)
  }

  test("button labels have at least 4.5:1 contrast on palettes of any brightness") {
    for (r <- 0 to 255 by 15; g <- 0 to 255 by 15; b <- 0 to 255 by 15) {
      val fill = Color.rgb((r << 16) | (g << 8) | b)
      val a = fill.foreground.luminance
      val bkg = fill.luminance
      assert((a.max(bkg) + .05) / (a.min(bkg) + .05) >= 4.5)
    }
  }

  test("preset label colors stay readable on both the rail and its cards") {
    for (scheme <- waike.config.Scheme.values) {
      val p = scheme.colors
      for {
        fill <- List(p.base, p.surface)
        text <- List(p.text, p.muted, p.accent, p.secondary, p.warm, p.danger)
      } {
        val a = fill.luminance
        val b = text.luminance
        val ratio = (a.max(b) + .05) / (a.min(b) + .05)
        assert(ratio >= 4.5, s"$scheme gives $ratio:1")
      }
    }
  }
}
