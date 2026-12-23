package imgv

class ViewSuite extends munit.FunSuite {
  private def view(layer: Boolean = false): View = {
    val v = new View
    v.configure(400, 300, false)
    v.load(800, 600)
    if (layer) v.configure(1000, 700, true)
    v
  }

  test("fit preserves aspect and reflows after rotation and resize") {
    val v = view()
    v.load(800, 400)
    assertEquals(v.image, Box(0, 50, 400, 200))
    v.rotate(1)
    assertEquals(v.image, Box(125, 0, 150, 300))
    v.configure(600, 800, false)
    assertEquals(v.image, Box(100, 0, 400, 800))
  }

  test("zoom keeps the pixel under the cursor stationary") {
    val v = view()
    v.zoom(2, Point(100, 60))
    assertEquals(v.image, Box(-100, -60, 800, 600))
    v.zoom(0.5, Point(100, 60))
    assertEquals(v.image, v.window)
  }

  test("ordinary pan clamps on all sides and reverses immediately") {
    val v = view()
    v.zoom(2, v.window.center)
    v.drag(Point(-900, -900), false)
    assertEquals(v.image.right, v.window.right)
    assertEquals(v.image.bottom, v.window.bottom)
    v.drag(Point(1, 1), false)
    assertEquals(v.image.origin, Point(-399, -299))
    v.drag(Point(900, 900), false)
    assertEquals(v.image.origin, v.window.origin)
    v.fit()
    v.drag(Point(20, 20), false)
    assertEquals(v.image, v.window)
  }

  test(
    "overflow locks the entire layer even at an edge, unless Super is held"
  ) {
    val v = view(true)
    val start = v.window.origin
    v.zoom(2, v.window.center)
    v.drag(Point(220, 75), false)
    assertEquals(v.window.origin, start)
    assertEquals(v.image.origin, v.window.origin + Point(0, -75))
    v.drag(Point(15, 10), true)
    assertEquals(v.window.origin, start + Point(15, 10))
    assertEquals(v.image.origin, v.window.origin + Point(0, -75))
    v.fit()
    v.drag(Point(-90, -30), false)
    assertEquals(v.window.origin, start + Point(-75, -20))
  }

  test("overflow on just one axis prevents dragging the layer on either axis") {
    val v = view(true)
    val start = v.window
    v.load(800, 200)
    v.zoom(1.5, start.center)
    v.drag(Point(180, 25), false)
    assertEquals(v.window, start)
    assertEquals(v.image.x, start.x)
    assertEquals(v.image.center.y, start.center.y)
    v.rotate(1)
    v.drag(Point(50, -400), false)
    assertEquals(v.window, start)
    assertEquals(v.image.center.x, start.center.x)
    assertEquals(v.image.bottom, start.bottom)
  }

  test("layer resizing uses the nearest corner, then restores its placement") {
    val v = view(true)
    val start = v.window
    v.resize(start, start.center - Point(2, 2), Point(-50, -25))
    assertEquals(v.window, Box(250, 175, 450, 325))
    val saved = v.window
    v.configure(600, 400, false)
    v.configure(1000, 700, true)
    assertEquals(v.window, saved)
  }

  test(
    "scrollbars map the thumb travel to the full range without moving the layer"
  ) {
    val v = view(true)
    val start = v.window
    assert(v.bars.isEmpty)
    v.zoom(2, v.window.center)
    assertEquals(v.bars.size, 2)
    v.bars.foreach { bar =>
      val distance = (bar.track.w - bar.thumb.w + bar.track.h - bar.thumb.h) / 2
      v.pan(bar.advance(Point(distance, distance)))
    }
    assertEquals(v.image.right, start.right)
    assertEquals(v.image.bottom, start.bottom)
    assertEquals(v.window, start)
  }

  test(
    "animation follows frame delays and seeking pauses until explicitly resumed"
  ) {
    val p = new Playback
    p.load(Vector(100, 40, 300), 0)
    assert(!p.tick(99999999L))
    assert(p.tick(100000000L))
    assertEquals(p.frame, 1)
    assert(p.tick(140000000L))
    assertEquals(p.frame, 2)
    p.seek(0)
    assert(!p.tick(900000000L))
    p.seek(-1)
    assertEquals(p.frame, 2)
    p.toggle(900000000L)
    assert(p.tick(1200000000L))
    assertEquals(p.frame, 0)
    p.load(Vector(100), 0)
    assert(!p.playing)
  }
}
