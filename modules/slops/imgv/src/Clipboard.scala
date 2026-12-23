package imgv

import cats.effect.IO
import cats.effect.std.Supervisor
import imgv.bindings.Png.*
import java.io.IOException
import scala.scalanative.unsafe.*
import scala.scalanative.libc.string.memset

private[imgv] final class ClipboardImage(viewer: Viewer, photo: Picture) {
  // The encoder shares the decoded pixels, which must stay immutable.
  private val frame = photo.frames(viewer.playback.frame)
  private val w = photo.width
  private val h = photo.height
  private val turns = viewer.view.rotation
  private val mirror = viewer.view.mirror
  private val brightness = viewer.brightness
  private val contrast = viewer.contrast
  private val width = if (turns % 2 == 0) w else h
  private val height = if (turns % 2 == 0) h else w

  // Match the renderer's transforms with straight alpha for PNG.
  private def rgba: Array[Byte] = {
    val src = frame.rgba
    if (turns == 0 && !mirror && brightness == 0 && contrast == 0) return src
    val tone = Array.tabulate[Byte](256) { n =>
      val value =
        (n - 127.5) * (1 + contrast / 100.0) + 127.5 + brightness * 2.55
      clamp(value, 0, 255).round.toByte
    }
    val dst = new Array[Byte](src.length)
    var y = 0
    while (y < h) {
      var x = 0
      while (x < w) {
        val u = turns match {
          case 1 => h - 1 - y
          case 2 => w - 1 - x
          case 3 => y
          case _ => x
        }
        val v = turns match {
          case 1 => x
          case 2 => h - 1 - y
          case 3 => w - 1 - x
          case _ => y
        }
        val from = 4 * (y * w + x)
        val to = 4 * (v * width + (if (mirror) width - 1 - u else u))
        dst(to) = tone(src(from) & 255)
        dst(to + 1) = tone(src(from + 1) & 255)
        dst(to + 2) = tone(src(from + 2) & 255)
        dst(to + 3) = src(from + 3)
        x += 1
      }
      y += 1
    }
    dst
  }

  def png(): Array[Byte] = {
    val pixels = rgba
    val image = stackalloc[Image]()
    memset(image.asInstanceOf[Ptr[Byte]], 0, sizeof[Image])
    image._2 = 1 // PNG_IMAGE_VERSION
    image._3 = width
    image._4 = height
    image._5 = 3 // PNG_FORMAT_RGBA
    image._6 = 2 // PNG_IMAGE_FLAG_FAST
    val size = stackalloc[CSize]()
    def write(buffer: Ptr[Byte]): Unit =
      if (
        png_image_write_to_memory(
          image,
          buffer,
          size,
          0,
          pixels.at(0),
          0,
          null,
        ) == 0
      )
        throw new IOException(fromCString(image._9.at(0)))
    try {
      write(null)
      if ((!size).toLong > Int.MaxValue) throw new IOException("PNG too large")
      val bytes = new Array[Byte]((!size).toInt)
      write(bytes.at(0))
      bytes
    } finally png_image_free(image)
  }

  def copy(): Unit = {
    val data = png()
    val process = new ProcessBuilder("wl-copy", "--type", "image/png")
      .redirectError(ProcessBuilder.Redirect.INHERIT)
      .start()
    try {
      val stream = process.getOutputStream
      try stream.write(data)
      finally stream.close()
      if (process.waitFor() != 0) throw new IOException("wl-copy failed")
    } finally if (process.isAlive) process.destroy()
  }
}

private final class Clipboard(supervisor: Supervisor[IO]) {
  // Concurrent writes could let an older copy overwrite a newer one.
  private var running = Option.empty[IO[Either[Throwable, Unit]]]

  def waitForInput(viewer: Viewer, input: IO[Unit]): IO[Unit] = IO.defer {
    running match {
      case None =>
        viewer.takeCopy() match {
          case None => input
          case Some(image) =>
            supervisor.supervise(IO.blocking(image.copy()).attempt).flatMap {
              job =>
                running = Some(job.joinWithNever)
                waitForInput(viewer, input)
            }
        }
      case Some(done) =>
        IO.race(done, input).flatMap {
          case Right(_) => IO.unit
          case Left(result) =>
            IO {
              running = None
              viewer.copyResult(result)
            }
        }
    }
  }
}
