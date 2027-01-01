package waike.bindings

import scala.scalanative.unsafe.*

@extern
private[waike] object Inotify {
  def inotify_init1(flags: CInt): CInt = extern
  def inotify_add_watch(fd: CInt, path: CString, mask: CUnsignedInt): CInt = extern
}
