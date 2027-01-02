package waike.desktop.bus

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import scala.collection.mutable
import scala.util.control.NonFatal
import waike.config.Services
import waike.desktop.{Track, Transport}
import waike.platform.Readiness
import waike.shell.{CustomOsd, Osd}

enum BusEvent {
  case Disconnected
  case NotificationServer
  case Command(name: String, output: String)
  case ShowOsd(request: CustomOsd, output: Option[String], themed: Option[Osd.ThemeIcon] = None)
  case Post(notice: Notice)
  case Withdraw(id: Int)
  case Items(items: Vector[TrayItem])
  case Playing(track: Option[Track])
  case Menu(item: String, parent: Int, rows: Vector[MenuEntry])
  case MenuChanged(item: String)
}

enum BusAction {
  case Close(id: Int, reason: CloseReason)
  case Invoke(id: Int, key: String, token: Option[String] = None)
  case Playback(track: Track, action: Transport)
  case Activate(item: TrayItem, secondary: Boolean)
  case Menu(item: TrayItem, parent: Int, opening: Boolean = true)
  case Choose(item: TrayItem, id: Int)
}

/** One session connection, pumped in order with the Wayland queue. No D-Bus callback can re-enter a
 *  component or retain a native message.
 */
final class DesktopBus private (
    bus: Bus,
    ready: Readiness,
    ids: Iterator[Int],
) {
  import DesktopBus.*
  private val inbox = mutable.ArrayBuffer.empty[BusEvent]
  private val notices = new Notifications(bus, inbox += _, ids)
  private var watcher = Option.empty[Tray]
  private var media = Option.empty[Media]
  private var wantsNotifications = false
  private var notificationServer = false
  def notifications: Boolean = notificationServer
  private[bus] def connected: Boolean = bus.connected
  private var queued = false

  def configure(services: Services): IO[Unit] = IO.blocking {
    wantsNotifications = services.notifications
    if (services.tray || services.media || wantsNotifications)
      bus.subscribe(
        "type='signal',sender='org.freedesktop.DBus',interface='org.freedesktop.DBus',member='NameOwnerChanged'"
      )
    if (services.notifications && !notificationServer)
      notificationServer = bus.own(Notifications.name)
    else if (!services.notifications && notificationServer) {
      notices.shutdown()
      bus.release(Notifications.name)
      notificationServer = false
    }
    if (services.tray && watcher.isEmpty) {
      val tray = new Tray(bus, inbox += _)
      tray.listen()
      watcher = Some(tray)
    } else if (!services.tray) {
      watcher.foreach(_.shutdown())
      watcher = None
    }
    if (services.media && media.isEmpty) {
      val player = new Media(bus, inbox += _)
      player.listen()
      media = Some(player)
    } else if (!services.media) media = None
  }

  private def receive(m: Message): Unit =
    try {
      if (m.kind == 1) {
        if (notifications && m.path == Notifications.path) notices.receive(m)
        else if (watcher.exists(_.owner) && m.path == Tray.path) watcher.foreach(_.receive(m))
        else if (
          m.path == path && m.api == "org.freedesktop.DBus.Introspectable" && m.member == "Introspect"
        )
          bus.reply(m)(_.put(xml))
        else bus.reject(m, "unknown method")
      } else if (
        m.kind == 4 && m.sender == "org.freedesktop.DBus" && m.api == "org.freedesktop.DBus" && m.member == "NameOwnerChanged"
      ) {
        val service = m.read()
        val previous = m.read()
        val owner = m.read()
        if (
          service == Notifications.name && owner.isEmpty && wantsNotifications && !notificationServer
        ) {
          notificationServer = bus.own(Notifications.name)
          if (notificationServer) inbox += BusEvent.NotificationServer
        }
        watcher.foreach(_.ownerChanged(service, previous, owner))
        media.foreach(_.ownerChanged(service, owner))
      } else {
        watcher.foreach(_.receive(m))
        media.foreach(_.receive(m))
      }
    } catch {
      case NonFatal(e) =>
        if (m.kind == 1) bus.reject(m, "malformed request")
        System.err.println(s"waike: D-Bus ${m.member}: ${e.getMessage}")
    }

  def send(action: BusAction): IO[Unit] = IO {
    action match {
      case BusAction.Playback(track, action) => media.foreach(_.send(track, action))
      case BusAction.Close(id, reason) => notices.close(id, reason)
      case BusAction.Invoke(id, key, token) => notices.invoke(id, key, token)
      case BusAction.Activate(item, secondary) =>
        watcher.foreach(_.activate(item, if (secondary) "SecondaryActivate" else "Activate"))
      case BusAction.Menu(item, parent, opening) => watcher.foreach(_.menu(item, parent, opening))
      case BusAction.Choose(item, id) => watcher.foreach(_.choose(item, id))
    }
  }

  /** Acknowledge a command only after the controller has accepted it. In particular a malformed
   *  config must produce a failing CLI exit code.
   */
  def drain(handle: BusEvent => IO[Unit]): IO[Unit] = {
    def flush: IO[Unit] = IO.defer {
      val values = inbox.toVector
      inbox.clear()
      values.traverse_(handle)
    }
    def deliver(m: Message): IO[Unit] = IO.defer {
      if (m.kind == 1 && m.path == path && m.api == api)
        IO {
          m.member match {
            case "Command" => BusEvent.Command(m.read(), m.read())
            case "ShowOsd" => readOsd(m)
            case _ => throw new IllegalArgumentException("unknown method")
          }
        }.flatMap(handle).attempt.flatMap {
          case Right(_) => IO(bus.ack(m))
          case Left(e) => IO(bus.reject(m, Option(e.getMessage).getOrElse("Invalid command")))
        }
      else {
        receive(m)
        flush
      }
    }
    def loop(left: Int): IO[Unit] =
      bus.next.use(d => d.message.traverse_(deliver).as(d.more)).flatMap { more =>
        if (more && left > 1) loop(left - 1)
        else IO { queued = more }
      }
    flush *> loop(64)
  }

  def await: IO[Unit] = IO.defer {
    if (queued || inbox.nonEmpty) IO.unit
    else if (bus.wantsWrite) IO.race(ready.readable, ready.writable).void
    else ready.readable
  }
}

