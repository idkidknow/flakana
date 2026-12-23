package imgv

import imgv.bindings.Magick.*
import java.nio.file.Files
import java.util.Base64

class PictureSuite extends munit.FunSuite {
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
}
