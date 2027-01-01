package waike.bindings

import scala.scalanative.unsafe.*

@extern
@link("gio-2.0")
@link("gobject-2.0")
@link("glib-2.0")
private[waike] object Gio {
  type Handle = Ptr[Byte]
  type GList = CStruct3[Handle, Handle, Handle]
  type Error = CStruct3[Int, Int, CString]

  def g_time_zone_new_identifier(id: CString): Handle = extern
  def g_time_zone_find_interval(zone: Handle, kind: Int, time: Long): Int = extern
  def g_time_zone_get_offset(zone: Handle, interval: Int): Int = extern
  def g_time_zone_unref(zone: Handle): Unit = extern

  def g_get_user_name(): CString = extern
  @blocking def g_app_info_get_all(): Ptr[GList] = extern
  def g_app_info_get_id(app: Handle): CString = extern
  def g_app_info_get_display_name(app: Handle): CString = extern
  def g_app_info_get_executable(app: Handle): CString = extern
  def g_app_info_get_icon(app: Handle): Handle = extern
  def g_app_info_should_show(app: Handle): Int = extern
  def g_type_check_instance_is_a(instance: Handle, kind: CSize): Int = extern
  def g_themed_icon_get_type(): CSize = extern
  def g_themed_icon_get_names(icon: Handle): Ptr[CString] = extern
  def g_desktop_app_info_get_type(): CSize = extern
  def g_desktop_app_info_get_keywords(info: Handle): Ptr[CString] = extern
  def g_desktop_app_info_get_generic_name(info: Handle): CString = extern
  def g_desktop_app_info_get_startup_wm_class(info: Handle): CString = extern
  def g_icon_to_string(icon: Handle): CString = extern
  def g_desktop_app_info_new(id: CString): Handle = extern
  @blocking def g_app_info_launch(
      app: Handle,
      files: Handle,
      context: Handle,
      error: Ptr[Ptr[Error]],
  ): Int = extern
  def g_error_free(error: Ptr[Error]): Unit = extern
  def g_object_unref(obj: Handle): Unit = extern
  def g_list_free(list: Ptr[GList]): Unit = extern
  def g_free(data: Handle): Unit = extern
}
