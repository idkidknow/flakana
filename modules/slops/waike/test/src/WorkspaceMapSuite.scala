package waike.shell

import munit.FunSuite
import waike.config.{Bar, Settings, Side}
import waike.desktop.{Window, WindowLayout}
import waike.graphics.*
import waike.ui.PointerButton
import WorkspaceLayout.*

class WorkspaceMapSuite extends FunSuite {
  private val output = "DP-1"
  private val model = Preview.sample(Settings(), output, None)
  private val spaces = model.workspaces(output)
  private val screen = Size(1440, 900)
  private val anchor = Rect(15, 435, 38, 30)
  private val group = Rect(15, 371, 38, 158)
  private def center(r: Rect) = Point(r.cx, r.cy)
  private def window(id: Long, col: Int, row: Int, width: Double, height: Double) =
    Window(
      id,
      s"Notes $id",
      "notes",
      Some(12L),
      false,
      false,
      layout = WindowLayout(Some(col -> row), Some(width -> height)),
    )
  private val windows = Vector(
    window(1, 2, 2, 480, 400),
    window(2, 1, 1, 960, 900),
    window(3, 2, 1, 480, 500),
    window(4, 1, 1, 200, 200).copy(floating = true),
    window(5, 1, 1, 100, 100).copy(layout = WindowLayout()),
    window(6, 1, 1, 250, 250).copy(workspace = Some(901L)),
  )

  test("read a dominant hue without transparent margins or neutral glyphs, then desaturate") {
    val gray = Iterator(0x00ffcc33, 0x3000ff00, 0xffffffff, 0xff232324)
    assertEquals(IconColor.tint(gray), None)
    val red = IconColor.tint(Iterator(0xffffffff, 0xffff0000, 0xff0000ff, 0xffff0000)).get.argb
    assert((red & 255) > 0)
    assert((red >>> 16 & 255) > 150 && (red >>> 16 & 255) < 255)
    assertEquals(red & 255, red >>> 8 & 255)
  }

  test(
    "both rail sides preserve niri order, stack proportions and IDs including floating windows"
  ) {
    for (side <- Side.values) {
      val f =
        layout(screen, Bar(side = side), spaces, windows, 2, anchor, group, 0, None, Map.empty, 120)
      assertEquals(f.rows.map(_.space.index), Vector(2, 3, 4))
      assertEquals(f.count, 5)
      val tiles = f.rows(1).tiles
      assertEquals(tiles.map(_._1.id), Vector(2L, 3L, 1L, 5L, 4L))
      val rects = tiles.map(_._2)
      assert(rects.head.w > rects(1).w)
      assertEquals(rects(1).x, rects(2).x)
      assert(rects(1).h > rects(2).h)
      assert(rects(1).bottom < rects(2).y)
      tiles.foreach { (w, r) => assertEquals(f.hit(center(r)), Some(Hit.Tile(w.id))) }
      assertEquals(f.hit(center(f.rows.head.rect)), Some(Hit.Expand(f.rows.head.space.id)))
      assertEquals(f.hit(center(f.toggle)), Some(Hit.Toggle))
      assertEquals(f.hit(center(f.rail)), None)
    }
  }

  test("unfolding anchors the large workspace, aligns the rail and exposes empty workspaces") {
    for (step <- 0 to 10) {
      val f =
        layout(screen, Bar(), spaces, windows, 2, anchor, group, step / 10f, None, Map.empty, 110)
      assertEqualsFloat(f.rows.find(_.space == f.main).get.rect.cy, anchor.cy, .001f)
      if (step == 10) {
        assertEquals(f.rows.size, spaces.size)
        f.rows.foreach { row =>
          assertEquals(row.label.cy, row.rect.cy)
          assertEquals(f.hit(center(row.label)), Some(Hit.Space(row.space.id)))
        }
        assertEquals(f.hit(center(f.rows.last.rect)), Some(Hit.Space(spaces.last.id)))
      }
    }
  }

  test("the expanded strip covers intersecting rail buttons completely") {
    val button = Rect(15, 600, 38, 94)
    val f = layout(
      screen,
      Bar(),
      spaces,
      windows,
      2,
      anchor,
      group,
      1,
      None,
      Map.empty,
      120,
      Vector(button, Rect(15, 710, 38, 30)),
    )
    assert(f.body.bottom > button.y && f.body.bottom < button.bottom)
    assertEquals(f.strip.bottom, button.bottom)
    assertEquals(f.hit(Point(button.cx, button.bottom - 2)), None)
  }

  test("a narrow output can reach the last column and scroll through long lists of workspaces") {
    val area = Size(320, 360)
    val many = Vector.tabulate(20)(i => spaces.head.copy(id = 10L + i, index = i + 1))
    val row = Vector.tabulate(24)(i => window(100 + i, i, 1, 600, 400))
    def page(x: Int, y: Float) = layout(
      area,
      Bar(),
      many,
      row,
      2,
      anchor.offset(0, -300),
      group.offset(0, -300),
      1,
      Some(y),
      Map(12L -> x),
      96,
    )
    val first = page(0, 0)
    assert(first.overflow > 0)
    assert(first.panel.bottom <= area.h && first.panel.right <= area.w)
    assertEquals(first.rows.head.space, many.head)
    val last = page(24, 0).rows.find(_.space.id == 12L).get
    assertEquals(last.tiles.last._1, row.last)
    assert(last.arrows.nonEmpty)
    assertEquals(page(0, first.overflow).rows.last.space, many.last)
  }

  test("rail dwell is cancellable, re-targets faster and closes on popups or workspace removal") {
    val metrics = new Metrics { def width(text: String, font: Font): Float = text.length * 7f }
    val s = new Screen(output, Bar(), model.theme, metrics)
    s.update(model, screen, screen, Size(376, 100), 0)
    val m = new WorkspaceMap(output, s.rail, metrics)
    def hover(id: Long, t: Long): Unit = {
      s.rail.move(center(s.rail.bounds(s"workspace-$id").get))
      m.onRail(t)
    }
    hover(11, 0)
    m.leave(200000000)
    m.tick(300000000, model, false)
    assert(!m.visible)
    hover(11, 400000000)
    m.tick(635000000, model, false)
    assertEquals(m.frame(635000000, model, screen).main.id, 11L)
    hover(12, 650000000)
    m.tick(735000000, model, false)
    assertEquals(m.frame(735000000, model, screen).main.id, 12L)
    m.leave(750000000)
    m.move(Point(200, 230), 800000000)
    m.tick(1100000000, model, false)
    assert(m.visible)
    m.tick(1200000000, model, true)
    assert(!m.visible)
    hover(11, 1300000000)
    assert(m.railButton(PointerButton.Middle, true, 1300000000))
    assert(m.railButton(PointerButton.Middle, false, 1300000001))
    assertEquals(m.frame(1300000001, model, screen).spread, 1f)
    m.tick(1400000000, model.copy(desktop = model.desktop.copy(workspaces = Vector.empty)), false)
    assert(!m.visible)
  }
}
