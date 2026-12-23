package imgv

import java.nio.file.Files

class ControlsSuite extends munit.FunSuite {
  private def fixture(animated: Boolean = false): (Viewer, Controls) = {
    val file = Files.createTempFile("imgv", ".gif")
    val album = try Album.open(file.toString)
    finally Files.delete(file)
    val frames = Vector.fill(if (animated) 101 else 1)(Frame(Array.empty, 80))
    val viewer = new Viewer(album, Picture(file.toFile, 800, 600, frames))
    viewer.canLayer = true
    viewer.view.configure(400, 300, false)
    viewer.view.configure(800, 600, true)
    (viewer, new Controls(viewer))
  }

  test(
    "right click opens menu, right drag from the center resizes without opening it"
  ) {
    val (viewer, c) = fixture()
    val w = viewer.view.window
    c.motion(w.center)
    c.button(273, true, 0)
    c.button(273, false, 5)
    val rotate = c.panel.get.buttons.find(_.text == "+90°").get
    c.motion(rotate.box.center)
    c.button(272, true, 10)
    c.button(272, false, 20)
    assertEquals(viewer.view.rotation, 1)
    c.motion(w.center)
    c.button(273, true, 100)
    c.motion(w.center + Point(30, 40))
    c.button(273, false, 140)
    assertEquals(viewer.view.window, w.copy(w = 430, h = 340))
    assert(c.panel.isEmpty)
  }

  test("a fractional menu origin maps each Cairo pixel to one output pixel") {
    val (viewer, c) = fixture()
    viewer.view.configure(800, 600, false)
    c.motion(Point(200.25, 150.25))
    c.button(273, true, 0)
    c.button(273, false, 5)
    for (ratio <- List(1.0, 1.25, 1.5, 2.0)) {
      var width = 0
      var height = 0
      val rect = Overlay.paint(c.panel.get, c.mouse, viewer.playback, ratio) {
        (w, h, _) =>
          width = w
          height = h
      }
      assertEqualsDouble(
        rect.x * ratio,
        (c.mouse.x * ratio).round.toDouble,
        1e-6,
      )
      assertEqualsDouble(
        rect.y * ratio,
        (c.mouse.y * ratio).round.toDouble,
        1e-6,
      )
      assertEqualsDouble(rect.w * ratio, width.toDouble, 1e-6)
      assertEqualsDouble(rect.h * ratio, height.toDouble, 1e-6)
    }
  }

  test("Super moves the layer immediately even over a scrollbar") {
    val (viewer, c) = fixture()
    val v = viewer.view
    v.zoom(3, v.window.center)
    val start = v.window
    val p = v.bars.head.thumb.center
    c.motion(p)
    c.superDown = true
    c.button(272, true, 0)
    c.motion(p + Point(40, 25))
    c.button(272, false, 60)
    assertEquals(v.window.origin, start.origin + Point(40, 25))
    assertEquals(v.image.center, v.window.center)
    assert(!c.inertia.active)
  }

  test("releasing Super mid-drag locks the layer again") {
    val (viewer, c) = fixture()
    val v = viewer.view
    val p = v.window.center
    v.zoom(3, p)
    c.motion(p)
    c.superDown = true
    c.button(272, true, 0)
    c.motion(p + Point(40, 0), 20)
    assertEquals(v.window.center, p + Point(40, 0))
    c.superDown = false
    c.motion(p + Point(60, 0), 40)
    assertEquals(v.window.center, p + Point(40, 0))
    assertEquals(v.image.center, p + Point(60, 0))
    c.button(272, false, 42)
    assert(c.inertia.active)
  }

