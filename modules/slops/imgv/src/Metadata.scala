package imgv

import imgv.bindings.Magick.*
import scala.scalanative.unsafe.*

final case class Metadata(
    format: String = "",
    depth: Int = 0,
    alpha: Option[Boolean] = None,
    exif: List[(String, String)] = Nil,
)

object Metadata {
  private val fields = List(
    "DateTimeOriginal" -> "Taken",
    "Make" -> "Camera make",
    "Model" -> "Camera model",
    "LensModel" -> "Lens",
    "ExposureTime" -> "Exposure",
    "FNumber" -> "Aperture",
    "PhotographicSensitivity" -> "ISO",
    "ISOSpeedRatings" -> "ISO",
    "FocalLength" -> "Focal length",
    "FocalLengthIn35mmFilm" -> "35 mm equivalent",
    "ExposureBiasValue" -> "Exposure bias",
    "Orientation" -> "Orientation",
    "Artist" -> "Artist",
    "Copyright" -> "Copyright",
    "Software" -> "Software",
    "ImageDescription" -> "Description",
  )

  private def decimal(raw: String): String = raw.split("/") match {
    case Array(n, d) =>
      (for {
        a <- n.toDoubleOption
        b <- d.toDoubleOption if b != 0
      } yield ((a / b * 100).round / 100.0).toString.stripSuffix(".0"))
        .getOrElse(raw)
    case _ => raw
  }

  private def format(key: String, raw: String): String = key match {
    case "ExposureTime" => s"$raw s"
    case "FNumber" => s"ƒ/${decimal(raw)}"
    case "FocalLength" | "FocalLengthIn35mmFilm" => s"${decimal(raw)} mm"
    case "ExposureBiasValue" => s"${decimal(raw)} EV"
    case _ => raw
  }

  /** Call on the first frame before auto-orientation and sRGB conversion. */
  def read(wand: Wand)(using Zone): Metadata = {
    def string(p: CString): String =
      if (p == null) ""
      else
        try fromCString(p).trim.take(2048)
        finally MagickRelinquishMemory(p)
    val exif = fields
      .flatMap { (key, name) =>
        val value =
          string(MagickGetImageProperty(wand, toCString(s"exif:$key")))
        Option.when(value.nonEmpty)(name -> format(key, value))
      }
      .distinctBy(_._1)
    Metadata(
      string(MagickGetImageFormat(wand)),
      MagickGetImageDepth(wand).toInt,
      Some(MagickGetImageAlphaChannel(wand) != 0),
      exif,
    )
  }
}
