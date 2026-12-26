//| extends: mill.script.ScalaModule.Raw
//| scalaVersion: 3.10.1
//| moduleDeps: [Session.scala]
//| mvnDeps: [net.java.dev.jna:jna:5.19.1]

package integration

import com.sun.jna.{Library, Memory, Native, Pointer}
import com.sun.jna.ptr.{ByteByReference, PointerByReference}
import java.nio.charset.StandardCharsets.UTF_8

object Bus {
  private type Out = PointerByReference
  private trait Systemd extends Library {
    def sd_bus_new(out: Out): Int
    def sd_bus_set_address(b: Pointer, address: String): Int
    def sd_bus_set_bus_client(b: Pointer, enabled: Int): Int
    def sd_bus_start(b: Pointer): Int
    def sd_bus_flush_close_unref(b: Pointer): Pointer
    def sd_bus_request_name(b: Pointer, name: String, flags: Long): Int
    def sd_bus_get_unique_name(b: Pointer, out: Out): Int
    def sd_bus_add_match(b: Pointer, slot: Pointer, rule: String, fn: Pointer, data: Pointer): Int
    def sd_bus_process(b: Pointer, out: Out): Int
    def sd_bus_wait(b: Pointer, micros: Long): Int
    def sd_bus_send(b: Pointer, m: Pointer, cookie: Pointer): Int
    def sd_bus_call(b: Pointer, m: Pointer, micros: Long, error: Pointer, out: Out): Int
    def sd_bus_message_new_method_call(
        b: Pointer,
        out: Out,
        dest: String,
        path: String,
        api: String,
        name: String,
    ): Int
    def sd_bus_message_new_method_return(m: Pointer, out: Out): Int
    def sd_bus_message_new_method_errno(m: Pointer, out: Out, errno: Int, error: Pointer): Int
    def sd_bus_message_new_signal(
        b: Pointer,
        out: Out,
        path: String,
        api: String,
        name: String,
    ): Int
    def sd_bus_message_get_type(m: Pointer, out: ByteByReference): Int
    def sd_bus_message_get_member(m: Pointer): String
    def sd_bus_message_get_path(m: Pointer): String
    def sd_bus_message_get_interface(m: Pointer): String
    def sd_bus_message_unref(m: Pointer): Pointer
    def sd_bus_message_append_basic(m: Pointer, kind: Byte, data: Pointer): Int
    def sd_bus_message_append_array(m: Pointer, kind: Byte, data: Array[Byte], size: Long): Int
    def sd_bus_message_open_container(m: Pointer, kind: Byte, contents: String): Int
    def sd_bus_message_close_container(m: Pointer): Int
    def sd_bus_message_read_basic(m: Pointer, kind: Byte, data: Pointer): Int
    def sd_bus_message_enter_container(m: Pointer, kind: Byte, contents: String): Int
    def sd_bus_message_exit_container(m: Pointer): Int
    def sd_bus_message_at_end(m: Pointer, complete: Int): Int
    def sd_bus_message_peek_type(m: Pointer, kind: ByteByReference, contents: Out): Int
  }
  private val lib = Native.load(sys.env.getOrElse("WAIKE_SYSTEMD_LIB", "systemd"), classOf[Systemd])
  import lib.*
  private def check(result: Int): Int = {
    require(result >= 0, s"sd-bus errno ${-result}")
    result
  }

  final case class Value(signature: String, write: Pointer => Unit)
  private def basic(kind: Char, data: Memory) =
    Value(kind.toString, m => check(sd_bus_message_append_basic(m, kind.toByte, data)))
  def str(s: String, kind: Char = 's'): Value = {
    val p = new Memory(s.getBytes(UTF_8).length + 1)
    p.setString(0, s, "UTF-8")
    basic(kind, p)
  }
  def path(s: String): Value = str(s, 'o')
  def number(n: Long, kind: Char = 'i'): Value = {
    val p = new Memory(8)
    p.setLong(0, n)
    basic(kind, p)
  }
  def uint(n: Int): Value = number(n, 'u')
  def bool(value: Boolean): Value = number(if (value) 1 else 0, 'b')
  def bytes(data: Array[Byte]) =
    Value("ay", m => check(sd_bus_message_append_array(m, 'y'.toByte, data, data.length)))
  private def group(kind: Char, signature: String, contents: String, values: Seq[Value]) =
    Value(
      signature,
      m => {
        check(sd_bus_message_open_container(m, kind.toByte, contents))
        values.foreach(_.write(m))
        check(sd_bus_message_close_container(m))
      },
    )
  def variant(v: Value): Value = group('v', "v", v.signature, Seq(v))
  def array(sig: String, values: Value*): Value = group('a', "a" + sig, sig, values)
  def strings(items: String*): Value = array("s", items.map(str(_))*)
  def paths(items: String*): Value = array("o", items.map(path)*)
  def struct(values: Value*): Value = {
    val sig = values.map(_.signature).mkString
    group('r', s"($sig)", sig, values)
  }
  private def dict(sig: String, items: Seq[(String, Value)]): Value =
    array(s"{$sig}", items.map((key, v) => group('e', s"{$sig}", sig, Seq(str(key), v)))*)
  def fields(items: (String, Value)*): Value = dict("sv", items.map((k, v) => k -> variant(v)))
  def profile(items: (String, Value)*): Value = dict("sa{sv}", items)

