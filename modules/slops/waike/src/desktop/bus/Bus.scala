package waike.desktop.bus

import cats.effect.{IO, Resource}
import scala.scalanative.unsafe.*
import scala.scalanative.posix.{fcntl, unistd}
import scala.scalanative.posix.poll.POLLOUT
import waike.bindings.SdBus.*
import waike.platform.Readiness

/** Each connection has one owner. Keep borrowed messages inside their dispatch or query scope. */
private final class Bus(private val ptr: Handle) {
  import Bus.*

  // sd_bus_process may close its own socket on disconnect. Keep a separate descriptor
  // alive until the poller has unregistered it, even if the original number is reused.
  def watch: Resource[IO, Readiness] = Resource
    .make(IO(retain(check(sd_bus_get_fd(ptr)))))(fd => IO(unistd.close(fd)).void)
    .flatMap(Readiness.watch)

  def connected: Boolean = sd_bus_is_open(ptr) > 0
  def setCallTimeout(micros: Long): Unit = {
    check(sd_bus_set_method_call_timeout(ptr, micros))
    ()
  }
  def wantsWrite: Boolean = (check(sd_bus_get_events(ptr)) & POLLOUT) != 0
  def own(name: String): Boolean = Zone {
    sd_bus_request_name(ptr, toCString(name), 0) match {
      case -17 => false // EEXIST, leave the incumbent service alone
      case rc => check(rc) > 0
    }
  }
  def release(name: String): Unit = Zone {
    check(sd_bus_release_name(ptr, toCString(name)))
    ()
  }

  // Floating slots live until disconnect. A reload can enable the same service again.
  private val subscriptions = scala.collection.mutable.Set.empty[String]
  def subscribe(rule: String): Unit = if (!subscriptions.contains(rule)) Zone {
    check(sd_bus_add_match(ptr, null, toCString(rule), null, null))
    subscriptions += rule
    ()
  }

  private def poll(): Dispatch = {
    val m = stackalloc[Handle]()
    !m = null
    val rc = check(sd_bus_process(ptr, m))
    Dispatch(rc > 0, Option.when(!m != null)(new Message(!m)))
  }

  /** libsystemd can make progress without handing the caller a message. */
  def next: Resource[IO, Dispatch] = Resource.make(IO(poll()))(d => IO(d.close()))

  def process(handle: Message => Unit): Boolean = {
    val d = poll()
    try { d.message.foreach(handle); d.more }
    finally d.close()
  }

  // Method timeouts do not cover authentication. Drive the initial handshake before
  // registering services, while no application messages are expected on this connection.
  private def handshake(): Unit = {
    val start = System.nanoTime()
    while (check(sd_bus_is_ready(ptr)) == 0) {
      val left = 2000000000L - (System.nanoTime() - start)
      if (left <= 0) throw new java.io.IOException("D-Bus handshake timed out")
      if (!process(_ => ()) && check(sd_bus_is_ready(ptr)) == 0)
        check(sd_bus_wait(ptr, left / 1000L))
    }
  }

  private def create[A](init: Ptr[Handle] => Int)(use: Message => A): A = {
    val m = stackalloc[Handle]()
    check(init(m))
    try use(new Message(!m))
    finally sd_bus_message_unref(!m)
  }

  private def send(m: Message): Long = {
    val cookie = stackalloc[Long]()
    check(sd_bus_send(ptr, m.raw, cookie))
    !cookie
  }

  def reply(call: Message)(write: Message => Unit): Unit =
    create(sd_bus_message_new_method_return(call.raw, _)) { m => write(m); send(m); () }
  def ack(call: Message): Unit = reply(call)(_ => ())

  def reject(call: Message, reason: String): Unit = Zone {
    val e = stackalloc[Error]()
    e._1 = c"org.freedesktop.DBus.Error.InvalidArgs"
    e._2 = toCString(reason)
    e._3 = 0
    create(sd_bus_message_new_method_error(call.raw, _, e))(send)
    ()
  }

  def signal(path: String, api: String, member: String)(write: Message => Unit): Unit = Zone {
    create(sd_bus_message_new_signal(ptr, _, toCString(path), toCString(api), toCString(member))) {
      m =>
        write(m)
        send(m)
        ()
    }
  }

