package imgv

import scala.scalanative.unsafe.*
import imgv.bindings.Cairo.*

/** The premultiplied ARGB pixels are valid only during the upload callback. */
object Overlay {
  private[imgv] def spinner(angle: Double, ratio: Double, overImage: Boolean)(
      upload: (Int, Int, Ptr[Byte]) => Unit
  ): Unit = {
    val n = (40 * ratio).round.toInt
    val surface = cairo_image_surface_create(0, n, n)
    val ctx = cairo_create(surface)
    try {
      cairo_scale(ctx, n / 40.0, n / 40.0)
      if (overImage) {
        cairo_set_source_rgba(ctx, 0.08, 0.09, 0.12, 0.78)
        cairo_arc(ctx, 20, 20, 20, 0, 2 * math.Pi)
        cairo_fill(ctx)
      }
      cairo_set_line_width(ctx, 3)
      cairo_set_line_cap(ctx, 1)
      cairo_set_source_rgba(ctx, 0.72, 0.82, 0.86, 0.16)
      cairo_arc(ctx, 20, 20, 15, 0, 2 * math.Pi)
      cairo_stroke(ctx)
      cairo_set_source_rgb(ctx, 0.525, 0.894, 0.824)
      cairo_arc(ctx, 20, 20, 15, angle, angle + 2.2)
      cairo_stroke(ctx)
      cairo_surface_flush(surface)
      upload(n, n, cairo_image_surface_get_data(surface))
    } finally {
      cairo_destroy(ctx)
      cairo_surface_destroy(surface)
    }
  }

  def caption(text: String, maxWidth: Double, ratio: Double)(
      upload: (Int, Int, Ptr[Byte]) => Unit
  ): Box = Zone {
    import bindings.Pango.*
    import bindings.Glib.g_object_unref
    val context =
      pango_font_map_create_context(pango_cairo_font_map_get_default())
    val layout = pango_layout_new(context)
    val font = pango_font_description_from_string(c"Sans Medium")
    try {
      val unit = ratio * 1024 // PANGO_SCALE
      pango_font_description_set_absolute_size(font, 14 * unit)
      pango_layout_set_font_description(layout, font)
      pango_layout_set_single_paragraph_mode(layout, 1)
      pango_layout_set_text(layout, toCString(text), -1)
      pango_layout_set_width(layout, ((maxWidth - 30) * unit).toInt.max(1))
      pango_layout_set_ellipsize(layout, 2) // PANGO_ELLIPSIZE_MIDDLE
      val width = stackalloc[Int]()
      val height = stackalloc[Int]()
      pango_layout_get_pixel_size(layout, width, height)
      val x = (15 * ratio).round.toInt
      val y = (7 * ratio).round.toInt
      val w = !width + 2 * x
      val h = !height + 2 * y
      val surface = cairo_image_surface_create(0, w, h)
      val ctx = cairo_create(surface)
      try {
        val r = w.min(h) / 2.0
        val half = math.Pi / 2
        cairo_arc(ctx, w - r, h / 2.0, r, -half, half)
        cairo_arc(ctx, r, h / 2.0, r, half, 3 * half)
        cairo_set_source_rgba(ctx, 0.08, 0.09, 0.12, 0.84)
        cairo_fill(ctx)
        cairo_move_to(ctx, x, y)
        cairo_set_source_rgb(ctx, 0.96, 0.97, 0.99)
        pango_cairo_show_layout(ctx, layout)
        cairo_surface_flush(surface)
        upload(w, h, cairo_image_surface_get_data(surface))
        Box(0, 0, w / ratio, h / ratio)
      } finally {
        cairo_destroy(ctx)
        cairo_surface_destroy(surface)
      }
    } finally {
      pango_font_description_free(font)
      g_object_unref(layout)
      g_object_unref(context)
    }
  }

  def paint(panel: Panel, mouse: Point, time: Playback, ratio: Double)(
      upload: (Int, Int, Ptr[Byte]) => Unit
  ): Box = Zone {
    val area = panel.box
    val w = (area.w * ratio).round.toInt.max(1)
    val h = (area.h * ratio).round.toInt.max(1)
    val sx = w / area.w
    val sy = h / area.h
    val surface = cairo_image_surface_create(0, w, h)
    val ctx = cairo_create(surface)
    val ext = stackalloc[Double](6)
    def color(rgb: Int): Unit =
      cairo_set_source_rgb(
        ctx,
        (rgb >> 16) / 255.0,
        ((rgb >> 8) & 255) / 255.0,
        (rgb & 255) / 255.0,
      )
    def rect(
        x: Double,
        y: Double,
        width: Double,
        height: Double,
        r: Double,
        rgb: Int,
    ): Unit = {
      color(rgb)
      cairo_new_path(ctx)
      if (r <= 0) cairo_rectangle(ctx, x, y, width, height)
      else {
        val half = math.Pi / 2
        cairo_arc(ctx, x + width - r, y + r, r, -half, 0)
        cairo_arc(ctx, x + width - r, y + height - r, r, 0, half)
        cairo_arc(ctx, x + r, y + height - r, r, half, math.Pi)
        cairo_arc(ctx, x + r, y + r, r, math.Pi, 3 * half)
      }
      cairo_fill(ctx)
    }
    try {
      cairo_scale(ctx, sx, sy)
      rect(0, 0, area.w, area.h, 10, 0x59606c)
      rect(1, 1, area.w - 2, area.h - 2, 9, 0x21252d)
      cairo_select_font_face(ctx, c"sans-serif", 0, 0)
      panel.buttons.foreach { b =>
        val box = b.box
        val hover = box.contains(mouse)
        val p = box.origin - area.origin
        if (hover || b.active)
          rect(
            p.x + 2,
            p.y + 2,
            box.w - 4,
            box.h - 4,
            6,
            if (hover) 0x424a59 else 0x283d40,
          )
        val text = toCString(b.text)
        val size = (box.h * 0.52).min(if (b.text.length == 1) 19 else 14)
        cairo_set_font_size(ctx, size)
        cairo_text_extents(ctx, text, ext)
        if (ext(2) > box.w - 6) {
          cairo_set_font_size(ctx, size * (box.w - 6).max(1) / ext(2))
          cairo_text_extents(ctx, text, ext)
        }
        val center = box.center - area.origin
        color(if (b.active) 0x86e4d2 else 0xf3f5fa)
        cairo_move_to(
          ctx,
          ((center.x - ext(0) - ext(2) / 2) * sx).round / sx,
          ((center.y - ext(1) - ext(3) / 2) * sy).round / sy,
        )
        cairo_show_text(ctx, text)
      }
      panel.seek.foreach { track =>
        val x = track.x - area.x
        val y = track.center.y - area.y
        val played = track.w * time.frame / (time.count - 1)
        rect(x, y - 2, track.w, 4, 2, 0x555d6c)
        rect(x, y - 2, played, 4, 0, 0x86e4d2)
        rect(x + played - 5, y - 5, 10, 10, 5, 0x86e4d2)
      }
      cairo_surface_flush(surface)
      upload(w, h, cairo_image_surface_get_data(surface))
      // Map each Cairo pixel onto exactly one buffer pixel, even when the
      // pointer position or output scale is fractional.
      Box(
        (area.x * ratio).round / ratio,
        (area.y * ratio).round / ratio,
        w / ratio,
        h / ratio,
      )
    } finally {
      cairo_destroy(ctx)
      cairo_surface_destroy(surface)
    }
  }
}
