package imgv

import scala.scalanative.unsafe.*
import imgv.bindings.Cairo.*
import imgv.bindings.Pango.*
import imgv.bindings.Glib.g_object_unref

private object Palette {
  val base = 0x17191e
  val card = 0x21252d
  val control = 0x303642
  val hover = 0x424a59
  val edge = 0x3a414e
  val text = 0xf3f5fa
  val muted = 0xabb4c4
  val accent = 0x86e4d2
  val selected = 0x283f42
  val ink = 0x102c29
  val error = 0xffa79e
}

private final class Canvas private (
    ctx: Ptr[Byte],
    layout: Ptr[Byte],
    regular: Ptr[Byte],
    medium: Ptr[Byte],
)(using Zone) {
  def rect(b: Box, rgb: Int, r: Double = 0, alpha: Double = 1): Unit = {
    if (b.w <= 0 || b.h <= 0) return
    cairo_set_source_rgba(
      ctx,
      (rgb >> 16) / 255.0,
      ((rgb >> 8) & 255) / 255.0,
      (rgb & 255) / 255.0,
      alpha,
    )
    cairo_new_path(ctx)
    val radius = r.min(b.w / 2).min(b.h / 2)
    if (radius <= 0) cairo_rectangle(ctx, b.x, b.y, b.w, b.h)
    else {
      val half = math.Pi / 2
      cairo_arc(ctx, b.right - radius, b.y + radius, radius, -half, 0)
      cairo_arc(ctx, b.right - radius, b.bottom - radius, radius, 0, half)
      cairo_arc(ctx, b.x + radius, b.bottom - radius, radius, half, math.Pi)
      cairo_arc(ctx, b.x + radius, b.y + radius, radius, math.Pi, 3 * half)
    }
    cairo_fill(ctx)
  }

  def clip(b: Box)(paint: => Unit): Unit = {
    cairo_save(ctx)
    cairo_rectangle(ctx, b.x, b.y, b.w, b.h)
    cairo_clip(ctx)
    try paint
    finally cairo_restore(ctx)
  }

  private val w = alloc[Int]()
  private val h = alloc[Int]()

  /** A zero-height text box wraps to its natural height. */
  def label(
      b: Box,
      value: String,
      rgb: Int = Palette.text,
      size: Int = 14,
      bold: Boolean = false,
      center: Boolean = false,
      end: Boolean = false,
  ): Int = {
    val font = if (bold) medium else regular
    pango_font_description_set_absolute_size(font, size * 1024.0)
    pango_layout_set_font_description(layout, font)
    pango_layout_set_single_paragraph_mode(layout, if (b.h > 0) 1 else 0)
    pango_layout_set_width(layout, (b.w * 1024).toInt.max(1))
    pango_layout_set_ellipsize(layout, if (b.h > 0) 2 else 0)
    pango_layout_set_text(layout, toCString(value), -1)
    pango_layout_get_pixel_size(layout, w, h)
    val x =
      if (end) b.right - !w else if (center) b.center.x - !w / 2.0 else b.x
    val y = if (b.h > 0) b.center.y - !h / 2.0 else b.y
    cairo_move_to(ctx, x.round.toDouble, y.round.toDouble)
    cairo_set_source_rgb(
      ctx,
      (rgb >> 16) / 255.0,
      ((rgb >> 8) & 255) / 255.0,
      (rgb & 255) / 255.0,
    )
    pango_cairo_show_layout(ctx, layout)
    !h
  }

  def thumbnail(b: Box, photo: Picture): Unit = {
    val scale = (b.w / photo.width).min(b.h / photo.height)
    val width = (photo.width * scale).round.toInt.max(1)
    val height = (photo.height * scale).round.toInt.max(1)
    val src = photo.frames.head.rgba
    val image = cairo_image_surface_create(0, width, height)
    try {
      val bytes = cairo_image_surface_get_data(image)
      var i = 0
      while (i < width * height) {
        val u = ((i % width + 0.5) / scale).toInt.min(photo.width - 1)
        val v = ((i / width + 0.5) / scale).toInt.min(photo.height - 1)
        val offset = (v * photo.width + u) * 4
        val a = src(offset + 3) & 255
        def channel(k: Int) = ((src(offset + k) & 255) * a / 255).toByte
        bytes(4 * i) = channel(2)
        bytes(4 * i + 1) = channel(1)
        bytes(4 * i + 2) = channel(0)
        bytes(4 * i + 3) = a.toByte
        i += 1
      }
      cairo_surface_mark_dirty(image)
      cairo_set_source_surface(
        ctx,
        image,
        (b.center.x - width / 2.0).round.toDouble,
        (b.center.y - height / 2.0).round.toDouble,
      )
      cairo_paint(ctx)
    } finally cairo_surface_destroy(image)
  }
}

private object Canvas {
  def paint(area: Box, ratio: Double)(
      draw: Canvas => Unit
  )(upload: (Int, Int, Ptr[Byte]) => Unit): Unit = Zone {
    val width = (area.w * ratio).round.toInt.max(1)
    val height = (area.h * ratio).round.toInt.max(1)
    val surface = cairo_image_surface_create(0, width, height)
    val ctx = cairo_create(surface)
    val context =
      pango_font_map_create_context(pango_cairo_font_map_get_default())
    val layout = pango_layout_new(context)
    val regular = pango_font_description_from_string(c"Sans")
    val medium = pango_font_description_from_string(c"Sans Semi-Bold")
    try {
      cairo_scale(ctx, width / area.w, height / area.h)
      pango_layout_set_wrap(layout, 2) // PANGO_WRAP_WORD_CHAR
      draw(new Canvas(ctx, layout, regular, medium))
      cairo_surface_flush(surface)
      upload(width, height, cairo_image_surface_get_data(surface))
    } finally {
      pango_font_description_free(regular)
      pango_font_description_free(medium)
      g_object_unref(layout)
      g_object_unref(context)
      cairo_destroy(ctx)
      cairo_surface_destroy(surface)
    }
  }
}
