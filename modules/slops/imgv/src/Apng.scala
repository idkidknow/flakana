package imgv

import imgv.bindings.Png.*
import java.io.{File, IOException}
import scala.scalanative.libc.stdio.FILE
import scala.scalanative.unsafe.*

private object Apng {

  def read(file: File, handle: Ptr[FILE])(using Zone): Option[Picture] = {
    val png = stackalloc[Handle]()
    val info = stackalloc[Handle]()
    !png = png_create_read_struct(png_get_libpng_ver(null), null, null, null)
    if (!png == null) throw new IOException("cannot initialize libpng")
    !info = png_create_info_struct(!png)
    try {
      if (!info == null) throw new IOException("cannot allocate PNG info")
      if (imgv_png_info(!png, !info, handle) == 0) return None
      val count = png_get_num_frames(!png, !info)
      // Preserve MagickWand's orientation handling for ordinary PNGs.
      Option.when(count > 1)(decode(file, !png, !info, count))
    } finally png_destroy_read_struct(png, info, null)
  }

  /** libpng supplies the changed rectangle of each frame. Save a full canvas
   *  before applying disposal so random seeks need no replay.
   */
  private def decode(file: File, png: Handle, info: Handle, count: Int)(using
      Zone
  ): Picture = {
    val width = png_get_image_width(png, info)
    val height = png_get_image_height(png, info)
    val depth = png_get_bit_depth(png, info).toInt
    val hidden = png_get_first_frame_is_hidden(png, info).toInt
    if (
      width <= 0 || height <= 0 || width.toLong * height > Int.MaxValue / 4 ||
      imgv_png_rgba(png, info) == 0 || png_get_rowbytes(
        png,
        info,
      ).toLong != 4 * width
    )
      throw new IOException("invalid APNG dimensions or pixel format")

    val pixels = new Array[Byte](width * height * 4)
    val rows = alloc[Ptr[Byte]](height)
    for (y <- 0 until height) rows(y) = pixels.at(4 * width * y)
    var canvas = new Array[Byte](pixels.length)
    val frames = Vector.newBuilder[Frame]
    for (i <- 0 until count) {
      if (imgv_png_frame_head(png, info) == 0)
        throw new IOException(s"invalid APNG frame header $i")
      val w = png_get_next_frame_width(png, info)
      val h = png_get_next_frame_height(png, info)
      val x = png_get_next_frame_x_offset(png, info)
      val y = png_get_next_frame_y_offset(png, info)
      if (
        i >= hidden && (w <= 0 || h <= 0 || x < 0 || y < 0 ||
          w > width || h > height || x > width - w || y > height - h)
      )
        throw new IOException(s"invalid APNG frame bounds $i")
      if (imgv_png_image(png, rows) == 0)
        throw new IOException(s"invalid APNG frame $i")

      if (i >= hidden) {
        val start = (y * width + x) * 4
        val next = canvas.clone()
        val blend = png_get_next_frame_blend_op(png, info).toInt != 0
        for (line <- 0 until h) {
          val row = line * width * 4
          if (blend) over(pixels, row, next, start + row, w)
          else System.arraycopy(pixels, row, next, start + row, 4 * w)
        }
        val num = png_get_next_frame_delay_num(png, info).toInt
        val den = png_get_next_frame_delay_den(png, info).toInt
        val ms = num * 1000 / (if (den == 0) 100 else den)
        frames += Frame(next, ms.max(10))
        png_get_next_frame_dispose_op(png, info).toInt match {
          case 2 => () // restore previous
          case 1 => // clear the updated rectangle
            canvas = next.clone()
            for (line <- 0 until h) {
              val offset = start + line * width * 4
              java.util.Arrays.fill(canvas, offset, offset + w * 4, 0.toByte)
            }
          case _ => canvas = next
        }
      }
    }
    Picture(file, width, height, frames.result(), Metadata("APNG", depth))
  }

  private def over(
      src: Array[Byte],
      from: Int,
      dst: Array[Byte],
      to: Int,
      width: Int,
  ): Unit = {
    var p = 0
    while (p < width * 4) {
      val s = from + p
      val d = to + p
      val alpha = src(s + 3) & 255
      val a = alpha * 255
      val b = (dst(d + 3) & 255) * (255 - alpha)
      val sum = a + b
      if (sum > 0) {
        var c = 0
        while (c < 3) {
          val color = (src(s + c) & 255) * a + (dst(d + c) & 255) * b
          dst(d + c) = ((color + sum / 2) / sum).toByte
          c += 1
        }
        dst(d + 3) = ((sum + 127) / 255).toByte
      }
      p += 4
    }
  }
}