  def request(destination: String, path: String, api: String, method: String)(
      write: Message => Unit
  ): Long = Zone {
    create(
      sd_bus_message_new_method_call(
        ptr,
        _,
        toCString(destination),
        toCString(path),
        toCString(api),
        toCString(method),
      )
    ) { m =>
      write(m)
      send(m)
    }
  }

  /** Only for short-lived clients or an independent worker connection. */
  def call(destination: String, path: String, api: String, method: String)(
      write: Message => Unit
  ): Unit =
    query(destination, path, api, method)(write)(_ => ())

  def query[A](
      destination: String,
      path: String,
      api: String,
      method: String,
      timeoutMicros: Long = 2000000L,
  )(
      write: Message => Unit
  )(read: Message => A): A = Zone {
    create(
      sd_bus_message_new_method_call(
        ptr,
        _,
        toCString(destination),
        toCString(path),
        toCString(api),
        toCString(method),
      )
    ) { m =>
      write(m)
      val e = stackalloc[Error]()
      e._1 = null
      e._2 = null
      e._3 = 0
      val reply = stackalloc[Handle]()
      check(sd_bus_message_set_auto_start(m.raw, 0))
      try {
        val rc = sd_bus_call(ptr, m.raw, timeoutMicros, e, reply)
        if (rc < 0)
          throw new java.io.IOException(if (e._2 == null) s"D-Bus error $rc" else fromCString(e._2))
        try read(new Message(!reply))
        finally sd_bus_message_unref(!reply)
      } finally sd_bus_error_free(e)
    }
  }
}

private object Bus {
  final case class Dispatch(more: Boolean, message: Option[Message]) {
    def close(): Unit = message.foreach(m => sd_bus_message_unref(m.raw))
  }

  def check(rc: Int): Int = {
    if (rc < 0) throw new java.io.IOException(s"sd-bus: errno ${-rc}")
    rc
  }
  def retain(fd: Int): Int = {
    val DupFdCloexec = 1030 // Linux F_DUPFD_CLOEXEC
    val copy = fcntl.fcntl(fd, DupFdCloexec, 3)
    if (copy < 0) throw new java.io.IOException("cannot retain D-Bus file descriptor")
    copy
  }
  def open: Resource[IO, Bus] = connect(sd_bus_open_user)
  def system: Resource[IO, Bus] = connect(sd_bus_open_system)
  private def connect(init: Ptr[Handle] => Int): Resource[IO, Bus] = Resource
    .make(IO.blocking {
      val p = stackalloc[Handle]()
      check(init(p))
      !p
    })(b =>
      IO.blocking {
        // Flushing an unfinished connection would wait for authentication again.
        if (sd_bus_is_ready(b) > 0) sd_bus_flush_close_unref(b) else sd_bus_close_unref(b)
      }.void
    )
    .evalMap(ptr =>
      IO.blocking {
        val bus = new Bus(ptr)
        bus.handshake()
        bus
      }
    )
}

private final class Message(val raw: Handle) {
  import Bus.check
  private def string(p: CString) = if (p == null) "" else fromCString(p)
  def destination(name: String): Unit = Zone {
    check(sd_bus_message_set_destination(raw, toCString(name))); ()
  }
  def sender = string(sd_bus_message_get_sender(raw))
  def path = string(sd_bus_message_get_path(raw))
  def api = string(sd_bus_message_get_interface(raw))
  def member = string(sd_bus_message_get_member(raw))
  def hasSignature(signature: String): Boolean = Zone {
    sd_bus_message_has_signature(raw, toCString(signature)) > 0
  }
  def kind: Int = {
    val p = stackalloc[Byte]()
    check(sd_bus_message_get_type(raw, p))
    (!p).toInt
  }
  def cookie: Long = {
    val p = stackalloc[Long]()
    check(sd_bus_message_get_reply_cookie(raw, p))
    !p
  }

