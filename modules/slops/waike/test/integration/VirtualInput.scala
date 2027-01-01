//| extends: mill.script.ScalaModule.Raw
//| scalaVersion: 3.10.1
//| moduleDeps: [Session.scala]
//| mvnDeps: [net.java.dev.jna:jna:5.19.1]

package integration

import com.sun.jna.{Library, Memory, Native, Pointer}
import java.io.ByteArrayOutputStream
import java.nio.{ByteBuffer, ByteOrder}
import java.nio.charset.StandardCharsets.UTF_8
import Session.*

object VirtualInput {
  private trait LibC extends Library {
    def socket(domain: Int, kind: Int, protocol: Int): Int
    def connect(fd: Int, address: Pointer, length: Int): Int
    def sendmsg(fd: Int, msg: Pointer, flags: Int): Long
    def poll(fds: Pointer, count: Long, timeout: Int): Int
    def pipe2(fds: Array[Int], flags: Int): Int
    def fcntl(fd: Int, cmd: Int, value: Int): Int
    def memfd_create(name: String, flags: Int): Int
    def write(fd: Int, data: Array[Byte], size: Long): Long
    def read(fd: Int, data: Array[Byte], size: Long): Long
    def close(fd: Int): Int
  }
  private val c = Native.load("c", classOf[LibC])
  private val cloexec = 0x80000
  private def checked(n: Int): Int = {
    require(n >= 0, s"system call failed with errno ${Native.getLastError}")
    n
  }
  private def poll(fd: Int, events: Int, timeout: Int = 3000): Int = {
    val p = new Memory(8)
    p.setInt(0, fd)
    p.setShort(4, events.toShort)
    assert(checked(c.poll(p, 1, timeout)) == 1, s"timeout polling fd $fd")
    p.getShort(6).toInt
  }
  private def ints(values: Int*): Array[Byte] = {
    val b = ByteBuffer.allocate(4 * values.size).order(ByteOrder.nativeOrder())
    values.foreach(b.putInt(_))
    b.array()
  }
  private def string(value: String): Array[Byte] = {
    val bytes = value.getBytes(UTF_8)
    ints(bytes.length + 1) ++ bytes ++ new Array[Byte](4 - bytes.length % 4)
  }
  private def readString(b: ByteBuffer): String = {
    val n = b.getInt()
    val bytes = new Array[Byte](n - 1)
    b.get(bytes)
    b.position((b.position() + 4) & ~3)
    new String(bytes, UTF_8)
  }
  private def time = (System.nanoTime() / 1000000).toInt

  private class Client(fd: Int) {
    def send(id: Int, op: Int, args: Array[Byte], descriptor: Int = -1): Unit = {
      val bytes = ints(id, op | ((args.length + 8) << 16)) ++ args
      if (descriptor < 0) assert(c.write(fd, bytes, bytes.length) == bytes.length)
      else {
        // Linux LP64 msghdr with one iovec and a single SCM_RIGHTS descriptor.
        require(Native.POINTER_SIZE == 8)
        val data = new Memory(bytes.length)
        data.write(0, bytes, 0, bytes.length)
        val iov = new Memory(16)
        iov.setPointer(0, data)
        iov.setLong(8, bytes.length)
        val control = new Memory(24)
        control.clear()
        control.setLong(0, 20)
        control.setInt(8, 1)
        control.setInt(12, 1)
        control.setInt(16, descriptor)
        val msg = new Memory(56)
        msg.clear()
        msg.setPointer(16, iov)
        msg.setLong(24, 1)
        msg.setPointer(32, control)
        msg.setLong(40, 24)
        assert(c.sendmsg(fd, msg, 0) == bytes.length)
        java.lang.ref.Reference.reachabilityFence(data)
        java.lang.ref.Reference.reachabilityFence(iov)
        java.lang.ref.Reference.reachabilityFence(control)
      }
    }
    private def read(n: Int): ByteBuffer = {
      val b = ByteBuffer.allocate(n).order(ByteOrder.nativeOrder())
      while (b.hasRemaining) {
        poll(fd, 1)
        val bytes = new Array[Byte](b.remaining())
        val count = c.read(fd, bytes, bytes.length).toInt
        assert(count > 0, "Wayland socket closed")
        b.put(bytes, 0, count)
      }
      b.flip()
    }
    def receive(): (Int, Int, ByteBuffer) = {
      val header = read(8)
      val id = header.getInt()
      val word = header.getInt()
      val op = word & 0xffff
      val args = read((word >>> 16) - 8)
      if (id == 1 && op == 0)
        sys.error(s"Wayland error on ${args.getInt()}: ${args.getInt()} ${readString(args)}")
      (id, op, args)
    }
    def bind(interfaces: Seq[String]): Unit = {
      send(1, 1, ints(2))
      send(1, 0, ints(3))
      var globals = Map.empty[String, Int]
      while (!interfaces.forall(globals.contains)) receive() match {
        case (3, _, _) =>
          sys.error(s"Sway did not advertise ${interfaces.filterNot(globals.contains)}")
        case (2, 0, args) =>
          val id = args.getInt()
          globals += readString(args) -> id
        case _ =>
      }
      // Client object IDs must be contiguous regardless of registry announcement order.
      interfaces.zipWithIndex.foreach { (name, index) =>
        send(2, 0, ints(globals(name)) ++ string(name) ++ ints(1, index + 4))
      }
    }
  }

