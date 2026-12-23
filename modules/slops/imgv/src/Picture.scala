package imgv

import cats.effect.{IO, Resource}
import java.io.{File, IOException}
import scala.scalanative.libc.stdio
import scala.scalanative.unsafe.*
import imgv.bindings.Magick.*

final case class Frame(rgba: Array[Byte], delay: Int)
final case class Picture(
    file: File,
    width: Int,
    height: Int,
    frames: Vector[Frame],
)

object Picture {
  val library = Resource.make(IO.blocking(MagickWandGenesis()))(_ =>
    IO.blocking(MagickWandTerminus())
  )

  private def check(wand: Wand, ok: Boolean): Unit = if (!ok) {
    val reason = MagickGetException(wand, stackalloc[Int]())
    if (reason == null) throw new IOException("image decoding failed")
    try throw new IOException(fromCString(reason))
    finally MagickRelinquishMemory(reason)
  }

  def load(file: File): Picture = Zone {
    // Pass a real stream so names containing brackets or colons stay literal.
    val handle = stdio.fopen(toCString(file.getPath), c"rb")
    if (handle == null) throw new IOException("cannot open file")
    try {
      val ext = file.getName
        .substring(file.getName.lastIndexOf('.') + 1)
        .toLowerCase(java.util.Locale.ROOT)
      val animation =
        if (ext == "png" || ext == "apng") Apng.read(file, handle) else None
      animation.getOrElse {
        stdio.rewind(handle)
        decode(file, handle, ext)
      }
    } finally stdio.fclose(handle)
  }

  private def decode(file: File, handle: Ptr[stdio.FILE], ext: String)(using
      Zone
  ): Picture = {
    val input = NewMagickWand()
    if (input == null) throw new IOException("cannot initialize MagickWand")
    var wand = input
    try {
      // These formats cannot reliably be identified by signature alone.
      if (ext == "ico" || ext == "cur" || ext == "tga")
        check(input, MagickSetFilename(input, toCString(s"image.$ext")) != 0)
      check(input, MagickReadImageFile(input, handle) != 0)
      val count = MagickGetNumberImages(input).toInt
      check(input, count > 0)
      if (count > 1) {
        val merged = MagickCoalesceImages(input)
        check(input, merged != null)
        wand = merged
        DestroyMagickWand(input)
      }
      MagickResetIterator(wand)
      var width = 0
      var height = 0
      val frames = Vector.tabulate(count) { i =>
        check(wand, MagickNextImage(wand) != 0)
        check(wand, MagickAutoOrientImage(wand) != 0)
        check(
          wand,
          MagickTransformImageColorspace(wand, 23) != 0,
        ) // sRGBColorspace
        val w = MagickGetImageWidth(wand)
        val h = MagickGetImageHeight(wand)
        if (i == 0) {
          width = w.toInt
          height = h.toInt
        }
        if (
          width <= 0 || height <= 0 || width.toLong * height > Int.MaxValue / 4 ||
          w.toLong != width || h.toLong != height
        )
          throw new IOException("invalid or inconsistent frame dimensions")
        val pixels = new Array[Byte](width * height * 4)
        val charPixel = 1
        check(
          wand,
          MagickExportImagePixels(
            wand,
            0.toSize,
            0.toSize,
            w,
            h,
            c"RGBA",
            charPixel,
            pixels.at(0),
          ) != 0,
        )
        val delay = MagickGetImageDelay(wand).toLong
        val hz = MagickGetImageTicksPerSecond(wand).toLong.max(1)
        Frame(
          pixels,
          if (delay == 0) 100
          else (delay * 1000 / hz).max(10).min(Int.MaxValue).toInt,
        )
      }
      Picture(file, width, height, frames)
    } finally DestroyMagickWand(wand)
  }
}

final class Album private (
    files: Vector[File],
    private var current: Int,
    directory: Boolean,
) {
  def position: String = s"${current + 1}/${files.size}"

  /** Keep the last good image on a failed navigation. */
  def read(step: Int): Picture = {
    val attempts =
      if (step != 0) files.size - 1 else if (directory) files.size else 1
    var n = 0
    while (n < attempts) {
      val i = Math.floorMod(
        current + (if (step == 0) n else step * (n + 1)),
        files.size,
      )
      val file = files(i)
      try {
        val picture = Picture.load(file)
        current = i
        return picture
      } catch {
        case e: IOException =>
          System.err.println(s"imgv: $file: ${e.getMessage}")
      }
      n += 1
    }
    throw new IOException(
      if (step == 0) "no readable image" else "no other readable images"
    )
  }

  def hasNeighbors: Boolean = files.size > 1
}

object Album {
  private val extensions =
    "png apng jpg jpeg jpe jfif gif webp bmp dib tif tiff avif heif heic jxl jp2 j2k jpf jpx svg svgz ico cur tga ppm pgm pbm pam pnm pfm qoi pcx dds xbm xpm hdr exr mng jng psd xcf dng cr2 nef arw raf orf rw2"
      .split(" ")
      .toSet

  def open(path: String): Album = {
    val file = new File(path).getAbsoluteFile
    val directory = file.isDirectory
    if (!directory && !file.isFile)
      throw new IOException(s"$file: no such image")
    val parent = if (directory) file else file.getParentFile
    val entries = Option(parent.listFiles()).toVector.flatten.filter { entry =>
      val name = entry.getName
      val dot = name.lastIndexOf('.')
      dot >= 0 && extensions.contains(
        name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT)
      ) && entry.isFile
    }
    val files =
      (if (directory || entries.contains(file)) entries else entries :+ file)
        .sortBy(f => (f.getName.toLowerCase(java.util.Locale.ROOT), f.getName))
    if (files.isEmpty) throw new IOException(s"$path: no images found")
    new Album(files, if (directory) 0 else files.indexOf(file), directory)
  }
}
