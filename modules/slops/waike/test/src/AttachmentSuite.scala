package waike.shell

import munit.FunSuite
import waike.config.{Bar, Side}
import waike.graphics.*

class AttachmentSuite extends FunSuite {
  test("snap, tangency and the full shoulder follow the configured radii") {
    val p = Attachment(Bar(width = 48, margin = 6), 900, 22)
    def at(y: Float) = {
      val span = p.place(y, 300)
      p.shape(1000, Rect(54, span.y, 560, span.height), 1)
    }
    assertEquals(at(12).panel.y, 6f)
    assertEquals(at(12).top, Attachment.End(0, 0, 0, 22))
    assertEquals(at(38).top.join, 10f)
    assertEqualsFloat(at(51).top.join, 18.7f, .001f)
    assertEquals(at(700).panel.bottom, 894f)
    assertEquals(at(700).bottom, at(12).top)
    assertEquals(p.place(260, 300), Attachment.Span(260, 300))
    assertEquals(p.place(12, 876), Attachment.Span(6, 888))
    assertEquals(p.place(38, 300, Some(at(12).panel)).y, 6f)
    assertEquals(p.place(44, 300, Some(at(12).panel)).y, 44f)
  }

  test("a flush desktop return travels with the tip and fits the remaining output") {
    val p = Attachment(Bar(margin = 0), 800, 22)
    val r = Rect(52, 0, 560, 800)
    assertEquals(p.shape(960, r, .5f).top.tip, -22f)
    assertEquals(p.shape(624, r, 1).bottom.tip, -12f)
    assertEquals(p.shape(612, r, 1).top.tip, 0f)
    assertEquals(p.shape(960, r.copy(y = 100, h = 600), 1).top.tip, 22f)
  }

  test("both ends stay disjoint during a resize and reveal on either side") {
    for {
      side <- Side.values
      margin <- List(0, 6, 40)
      radius <- List(0f, 4f, 22f, 32f)
      width <- List(44, 84)
    } {
      val p = Attachment(Bar(side = side, width = width, margin = margin), 480, radius)
      for (step <- 0 to 60; progress <- List(0f, .01f, .5f, 1f)) {
        val x = if (side == Side.Left) margin + width else 640 - margin - width - 300
        val r = Rect(x.toFloat, margin + step.toFloat, 300, p.available - step * 2)
        val s = p.shape(640, r, progress)
        assertEquals(s.top, s.bottom)
        assert(s.top.join >= 0 && s.top.cap + s.top.join <= s.top.gap + .001f)
        assert(s.top.tip.abs * 2 <= r.h)
        assertEquals(s.visible.w, 300 * progress)
        if (side == Side.Left) assertEquals(s.visible.x, r.x)
        else assertEquals(s.visible.right, r.right)
      }
    }
  }
}
