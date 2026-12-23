package imgv

import imgv.bindings.Magick.*
import java.nio.file.Files
import java.util.Base64

class PictureSuite extends munit.FunSuite {
  test(
    "rapid navigation wraps from the requested file without moving the displayed cursor"
  ) {
    val dir = Files.createTempDirectory("imgv-arrows")
    val files = List("a.ppm", "b.ppm", "c.ppm", "d.ppm").map(name =>
      Files.createFile(dir.resolve(name))
    )
    try {
      val album = Album.open(files.head.toString)
      val right = album.target(None, 1)
      val twice = album.target(right, 1)
      assertEquals(right.map(album.name), Some("b.ppm"))
      assertEquals(twice.map(album.name), Some("c.ppm"))
      assertEquals(album.target(right, -1), None)
      assertEquals(album.target(None, -1).map(album.name), Some("d.ppm"))
      assertEquals(album.position, "1/4")
    } finally (files :+ dir).foreach(Files.delete)
  }

  test(
    "a background read skips bad files and never commits to the original album"
  ) {
    val dir = Files.createTempDirectory("imgv-neighbors")
    val pixels = "P6\n1 1\n255\nRGB".getBytes
    val a = Files.write(dir.resolve("a.ppm"), pixels)
    val b = Files.createFile(dir.resolve("b.ppm"))
    val c = Files.write(dir.resolve("c.ppm"), pixels)
    MagickWandGenesis()
    try {
      val album = Album.open(a.toString)
      val (next, image) = album.neighbor(1, 1)
      assertEquals(image.file, c.toFile)
      assertEquals(next.position, "3/3")
      assertEquals(album.position, "1/3")
      intercept[java.io.IOException](album.neighbor(1, -1))
      assertEquals(album.position, "1/3")
    } finally {
      MagickWandTerminus()
      List(a, b, c, dir).foreach(Files.delete)
    }
  }

  test(
    "copy snapshots a full RGBA frame and applies display transforms before PNG encoding"
  ) {
    val file = Files.createTempFile("imgv-copy", ".png")
    MagickWandGenesis()
    try {
      val rgba = Array
        .tabulate(6)(i => Array[Byte](i.toByte, 80, -1, (50 + i * 40).toByte))
        .flatten
      val frames =
        Vector(Frame(new Array[Byte](rgba.length), 100), Frame(rgba, 100))
      val viewer = new Viewer(
        Album.open(file.toString),
        Picture(file.toFile, 2, 3, frames),
      )
      viewer.playback.seek(1)
      viewer.requestCopy()
      val original = viewer.takeCopy().get
      viewer.view.rotate(1)
      viewer.view.mirror = true
      viewer.view.zoom(2, viewer.view.window.center)
      viewer.brightness = 20
      viewer.requestCopy()
      val adjusted = viewer.takeCopy().get
      viewer.playback.seek(0)
      viewer.reset()
      Files.write(file, original.png())
      assertEquals(Picture.dimensions(file.toFile), Some(Size(2, 3)))
      val plain = Picture.load(file.toFile)
      assertEquals(plain.frames.head.rgba.toList, rgba.toList)
      Files.write(file, adjusted.png())
      val rotated = Picture.load(file.toFile)
      assertEquals((rotated.width, rotated.height), (3, 2))
      val pixels =
        rotated.frames.head.rgba.map(_ & 255).grouped(4).map(_.toList).toList
      assertEquals(
        pixels,
        List(0, 2, 4, 1, 3, 5).map(i => List(i + 51, 131, 255, 50 + i * 40)),
      )
    } finally {
      MagickWandTerminus()
      Files.delete(file)
    }
  }

