package waike.bindings

import scala.scalanative.posix.spawn.posix_spawn_file_actions_t
import scala.scalanative.unsafe.*

/** Linux and glibc calls missing from scala.scalanative.posix. */
@extern
private[waike] object Linux {
  def memfd_create(name: CString, flags: CUnsignedInt): CInt = extern
  def posix_spawn_file_actions_addclosefrom_np(
      actions: Ptr[posix_spawn_file_actions_t],
      low: CInt,
  ): CInt = extern
  def explicit_bzero(bytes: Ptr[Byte], size: CSize): Unit = extern
  def mlock(bytes: Ptr[Byte], size: CSize): CInt = extern
  def munlock(bytes: Ptr[Byte], size: CSize): CInt = extern
  def prctl(
      option: CInt,
      arg2: CUnsignedLong,
      arg3: CUnsignedLong,
      arg4: CUnsignedLong,
      arg5: CUnsignedLong,
  ): CInt = extern
}