object DesktopBus {
  private val api = "org.waike.Shell"
  private val path = "/org/waike/Shell"
  private val xml = s"""<node>
    |  <interface name="$api">
    |    <method name="Command">
    |      <arg name="command" type="s" direction="in"/>
    |      <arg name="output" type="s" direction="in"/>
    |    </method>
    |    <method name="ShowOsd">
    |      <arg name="kind" type="s" direction="in"/>
    |      <arg name="label" type="s" direction="in"/>
    |      <arg name="options" type="a{sv}" direction="in"/>
    |    </method>
    |  </interface>
    |</node>""".stripMargin

  private[bus] def name: String =
    api + ".d" + sys.env
      .getOrElse("WAYLAND_DISPLAY", "wayland-0")
      .map { c =>
        if (c.isLetterOrDigit || c == '_') c else '_'
      }
      .takeRight(160)

  private def call(method: String)(write: Message => Unit): IO[Unit] =
    Bus.open.use(b => IO.blocking(b.call(name, path, api, method)(write)))

  def command(command: String, output: String): IO[Unit] = call("Command") { m =>
    m.put(command)
    m.put(output)
  }

  def showOsd(request: CustomOsd, output: Option[String]): IO[Unit] = call("ShowOsd") { m =>
    def field(key: String, signature: String)(write: => Unit): Unit = m.group('e', "sv") {
      m.put(key)
      m.group('v', signature)(write)
    }
    m.put(request.kind)
    m.put(request.label)
    m.group('a', "{sv}") {
      request.id.foreach(s => field("id", "s")(m.put(s)))
      request.icon.foreach(s => field("icon", "s")(m.put(s)))
      request.color.foreach(s => field("color", "s")(m.put(s)))
      request.durationMs.foreach(n => field("duration_ms", "u")(m.putUnsigned(n)))
      output.foreach(s => field("output", "s")(m.put(s)))
      request.content match {
        case Osd.Text => ()
        case Osd.Toggle(on) => field("state", "b")(m.putBool(on))
        case Osd.Choice(text) => field("value", "s")(m.put(text))
        case g: Osd.Gauge =>
          field("value", "u")(m.putUnsigned(g.value))
          field("max", "u")(m.putUnsigned(g.maximum))
          field("unit", "s")(m.put(g.unit))
          field("muted", "b")(m.putBool(g.muted))
      }
    }
  }

  private def readOsd(m: Message): BusEvent = {
    require(m.hasSignature("ssa{sv}"), "ShowOsd expects ssa{sv}")
    val kind = m.read()
    val label = m.read()
    var options = Map.empty[String, String]
    m.fields { case (key, signature) =>
      val option = if (key == "duration_ms") "duration-ms" else key
      require(!options.contains(option), s"repeated ShowOsd option '$key'")
      val value = (key, signature) match {
        case ("id" | "icon" | "color" | "output" | "unit", "s") => m.read()
        case ("value", "s") if kind == "choice" => m.read()
        case ("value", "u") if kind == "gauge" => m.unsigned().toString
        case ("max" | "duration_ms", "u") => m.unsigned().toString
        case ("state" | "muted", "b") => if (m.bool()) "on" else "off"
        case _ => throw new IllegalArgumentException(s"invalid ShowOsd option '$key' ($signature)")
      }
      options = options.updated(option, value)
    }
    val output = options.get("output")
    CustomOsd.validateOutput(output)
    BusEvent.ShowOsd(CustomOsd.parse(kind, label, options - "output"), output)
  }

  private[bus] def open(ids: Iterator[Int]): Resource[IO, DesktopBus] = for {
    b <- Bus.open
    ready <- b.watch
    service <- Resource.eval(IO.blocking {
      // Bound synchronous name requests and match registration, including during reload.
      b.setCallTimeout(2000000L)
      require(b.own(name), "Waike is already running on this display")
      new DesktopBus(b, ready, ids)
    })
  } yield service
}
