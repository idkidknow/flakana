package waike.platform

import cats.effect.{FileDescriptorPoller, FileDescriptorPollHandle, IO, Resource}
import scala.scalanative.posix.poll.*
import scala.scalanative.posix.errno.*
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

/** Wait through the Cats Effect native poller without reading the descriptor. libwayland and sd-bus
 *  must do their own reads and preserve ancillary data.
 */
private[waike] final class Readiness private (fd: Int, handle: FileDescriptorPollHandle) {
  private def probe(mask: Int): IO[Either[Unit, Unit]] = IO {
    val p = stackalloc[struct_pollfd]()
    p._1 = fd
    p._2 = mask.toShort
    p._3 = 0
    val n = poll(p, 1.toUSize, 0)
    if (n < 0 && errno != EINTR) throw new java.io.IOException(s"poll($fd): errno $errno")
    if (n > 0) Right(()) else Left(())
  }
  val readable: IO[Unit] = handle.pollReadRec(())(_ => probe(POLLIN))
  val writable: IO[Unit] = handle.pollWriteRec(())(_ => probe(POLLOUT))
}

private[waike] object Readiness {
  def watch(fd: Int): Resource[IO, Readiness] =
    Resource
      .eval(FileDescriptorPoller.get)
      .flatMap(_.registerFileDescriptor(fd, true, true))
      .map(new Readiness(fd, _))
}
