package imgv

import cats.effect.IO
import imgv.bindings.Glib.*
import scala.scalanative.unsafe.*
import Palette.*

private object Details {
  def fields(photo: Picture): List[(String, List[(String, String)])] = {
    val file = photo.file
    val metadata = photo.metadata
    val properties = List.newBuilder[(String, String)]
    properties += "Path" -> file.getAbsolutePath
    def owned(key: String, value: CString): Unit =
      if (value != null) try properties += key -> fromCString(value)
      finally g_free(value)
    if (file.isFile) {
      owned("Size", g_format_size_full(file.length(), 3))
      val time = g_date_time_new_from_unix_local(file.lastModified() / 1000)
      if (time != null)
        try
          owned("Modified", g_date_time_format(time, c"%Y-%m-%d  %H:%M:%S %Z"))
        finally g_date_time_unref(time)
    }
    val image = List.newBuilder[(String, String)]
    image += "Dimensions" -> s"${photo.width} × ${photo.height} px"
    image += "Format" -> metadata.format
    if (metadata.depth > 0)
      image += "Bit depth" -> s"${metadata.depth} bits/channel"
    metadata.alpha.foreach(a =>
      image += "Alpha channel" -> (if (a) "Yes" else "No")
    )
    if (photo.frames.size > 1) {
      image += "Frames" -> photo.frames.size.toString
      val seconds = photo.frames.map(_.delay.toLong).sum / 1000.0
      image += "Duration" -> s"$seconds s per loop"
    }
    List(
      "File" -> properties.result(),
      "Image" -> image.result(),
      "EXIF" -> metadata.exif,
    )
  }
}

private final class Details(v: Viewer, photo: Picture)
    extends DialogPanel(v, "Image details", 580, 646) {
  private val fields = Details.fields(photo)

  private def copy(label: String, value: String): IO[Unit] = attempt(
    IO.blocking {
      val process = new ProcessBuilder("wl-copy", "--", value).start()
      if (process.waitFor() != 0) message("Clipboard unavailable", true)
      else message(label + " copied")
    }
  )

  protected def body(c: Canvas): Unit = {
    scrollable(c, Box(1, 64, width - 2, footer - 64)) { top =>
      val preview = Box(24, top + 20, 78, 66)
      c.rect(preview, card, 8)
      c.thumbnail(preview.expand(-4), photo)
      c.label(
        Box(120, top + 24, width - 146, 30),
        photo.file.getName,
        text,
        17,
        true,
      )
      c.label(
        Box(120, top + 54, width - 146, 25),
        s"${photo.metadata.format}   ·   ${viewer.dimensions} px",
        muted,
      )
      var y = top + 100
      fields.foreach { (name, section) =>
        c.label(Box(24, y, width - 48, 42), name, accent, 15, true)
        y += 42
        if (section.isEmpty) {
          c.label(Box(24, y, width - 48, 32), "No EXIF fields available", muted)
          y += 32
        }
        section.foreach { (key, value) =>
          val row = Box(19, y, width - 38, 36)
          if (hot(row)) c.rect(row, card, 6)
          c.label(Box(26, y, 148, 36), key, muted, 13)
          val h = c.label(Box(182, y + 8, width - 214, 0), value)
          val full = row.copy(h = (h + 16).max(36))
          hit(name + key, full)(copy(key, value))
          y += full.h
          c.rect(Box(25, y, width - 50, 1), card)
        }
      }
      y - top + 22
    }
    status(c, Box(24, footer + 16, width - 168, 40), "Click a value to copy")
    done(c)
  }
}
