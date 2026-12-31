package waike.graphics

import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*
import waike.bindings.Skia.*

/** Owned by the Wayland capture service. Never cache window pixels with icons or wallpapers. */
private[waike] final class WindowImage private (
    private[graphics] val handle: Handle,
    val aspect: Float,
) {
  def close(): Unit = sk_image_unref(handle)
}

private[waike] object WindowImage {
  def thumbnailSize(w: Int, h: Int, maxHeight: Int): (Int, Int) = {
    val scale = (640.0 / w).min(maxHeight.min(384).max(1).toDouble / h).min(1.0)
    ((w * scale).round.toInt.max(1), (h * scale).round.toInt.max(1))
  }

  // Read straight from the completed wl_shm buffer. Only the reduced image outlives the frame.
  def copy(pixels: Ptr[Byte], w: Int, h: Int, opaque: Boolean, maxHeight: Int): WindowImage = {
    val (width, height) = thumbnailSize(w, h, maxHeight)
    val info = stackalloc[ImageInfo]()
    info._1 = null
    info._2 = w
    info._3 = h
    info._4 = 6 // BGRA8888
    info._5 = if (opaque) 1 else 2
    val src = checked("capture source", sk_pixmap_new_with_params(info, pixels, (4 * w).toUSize))
    try {
      val surface = checked("thumbnail", Raster.surface(width, height))
      try {
        val dst = checked("capture destination", sk_pixmap_new())
        try {
          val options = stackalloc[Sampling]()
          ImageFile.linearSampling(options)
          require(sk_surface_peek_pixels(surface, dst) && sk_pixmap_scale_pixels(src, dst, options))
          val image = checked("window image", sk_surface_new_image_snapshot(surface))
          new WindowImage(image, w.toFloat / h)
        } finally sk_pixmap_destructor(dst)
      } finally sk_surface_unref(surface)
    } finally sk_pixmap_destructor(src)
  }
}
