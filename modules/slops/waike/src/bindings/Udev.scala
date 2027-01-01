package waike.bindings

import scala.scalanative.unsafe.*

@extern
@link("udev")
private[waike] object Udev {
  type Handle = Ptr[Byte]
  def udev_new(): Handle = extern
  def udev_unref(context: Handle): Handle = extern
  def udev_device_unref(device: Handle): Handle = extern
  def udev_device_get_action(device: Handle): CString = extern
  def udev_device_get_sysname(device: Handle): CString = extern
  def udev_monitor_new_from_netlink(context: Handle, name: CString): Handle = extern
  def udev_monitor_unref(monitor: Handle): Handle = extern
  def udev_monitor_filter_add_match_subsystem_devtype(
      monitor: Handle,
      subsystem: CString,
      kind: CString,
  ): Int = extern
  def udev_monitor_enable_receiving(monitor: Handle): Int = extern
  def udev_monitor_get_fd(monitor: Handle): Int = extern
  def udev_monitor_receive_device(monitor: Handle): Handle = extern
}
