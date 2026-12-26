package waike.desktop.bus

final case class Pixmap(width: Int, height: Int, argb: Array[Int]) extends waike.graphics.Bitmap

object Pixmap {

  /** The last row can omit padding. Copy only a bounded thumbnail while the message is borrowed. */
  def notification(
      w: Int,
      h: Int,
      stride: Int,
      alpha: Boolean,
      bits: Int,
      channels: Int,
      length: Long,
  )(byte: Int => Int): Option[Pixmap] = {
    val row = w.toLong * channels
    Option.when(
      w > 0 && h > 0 && w <= 8192 && h <= 8192 &&
        bits == 8 && channels == (if (alpha) 4 else 3) &&
        stride >= row && length <= 32L * 1024 * 1024 &&
        length >= (h - 1L) * stride + row && length <= h.toLong * stride
    ) {
      val scale = 480d / w.max(h).max(480)
      val width = (w * scale).round.toInt.max(1)
      val height = (h * scale).round.toInt.max(1)
      val pixels = Array.tabulate(width * height) { i =>
        val x = (i % width) * w / width
        val y = (i / width) * h / height
        val offset = y * stride + x * channels
        val a = if (alpha) byte(offset + 3) else 255
        (a << 24) | (byte(offset) << 16) | (byte(offset + 1) << 8) | byte(offset + 2)
      }
      Pixmap(width, height, pixels)
    }
  }
}