  def put(s: String): Unit = putString(s, 's')
  def putString(s: String, kind: Char): Unit = Zone {
    check(sd_bus_message_append_basic(raw, kind.toByte, toCString(s)))
    ()
  }
  def putBytes(value: Vector[Byte]): Unit = group('a', "y") {
    val p = stackalloc[Byte]()
    value.foreach { b =>
      !p = b
      check(sd_bus_message_append_basic(raw, 'y'.toByte, p))
    }
  }
  def putInt(i: Int, kind: Char = 'i'): Unit = {
    val p = stackalloc[Int]()
    !p = i
    check(sd_bus_message_append_basic(raw, kind.toByte, p.asInstanceOf[Handle]))
    ()
  }
  def putLong(i: Long): Unit = {
    val p = stackalloc[Long]()
    !p = i
    check(sd_bus_message_append_basic(raw, 'x'.toByte, p.asInstanceOf[Handle]))
    ()
  }
  def putUnsigned(i: Int): Unit = putInt(i, 'u')
  def putBool(b: Boolean): Unit = putInt(if (b) 1 else 0, 'b')
  def group(kind: Char, signature: String)(write: => Unit): Unit = Zone {
    check(sd_bus_message_open_container(raw, kind.toByte, toCString(signature)))
    write
    check(sd_bus_message_close_container(raw))
    ()
  }

  private def required(rc: Int): Unit = if (check(rc) == 0)
    throw new IllegalArgumentException("incomplete D-Bus message")
  def read(kind: Char = 's'): String = {
    val p = stackalloc[CString]()
    required(sd_bus_message_read_basic(raw, kind.toByte, p.asInstanceOf[Handle]))
    string(!p)
  }
  def int(kind: Char = 'i'): Int = {
    val p = stackalloc[Int]()
    !p = 0
    required(sd_bus_message_read_basic(raw, kind.toByte, p.asInstanceOf[Handle]))
    !p
  }
  def long(): Long = {
    val p = stackalloc[Long]()
    required(sd_bus_message_read_basic(raw, 'x'.toByte, p.asInstanceOf[Handle]))
    !p
  }
  def double(): Double = {
    val p = stackalloc[Double]()
    required(sd_bus_message_read_basic(raw, 'd'.toByte, p.asInstanceOf[Handle]))
    !p
  }
  def unsigned(): Int = int('u')
  def bool(): Boolean = int('b') != 0
  def rewind(): Unit = { check(sd_bus_message_rewind(raw, 1)); () }
  def copyValue(source: Message): Unit = required(sd_bus_message_copy(raw, source.raw, 0))
  def skip(): Unit = required(sd_bus_message_skip(raw, null))
  def enter(kind: Char)(body: => Unit): Unit = {
    required(sd_bus_message_enter_container(raw, kind.toByte, null))
    body
    required(sd_bus_message_exit_container(raw))
  }
  def array(body: => Unit): Unit = enter('a') {
    while (check(sd_bus_message_at_end(raw, 0)) == 0) body
  }
  def bytes(): Vector[Byte] = {
    val values = Vector.newBuilder[Byte]
    array { values += int('y').toByte }
    values.result()
  }
  def strings(kind: Char = 's'): Vector[String] = {
    val values = Vector.newBuilder[String]
    array { values += read(kind) }
    values.result()
  }
  def fields(f: PartialFunction[(String, String), Unit]): Unit = array {
    enter('e') {
      val key = read()
      val contents = stackalloc[CString]()
      required(sd_bus_message_peek_type(raw, null, contents))
      val signature = string(!contents)
      enter('v') { f.applyOrElse((key, signature), (_: (String, String)) => skip()) }
    }
  }

  def notificationImage(): Option[Pixmap] = {
    var result = Option.empty[Pixmap]
    enter('r') {
      val width = int()
      val height = int()
      val stride = int()
      val alpha = bool()
      val bits = int()
      val channels = int()
      val data = stackalloc[Handle]()
      val length = stackalloc[CSize]()
      required(sd_bus_message_read_array(raw, 'y'.toByte, data, length))
      val bytes = !data
      result = Pixmap.notification(width, height, stride, alpha, bits, channels, (!length).toLong)(
        offset => bytes(offset) & 255
      )
    }
    result
  }

  /** StatusNotifierItem pixmaps are big-endian ARGB, independent of host order. */
  def pixels(w: Int, h: Int): Option[Array[Int]] = {
    val data = stackalloc[Handle]()
    val length = stackalloc[CSize]()
    required(sd_bus_message_read_array(raw, 'y'.toByte, data, length))
    Option.when(w > 0 && h > 0 && w <= 256 && h <= 256 && (!length).toLong == w * h * 4) {
      val bytes = !data
      Array.tabulate(w * h) { i =>
        val p = 4 * i
        ((bytes(p) & 255) << 24) | ((bytes(p + 1) & 255) << 16) | ((bytes(
          p + 2
        ) & 255) << 8) | (bytes(p + 3) & 255)
      }
    }
  }
}