  test("decode GIF colors and delays, traverse only images and wrap around") {
    val dir = Files.createTempDirectory("imgv-test")
    val gif = Base64.getDecoder.decode(
      "R0lGODlhAgABAPAAAP8AAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQACgAAACwAAAAAAgABAAACAgQKACH5BAAUAAAALAAAAAACAAEAgAAA/wAAAAICBAoAOw=="
    )
    val a = Files.write(dir.resolve("A[0].GIF"), gif)
    val b = Files.write(dir.resolve("b.gif"), gif)
    val text = Files.write(dir.resolve("ignored.txt"), gif)
    MagickWandGenesis()
    try {
      val album = Album.open(b.toString)
      val image = album.read(0)
      assertEquals(image.file, b.toFile)
      assertEquals(image.frames.map(_.delay), Vector(100, 200))
      assertEquals(
        image.frames.head.rgba.take(4).map(_ & 255).toList,
        List(255, 0, 0, 255),
      )
      assertEquals(
        image.frames.last.rgba.take(4).map(_ & 255).toList,
        List(0, 0, 255, 255),
      )
      assertEquals(album.read(1).file, a.toFile)
      assertEquals(album.read(-1).file, b.toFile)
      assertEquals(Album.open(dir.toString).read(0).file, a.toFile)
    } finally {
      MagickWandTerminus()
      List(a, b, text, dir).foreach(Files.delete)
    }
  }

  test(
    "APNG skips hidden cover and blends partial frames over the saved canvas"
  ) {
    val bytes = Base64.getDecoder.decode(
      "iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAYAAAD0In+KAAAACGFjVEwAAAACAAAAAPONk3AAAAALSURBVHicY2CAAgAACQAB+1K4qQAAABpmY1RMAAAAAAAAAAIAAAABAAAAAAAAAAAAAQAFAADydfFEAAAAEmZkQVQAAAABeJxj+M/A8B+EARH3A/3bclqgAAAAGmZjVEwAAAACAAAAAQAAAAEAAAABAAAAAAACAAUAAU2cMYIAAAARZmRBVAAAAAN4nGNg+M/QAAADggGAfMtw9QAAAABJRU5ErkJggg=="
    )
    val file = Files.write(Files.createTempFile("imgv", ".png"), bytes)
    MagickWandGenesis()
    try {
      val image = Picture.load(file.toFile)
      assertEquals(image.frames.map(_.delay), Vector(200, 400))
      assertEquals(
        image.frames.last.rgba.map(_ & 255).toList,
        List(255, 0, 0, 255, 127, 128, 0, 255),
      )
    } finally {
      MagickWandTerminus()
      Files.delete(file)
    }
  }
  test("EXIF metadata survives automatic rotation") {
    val bytes = Base64.getDecoder.decode(
      "/9j/4AAQSkZJRgABAQAAAQABAAD/4QBMRXhpZgAATU0AKgAAAAgAAwEPAAIAAAAIAAAAMgEQAAIAAAAKAAAAOgESAAMAAAABAAYAAAAAAABFeGFtcGxlAENhbWVyYSA0MgD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAACAAQDASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAT/xAAUEAEAAAAAAAAAAAAAAAAAAAAA/8QAFQEBAQAAAAAAAAAAAAAAAAAABQb/xAAUEQEAAAAAAAAAAAAAAAAAAAAA/9oADAMBAAIRAxEAPwC4Agk3/9k="
    )
    val file = Files.write(Files.createTempFile("imgv", ".jpg"), bytes)
    MagickWandGenesis()
    try {
      assertEquals(Picture.dimensions(file.toFile), Some(Size(2, 4)))
      val image = Picture.load(file.toFile)
      assertEquals((image.width, image.height), (2, 4))
      assertEquals(image.metadata.format, "JPEG")
      assertEquals(image.metadata.depth, 8)
      assertEquals(
        image.metadata.exif.toMap.get("Camera model"),
        Some("Camera 42"),
      )
      assertEquals(image.metadata.exif.toMap.get("Orientation"), Some("6"))
    } finally {
      MagickWandTerminus()
      Files.delete(file)
    }
  }
}
