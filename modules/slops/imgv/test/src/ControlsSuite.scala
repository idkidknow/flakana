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
    "copy is available in the layer menu only with an image and reports the result without filenames"
  ) {
    val empty = new Viewer
    val c = new Controls(empty)
    c.motion(empty.view.window.center)
    c.button(273, true, 0)
    c.button(273, false, 1)
    assert(!c.panel.get.buttons.exists(_.text.startsWith("Copy image")))
    c.copyImage()
    assertEquals(empty.takeCopy(), None)
    val (viewer, controls) = fixture()
    viewer.settings = Settings(filename = false)
    controls.motion(viewer.view.window.center)
    controls.button(273, true, 2)
    controls.button(273, false, 3)
    val copy =
      controls.panel.get.buttons.find(_.text.startsWith("Copy image")).get
    controls.motion(copy.box.center)
    controls.button(272, true, 4)
    controls.button(272, false, 5)
    assert(controls.panel.isEmpty)
    assert(viewer.takeCopy().isDefined)
    assertEquals(viewer.takeCopy(), None)
    viewer.copyResult(Right(()))
    assertEquals(controls.caption, Some("Image copied"))
    viewer.tick(viewer.captionDeadline)
    assertEquals(controls.caption, None)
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

  test(
    "empty startup has an open action, a compact menu and no image-only actions"
  ) {
    val viewer = new Viewer()
    val controls = new Controls(viewer)
    assert(viewer.empty)
    assertEquals(viewer.title, "imgv")
    val p = viewer.view.window.center
    controls.motion(p)
    controls.button(272, true, 1)
    controls.button(272, false, 2)
    assertEquals(viewer.dialog, Some(Dialog.Open))
    viewer.dialog = None
    controls.button(273, true, 3)
    controls.button(273, false, 4)
    val names = controls.panel.get.buttons.map(_.text)
    assert(names.contains("Open…") && names.contains("Settings"))
    assert(!names.contains("Details") && !names.contains("Reset"))
  }

  test(
    "layer dialogs share the screen with the picture and stay put while it moves"
  ) {
    for (kind <- List(Dialog.Settings, Dialog.Details, Dialog.Open)) {
      val (viewer, controls) = fixture()
      viewer.view.configure(1800, 900, true)
      viewer.view.move(Point(-1000, 0))
      val before = viewer.view.window
      viewer.request(kind)
      val panel = DialogPanel.create(viewer, kind)
      val placed = panel.place(1800, 900, true)
      assert(placed.x > before.right)
      assert(placed.right <= 1800 && placed.bottom <= 900)
      assert(!panel.captures(before.center))
      assert(panel.captures(placed.center))
      assertEquals(viewer.view.window, before)
      controls.motion(before.center)
      controls.button(272, true, 1)
      controls.motion(before.center + Point(50, 0), 10)
      controls.button(272, false, 20)
      assertEquals(viewer.view.window.x, before.x + 50)
      assertEquals(panel.place(1800, 900, true), placed)
      val scale = viewer.view.scale
      controls.wheel(-10)
      assert(viewer.view.scale > scale)
      assertEquals(viewer.dialog, Some(kind))
    }
  }

  test(
    "a panel uses the free side of the output and remains reachable after a resize"
  ) {
    val (viewer, _) = fixture()
    viewer.view.configure(1600, 900, true)
    viewer.view.move(Point(2000, 0))
    val panel = new Preferences(viewer)
    val placed = panel.place(1600, 900, true)
    assert(placed.right < viewer.view.window.x)
    val small = panel.place(620, 540, true)
    assert(
      small.x >= 0 && small.y >= 0 && small.right <= 620 && small.bottom <= 540
    )
  }

  test("the caption expires, reappears on hover and respects the setting") {
    val (viewer, controls) = fixture()
    val file = viewer.picture.get.file.getName
    assertEquals(controls.caption, Some(file))
    viewer.tick(viewer.captionDeadline)
    assertEquals(controls.caption, None)
    controls.motion(viewer.view.window.origin + Point(40, 12))
    assertEquals(controls.caption, Some(file))
    viewer.settings = Settings(filename = false)
    assertEquals(controls.caption, None)
    val text = "旅行记录".repeat(60) + ".png"
    val rect = Overlay.caption(text, 260, 1.5) { (_, _, _) => () }
    assert(rect.w <= 261 && rect.w > 100)
  }

  test(
    "dragging over a left-hand output transfers on release and preserves the grab"
  ) {
    val (viewer, c) = fixture()
    val target = Monitor(11, "Left", Some(Box(-1200, -50, 1200, 900)))
    viewer.monitors =
      List(target, Monitor(22, "Right", Some(Box(0, 0, 800, 600))))
    viewer.output = Some(22)
    c.motion(viewer.view.window.origin + Point(20, 30))
    c.button(272, true, 1)
    c.motion(Point(-400, 230), 10)
    assertEquals(viewer.transfer, None)
    assert(c.caption.exists(_.contains("Left")))
    c.button(272, false, 20)
    assertEquals(viewer.transfer, Some(Transfer(target, Some(Point(780, 250)))))
  }

  test(
    "a menu transfer works without logical geometry and panning stays local"
  ) {
    val (viewer, c) = fixture()
    val target = Monitor(11, "Left", None)
    viewer.monitors = List(target, Monitor(22, "Right", None))
    viewer.output = Some(22)
    val center = viewer.view.window.center
    viewer.view.zoom(2, center)
    c.motion(center)
    c.button(272, true, 1)
    c.motion(Point(-400, 230), 10)
    c.button(272, false, 20)
    assertEquals(viewer.transfer, None)
    c.motion(center)
    c.button(273, true, 30)
    c.button(273, false, 35)
    for (name <- List("Move to display   ›", "Left")) {
      val button = c.panel.get.buttons.find(_.text == name).get
      c.motion(button.box.center)
      c.button(272, true, 40)
      c.button(272, false, 45)
    }
    assertEquals(viewer.transfer, Some(Transfer(target, None)))
  }

  test(
    "a small layer keeps file and display actions legible alongside adjustments"
  ) {
    val (viewer, c) = fixture(animated = true)
    viewer.monitors = List(Monitor(1, "A", None), Monitor(2, "B", None))
    val w = viewer.view.window
    viewer.view.resize(w, w.center, Point(-180, -140))
    c.motion(viewer.view.window.center)
    c.button(273, true, 0)
    c.button(273, false, 5)
    def click(text: String): Unit = {
      val buttons = c.panel.get.buttons
      assert(buttons.forall(_.box.h >= 24))
      c.motion(buttons.find(_.text == text).get.box.center)
      c.button(272, true, 10)
      c.button(272, false, 15)
    }
    click("Transform   ›")
    click("+90°")
    assertEquals(viewer.view.rotation, 1)
    click("‹   Back")
    click("Adjust   ›")
    click("+")
    assertEquals(viewer.brightness, 5)
    click("‹   Back")
    click("Details")
    assertEquals(viewer.dialog, Some(Dialog.Details))
  }
}
