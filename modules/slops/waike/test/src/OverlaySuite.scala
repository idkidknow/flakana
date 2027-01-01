package waike.platform

import munit.FunSuite
import waike.config.{Bar, OsdPosition, OsdSettings, Side, ToastPosition}
import waike.graphics.{Point, Rect, Size}
import waike.shell.Chrome

class OverlaySuite extends FunSuite {
  private val area = Size(1441, 901)

  test("the toast stack avoids the rail on either edge and keeps its bottom margin") {
    for (side <- Side.values) {
      val bar = Bar(side = side)
      val left = side == Side.Left
      val auto = Placement.toast(area, bar, ToastPosition.Auto, 200)
      assertEquals(if (left) area.w - auto.right else auto.x, 6f)
      val corner = if (left) ToastPosition.BottomLeft else ToastPosition.BottomRight
      val pinned = Placement.toast(area, bar, corner, 200)
      assertEquals(if (left) pinned.x else area.w - pinned.right, bar.zone.toFloat)
      assertEquals(area.h - pinned.bottom, 6f)
      val hidden = Placement.toast(area, bar.copy(enabled = false), corner, 200)
      assertEquals(if (left) hidden.x else area.w - hidden.right, 6f)
    }
  }

  test("centered OSD has a stable integral origin on an odd-sized output") {
    val settings = OsdSettings(position = OsdPosition.Center)
    val r = Placement.indicator(area, settings)
    assertEquals(r.x, 568f)
    assertEquals(r.y, ((area.h - Chrome.osdHeight) / 2).floor)
    assertEquals(r.size, Size(settings.width.toFloat, Chrome.osdHeight.toFloat))
  }

  test("automatic banners take the first free gap on the preferred edge on either side") {
    val small = Size(800, 900)
    val osd = Placement.indicator(small, OsdSettings(position = OsdPosition.Top))
    for (side <- Side.values) {
      val bar = Bar(side = side)
      val preferred = Placement.toast(small, bar, ToastPosition.Auto, 150)
      val x = if (side == Side.Left) 60f else 240f
      val panel = Rect(x, 200, 500, 320.2f)
      def place(blockers: Rect*) =
        Placement.toast(small, bar, ToastPosition.Auto, 150, blockers.toVector)
      assertEquals(place(panel), preferred)
      assertEquals(place(osd), preferred.copy(y = osd.bottom + 6))
      assertEquals(place(panel, osd), preferred.copy(y = 527))
      assertEquals(place(osd, panel), place(panel, osd))
      assertEquals(place(small.bounds), preferred)
    }
  }

  test("a blocked edge can switch sides, while manual and held positions stay put") {
    val bar = Bar()
    val blocked = Vector(Rect(835, 0, 606, area.h))
    val preferred = Placement.toast(area, bar, ToastPosition.Auto, 180)
    val shifted = Placement.toast(area, bar, ToastPosition.Auto, 180, blocked)
    assertEquals(shifted.x, bar.zone.toFloat)
    assertEquals(Placement.toast(area, bar, ToastPosition.TopRight, 180, blocked), preferred)
    assertEquals(
      Placement.toast(area, bar, ToastPosition.Auto, 180, held = Some(shifted.origin)),
      shifted,
    )
    val narrow = Size(320, 480)
    val resized =
      Placement.toast(narrow, bar, ToastPosition.Auto, 260, held = Some(Point(580, 410)))
    assertEquals(resized, Rect(0, 220, 320, 260))
  }

  test("the overlay leaves toast gaps and the OSD transparent to the independent map root") {
    val map = Rect(0, 40, 180, 80)
    val stack = Rect(100, 40, 376, 180)
    val cards = Vector(Rect(110.6f, 50, 350, 50), Rect(111, 130, 350, 70))
    val top = OverlayInput(false, Vector(Placement(Plane.WorkspaceMap, map, Vector(map))))
    val routing = OverlayInput(
      false,
      Vector(
        Placement(Plane.Toast, stack, cards).withShadow(area, Chrome.toast.bleed),
        Placement(Plane.Indicator, area.bounds).withShadow(area, Chrome.osd.bleed),
      ),
    )
    assertEquals(routing.origin(Plane.Toast), stack.origin)
    assertEquals(routing.regions, Vector(Rect(111, 50, 350, 50), cards.last))
    assertEquals(top.regions, Vector(map))
    assertEquals(routing.hit(Point(110.9f, 60)), None)
    assertEquals(routing.hit(Point(111, 60)), Some(Plane.Toast))
    assertEquals(routing.hit(Point(111, 100)), None)
    assertEquals(top.hit(Point(111, 100)), Some(Plane.WorkspaceMap))
    assertEquals(routing.hit(Point(200, 110)), None)
    assertEquals(routing.hit(Point(200, 130)), Some(Plane.Toast))
    assertEquals(routing.hit(Point(720, 450)), None)
  }

  test("shadow buffers stop at the output edge and preserve the content origin") {
    def at(x: Float) = Placement(Plane.Toast, Rect(x, 6, 376, 100))
      .withShadow(area, Chrome.toast.bleed)
    val left = at(6)
    val right = at(area.w - 382)
    assertEquals(left.buffer.origin, Point(0, 0))
    assertEquals(right.buffer.right, area.w)
    assertEquals(left.buffer.size, right.buffer.size)
    assertEquals(left.offset, Point(6, 6))
    assertEquals(right.offset, Point(Chrome.toast.bleed, 6))
    for (p <- List(left, right)) {
      assertEquals(p.buffer.bottom, p.bounds.bottom + Chrome.toast.bleed)
      assertEquals(p.buffer.offset(p.offset.x, p.offset.y).origin, p.bounds.origin)
    }
  }
}
