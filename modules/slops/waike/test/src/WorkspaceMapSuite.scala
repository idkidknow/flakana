package waike.shell

import munit.FunSuite
import waike.config.{Bar, Settings, Side}
import waike.desktop.{Window, WindowLayout}
import waike.graphics.*
import waike.platform.WindowCapture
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
      tiles.foreach { (w, r) =>
        assertEquals(f.hit(center(r)), Some(Hit.Tile(w.id)))
        assertEquals(f.workspaceOf(w.id), Some(12L))
      }
      assertEquals(f.workspaceOf(6L), None)
      assertEquals(f.hit(center(f.rows.head.rect)), Some(Hit.Expand(f.rows.head.space.id)))
      assertEquals(f.hit(center(f.toggle)), Some(Hit.Toggle))
      assertEquals(f.hit(center(f.rail)), None)
    }
  }

  test("unfolding moves the rail labels with the rows and exposes empty workspaces") {
    for (step <- 0 to 10) {
      val f =
        layout(screen, Bar(), spaces, windows, 2, anchor, group, step / 10f, None, Map.empty, 110)
      f.rows.zip(f.rows.tail).foreach { (upper, lower) =>
        assertEqualsFloat(lower.rect.y - upper.rect.bottom, 12f, .001f)
      }
      if (step == 0) assertEqualsFloat(f.rows(1).rect.cy, anchor.cy, .001f)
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

  test("short previews fit both neighboring rows around the main row") {
    val area = Size(320, 280)
    val dy = (area.h - screen.h) / 2
    val f = layout(
      area,
      Bar(),
      spaces,
      windows,
      2,
      anchor.offset(0, dy),
      group.offset(0, dy),
      0,
      None,
      Map.empty,
      110,
    )
    assertEquals(f.rows.size, 3)
    assertEquals(f.rows.head.rect.y, f.body.y)
    assertEquals(f.rows.last.rect.bottom, f.body.bottom)
    assertEquals(f.rows.head.rect.h, f.rows.last.rect.h)
    assertEquals(f.rows(1).rect.cy, f.body.cy)
  }

  test("expansion follows the workspace group and stays within the screen margins") {
    def at(dy: Float, index: Int, spread: Float) = layout(
      screen,
      Bar(),
      spaces,
      windows,
      index,
      anchor.offset(0, dy + (index - 2) * 30f),
      group.offset(0, dy),
      spread,
      None,
      Map.empty,
      110,
    )
    for (i <- spaces.indices) {
      assertEquals(at(-100, i, 1).body.cy, group.cy - 100)
      assertEquals(at(310, i, 1).panel.bottom, screen.h - Bar().margin)
      for (step <- 0 to 10)
        assertEqualsFloat(at(-310, i, step / 10f).toggle.cy, Bar().margin + 24f, .001f)
    }
  }

  test("map snaps at the actual rail ends and interpolates across the threshold") {
    for (side <- Side.values; margin <- List(0, 6, 40)) {
      val bar = Bar(side = side, width = 48, margin = margin)
      def at(offset: Float) = layout(
        screen,
        bar,
        spaces,
        windows,
        2,
        anchor.copy(y = margin + 194f),
        group.copy(y = margin + 25f),
        0,
        None,
        Map.empty,
        110,
        aimOffset = offset,
        radius = 32,
      )
      val first = at(0)
      val next = at(1)
      assertEquals(first.panel.y, margin.toFloat)
      assertEquals(next.panel.y, margin + 43f)
      assertEqualsFloat(at(.5f).panel.y, (first.panel.y + next.panel.y) / 2, .001f)
      assertEquals(first.hit(center(first.toggle)), Some(Hit.Toggle))
    }
  }

  test("the map widens from six to eight columns, then falls back to icons before paging") {
    val ws = Vector.tabulate(14)(i => window(i + 1, i + 1, 1, 960, 600))
    val widths = Vector(560f, 628f, 696f, 760f)
    for (n <- 3 to 14) {
      val f = layout(screen, Bar(), spaces, ws.take(n), 2, anchor, group, 1, None, Map.empty, 110)
      val row = f.rows.find(_.space.id == 12).get
      assertEquals(f.panel.w, widths((n - 5).max(0).min(3)))
      assertEquals(row.tiles.size, n)
      assert(row.arrows.isEmpty)
      assertEquals(WorkspacePreview.demand(f), if (n <= 8) ws.take(n) else Vector.empty)
      row.tiles.foreach { (w, r) =>
        assert(r.w >= 44)
        assertEquals(f.hit(center(r)), Some(Hit.Tile(w.id)))
      }
    }
  }

  test("width follows the widest local row even outside the preview, counting stacks once") {
    val five = Vector.tabulate(5)(i => window(i + 1, i + 1, 1, 960, 600))
    val stack = window(6, 1, 2, 960, 300)
    val other = Vector.tabulate(9) { i =>
      window(i + 10, i + 1, 1, 960, 600).copy(workspace = Some(901L))
    }
    def open(ws: Vector[Window], index: Int, spread: Float) =
      layout(screen, Bar(), spaces, ws, index, anchor, group, spread, None, Map.empty, 110)
    val base = five ++ other :+ stack
    assertEquals(open(base, 0, 1).panel.w, 560f)
    val six = base :+ window(7, 6, 1, 960, 600)
    val preview = open(six, 0, 0)
    assert(!preview.rows.exists(_.space.id == 12))
    assertEquals(preview.panel.w, 628f)
    for (i <- spaces.indices; spread <- Vector(0f, .5f, 1f))
      assertEquals(open(six, i, spread).panel.w, preview.panel.w)
  }

  test("both rail sides page only when the output cannot fit every click target") {
    val ws = Vector.tabulate(5)(i => window(i + 1, i + 1, 1, 960, 600))
    for (side <- Side.values) {
      val bar = Bar(side = side)
      val exact = bar.margin + bar.width + 12 + 28 + 5 * 44 + 4 * 8
      def open(width: Int, first: Int) = {
        val area = Size(width.toFloat, 900)
        layout(area, bar, spaces, ws, 2, anchor, group, 1, None, Map(12L -> first), 110)
      }
      def row(f: Frame) = f.rows.find(_.space.id == 12).get
      val fit = open(exact, 0)
      assert(row(fit).arrows.isEmpty)
      assertEquals(row(fit).tiles.map(_._2.w), Vector.fill(5)(44f))
      val narrow = open(exact - 1, 0)
      if (side == Side.Left) assertEquals(narrow.panel.right, exact - 13f)
      else assertEquals(narrow.panel.x, 12f)
      val (next, arrow) = row(narrow).arrows.head
      assertEquals(narrow.hit(center(arrow)), Some(next))
      val last = open(exact - 1, next.start)
      assertEquals(last.hit(center(row(last).tiles.last._2)), Some(Hit.Tile(5L)))
      assertEquals(row(last).arrows.head._1, Hit.Page(12L, 0))
    }
  }

  test("all entry points converge on the same expanded rows, labels, pages and click targets") {
    val many = Vector.tabulate(16)(i => window(i + 1, i + 1, 1, 640, 900))
    for (side <- Side.values; size <- Vector(screen, Size(340, 360))) {
      def open(index: Int, active: Long) = layout(
        size,
        Bar(side = side),
        spaces.map(s => if (s.id == 12) s.copy(window = Some(active)) else s),
        many.map(w => w.copy(focused = w.id == active)),
        index,
        anchor.offset(0, (index - 2) * 30f),
        group,
        1,
        None,
        Map.empty,
        110,
      )
      val first = open(0, 1)
      def positions(f: Frame) =
        f.rows.map(row => (row.rect, row.label, row.arrows, row.tiles.map((w, r) => w.id -> r)))
      for (i <- spaces.indices) {
        val f = open(i, 16)
        assertEquals(f.panel, first.panel)
        assertEquals(f.scroll, 0f)
        assertEquals(positions(f), positions(first))
        assert(f.rows.forall(r => r.emphasis == 0 && r.dim == 0))
        val row = f.rows.find(_.space.id == 12L).get
        assertEquals(row.tiles.head._1.id, 1L)
        assertEquals(f.hit(center(row.tiles.head._2)), Some(Hit.Tile(1L)))
      }
    }
  }

  private def atX(w: Window, x: Double): Window =
    w.copy(layout = w.layout.copy(viewPosition = Some(x -> 0.0)))

  test("viewport edges follow individual tile widths and curl only inside clipped windows") {
    val a = window(1, 1, 1, 600, 700)
    val b = window(2, 2, 1, 1200, 700)
    val left = Rect(10, 0, 100, 80)
    val right = Rect(118, 0, 160, 80)
    val floating = atX(a.copy(id = 3, floating = true), 5) -> Rect(286, 0, 110, 80)
    def view(x: Double, width: Float) = viewport(
      Vector(atX(a, x) -> left, atX(b, x + 620) -> right, floating),
      width,
    )
    assertEquals(view(-300, 920), Some(Viewport(60, 198, 2, 2)))
    assertEquals(view(0, 1220), Some(Viewport(10, 198, 0, 2)))
    assertEquals(view(-300, 1520), Some(Viewport(60, 278, 2, 0)))
    assertEquals(view(0, 610), Some(Viewport(10, 110, 0, 0)))
    assertEquals(view(0, 1820), None)
    assertEquals(view(-.5, 1820), None)
    assertEquals(view(1000, 800), None)
  }

  test("off-screen columns keep their space, while a stacked column has just one span") {
    val left = window(1, 1, 1, 600, 700) -> Rect(10, 0, 100, 80)
    val upper = window(2, 2, 1, 600, 350) -> Rect(118, 0, 100, 37)
    val lower = window(3, 2, 2, 600, 350) -> Rect(118, 43, 100, 37)
    val right = window(4, 3, 1, 600, 700) -> Rect(226, 0, 100, 80)
    val stack = Vector(upper, lower).map((w, r) => atX(w, 0) -> r)
    assertEquals(viewport(Vector(left, upper, lower, right), 600), None)
    assertEquals(viewport(stack, 600), None)
    assertEquals(viewport(left +: stack :+ right, 600), Some(Viewport(118, 218, 0, 0)))
    val next = atX(right._1, 612) -> right._2
    assertEquals(viewport(left +: stack :+ next, 912), Some(Viewport(118, 276, 0, 2)))
  }

  test("panning animates the line and its tips without moving tiles or adding hit targets") {
    val w = window(1, 1, 1, 2000, 900)
    def at(x: Double) = layout(
      screen,
      Bar(),
      spaces,
      Vector(atX(w, x)),
      2,
      anchor,
      group,
      1,
      None,
      Map.empty,
      110,
    )
    def row(f: Frame) = f.rows.find(_.space.id == 12).get
    def line(f: Frame) = row(f).viewport.get
    val left = at(0)
    val right = at(-560)
    val tile = row(left).tiles.head._2
    assertEquals(row(right).tiles.head._2, tile)
    assertEquals(WorkspacePreview.demand(right).map(_.id), WorkspacePreview.demand(left).map(_.id))
    assertEquals(left.hit(Point(line(left).left + 10, tile.bottom + 5)), None)
    val motion = new WorkspaceMotion
    motion.reflow(left, 0, true)
    assertEquals(line(motion.reflow(right, 10000000, true)), line(left))
    val mid = motion.reflow(right, 40000000, true)
    assert(motion.moving)
    assert(line(mid).left > line(left).left && line(mid).left < line(right).left)
    assert(line(mid).leftRise > 0 && line(mid).leftRise < 2)
    assert(line(mid).rightRise > 0 && line(mid).rightRise < 2)
    assertEquals(mid.hit(center(tile)), Some(Hit.Tile(1L)))
    assertEquals(line(motion.reflow(right, 50000000, false)), line(right))
    assert(!motion.moving)
    motion.reflow(left, 60000000, true)
    val hidden = at(-2000)
    motion.reflow(hidden, 70000000, true)
    val fading = line(motion.reflow(hidden, 100000000, true)).opacity
    assert(fading > 0 && fading < 1)
    assertEquals(row(motion.reflow(hidden, 500000000, true)).viewport, None)
    motion.reflow(left, 510000000, true)
    val appearing = line(motion.reflow(left, 540000000, true))
    assert(appearing.opacity > 0 && appearing.opacity < 1)
    assertEquals(line(motion.reflow(left, 900000000, true)), line(left))
    assert(!motion.moving)
  }

  test("only near fits inset the whole row symmetrically, up to 14 px on each side") {
    def pair(width: Int) = {
      val ws = Vector(window(1, 1, 1, width, 114), window(2, 2, 1, width, 114))
      val f = layout(screen, Bar(), spaces, ws, 0, anchor, group, 1, None, Map.empty, 110)
      val row = f.rows.find(_.space.id == 12).get
      assertEqualsFloat(row.rect.cx, f.body.cx, .001f)
      assertEqualsFloat(row.tiles.last._2.right, row.rect.right, .001f)
      row.rect.x - f.body.x
    }
    assertEquals(pair(244), 12f)
    assertEquals(pair(242), 14f)
    assertEquals(pair(100), 0f)
    assertEquals(pair(320), 0f)
  }

  test("fit whole images and place a single caption beside, below or over the preview") {
    import WorkspacePreview.*
    for (
      (rect, aspect, mode) <- Vector(
        (Rect(10, 30, 532, 96), 1.1f, Caption.Beside),
        (Rect(10, 30, 240, 55), 2.2f, Caption.Beside),
        (Rect(10, 30, 170, 106), 2.4f, Caption.Below),
        (Rect(10, 30, 250, 120), 2.1f, Caption.Overlay),
      )
    ) {
      val plan = fit(rect, aspect).get
      assertEquals(plan.caption, mode)
      assertEqualsFloat(plan.image.w / plan.image.h, aspect, .001f)
      for (part <- Vector(plan.image, plan.label)) {
        val visible = part.intersection(rect)
        assertEqualsFloat(visible.w, part.w, .001f)
        assertEqualsFloat(visible.h, part.h, .001f)
      }
      assertEquals(plan.label.intersects(plan.image), mode == Caption.Overlay)
      if (mode == Caption.Beside)
        assertEqualsFloat((plan.image.x + plan.label.right) / 2, rect.cx, .001f)
    }
    assertEquals(fit(Rect(0, 0, 69, 110), 1), None)
    assertEquals(fit(Rect(0, 0, 200, 42), 2), None)
    assertEquals(fit(Rect(0, 0, 200, 100), 20), None)
    assertEquals(fit(Rect(0, 0, 200, 100), Float.NaN), None)
  }

  test("captures follow visible tiles only and ignore the expanded map's entry point") {
    val ws = Vector(
      window(1, 1, 1, 600, 700),
      window(2, 1, 1, 640, 400).copy(workspace = Some(11L)),
      window(3, 1, 1, 640, 400).copy(workspace = Some(13L)),
    )
    def requests(index: Int, spread: Float) = WorkspacePreview
      .demand(
        layout(screen, Bar(), spaces, ws, index, anchor, group, spread, None, Map.empty, 110)
      )
      .map(_.id)
    assertEquals(requests(2, 0), Vector(1L))
    assertEquals(requests(0, 1), Vector(2L, 1L, 3L))
    assertEquals(requests(0, 1), requests(4, 1))
  }

  test("title changes supersede pending captures and settle before a single new attempt") {
    val requests = new WindowCapture.Requests
    val w = WindowCapture.Request(window(1, 1, 1, 600, 400), 184)
    assertEquals(requests.update(Vector(w), 0), Vector(1L))
    requests.start(w.id)
    val tab = w.copy(title = "New tab")
    assertEquals(requests.update(Vector(tab), 100000000L), Vector.empty)
    assert(!requests.started(w.id))
    assertEquals(requests.deadline, 300000000L)
    val page = tab.copy(title = "Notes")
    assertEquals(requests.update(Vector(page), 200000000L), Vector.empty)
    assertEquals(requests.update(Vector(page), 300000000L), Vector.empty)
    assertEquals(requests.deadline, 400000000L)
    assertEquals(requests.update(Vector(page), 400000000L), Vector(1L))
    assertEquals(requests.deadline, Long.MaxValue)
    requests.start(w.id)
    assertEquals(requests.update(Vector(page), 5000000000L), Vector.empty)
    assertEquals(requests.deadline, Long.MaxValue)
  }

  test("refresh on window size changes, ignoring focus, tile size and viewport movement") {
    val requests = new WindowCapture.Requests
    def preview(w: Window) = Vector(WindowCapture.Request(w, 184))
    val w = window(1, 1, 1, 600, 400)
    val a = w.copy(layout = w.layout.copy(windowSize = Some(540.0 -> 360.0)))
    requests.update(preview(a), 0)
    requests.start(a.id)
    val b = atX(a.copy(focused = true, lastFocus = 10), -480)
    val c = b.copy(layout = b.layout.copy(tileSize = Some(700.0 -> 500.0)))
    assertEquals(requests.update(preview(c), 10), Vector.empty)
    assert(requests.started(a.id))
    assertEquals(requests.deadline, Long.MaxValue)
    val resized = c.copy(layout = c.layout.copy(windowSize = Some(600.0 -> 400.0)))
    assertEquals(requests.update(preview(resized), 20), Vector.empty)
    assertEquals(requests.update(preview(resized), 200000020L), Vector(1L))
  }

  test("a scale change refreshes only the affected output's previews") {
    val requests = new WindowCapture.Requests
    val a = WindowCapture.Request(window(1, 1, 1, 1280, 800), WorkspaceMap.previewHeight(1))
    val b = WindowCapture.Request(window(2, 1, 1, 1280, 800), WorkspaceMap.previewHeight(2))
    assertEquals(requests.update(Vector(a, b), 0), Vector(1L, 2L))
    requests.start(a.id)
    requests.start(b.id)
    assertEquals(requests.maxHeight(a.id), 184)
    assertEquals(requests.maxHeight(b.id), 368)
    val changed = Vector(a.copy(maxHeight = WorkspaceMap.previewHeight(1.25f)), b)
    assertEquals(requests.update(changed, 10), Vector.empty)
    assertEquals(requests.update(changed, 200000010L), Vector(1L))
    assertEquals(requests.maxHeight(a.id), 230)
    assert(requests.started(b.id))
  }

  test("preview pixels fit the tallest row at output scale without enlarging small sources") {
    def size(w: Int, h: Int, scale: Float) =
      WindowImage.thumbnailSize(w, h, WorkspaceMap.previewHeight(scale))
    assertEquals(size(1280, 800, 1), (294, 184))
    assertEquals(size(1280, 800, 1.25f), (368, 230))
    assertEquals(size(1280, 800, 2), (589, 368))
    assertEquals(size(1280, 800, 3), (614, 384))
    assertEquals(size(2560, 400, 1), (640, 100))
    assertEquals(size(80, 60, 1), (80, 60))
  }

  test("debounced captures do not block new windows or survive leaving the map") {
    val requests = new WindowCapture.Requests
    val a = WindowCapture.Request(window(1, 1, 1, 600, 400), 184)
    val b = WindowCapture.Request(window(2, 2, 1, 600, 400), 184)
    requests.update(Vector(a), 0)
    requests.start(a.id)
    val resized = WindowCapture.Request(window(1, 1, 1, 700, 400), 184)
    assertEquals(requests.update(Vector(resized, b, b), 10), Vector(2L))
    assertEquals(requests.deadline, 200000010L)
    requests.start(b.id)
    assertEquals(requests.update(Vector(b), 20), Vector.empty)
    assertEquals(requests.deadline, Long.MaxValue)
    assertEquals(requests.update(Vector(resized, b), 30), Vector(1L))
    requests.start(a.id)
    requests.remove(a.id)
    assertEquals(requests.update(Vector(resized, b), 40), Vector(1L))
    requests.update(Vector.empty, 50)
    assert(requests.isEmpty)
  }

  test("new thumbnails fade in, expire immediately and respect reduced motion") {
    val m = new WorkspaceMotion
    assert(m.images(Set(1L), 0, true))
    assertEquals(m.photo(1), 0f)
    assert(!m.images(Set(1L), 60000000L, true))
    assert(m.photo(1) > 0 && m.photo(1) < 1)
    assert(m.images(Set(2L), 70000000L, false))
    assertEquals(m.photo(1), 0f)
    assertEquals(m.photo(2), 1f)
    assert(!m.moving)
  }

  test("only a live tile can finish fading from its snapshot back to its icon") {
    val m = new WorkspaceMotion
    m.images(Set(1L, 2L), 0, false)
    m.images(Set.empty, 10000000, true, _ == 1L)
    m.images(Set.empty, 50000000, true, _ == 1L)
    assert(m.fading(1) && m.photo(1) > 0 && m.photo(1) < 1)
    assertEquals(m.photo(2), 0f)
    val small = Rect(0, 0, 75, 80)
    assertEquals(WorkspacePreview.fit(small, 1.5f), None)
    assert(WorkspacePreview.fit(small, 1.5f, true).isDefined)
    m.images(Set.empty, 500000000, true, _ == 1L)
    assert(!m.hasFadingPhotos && !m.moving)
  }

  test("capture buffer sizes are bounded before any stride or allocation arithmetic") {
    import waike.platform.WindowCapture.validSize
    assert(validSize(3840, 2160))
    assert(!validSize(Int.MaxValue, Int.MaxValue))
    assert(!validSize(0, 500))
    assert(!validSize(500, -1))
  }

  test("the expanded strip covers intersecting rail buttons completely") {
    val button = Rect(15, 550, 38, 94)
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
    assert(f.stripPoint(Point(button.cx, button.bottom - 2), f.rail).isDefined)
    assertEquals(f.hit(Point(button.cx, button.bottom - 2)), None)
  }

  test("numbered strips use rail-local coordinates and release the rail when collapsed") {
    for (side <- Side.values) {
      val bar = Bar(side = side, margin = 6)
      val local = Chrome.rail(Size(Chrome.railSize(bar).toFloat, screen.h), bar)
      val f = layout(screen, bar, spaces, windows, 2, anchor, group, 1, None, Map.empty, 110)
      f.rows.foreach { row =>
        val p = Point(local.cx, row.label.cy)
        assertEquals(f.stripPoint(p, local).flatMap(f.hit), Some(Hit.Space(row.space.id)))
        assertEquals(f.copy(spread = 0).stripPoint(p, local), None)
      }
      assertEquals(f.stripPoint(Point(local.cx, f.strip.bottom), local), None)
    }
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

  test("retargeting a preview exchanges height, opacity and anchor without replacing the rows") {
    def at(index: Int, offset: Float) = layout(
      screen,
      Bar(),
      spaces,
      windows,
      index,
      anchor.offset(0, (index - 2) * 30f),
      group,
      0,
      None,
      Map.empty,
      110,
      aimOffset = offset,
    )
    val initial = at(2, 0)
    val first = at(3, -1)
    assertEquals(first.panel, initial.panel)
    assertEquals(first.rows, initial.rows)
    assertEquals(first.marker, initial.marker)
    val mid = at(3, -.5f)
    val old = mid.rows.find(_.space.id == 12L).get
    val next = mid.rows.find(_.space.id == 13L).get
    assertEquals(old.rect.h, next.rect.h)
    assertEquals(old.dim, .5f)
    assertEquals(next.emphasis, .5f)
    assertEquals(old.rect.bottom + 12, next.rect.y)
    assertEquals(mid.marker, anchor.cy + 15)
    assertEquals(mid.rows, at(2, .5f).rows)
    assertEquals(at(0, 0).rows.size, 2)
    assertEquals(at(4, 0).rows.size, 2)
  }

  test("outgoing tile emphasis decays independently of incoming title and icon movement") {
    val f = layout(screen, Bar(), spaces, windows, 2, anchor, group, 1, None, Map.empty, 110)
    val m = new WorkspaceMotion
    val a = Hit.Tile(1)
    val b = Hit.Tile(2)
    m.feedback(f, Some(a), 0, true)
    m.feedback(f, Some(a), 70000000, true)
    val first = m.strength(a)
    assert(first > .5f && first < 1)
    m.feedback(f, Some(b), 70000000, true)
    assertEquals(m.strength(a), first)
    assertEquals(m.lift(2), 0f)
    m.feedback(f, Some(b), 120000000, true)
    assert(m.strength(a) > 0 && m.strength(a) < first)
    assert(m.lift(2) > 0 && m.lift(2) < 1)
    assert(m.moving)
    m.feedback(f, None, 130000000, true)
    m.feedback(f, None, 700000000, true)
    assert(!m.moving)
    assertEquals(m.strength(b), 0f)
    m.feedback(f, Some(b), 900000000, false)
    assertEquals(m.lift(2), 1f)
    assertEquals(m.strength(b), 1f)
    assert(!m.moving)
  }

  test("the actual animated rectangle wins hit testing while removed windows leave immediately") {
    def frame(ws: Vector[Window]) =
      layout(screen, Bar(), spaces, ws, 2, anchor, group, 0, None, Map.empty, 110)
    val m = new WorkspaceMotion
    val left = window(1, 1, 1, 500, 500)
    val right = window(2, 2, 1, 500, 500)
    val a = frame(Vector(left, right))
    val b = frame(Vector(right))
    def tile(f: Frame) = f.rows(1).tiles.last._2
    m.reflow(a, 0, true)
    val start = m.reflow(b, 10000000, true)
    assertEquals(tile(start), tile(a))
    assertEquals(start.hit(center(a.rows(1).tiles.head._2)), None)
    val moving = m.reflow(b, 45000000, true)
    assert(tile(moving).x > tile(b).x && tile(moving).x < tile(a).x)
    assertEquals(moving.hit(center(tile(moving))), Some(Hit.Tile(2)))
    assertEquals(tile(m.reflow(b, 800000000, true)), tile(b))
    assert(!m.moving)
  }

  private def columnsOf(n: Int) = Vector.tabulate(n)(i => window(i + 1, i + 1, 1, 960, 600))
  private def expanded(ws: Vector[Window], workspaces: Vector[waike.desktop.Workspace] = spaces) =
    layout(screen, Bar(), workspaces, ws, 2, anchor, group, 1, None, Map.empty, 110)
  private def rowOf(f: Frame, id: Long) = f.rows.find(_.space.id == id).get
  private def tileOf(f: Frame, id: Long) = f.rows.flatMap(_.tiles).find(_._1.id == id).get._2

  test("expanded windows, rows and frame resize together in both directions") {
    val pairs = Vector(1 -> 2, 2 -> 3, 3 -> 4, 5 -> 6, 6 -> 7, 7 -> 8)
    for ((from, to) <- pairs ++ pairs.map(_.swap)) {
      val m = new WorkspaceMotion
      val a = expanded(columnsOf(from))
      val b = expanded(columnsOf(to))
      m.reflow(a, 0, true)
      val first = m.reflow(b, 10000000, true)
      assertEquals(first.panel, a.panel)
      assertEquals(tileOf(first, 1), tileOf(a, 1))
      val mid = m.reflow(b, 50000000, true)
      assert(m.moving)
      assert(mid.panel != a.panel && mid.panel != b.panel)
      val card = tileOf(mid, 1)
      assert(card != tileOf(a, 1) && card != tileOf(b, 1))
      assertEquals(mid.hit(center(card)), Some(Hit.Tile(1L)))
      assertEqualsFloat(rowOf(mid, 12).label.cy, rowOf(mid, 12).rect.cy, .001f)
      assertEqualsFloat(mid.toggle.right, mid.panel.right - 12, .001f)
      assertEqualsFloat(mid.body.w, mid.panel.w - 28, .001f)
      assertEquals(m.reflow(b, 800000000, true), b)
      assert(!m.moving)
    }
  }

  test("reserve one buffer extent through a resize while input tracks the panel") {
    val metrics = new Metrics { def width(text: String, font: Font): Float = text.length * 7f }
    val s = new Screen(output, Bar(), model.theme, metrics)
    val m = new WorkspaceMap(output, s.rail, metrics)
    def step(n: Int, now: Long): Frame = {
      val state = model.copy(desktop = model.desktop.copy(windows = columnsOf(n)))
      s.update(state, screen, screen, Size(376, 100), now)
      if (!m.visible) {
        s.rail.move(center(s.rail.bounds("workspace-12").get))
        m.railButton(PointerButton.Middle, true, now)
        m.railButton(PointerButton.Middle, false, now)
      }
      m.tick(now, state, false)
      m.frame(now, state, screen)
    }
    val small = step(5, 0)
    val first = step(6, 500000000L)
    val reserved = m.bufferBounds(first)
    assert(reserved.w > small.panel.w)
    for (ms <- Seq(20, 45, 90)) {
      val frame = step(6, 500000000L + ms * 1000000L)
      assertEquals(m.bufferBounds(frame), reserved)
      assertEquals(m.input(frame), Vector(frame.panel))
      assert(frame.panel.w > small.panel.w && frame.panel.w < reserved.w)
    }
    val large = step(6, 1100000000L)
    assertEquals(large.panel, reserved)
    step(5, 1200000000L)
    assertEquals(m.bufferBounds(step(5, 1250000000L)), reserved)
    val done = step(5, 1750000000L)
    assertEquals(m.bufferBounds(done), small.panel)
  }

  test("an empty row and its first card crossfade and can reverse before settling") {
    val m = new WorkspaceMotion
    val a = expanded(Vector.empty)
    val b = expanded(columnsOf(1))
    m.reflow(a, 0, true)
    m.reflow(b, 10000000, true)
    val mid = m.reflow(b, 50000000, true)
    val alpha = m.geometry.tileOpacity(1)
    assert(alpha > 0 && alpha < 1)
    assertEqualsFloat(m.geometry.empty(12), 1 - alpha, .001f)
    assert(tileOf(mid, 1).w < tileOf(b, 1).w)
    val removed = m.reflow(a, 50000000, true)
    assertEquals(removed.panel, mid.panel)
    assertEquals(removed.workspaceOf(1), None)
    assertEquals(WorkspacePreview.demand(removed), Vector.empty)
    assert(!m.geometry.live(1))
    assertEquals(m.geometry.departingTiles.toList, List(tileOf(mid, 1) -> alpha))
    assertEquals(m.reflow(a, 700000000, true), a)
    assert(m.geometry.departingTiles.isEmpty && !m.moving)
  }

  test("a window crossing another workspace stays on top for painting and input") {
    val m = new WorkspaceMotion
    val a = expanded(columnsOf(2))
    val b = expanded(columnsOf(2).updated(0, columnsOf(1).head.copy(workspace = Some(14L))))
    m.reflow(a, 0, true)
    val first = m.reflow(b, 10000000, true)
    assertEquals(tileOf(first, 1), tileOf(a, 1))
    val mid = m.reflow(b, 40000000, true)
    val tile = tileOf(mid, 1)
    assertEquals(mid.transfers, Set(1L))
    assertEquals(mid.workspaceOf(1), Some(14L))
    assert(!rowOf(mid, 14).rect.contains(center(tile)))
    assertEquals(mid.hit(center(tile)), Some(Hit.Tile(1L)))
    assert(m.geometry.departingTiles.isEmpty)
    assertEquals(m.reflow(b, 800000000, true), b)
    assert(!m.moving)
  }

  test("row order follows workspace IDs, and removed rows leave no input") {
    val m = new WorkspaceMotion
    val ws = columnsOf(2)
    val a = expanded(ws)
    val b = expanded(ws, spaces.reverse)
    m.reflow(a, 0, true)
    m.reflow(b, 10000000, true)
    val mid = m.reflow(b, 50000000, true)
    val id = spaces.head.id
    assert(rowOf(mid, id).rect.cy > rowOf(a, id).rect.cy)
    assert(rowOf(mid, id).rect.cy < rowOf(b, id).rect.cy)
    val c = expanded(ws, spaces.reverse.dropRight(1))
    val removed = m.reflow(c, 60000000, true)
    assert(!removed.rows.exists(_.space.id == id))
    assert(m.geometry.departingRows.nonEmpty)
    m.reflow(c, 600000000, true)
    assert(m.geometry.departingRows.isEmpty && !m.moving)
    m.reflow(b, 610000000, true)
    m.reflow(b, 650000000, true)
    assert(m.geometry.rowOpacity(id) > 0 && m.geometry.rowOpacity(id) < 1)
    assertEquals(m.reflow(b, 660000000, false), b)
    assert(!m.moving)
  }

  test("active workspace and window focus fade without displacing hit targets") {
    val m = new WorkspaceMotion
    def at(w: Long, id: Long) = expanded(
      columnsOf(2).map(t => t.copy(focused = t.id == w)),
      spaces.map(s => s.copy(active = s.id == id)),
    )
    val a = at(1, 12)
    val b = at(2, 13)
    m.reflow(a, 0, true)
    m.reflow(b, 10000000, true)
    assertEquals(m.reflow(b, 50000000, true), b)
    val g = m.geometry
    assert(g.focus(1) > 0 && g.focus(2) > 0)
    assertEqualsFloat(g.focus(1) + g.focus(2), 1, .001f)
    assert(g.active(12) > 0 && g.active(13) > 0)
    m.reflow(b, 60000000, false)
    assertEquals(g.active(13), 1f)
    assertEquals(g.focus(1), 0f)
    assert(!m.moving)
  }

  test("collapse starts on the chosen row without sweeping through intermediate previews") {
    val m = new WorkspaceMotion
    def frame(i: Int) = layout(
      screen,
      Bar(),
      spaces,
      windows,
      i,
      anchor.offset(0, (i - 2) * 30f),
      group,
      m.spread,
      None,
      Map.empty,
      110,
      aimOffset = m.offset(i),
    )
    m.opening(0, true)
    m.layout(0, true, 0, true)
    val entry = frame(0)
    m.feedback(entry, None, 0, true)
    m.layout(2, false, 500000000, true)
    val chosen = frame(2)
    assertEquals(chosen.rows, entry.rows)
    m.feedback(chosen, None, 500000000, true)
    assertEquals(m.captions.toList.map(_._1.index), List(spaces(2).index))
    m.layout(2, false, 550000000, true)
    assert(m.spread > 0 && m.spread < 1)
    assertEquals(m.offset(2), 0f)
    assertEquals(frame(2).rows.filter(_.emphasis > 0).map(_.space.id), Vector(12L))
  }

  test("map dismissal can reverse, and reduced motion finishes a transition in place") {
    val m = new WorkspaceMotion
    m.opening(0, false)
    m.layout(2, false, 0, true)
    m.layout(2, true, 40000000, true)
    m.layout(3, true, 110000000, true)
    assert(m.spread > 0 && m.spread < 1)
    m.dismiss(110000000)
    m.layout(3, true, 170000000, true)
    assert(m.closing && m.amount > 0 && m.amount < 1)
    val halfway = m.amount
    m.opening(170000000, false)
    assertEquals(m.amount, halfway)
    m.layout(4, false, 190000000, false)
    assertEquals(m.spread, 0f)
    assertEquals(m.offset(4), 0f)
    assertEquals(m.amount, 1f)
    assert(!m.moving)
  }

  test("the expanded map survives a focus switch that moves its entry off a crowded rail") {
    val metrics = new Metrics { def width(text: String, font: Font): Float = text.length * 7f }
    val s = new Screen(output, Bar(), model.theme, metrics)
    val m = new WorkspaceMap(output, s.rail, metrics)
    def focus(index: Int, now: Long): Frame = {
      val many = Vector.tabulate(48) { i =>
        spaces.head.copy(id = 10L + i, index = i + 1, active = i == index, focused = i == index)
      }
      val state = model.copy(desktop = model.desktop.copy(workspaces = many))
      s.update(state, screen, screen, Size(376, 100), now)
      if (index == 0) {
        s.rail.move(center(s.rail.bounds("workspace-10").get))
        m.railButton(PointerButton.Middle, true, now)
        m.railButton(PointerButton.Middle, false, now)
      }
      m.tick(now, state, false)
      assert(m.visible)
      m.frame(now, state, screen)
    }
    val before = focus(0, 0)
    val after = focus(47, 500000000L)
    assert(s.rail.bounds("workspace-10").isEmpty)
    assertEquals(after.spread, 1f)
    assertEquals(after.rows.map(_.rect), before.rows.map(_.rect))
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
    val full = m.frame(1300000001, model, screen)
    assertEquals(full.spread, 1f)
    assert(m.demand.nonEmpty)
    val ready = m.demand.map(_.id).toSet
    assertEquals(m.frame(1300000002, model, screen, ready), full)
    val bar = model.bar(output).copy(workspacePreviews = false)
    val disabled = model.copy(settings = model.settings.copy(outputs = Map(output -> bar)))
    assertEquals(m.frame(1300000003, disabled, screen, ready), full)
    assert(m.demand.isEmpty)
    assertEquals(m.frame(1300000004, model, screen), full)
    assertEquals(m.demand.map(_.id).toSet, ready)
    m.leave(1310000000)
    m.tick(1580000000, model, false)
    assert(m.deadline < Long.MaxValue)
    m.tick(m.deadline, model, false)
    assert(!m.visible && m.demand.isEmpty)
    hover(11, 1900000000)
    m.tick(2200000000L, model, false)
    assert(m.visible)
    m.tick(2300000000L, model.copy(desktop = model.desktop.copy(workspaces = Vector.empty)), false)
    assert(!m.visible)
  }
}