  private def devices[A](s: Session, interfaces: String*)(test: Client => A): A =
    connect(s, "wayland-1", interfaces)(test)

  private def connect[A](s: Session, display: String, interfaces: Seq[String])(
      test: Client => A
  ): A = {
    require(os.isFile(s.root / "isolated-waike-test") && s.env("WLR_BACKENDS") == "headless")
    require(s.env("XDG_RUNTIME_DIR") == s.root.toString && s.env("WAYLAND_DISPLAY") == "wayland-1")
    val address = new Memory(110)
    address.clear()
    address.setShort(0, 1)
    address.setString(2, (s.root / display).toString)
    val fd = checked(c.socket(1, 1 | cloexec, 0))
    try {
      checked(c.connect(fd, address, 110))
      val client = new Client(fd)
      client.bind(interfaces)
      test(client)
    } finally c.close(fd)
  }

  final class TestWindow private[VirtualInput] (client: Client) {
    private var nextId = 10

    def rename(title: String): Unit = {
      client.send(9, 2, string(title))
      client.send(7, 6, Array.emptyByteArray)
    }

    def paint(color: Int, width: Int, height: Int): Unit = {
      val pool = nextId
      val buffer = nextId + 1
      nextId += 2
      val pixels = ByteBuffer.allocate(width * height * 4).order(ByteOrder.nativeOrder())
      while (pixels.hasRemaining) pixels.putInt(0xff000000 | color)
      val fd = checked(c.memfd_create("map-test", 1))
      try {
        val bytes = pixels.array()
        assert(c.write(fd, bytes, bytes.length) == bytes.length)
        client.send(5, 0, ints(pool, bytes.length), fd)
      } finally c.close(fd)
      client.send(pool, 0, ints(buffer, 0, width, height, width * 4, 0))
      client.send(pool, 1, Array.emptyByteArray)
      client.send(7, 1, ints(buffer, 0, 0))
      client.send(7, 2, ints(0, 0, width, height))
      client.send(7, 6, Array.emptyByteArray)
    }
  }

  /** A solid xdg-toplevel on nested niri. Its distinctive color must reach the map via wl_shm. */
  def window(s: Session, color: Int, title: String, width: Int = 360, height: Int = 220)(
      test: TestWindow => Unit
  ): Unit =
    connect(s, "wayland-2", Seq("wl_compositor", "wl_shm", "xdg_wm_base")) { client =>
      client.send(4, 0, ints(7)) // wl_surface
      client.send(6, 2, ints(8, 7)) // xdg_surface
      client.send(8, 1, ints(9)) // xdg_toplevel
      client.send(9, 2, string(title))
      client.send(9, 3, string("waike.test"))
      client.send(7, 6, Array.emptyByteArray)
      var configured = false
      while (!configured) client.receive() match {
        case (6, 0, args) => client.send(6, 3, ints(args.getInt()))
        case (8, 0, args) =>
          client.send(8, 4, ints(args.getInt()))
          configured = true
        case _ =>
      }
      val window = new TestWindow(client)
      window.paint(color, width, height)
      test(window)
    }

  final class Selection private[VirtualInput] (fd: Int) {
    def awaitHangup(): Unit =
      assert((poll(fd, 0, 4000) & 16) != 0, "clipboard writer still blocked")
    def read(): Array[Byte] = {
      val bytes = new ByteArrayOutputStream
      val block = new Array[Byte](4096)
      var count = 0
      while ({
        poll(fd, 1)
        count = checked(c.read(fd, block, block.length).toInt)
        count > 0
      }) bytes.write(block, 0, count)
      bytes.toByteArray
    }
  }

