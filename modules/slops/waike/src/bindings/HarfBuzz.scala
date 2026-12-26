package waike.bindings

import scala.scalanative.unsafe.*

@extern
@link("harfbuzz")
private[waike] object HarfBuzz {
  type Handle = Ptr[Byte]
  type Info = CStruct5[Int, Int, Int, Int, Int]
  type Position = CStruct5[Int, Int, Int, Int, Int]

  def hb_blob_create(data: Handle, size: Int, mode: Int, ctx: Handle, release: Handle): Handle =
    extern
  def hb_face_create_for_tables(
      read: CFuncPtr3[Handle, Int, Handle, Handle],
      ctx: Handle,
      release: Handle,
  ): Handle = extern
  def hb_face_destroy(face: Handle): Unit = extern
  def hb_font_create(face: Handle): Handle = extern
  def hb_font_destroy(font: Handle): Unit = extern
  def hb_font_set_scale(font: Handle, x: Int, y: Int): Unit = extern
  def hb_buffer_create(): Handle = extern
  def hb_buffer_destroy(buffer: Handle): Unit = extern
  def hb_buffer_reset(buffer: Handle): Unit = extern
  def hb_buffer_add_utf8(buffer: Handle, text: CString, length: Int, offset: Int, size: Int): Unit =
    extern
  def hb_buffer_guess_segment_properties(buffer: Handle): Unit = extern
  def hb_shape(font: Handle, buffer: Handle, features: Handle, length: Int): Unit = extern
  def hb_buffer_get_glyph_infos(buffer: Handle, length: Ptr[Int]): Ptr[Info] = extern
  def hb_buffer_get_glyph_positions(buffer: Handle, length: Ptr[Int]): Ptr[Position] = extern
}
