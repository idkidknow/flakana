package waike.platform

import cats.effect.{IO, Resource}
import scala.scalanative.posix.unistd
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*
import waike.bindings.Linux
import wayland4s.cats.client.protocol.*

private object SharedBuffer {
  def file(bytes: Int): Resource[IO, Int] =
    Resource
      .make(IO {
        val fd = Linux.memfd_create(c"waike-shm", 1.toUInt) // MFD_CLOEXEC
        require(fd >= 0, "memfd_create failed")
        fd
      })(fd => IO(unistd.close(fd)).void)
      .evalTap(fd => IO(require(unistd.ftruncate(fd, bytes.toSize) == 0)))

  // New memfds are zero-filled, including the alpha channel.
  def transparent(shm: W[WlShm]): Resource[IO, W[WlBuffer]] = for {
    fd <- file(4)
    pool <- shm.createPool(fd, 4).managed
    pixel <- pool.createBuffer(0, 1, 1, 4, WlShm.Format.Argb8888).managed
  } yield pixel
}
