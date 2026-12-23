package imgv

import java.nio.file.Files
import java.nio.charset.StandardCharsets.UTF_8

class SettingsSuite extends munit.FunSuite {
  test(
    "settings round trip independently and invalid fields fall back individually"
  ) {
    val custom =
      Settings(Style(2, 0x0011ff, 8, 37), Style(6, 0xaabbcc, 0, 0), false)
    assertEquals(Settings.parse(custom.encode), custom)
    assertEquals(
      Settings.parse(
        "[window]\nborder=-2\ncolor=#abcdgg\nshadow=2\nopacity=101\n"
      ),
      Settings(window = Style(shadow = 2)),
    )
    assertEquals(Settings.parse(""), Settings())
  }

  test(
    "default applications preserve other types and fallback order, including on repeat"
  ) {
    val src = """# desktop
      |[Added Associations]
      |image/png=paint.desktop;
      |[Default Applications]
      |text/plain=editor.desktop
      |image/png=other.desktop;imgv.desktop;backup.desktop;
      |[Removed Associations]
      |image/png=imgv.desktop;old.desktop;
      |image/webp=imgv.desktop;
      |""".stripMargin
    val next = MimeApps.updated(src, "imgv.desktop")
    assert(next.startsWith(src.take(src.indexOf("image/png=other"))))
    assert(
      next.contains("image/png=imgv.desktop;other.desktop;backup.desktop;")
    )
    assert(next.endsWith("[Removed Associations]\nimage/png=old.desktop;\n"))
    assertEquals(MimeApps.updated(next, "imgv.desktop"), next)
    val layer = MimeApps.updated(next, "imgv-layer.desktop")
    MimeApps.types.foreach(t =>
      assert(layer.contains(s"$t=imgv-layer.desktop;imgv.desktop;"))
    )
    assertEquals(MimeApps.updated(layer, "imgv-layer.desktop"), layer)
  }

  test("config and MIME writes create and replace only the requested files") {
    val root = Files.createTempDirectory("imgv-settings")
    val config = root.resolve("imgv/config.ini")
    val mime = root.resolve("mimeapps.list")
    try {
      Settings.write(config, Settings().encode)
      Settings.write(config, Settings(filename = false).encode)
      assert(
        !Settings.parse(new String(Files.readAllBytes(config), UTF_8)).filename
      )
      Settings.setDefault(false, mime)
      Settings.setDefault(true, mime)
      val result = new String(Files.readAllBytes(mime), UTF_8)
      assert(result.startsWith("[Default Applications]\n"))
      assert(result.contains("image/jpeg=imgv-layer.desktop;imgv.desktop;"))
      val link = root.resolve("managed")
      Files.createSymbolicLink(link, mime)
      try intercept[java.io.IOException](Settings.setDefault(false, link))
      finally Files.delete(link)
      assertEquals(new String(Files.readAllBytes(mime), UTF_8), result)
    } finally
      List(config, config.getParent, mime, root).foreach(Files.deleteIfExists)
  }

  test(
    "styles reserve shadow space outside normal window geometry and border inside"
  ) {
    val v = new View
    val style = Style(border = 3, shadow = 18)
    v.configure(400, 300, false, style)
    assertEquals(v.window, Box(21, 21, 394, 294))
    v.configure(800, 600, true, style)
    v.move(Point(2000, 2000))
    val frame = v.window.expand(3)
    assertEquals(frame.right, 800.0)
    assertEquals(frame.bottom, 600.0)
  }
}
