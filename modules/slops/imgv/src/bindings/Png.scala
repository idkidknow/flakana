package imgv.bindings

import scala.scalanative.libc.stdio.FILE
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

@extern
@link("png")
private[imgv] object Png {
  type Handle = Ptr[Byte]

  def png_get_libpng_ver(png: Handle): CString = extern
  def png_create_read_struct(
      version: CString,
      data: Handle,
      error: Handle,
      warn: Handle,
  ): Handle = extern
  def png_create_info_struct(png: Handle): Handle = extern
  def png_destroy_read_struct(
      png: Ptr[Handle],
      info: Ptr[Handle],
      end: Ptr[Handle],
  ): Unit = extern
  def png_get_num_frames(png: Handle, info: Handle): Int = extern
  def png_get_first_frame_is_hidden(png: Handle, info: Handle): UByte = extern
  def png_get_image_width(png: Handle, info: Handle): Int = extern
  def png_get_image_height(png: Handle, info: Handle): Int = extern
  def png_get_rowbytes(png: Handle, info: Handle): CSize = extern
  def png_get_next_frame_width(png: Handle, info: Handle): Int = extern
  def png_get_next_frame_height(png: Handle, info: Handle): Int = extern
  def png_get_next_frame_x_offset(png: Handle, info: Handle): Int = extern
  def png_get_next_frame_y_offset(png: Handle, info: Handle): Int = extern
  def png_get_next_frame_delay_num(png: Handle, info: Handle): UShort = extern
  def png_get_next_frame_delay_den(png: Handle, info: Handle): UShort = extern
  def png_get_next_frame_dispose_op(png: Handle, info: Handle): UByte = extern
  def png_get_next_frame_blend_op(png: Handle, info: Handle): UByte = extern

  @blocking def imgv_png_info(png: Handle, info: Handle, file: Ptr[FILE]): Int =
    extern
  @blocking def imgv_png_rgba(png: Handle, info: Handle): Int = extern
  @blocking def imgv_png_frame_head(png: Handle, info: Handle): Int = extern
  @blocking def imgv_png_image(png: Handle, rows: Ptr[Ptr[Byte]]): Int = extern
}