  test("left drag coasts in both window modes and stops on the next press") {
    for (layer <- List(false, true)) {
      val (viewer, c) = fixture()
      val v = viewer.view
      if (!layer) v.configure(400, 300, false)
      val w = v.window
      v.zoom(3, w.center)
      c.motion(w.center)
      c.button(272, true, 0)
      c.motion(w.center + Point(30, -15), 30)
      c.button(272, false, 32, 0L)
      val released = v.image.center
      assert(c.inertia.tick(50000000L))
      assert(v.image.center.x > released.x && v.image.center.y < released.y)
      assertEquals(v.window, w)
      val caught = v.image
      c.button(272, true, 90)
      assert(!c.inertia.tick(100000000L))
      assertEquals(v.image, caught)
    }
  }

  test("inertia stops at each edge independently and never moves the layer") {
    val (viewer, c) = fixture()
    val v = viewer.view
    val w = v.window
    v.zoom(2, w.center)
    v.pan(Point(160, 0))
    c.motion(w.center)
    c.button(272, true, 0)
    c.motion(w.center + Point(30, 10), 25)
    c.button(272, false, 26, 0L)
    assert(c.inertia.tick(50000000L))
    assertEquals(v.image.x, w.x)
    val y = v.image.y
    assert(c.inertia.tick(100000000L))
    assertEquals(v.image.x, w.x)
    assert(v.image.y > y)
    c.inertia.tick(2000000000L)
    assert(!c.inertia.active)
    assertEquals(v.window, w)
  }

  test(
    "release speed sets travel, independent of refresh rate and clock wrap"
  ) {
    def travel(dt: Int, pause: Int, frames: Int): Double = {
      val (viewer, c) = fixture()
      val v = viewer.view
      val p = v.window.center
      v.zoom(4, p)
      val t = Int.MaxValue - 10
      c.motion(p)
      c.button(272, true, t)
      c.motion(p + Point(35, 0), t + dt)
      c.button(272, false, t + dt + pause, 0L)
      val x = v.image.x
      for (f <- 1 to frames) c.inertia.tick(f * 200000000L / frames)
      v.image.x - x
    }
    val fast = travel(20, 1, 12)
    assert(fast > travel(90, 1, 12))
    assertEqualsDouble(fast, travel(20, 1, 24), 1e-6)
    assertEquals(travel(20, 100, 12), 0.0)
  }

  test("moving the layer or dragging a scrollbar never starts a fling") {
    val (viewer, c) = fixture()
    val v = viewer.view
    def flick(p: Point): Unit = {
      c.motion(p)
      c.button(272, true, 0)
      c.motion(p + Point(25, 0), 20)
      c.button(272, false, 21)
      assert(!c.inertia.active)
    }
    val start = v.window
    flick(start.center)
    assertEquals(v.window.origin, start.origin + Point(25, 0))
    v.zoom(3, v.window.center)
    flick(v.bars.head.thumb.center)
    assert(v.image.center.x < v.window.center.x)
    assertEquals(v.window.origin, start.origin + Point(25, 0))
  }

  test("wheel zoom cancels a fling") {
    val (viewer, c) = fixture()
    val v = viewer.view
    val p = v.window.center
    v.zoom(3, p)
    c.motion(p)
    c.button(272, true, 0)
    c.motion(p + Point(0, 32), 30)
    c.button(272, false, 35)
    assert(c.inertia.active)
    c.wheel(-10)
    assert(!c.inertia.active)
  }

  test("only a pair of nearby clicks switches roles") {
    val (viewer, c) = fixture()
    c.motion(viewer.view.window.center)
    for (t <- List(5, 800, 1000)) {
      c.button(272, true, t)
      c.button(272, false, t + 10)
      assertEquals(viewer.switch, t == 1000)
    }
  }

  test(
    "scrubbing selects any frame and stays paused when the mouse leaves the track"
  ) {
    val (viewer, c) = fixture(true)
    val clock = viewer.playback
    c.motion(viewer.view.window.center + Point(0, 100))
    val bar = c.panel.get.seek.get
    c.motion(bar.center)
    c.button(272, true, 0)
    assertEquals(clock.frame, 50)
    assert(!clock.playing)
    c.motion(Point(bar.right + 20, bar.y))
    c.button(272, false, 100)
    assertEquals(clock.frame, 100)
    assert(!clock.playing)
  }
}
