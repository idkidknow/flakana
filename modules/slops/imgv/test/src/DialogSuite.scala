package imgv

import java.nio.file.Files
import cats.effect.IO
import cats.effect.unsafe.implicits.global

class DialogSuite extends munit.FunSuite {
  private def paint(panel: DialogPanel, area: Box, scale: Double): Unit = {
    var uploaded = false
    Canvas.paint(area, scale)(panel.paint) { (w, h, bytes) =>
      assertEquals(w, (area.w * scale).round.toInt)
      assertEquals(h, (area.h * scale).round.toInt)
      assert(bytes != null)
      uploaded = true
    }
    assert(uploaded)
  }

  test(
    "local picker and album share case-insensitive image extensions, folders sort first"
  ) {
    val root = Files.createTempDirectory("imgv-picker")
    val file = Files.createFile(root.resolve("旅行.JpG"))
    val dir = Files.createDirectory(root.resolve("zzz"))
    val text = Files.createFile(root.resolve("a.txt"))
    try {
      val entries = Chooser.list(root.toFile)
      assertEquals(
        entries.map(_.file),
        Vector(dir.toFile, text.toFile, file.toFile),
      )
      assertEquals(entries.filter(_.image).map(_.file), Vector(file.toFile))
    } finally List(file, dir, text, root).foreach(Files.delete)
  }

  test(
    "self-drawn dialogs lay out and paint without a display or a settings service"
  ) {
    val file = Files.createTempFile("旅行", ".png")
    try {
      val metadata = Metadata(
        "PNG",
        8,
        Some(true),
        List("Description" -> ("very long " * 40)),
      )
      val photo = Picture(
        file.toFile,
        1,
        1,
        Vector(Frame(Array[Byte](0, 0, 0, 0), 0)),
        metadata,
      )
      val viewer = new Viewer(Album.open(file.toString), photo)
      val sections = Details.fields(photo).toMap
      assertEquals(sections("EXIF"), metadata.exif)
      assertEquals(sections("File").head._2, file.toString)
      assertEquals(sections("Image").head._2, "1 × 1 px")
      for (kind <- List(Dialog.Settings, Dialog.Details, Dialog.Open)) {
        val panel = DialogPanel.create(viewer, kind)
        val area = panel.place(460, 320, false)
        paint(panel, area, 1.25)
        panel.wheel(1000)
        paint(panel, area, 2)
      }
    } finally Files.delete(file)
  }

  test(
    "dragging a layer panel keeps its pointer grab and never moves the picture"
  ) {
    val viewer = new Viewer
    viewer.view.configure(1200, 800, true)
    val before = viewer.view.window
    val panel = new Preferences(viewer)
    val area = panel.place(1200, 800, true)
    paint(panel, area, 1)
    panel.motion(area.origin + Point(120, 30))
    val target = Point(0, 0)
    (panel.button(true, 1) *> IO {
      assert(panel.captures(target))
      panel.motion(target)
      assertEquals(panel.bounds.origin, target)
      assertEquals(viewer.view.window, before)
    } *> panel.button(false, 2) *> IO {
      assert(!panel.captures(Point(1100, 500)))
      assert(!panel.closed)
    }).unsafeToFuture()
  }

  test(
    "animation frames reuse the rendered panel until input, resize, or scale changes"
  ) {
    val panel = new Preferences(new Viewer)
    panel.place(1200, 800, true)
    var renders = 0
    def frame(scale: Double) = panel.refreshTexture(scale) { renders += 1 }
    frame(1)
    frame(1)
    assertEquals(renders, 1)
    panel.motion(panel.bounds.center)
    frame(1)
    frame(1.25)
    panel.place(480, 350, true)
    frame(1.25)
    assertEquals(renders, 4)
  }

  test("editing a layer style then cancelling leaves the viewer unchanged") {
    val viewer = new Viewer
    viewer.view.configure(1000, 800, true)
    val panel = new Preferences(viewer)
    val area = panel.place(1000, 800, true)
    assertEquals(area.center, Point(500, 400))
    paint(panel, area, 1)
    panel.motion(area.origin + Point(310, 266))
    (panel.button(true, 1) *> panel.button(false, 2) *> IO {
      paint(panel, area, 1)
      assert(!panel.closed)
    } *> panel.key(0xff1b, 0) *> IO {
      assert(panel.closed)
      assertEquals(viewer.settings, Settings())
    }).unsafeToFuture()
  }
}
