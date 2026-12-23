package imgv

class ViewSuite extends munit.FunSuite {
  private def view(layer: Boolean = false): View = {
    val v = new View
    v.configure(400, 300, false)
    v.load(800, 600)
    if (layer) v.configure(1000, 700, true)
    v
  }

  test("opening an image uses one output pixel per image pixel when it fits") {
    val v = new View
    val bounds = Size(1600, 1000)
    val style = Style(border = 4, shadow = 18)
    v.load(720, 450)
    for (ratio <- List(1.0, 1.5, 2.0)) {
      v.pixelRatio = ratio
      val size = v.initialSize(bounds, style)
      v.configure(size.width + 8, size.height + 8, false, style)
      assertEquals(v.image, v.window)
      assertEquals(v.scale * ratio, 1.0)
    }
  }

  test("small images grow proportionally to reach the control minimum") {
    val v = new View
    v.load(32, 32)
    assertEquals(v.initialSize(Size(1280, 720), Style()), Size(220, 220))
    v.load(12, 6)
    assertEquals(v.initialSize(Size(1280, 720), Style()), Size(320, 160))
    v.load(2, 4)
    assertEquals(v.initialSize(Size(1280, 720), Style()), Size(220, 440))
  }

  test("large images fit both axes with room for the frame and shadow") {
    val v = new View
    val style = Style(border = 2, shadow = 40)
    v.load(3000, 1500)
    assertEquals(v.initialSize(Size(1000, 600), style), Size(896, 448))
    v.load(1500, 3000)
    assertEquals(v.initialSize(Size(1000, 600), style), Size(258, 516))
  }

  test("extreme aspect ratios leave space for the menu without cropping") {
    val v = new View
    v.load(9000, 100)
    val size = v.initialSize(Size(1000, 800), Style())
    assertEquals(size, Size(900, 160))
    v.configure(size.width, size.height, false)
    assertEquals(v.image, Box(0, 75, 900, 10))
  }

  test("opening a layer centers the image and later loads keep the placement") {
    val v = new View
    val style = Settings().layer
    v.pixelRatio = 1.5
    v.load(720, 450)
    v.configure(1200, 800, true, style)
    v.centerLayer(v.initialSize(Size(1200, 800), style))
    assertEquals(v.window, Box(360, 250, 480, 300))
    assertEquals(v.image, v.window)
    v.move(Point(40, -30))
    val moved = v.window
    v.load(800, 1600)
    v.configure(1200, 800, true, style)
    assertEquals(v.window, moved)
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
