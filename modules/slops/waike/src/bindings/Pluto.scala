package waike.bindings

import scala.scalanative.unsafe.*

/** Skia copies the raster before the temporary PlutoVG surface is freed. */
@extern
@link("plutosvg")
@link("plutovg")
private[waike] object Pluto {
  type PtrHandle = Ptr[Byte]
  @blocking def plutosvg_document_load_from_file(
      file: CString,
      width: Float,
      height: Float,
  ): PtrHandle =
    extern
  def plutosvg_document_destroy(doc: PtrHandle): Unit = extern
  def plutosvg_document_get_width(doc: PtrHandle): Float = extern
  def plutosvg_document_get_height(doc: PtrHandle): Float = extern
  @blocking def plutosvg_document_render_to_surface(
      doc: PtrHandle,
      id: CString,
      width: Int,
      height: Int,
      currentColor: PtrHandle,
      paletteFunc: PtrHandle,
      closure: PtrHandle,
  ): PtrHandle = extern
  def plutovg_surface_get_data(surface: PtrHandle): PtrHandle = extern
  def plutovg_surface_get_stride(surface: PtrHandle): Int = extern
  def plutovg_surface_destroy(surface: PtrHandle): Unit = extern
}
