package waike.platform

import cats.effect.{IO, Resource}
import scala.scalanative.libc.stdlib.{calloc, free}
import scala.scalanative.posix.{fcntl, unistd}
import scala.scalanative.posix.errno.*
import scala.scalanative.posix.sys.socket.*
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*
import waike.bindings.{Linux, Pam}
import waike.desktop.Launcher

/** Encode one key at a time directly into native storage. No managed copy of the password. */
private[platform] final class Password {
  private val size = Pam.ResponseSize.toUSize
  private val bytes = calloc(1, Pam.ResponseSize)
  require(bytes != null, "cannot allocate lock input")
  Linux.mlock(bytes, size)
  private var used = 0

  def clear(): Unit = {
    Linux.explicit_bzero(bytes, size)
    used = 0
  }
  def close(): Unit = {
    clear()
    Linux.munlock(bytes, size)
    free(bytes)
  }

  /** Return the change in the visible digit count, independent of the UTF-8 byte length. */
  def key(cp: Int): Int = {
    if (cp == 8) {
      if (used == 0) return 0
      var start = used - 1
      while (start > 0 && (bytes(start) & 0xc0) == 0x80) start -= 1
      Linux.explicit_bzero(bytes + start, (used - start).toUSize)
      used = start
      -1
    } else if (
      cp < 32 || (cp >= 127 && cp < 160) || cp > 0x10ffff ||
      (cp >= 0xd800 && cp <= 0xdfff)
    ) 0
    else {
      val n = if (cp < 128) 1 else if (cp < 2048) 2 else if (cp < 65536) 3 else 4
      if (used + n >= Pam.ResponseSize) return 0
      var i = n - 1
      var value = cp
      while (i > 0) {
        bytes(used + i) = (0x80 | (value & 63)).toByte
        value = value >>> 6
        i -= 1
      }
      val prefix = if (n == 1) 0 else if (n == 2) 0xc0 else if (n == 3) 0xe0 else 0xf0
      bytes(used) = (prefix | value).toByte
      used += n
      1
    }
  }

  def submit(fd: Int): Boolean =
    try used > 0 && send(fd, bytes, used.toUSize, MSG_NOSIGNAL).toInt == used
    finally clear()
}

/** A private SOCK_SEQPACKET channel to a separate, short-lived PAM process. */
private[platform] final class PamClient private (val fd: Int, val password: Password) {
  def begin(): Boolean = send(fd, c"B", 1.toUSize, MSG_NOSIGNAL).toInt == 1

  def event(buf: CString): Char = {
    val MsgDontWait = 0x40
    val n = recv(fd, buf, Pam.MessageSize.toUSize, MsgDontWait).toInt
    if (n < 0 && (errno == EAGAIN || errno == EINTR)) 0.toChar
    else if (n <= 0)
      throw new java.io.IOException("PAM unavailable. Check /etc/pam.d/waike or swaylock")
    else {
      buf(n) = 0.toByte
      buf(0).toChar
    }
  }
}

private[platform] object PamClient {
  private def connect(): (Int, Int) = {
    require(PamHelper.disableDumps(), "cannot protect lock process")
    val pair = stackalloc[Int](2)
    // On Linux SOCK_CLOEXEC has the same value as O_CLOEXEC.
    require(
      socketpair(AF_UNIX, SOCK_SEQPACKET | fcntl.O_CLOEXEC, 0, pair) == 0,
      "cannot open PAM channel",
    )
    var pid = -1
    try {
      pid = Launcher.pamHelper(pair(1))
      (pair(0), pid)
    } finally {
      unistd.close(pair(1))
      if (pid < 0) unistd.close(pair(0))
    }
  }

  def open: Resource[IO, PamClient] = for {
    connection <- Resource.make(IO.blocking(connect())) { (fd, pid) =>
      IO.blocking {
        unistd.close(fd)
        Launcher.stopHelper(pid)
      }
    }
    password <- Resource.make(IO(new Password))(p => IO(p.close()))
  } yield new PamClient(connection._1, password)
}
