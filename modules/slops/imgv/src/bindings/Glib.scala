package imgv.bindings

import scala.scalanative.unsafe.*

@extern
@link("gobject-2.0")
@link("glib-2.0")
private[imgv] object Glib {
  def g_free(data: Ptr[Byte]): Unit = extern
  def g_object_unref(obj: Ptr[Byte]): Unit = extern
  def g_format_size_full(size: Long, flags: Int): CString = extern
  def g_date_time_new_from_unix_local(seconds: Long): Ptr[Byte] = extern
  def g_date_time_format(time: Ptr[Byte], format: CString): CString = extern
  def g_date_time_unref(time: Ptr[Byte]): Unit = extern
}
