package waike.bindings

import scala.scalanative.unsafe.*

@extern
@link("systemd")
private[waike] object SdBus {
  type Handle = Ptr[Byte]
  type Error = CStruct3[CString, CString, Int]
  @blocking def sd_bus_open_user(bus: Ptr[Handle]): Int = extern
  @blocking def sd_bus_open_system(bus: Ptr[Handle]): Int = extern
  @blocking def sd_bus_flush_close_unref(bus: Handle): Handle = extern
  def sd_bus_close_unref(bus: Handle): Handle = extern
  def sd_bus_get_fd(bus: Handle): Int = extern
  def sd_bus_is_open(bus: Handle): Int = extern
  def sd_bus_is_ready(bus: Handle): Int = extern
  @blocking def sd_bus_wait(bus: Handle, micros: Long): Int = extern
  def sd_bus_set_method_call_timeout(bus: Handle, micros: Long): Int = extern
  def sd_bus_get_events(bus: Handle): Int = extern
  def sd_bus_process(bus: Handle, message: Ptr[Handle]): Int = extern
  @blocking def sd_bus_request_name(bus: Handle, name: CString, flags: Long): Int = extern
  @blocking def sd_bus_release_name(bus: Handle, name: CString): Int = extern
  @blocking def sd_bus_add_match(
      bus: Handle,
      slot: Ptr[Handle],
      rule: CString,
      callback: Handle,
      data: Handle,
  ): Int = extern
  def sd_bus_send(bus: Handle, message: Handle, cookie: Ptr[Long]): Int = extern
  @blocking def sd_bus_call(
      bus: Handle,
      message: Handle,
      micros: Long,
      error: Ptr[Error],
      reply: Ptr[Handle],
  ): Int = extern
  def sd_bus_error_free(error: Ptr[Error]): Unit = extern
  def sd_bus_message_unref(m: Handle): Handle = extern
  def sd_bus_message_new_method_return(call: Handle, out: Ptr[Handle]): Int = extern
  def sd_bus_message_new_method_error(call: Handle, out: Ptr[Handle], error: Ptr[Error]): Int =
    extern
  def sd_bus_message_set_destination(m: Handle, destination: CString): Int = extern
  def sd_bus_message_new_signal(
      bus: Handle,
      out: Ptr[Handle],
      path: CString,
      api: CString,
      member: CString,
  ): Int = extern
  def sd_bus_message_new_method_call(
      bus: Handle,
      out: Ptr[Handle],
      dest: CString,
      path: CString,
      api: CString,
      method: CString,
  ): Int = extern
  def sd_bus_message_set_auto_start(m: Handle, enabled: Int): Int = extern
  def sd_bus_message_get_type(m: Handle, kind: Ptr[Byte]): Int = extern
  def sd_bus_message_get_sender(m: Handle): CString = extern
  def sd_bus_message_get_path(m: Handle): CString = extern
  def sd_bus_message_get_interface(m: Handle): CString = extern
  def sd_bus_message_get_member(m: Handle): CString = extern
  def sd_bus_message_has_signature(m: Handle, signature: CString): Int = extern
  def sd_bus_message_get_reply_cookie(m: Handle, cookie: Ptr[Long]): Int = extern
  def sd_bus_message_append_basic(m: Handle, kind: Byte, value: Handle): Int = extern
  def sd_bus_message_open_container(m: Handle, kind: Byte, contents: CString): Int = extern
  def sd_bus_message_close_container(m: Handle): Int = extern
  def sd_bus_message_read_basic(m: Handle, kind: Byte, value: Handle): Int = extern
  def sd_bus_message_read_array(m: Handle, kind: Byte, data: Ptr[Handle], size: Ptr[CSize]): Int =
    extern
  def sd_bus_message_rewind(message: Handle, complete: Int): Int = extern
  def sd_bus_message_copy(target: Handle, source: Handle, all: Int): Int = extern
  def sd_bus_message_skip(m: Handle, types: CString): Int = extern
  def sd_bus_message_enter_container(m: Handle, kind: Byte, contents: CString): Int = extern
  def sd_bus_message_exit_container(m: Handle): Int = extern
  def sd_bus_message_at_end(m: Handle, complete: Int): Int = extern
  def sd_bus_message_peek_type(m: Handle, kind: Ptr[Byte], contents: Ptr[CString]): Int = extern
}
