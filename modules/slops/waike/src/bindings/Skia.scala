package waike.bindings

import scala.scalanative.unsafe.*

/** The C headers in mono/skia b2cfee47, built as libSkiaSharp.so.159. A canvas is borrowed from its
 *  surface. The other handles are owned unless the function name says get. Keep all of them behind
 *  the graphics API.
 */
@extern
@link("SkiaSharp")
private[waike] object Skia {
  type Handle = Ptr[Byte]
  type Framebuffer = CStruct3[Int, Int, Boolean]
  type ImageInfo = CStruct5[Handle, Int, Int, Int, Int]
  type PngOptions = CStruct5[Int, Int, Handle, Handle, Handle]
  type Run = CStruct4[Ptr[Short], Ptr[Float], Handle, Handle]
  type Sampling = CStruct6[Int, Boolean, Float, Float, Int, Int]

  def gr_glinterface_assemble_gles_interface(
      ctx: Handle,
      get: CFuncPtr2[Handle, CString, Handle],
  ): Handle = extern
  def gr_glinterface_validate(gl: Handle): Boolean = extern
  def gr_glinterface_unref(gl: Handle): Unit = extern
  @blocking def gr_direct_context_make_gl(gl: Handle): Handle = extern
  def gr_direct_context_reset_context(ctx: Handle, state: Int): Unit = extern
  def gr_direct_context_set_resource_cache_limit(ctx: Handle, bytes: CSize): Unit = extern
  @blocking def gr_direct_context_perform_deferred_cleanup(ctx: Handle, ms: Long): Unit = extern
  @blocking def gr_direct_context_purge_unlocked_resources(ctx: Handle, options: Int): Unit = extern
  @blocking def gr_direct_context_flush_and_submit(ctx: Handle, sync: Boolean): Unit = extern
  @blocking def gr_recording_context_unref(ctx: Handle): Unit = extern
  def gr_backendrendertarget_new_gl(
      w: Int,
      h: Int,
      samples: Int,
      stencils: Int,
      gl: Ptr[Framebuffer],
  ): Handle = extern
  def gr_backendrendertarget_delete(target: Handle): Unit = extern

  def sk_surface_new_backend_render_target(
      ctx: Handle,
      target: Handle,
      origin: Int,
      colorType: Int,
      space: Handle,
      props: Handle,
  ): Handle = extern
  def sk_surface_new_raster(info: Ptr[ImageInfo], rowBytes: CSize, props: Handle): Handle = extern
  def sk_surface_get_canvas(surface: Handle): Handle = extern
  def sk_surface_new_image_snapshot(surface: Handle): Handle = extern
  def sk_surface_unref(surface: Handle): Unit = extern
  def sk_surface_peek_pixels(surface: Handle, pixmap: Handle): Boolean = extern
  def sk_pixmap_get_pixel_color(pixmap: Handle, x: Int, y: Int): Int = extern
  def sk_pixmap_new(): Handle = extern
  def sk_pixmap_new_with_params(info: Ptr[ImageInfo], pixels: Handle, stride: CSize): Handle =
    extern
  def sk_pixmap_scale_pixels(src: Handle, dst: Handle, sampling: Ptr[Sampling]): Boolean = extern
  def sk_pixmap_destructor(pixmap: Handle): Unit = extern
  def sk_filewstream_new(path: CString): Handle = extern
  def sk_filewstream_is_valid(stream: Handle): Boolean = extern
  def sk_filewstream_destroy(stream: Handle): Unit = extern
  @blocking def sk_pngencoder_encode(
      stream: Handle,
      pixmap: Handle,
      options: Ptr[PngOptions],
  ): Boolean = extern

  def sk_canvas_save(canvas: Handle): Int = extern
  def sk_canvas_save_layer(canvas: Handle, bounds: Ptr[Float], paint: Handle): Int = extern
  def sk_canvas_restore(canvas: Handle): Unit = extern
  def sk_canvas_clear(canvas: Handle, color: Int): Unit = extern
  def sk_canvas_translate(canvas: Handle, x: Float, y: Float): Unit = extern
  def sk_canvas_scale(canvas: Handle, sx: Float, sy: Float): Unit = extern
  def sk_canvas_clip_path_with_operation(canvas: Handle, path: Handle, op: Int, aa: Boolean): Unit =
    extern
  def sk_canvas_clip_rect_with_operation(
      canvas: Handle,
      rect: Ptr[Float],
      op: Int,
      aa: Boolean,
  ): Unit = extern
  def sk_canvas_clip_rrect_with_operation(
      canvas: Handle,
      rect: Handle,
      op: Int,
      aa: Boolean,
  ): Unit = extern
  def sk_rrect_new(): Handle = extern
  def sk_rrect_delete(r: Handle): Unit = extern
  def sk_rrect_set_rect_xy(r: Handle, rect: Ptr[Float], x: Float, y: Float): Unit = extern
  def sk_canvas_draw_round_rect(
      canvas: Handle,
      rect: Ptr[Float],
      rx: Float,
      ry: Float,
      paint: Handle,
  ): Unit = extern
  def sk_canvas_draw_line(
      canvas: Handle,
      x1: Float,
      y1: Float,
      x2: Float,
      y2: Float,
      paint: Handle,
  ): Unit = extern
  def sk_canvas_draw_circle(canvas: Handle, x: Float, y: Float, r: Float, paint: Handle): Unit =
    extern
  def sk_canvas_draw_arc(
      canvas: Handle,
      oval: Ptr[Float],
      from: Float,
      sweep: Float,
      center: Boolean,
      paint: Handle,
  ): Unit = extern
  def sk_canvas_draw_path(canvas: Handle, path: Handle, paint: Handle): Unit = extern
  def sk_canvas_draw_text_blob(
      canvas: Handle,
      text: Handle,
      x: Float,
      y: Float,
      paint: Handle,
  ): Unit = extern
  def sk_canvas_draw_image_rect(
      canvas: Handle,
      image: Handle,
      src: Ptr[Float],
      dest: Ptr[Float],
      sampling: Ptr[Sampling],
      paint: Handle,
  ): Unit = extern

  def sk_paint_new(): Handle = extern
  def sk_paint_delete(paint: Handle): Unit = extern
  def sk_paint_set_antialias(paint: Handle, aa: Boolean): Unit = extern
  def sk_paint_set_color(paint: Handle, color: Int): Unit = extern
  def sk_paint_get_blendmode(paint: Handle): Int = extern
  def sk_paint_set_blendmode(paint: Handle, mode: Int): Unit = extern
  def sk_paint_set_style(paint: Handle, style: Int): Unit = extern
  def sk_paint_set_stroke_width(paint: Handle, width: Float): Unit = extern
  def sk_paint_set_stroke_cap(paint: Handle, cap: Int): Unit = extern
  def sk_paint_set_stroke_join(paint: Handle, join: Int): Unit = extern
  def sk_paint_set_shader(paint: Handle, shader: Handle): Unit = extern
  def sk_paint_set_imagefilter(paint: Handle, filter: Handle): Unit = extern
  def sk_imagefilter_new_blur(x: Float, y: Float, tile: Int, input: Handle, crop: Handle): Handle =
    extern
  def sk_imagefilter_unref(filter: Handle): Unit = extern
  def sk_paint_set_maskfilter(paint: Handle, filter: Handle): Unit = extern
  def sk_maskfilter_new_blur(style: Int, sigma: Float): Handle = extern
  def sk_maskfilter_unref(filter: Handle): Unit = extern
  def sk_paint_set_dither(paint: Handle, enabled: Boolean): Unit = extern

  def sk_string_new_empty(): Handle = extern
  def sk_string_new_with_copy(source: CString, length: CSize): Handle = extern
  def sk_string_get_c_str(str: Handle): CString = extern
  def sk_string_destructor(str: Handle): Unit = extern
  def sk_runtimeeffect_make_for_shader(source: Handle, errors: Handle): Handle = extern
  def sk_runtimeeffect_get_uniform_byte_size(effect: Handle): CSize = extern
  def sk_runtimeeffect_make_shader(
      effect: Handle,
      uniforms: Handle,
      children: Ptr[Handle],
      count: CSize,
      matrix: Handle,
  ): Handle = extern
  def sk_runtimeeffect_unref(effect: Handle): Unit = extern
  def sk_shader_new_linear_gradient(
      points: Ptr[Float],
      colors: Ptr[Int],
      stops: Ptr[Float],
      count: Int,
      tile: Int,
      matrix: Handle,
  ): Handle = extern
  def sk_shader_unref(shader: Handle): Unit = extern
  def sk_path_new(): Handle = extern
  def sk_path_delete(path: Handle): Unit = extern
  def sk_path_parse_svg_string(path: Handle, svg: CString): Boolean = extern
  def sk_pathbuilder_new(): Handle = extern
  def sk_pathbuilder_delete(builder: Handle): Unit = extern
  def sk_pathbuilder_move_to(builder: Handle, x: Float, y: Float): Unit = extern
  def sk_pathbuilder_line_to(builder: Handle, x: Float, y: Float): Unit = extern
  def sk_pathbuilder_cubic_to(
      builder: Handle,
      x1: Float,
      y1: Float,
      x2: Float,
      y2: Float,
      x: Float,
      y: Float,
  ): Unit = extern
  def sk_pathbuilder_close(builder: Handle): Unit = extern
  def sk_pathbuilder_detach_path(builder: Handle): Handle = extern

  def sk_data_new_with_copy(source: Handle, length: CSize): Handle = extern
  @blocking def sk_data_new_from_file(path: CString): Handle = extern
  def sk_data_unref(data: Handle): Unit = extern
  def sk_image_new_from_encoded(data: Handle): Handle = extern
  @blocking def sk_image_make_raster_image(image: Handle): Handle = extern
  def sk_image_ref(image: Handle): Unit = extern
  def sk_image_new_raster_copy(info: Ptr[ImageInfo], pixels: Handle, rowBytes: CSize): Handle =
    extern
  def sk_image_make_shader(
      image: Handle,
      tileX: Int,
      tileY: Int,
      options: Ptr[Sampling],
      matrix: Handle,
  ): Handle = extern
  def sk_image_get_width(image: Handle): Int = extern
  def sk_image_get_height(image: Handle): Int = extern
  def sk_image_unref(image: Handle): Unit = extern

  def sk_fontmgr_create_default(): Handle = extern
  def sk_fontmgr_unref(manager: Handle): Unit = extern
  def sk_fontstyle_new(weight: Int, width: Int, slant: Int): Handle = extern
  def sk_fontstyle_delete(style: Handle): Unit = extern
  def sk_fontmgr_legacy_create_typeface(manager: Handle, family: CString, style: Handle): Handle =
    extern
  def sk_fontmgr_match_family_style_character(
      manager: Handle,
      family: CString,
      style: Handle,
      languages: Ptr[CString],
      n: Int,
      code: Int,
  ): Handle = extern
  def sk_typeface_unref(face: Handle): Unit = extern
  def sk_typeface_unichar_to_glyph(face: Handle, code: Int): Short = extern
  def sk_typeface_copy_table_data(face: Handle, tag: Int): Handle = extern
  def sk_data_get_size(data: Handle): CSize = extern
  def sk_data_get_data(data: Handle): Handle = extern
  def sk_font_new_with_values(face: Handle, size: Float, sx: Float, skew: Float): Handle = extern
  def sk_font_set_subpixel(font: Handle, enabled: Boolean): Unit = extern
  def sk_font_set_linear_metrics(font: Handle, enabled: Boolean): Unit = extern
  def sk_font_get_metrics(font: Handle, metrics: Ptr[Float]): Float = extern
  def sk_font_delete(font: Handle): Unit = extern
  def sk_textblob_builder_new(): Handle = extern
  def sk_textblob_builder_delete(builder: Handle): Unit = extern
  def sk_textblob_builder_alloc_run_pos(
      builder: Handle,
      font: Handle,
      n: Int,
      bounds: Ptr[Float],
      run: Ptr[Run],
  ): Unit = extern
  def sk_textblob_builder_make(builder: Handle): Handle = extern
  def sk_textblob_unref(blob: Handle): Unit = extern
}
