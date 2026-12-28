package waike.platform

import munit.FunSuite
import scala.scalanative.posix.sys.socket.*
import scala.scalanative.posix.unistd
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*
import waike.bindings.Pam

class PasswordSuite extends FunSuite {
  private def withPassword(check: (Password, Int, Int) => Unit): Unit = {
    val pair = stackalloc[Int](2)
    assertEquals(socketpair(AF_UNIX, SOCK_SEQPACKET, 0, pair), 0)
    val password = new Password
    try check(password, pair(0), pair(1))
    finally {
      password.close()
      unistd.close(pair(0))
      unistd.close(pair(1))
    }
  }

  test("backspace removes one code point and a response is submitted only once") {
    withPassword { (p, fd, peer) =>
      assertEquals(p.key(8), 0)
      for (cp <- List(0, 13, 27, 127, 159, 0xd800, 0xdfff, 0x110000)) assertEquals(p.key(cp), 0)
      for (cp <- List(65, 233, 0x4e2d, 0x1f642, 0x1f641)) assertEquals(p.key(cp), 1)
      assertEquals(p.key(8), -1)
      assert(p.submit(fd))
      assert(!p.submit(fd))
      val packet = stackalloc[Byte](Pam.ResponseSize)
      val length = recv(peer, packet, Pam.ResponseSize.toUSize, MSG_TRUNC).toInt
      val expected = "Aé中🙂".getBytes(java.nio.charset.StandardCharsets.UTF_8)
      assertEquals(length, expected.length)
      expected.indices.foreach(i => assertEquals(packet(i), expected(i)))
    }
  }

  test("reserve the PAM terminator and wipe the buffer on cancellation and failed writes") {
    withPassword { (p, fd, _) =>
      for (_ <- 0 until Pam.ResponseSize - 2) assertEquals(p.key(65), 1)
      assertEquals(p.key(233), 0)
      assertEquals(p.key(66), 1)
      assertEquals(p.key(67), 0)
      p.clear()
      assert(!p.submit(fd))
      assertEquals(p.key(65), 1)
      assert(!p.submit(-1))
      assert(!p.submit(fd))
    }
  }
}
