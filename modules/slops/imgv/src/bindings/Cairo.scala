package imgv.bindings

import scala.scalanative.unsafe.*

@extern
@link("cairo")
private[imgv] object Cairo {
  type Handle = Ptr[Byte]
  def cairo_image_surface_create(format: Int, w: Int, h: Int): Handle = extern
  def cairo_image_surface_get_data(s: Handle): Ptr[Byte] = extern
  def cairo_surface_flush(s: Handle): Unit = extern
  def cairo_surface_destroy(s: Handle): Unit = extern
  def cairo_create(s: Handle): Handle = extern
  def cairo_destroy(c: Handle): Unit = extern
  def cairo_scale(c: Handle, sx: Double, sy: Double): Unit = extern
  def cairo_set_source_rgb(c: Handle, r: Double, g: Double, b: Double): Unit =
    extern
  def cairo_rectangle(
      c: Handle,
      x: Double,
      y: Double,
      w: Double,
      h: Double,
  ): Unit = extern
  def cairo_fill(c: Handle): Unit = extern
  def cairo_new_path(c: Handle): Unit = extern
  def cairo_move_to(c: Handle, x: Double, y: Double): Unit = extern
  def cairo_arc(
      c: Handle,
      x: Double,
      y: Double,
      r: Double,
      from: Double,
      to: Double,
  ): Unit = extern
  def cairo_select_font_face(
      c: Handle,
      name: CString,
      slant: Int,
      weight: Int,
  ): Unit = extern
  def cairo_set_font_size(c: Handle, size: Double): Unit = extern
  def cairo_text_extents(c: Handle, text: CString, extents: Ptr[Double]): Unit =
    extern
  def cairo_show_text(c: Handle, text: CString): Unit = extern
}
