package waike.ui

import munit.FunSuite
import waike.graphics.Rect

class SpringSuite extends FunSuite {
  test("spring sampling is independent of display refresh and callback delays") {
    for (curve <- List(Spring.Layout, Spring.Accent)) {
      val a = new Spring()
      val b = new Spring()
      a.to(1, 0, curve)
      b.to(1, 0, curve)
      for (i <- 1 to 12) a.advance(i * 8000000L)
      assertEqualsFloat(a.value, b.advance(96000000), .00001f)
      assertEquals(b.advance(1200000000L), 1f)
      assert(!b.moving)
    }
  }

  test("a reversal keeps momentum, then converges to the most recent target") {
    val s = new Spring()
    s.to(1, 0, Spring.Layout)
    val before = s.advance(40000000)
    s.to(0, 40000000, Spring.Layout)
    assertEquals(s.value, before)
    assert(s.advance(41000000) > before)
    assert(s.advance(160000000) < before)
    assertEquals(s.advance(800000000), 0f)
    assert(!s.moving)
  }

  test("only the accent spring overshoots and disabling motion drops all velocity") {
    val s = new Spring()
    s.to(1, 0, Spring.Accent)
    val crest = s.advance(135000000)
    assert(crest > 1 && crest < 1.04f)
    s.to(0, 135000000, Spring.Accent, enabled = false)
    assertEquals(s.advance(155000000), 0f)
    assert(!s.moving)
    for (curve <- List(Spring.Feedback, Spring.Control, Spring.Panel, Spring.Exit, Spring.Layout)) {
      val p = new Spring()
      p.to(1, 0, curve)
      for (i <- 1 to 32) {
        val old = p.value
        val next = p.advance(i * 16000000L)
        assert(next >= old && next <= 1)
      }
      assert(!p.moving)
    }
  }

  test("rapid panel resize requests preserve current bounds and stop on the last size") {
    val start = Rect(60, 50, 440, 360)
    val finish = Rect(60, 80, 420, 280)
    val panel = new SpringRect(start)
    panel.to(start.copy(h = 560), 0, Spring.Resize)
    val mid = panel.advance(60000000)
    assert(mid.h > start.h && mid.h < 560)
    panel.to(finish, 60000000, Spring.Resize)
    assertEquals(panel.advance(60000000), mid)
    assertEquals(panel.advance(400000000), finish)
    assert(!panel.moving)
  }
}
