package imgv.bindings

import scala.scalanative.unsafe.*

@extern
@link("pangocairo-1.0")
@link("pango-1.0")
private[imgv] object Pango {
  type Handle = Ptr[Byte]
  def pango_cairo_font_map_get_default(): Handle = extern
  def pango_font_map_create_context(map: Handle): Handle = extern
  def pango_layout_new(context: Handle): Handle = extern
  def pango_font_description_from_string(name: CString): Handle = extern
  def pango_font_description_set_absolute_size(
      font: Handle,
      size: Double,
  ): Unit = extern
  def pango_font_description_free(font: Handle): Unit = extern
  def pango_layout_set_font_description(layout: Handle, font: Handle): Unit =
    extern
  def pango_layout_set_single_paragraph_mode(
      layout: Handle,
      enabled: Int,
  ): Unit = extern
  def pango_layout_set_text(layout: Handle, text: CString, bytes: Int): Unit =
    extern
  def pango_layout_set_wrap(layout: Handle, mode: Int): Unit = extern
  def pango_layout_set_width(layout: Handle, width: Int): Unit = extern
  def pango_layout_set_ellipsize(layout: Handle, mode: Int): Unit = extern
  def pango_layout_get_pixel_size(
      layout: Handle,
      w: Ptr[Int],
      h: Ptr[Int],
  ): Unit = extern
  def pango_cairo_show_layout(context: Handle, layout: Handle): Unit = extern
}