  // A message borrows its native storage only for the duration of a dispatch or call.
  final class Message(private[Bus] val ptr: Pointer) {
    def member = sd_bus_message_get_member(ptr)
    def location = sd_bus_message_get_path(ptr)
    def api = sd_bus_message_get_interface(ptr)
    def kind: Int = {
      val p = new ByteByReference
      check(sd_bus_message_get_type(ptr, p))
      p.getValue.toInt
    }
    private def basicData(k: Char) = {
      val p = new Memory(8)
      p.clear()
      require(check(sd_bus_message_read_basic(ptr, k.toByte, p)) > 0, s"missing $k")
      p
    }
    def text(k: Char = 's'): String = basicData(k).getPointer(0).getString(0, "UTF-8")
    def int(k: Char = 'i'): Int = basicData(k).getInt(0)
    def long(): Long = basicData('x').getLong(0)
    def end: Boolean = check(sd_bus_message_at_end(ptr, 0)) > 0
    def group[A](k: Char)(read: => A): A = {
      require(check(sd_bus_message_enter_container(ptr, k.toByte, null)) > 0)
      val result = read
      check(sd_bus_message_exit_container(ptr))
      result
    }
    def list[A](read: => A): Vector[A] = group('a') {
      val values = Vector.newBuilder[A]
      while (!end) values += read
      values.result()
    }
    def properties(): Map[String, ujson.Value] = list {
      group('e') {
        text() -> group('v') {
          val kind = new ByteByReference
          val inner = new Out
          check(sd_bus_message_peek_type(ptr, kind, inner))
          kind.getValue.toChar match {
            case 's' => ujson.Str(text())
            case 'b' => ujson.Bool(int('b') != 0)
            case 'a' if inner.getValue.getString(0) == "y" =>
              ujson.Str(new String(list(int('y').toByte).toArray, UTF_8))
            case 'a' => ujson.Arr.from(list(ujson.Str(text())))
            case other => sys.error(s"unexpected setting type $other")
          }
        }
      }
    }.toMap
    def settings() = list(group('e')(text() -> properties())).toMap
  }

  def open(session: Session): Bus = {
    require(session.address == s"unix:path=${session.root}/bus")
    val p = new Out
    check(sd_bus_new(p))
    val bus = new Bus(p.getValue)
    try {
      check(sd_bus_set_address(p.getValue, session.address))
      check(sd_bus_set_bus_client(p.getValue, 1))
      check(sd_bus_start(p.getValue))
      bus
    } catch {
      case scala.util.control.NonFatal(e) => bus.close(); throw e
    }
  }
}

final class Bus private (ptr: Pointer) extends AutoCloseable {
  import Bus.*
  import lib.*
  def close(): Unit = { sd_bus_flush_close_unref(ptr); () }
  def own(name: String): Unit = { check(sd_bus_request_name(ptr, name, 0)); () }
  def unique: String = {
    val out = new Out
    check(sd_bus_get_unique_name(ptr, out))
    out.getValue.getString(0)
  }
  def subscribe(api: String): Unit = {
    check(sd_bus_add_match(ptr, null, s"type='signal',interface='$api'", null, null))
    ()
  }
  private def message[A](create: Out => Int)(use: Message => A): A = {
    val out = new Out
    check(create(out))
    try use(new Message(out.getValue))
    finally sd_bus_message_unref(out.getValue)
  }
  private def send(create: Out => Int, values: Seq[Value]): Unit = message(create) { msg =>
    values.foreach(_.write(msg.ptr))
    check(sd_bus_send(ptr, msg.ptr, null))
    ()
  }
  def reply(call: Message, values: Value*): Unit =
    send(sd_bus_message_new_method_return(call.ptr, _), values)
  def error(call: Message, errno: Int): Unit =
    send(sd_bus_message_new_method_errno(call.ptr, _, errno, null), Nil)
  def signal(path: String, api: String, member: String, values: Value*): Unit =
    send(sd_bus_message_new_signal(ptr, _, path, api, member), values)
  def call[A](dest: String, path: String, api: String, name: String, values: Value*)(
      read: Message => A
  ): A =
    message(sd_bus_message_new_method_call(ptr, _, dest, path, api, name)) { m =>
      values.foreach(_.write(m.ptr))
      message(sd_bus_call(ptr, m.ptr, 3000000, null, _))(read)
    }
  def dispatch(handle: Message => Unit): Unit = {
    val out = new Out
    if (check(sd_bus_process(ptr, out)) == 0) check(sd_bus_wait(ptr, 20000))
    else if (out.getValue != null) {
      try handle(new Message(out.getValue))
      finally sd_bus_message_unref(out.getValue)
    }
  }
}