  def pausedSelection(s: Session)(test: Selection => Unit): Unit =
    devices(s, "zwlr_data_control_manager_v1", "wl_seat") { client =>
      client.send(4, 1, ints(6, 5))
      var offers = Set.empty[Int]
      var selected = 0
      while (selected == 0) client.receive() match {
        case (6, 1, args) =>
          selected = args.getInt()
          assert(offers(selected), "no UTF-8 selection")
        // Server-allocated offer IDs have the high bit set.
        case (id, 0, args) if Integer.compareUnsigned(id, 6) > 0 && readString(args) == mime =>
          offers += id
        case _ =>
      }
      val fds = new Array[Int](2)
      checked(c.pipe2(fds, cloexec))
      try {
        try {
          checked(c.fcntl(fds(0), 1031, 4096)) // F_SETPIPE_SZ forces backpressure.
          client.send(selected, 0, string(mime), fds(1))
        } finally c.close(fds(1))
        assert(poll(fds(0), 1) == 1, "no data in clipboard pipe")
        test(new Selection(fds(0)))
      } finally c.close(fds(0))
    }

  final class Drag private[VirtualInput] (event: (Int, Int, Int) => Unit) {
    def apply(dx: Int, dy: Int, beforeRelease: => Unit = ()): Unit = {
      event(2, 0x110, 1)
      try {
        for (i <- 1 to 12) {
          def delta(d: Int) = math.round(d * 256 * i / 12f) - math.round(d * 256 * (i - 1) / 12f)
          pause(17)
          event(0, delta(dx), delta(dy))
        }
        beforeRelease
      } finally event(2, 0x110, 0)
    }
  }

  def pointer(s: Session)(test: Drag => Unit): Unit =
    devices(s, "zwlr_virtual_pointer_manager_v1") { client =>
      client.send(4, 0, ints(0, 5))
      def event(op: Int, a: Int, b: Int): Unit = {
        client.send(5, op, ints(time, a, b))
        client.send(5, 4, Array.emptyByteArray)
      }
      test(new Drag(event))
    }

  def keyboard(s: Session)(test: ((Seq[Int], Int) => Unit) => Unit): Unit =
    devices(s, "zwp_virtual_keyboard_manager_v1", "wl_seat") { client =>
      client.send(4, 0, ints(5, 6))
      // Nested niri receives physical evdev codes through winit.
      val keymap =
        (s.run("xkbcli", "compile-keymap", "--layout", "us") + "\n\u0000").getBytes(UTF_8)
      val fd = checked(c.memfd_create("waike-keymap", 1))
      try {
        assert(c.write(fd, keymap, keymap.length) == keymap.length)
        client.send(6, 0, ints(1, keymap.length), fd)
      } finally c.close(fd)
      test { (codes, delay) =>
        codes.foreach { code =>
          client.send(6, 1, ints(time, code, 1))
          client.send(6, 1, ints(time, code, 0))
          pause(delay)
        }
      }
    }

  def checkIme(s: Session, switchPanel: Boolean = false): Unit =
    devices(s, "zwp_input_method_manager_v2", "wl_seat") { client =>
      var serial = 0
      var active = false
      var surrounding = Option.empty[(String, Int, Int)]
      client.send(4, 0, ints(5, 6))
      def expect(text: Option[String]): Unit = {
        val wanted = text.map { t =>
          val end = t.getBytes(UTF_8).length
          (t, end, end)
        }
        val matched = (1 to 40).exists { _ =>
          client.receive() match {
            case (6, op @ (0 | 1), _) => active = op == 0; surrounding = None; false
            case (6, 2, args) =>
              surrounding = Some((readString(args), args.getInt(), args.getInt())); false
            case (6, 5, _) =>
              serial += 1 // Each done advances the IME's commit serial.
              active == text.isDefined && surrounding == wanted
            case (6, 6, _) => sys.error("test seat already has an input method")
            case _ => false
          }
        }
        assert(matched, s"expected $wanted, got $surrounding")
      }
      def commit(): Unit = client.send(6, 3, ints(serial))
      s.toggle("launcher")
      expect(Some(""))
      // The animated panel moves the IME cursor several times. Drain the queued done
      // events so the first preedit uses the compositor's current serial.
      client.send(1, 0, ints(7))
      var ready = false
      while (!ready) client.receive() match {
        case (6, 5, _) => serial += 1
        case (7, _, _) => ready = true
        case _ =>
      }
      for ((preedit, start, end) <- List(("hua", 3, 3), ("画shi", 3, 6), ("画shi", -1, -1))) {
        client.send(6, 1, string(preedit) ++ ints(start, end))
        commit()
        expect(Some(""))
      }
      client.send(6, 0, string("画室🍵"))
      commit()
      expect(Some("画室🍵"))
      client.send(6, 2, ints(7, 0)) // One CJK character and one emoji occupy seven UTF-8 bytes.
      client.send(6, 0, string("板"))
      commit()
      expect(Some("画板"))
      if (switchPanel) {
        client.send(6, 1, string("pending") ++ ints(7, 7))
        commit()
        expect(Some("画板"))
        s.toggle("calendar")
        expect(None)
        s.closePanel()
      } else {
        s.closePanel()
        expect(None)
      }
      println("PASS  IME preedit, UTF-8 deletion and leave")
    }
}
