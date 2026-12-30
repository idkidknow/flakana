package waike.desktop.bus

import cats.effect.IO
import fs2.Stream
import scala.concurrent.duration.*
import scala.scalanative.unsafe.fromCString
import scala.util.Try
import waike.bindings.Gio
import waike.desktop.*
import waike.platform.Readiness

/** The monitor and each user action have independent system bus connections. */
private[waike] object NetworkManager {
  private[bus] val api = "org.freedesktop.NetworkManager"
  private[bus] val path = "/org/freedesktop/NetworkManager"
  private[bus] val properties = "org.freedesktop.DBus.Properties"
  private[bus] val wirelessApi = api + ".Device.Wireless"
  private[bus] val activeApi = api + ".Connection.Active"
  private[bus] val connectionApi = api + ".Settings.Connection"
  private[bus] val wireless = "802-11-wireless"
  private[bus] val securitySetting = "802-11-wireless-security"

  def radio(enabled: Boolean): IO[Unit] = Bus.system.use { bus =>
    IO.blocking(bus.call(api, path, properties, "Set") { m =>
      m.put(api)
      m.put("WirelessEnabled")
      m.group('v', "b")(m.putBool(enabled))
    })
  }

  private def property[A](bus: Bus, path: String, iface: String, key: String)(
      read: Message => A
  ): A = bus.query(api, path, properties, "Get") { m =>
    m.put(iface)
    m.put(key)
  } { m =>
    var result = Option.empty[A]
    m.enter('v') { result = Some(read(m)) }
    result.get
  }

  private def scan(bus: Bus, devices: Vector[WifiDevice]): IO[Unit] = {
    def last(d: WifiDevice) = property(bus, d.path, wirelessApi, "LastScan")(_.long())
    val start = IO.blocking {
      require(devices.nonEmpty)
      devices.map { d =>
        Try {
          val before = last(d)
          bus.call(api, d.path, wirelessApi, "RequestScan")(_.group('a', "{sv}")(()))
          d -> before
        }
      }
    }
    // A successful RequestScan only means the request was accepted.
    def waitFor(pending: Vector[(WifiDevice, Long)]): IO[Unit] =
      IO.sleep(400.millis) *> IO.blocking(pending.filter((d, t) => last(d) == t)).flatMap { rest =>
        if (rest.isEmpty) IO.unit else waitFor(rest)
      }
    start.flatMap { attempts =>
      val accepted = attempts.flatMap(_.toOption)
      if (accepted.isEmpty) IO.raiseError(attempts.head.failed.get)
      else waitFor(accepted).timeout(20.seconds)
    }
  }

  private def join(bus: Bus, request: WifiJoin): (String, String) = {
    require(request.valid)
    request.point.foreach { p =>
      require(WifiDiscovery.accessPoint(bus, p.device, p.path).exists(_.sameNetwork(p)))
    }
    val username = fromCString(Gio.g_get_user_name())
    require(username.nonEmpty && !username.contains(':'))
    bus.query(api, path, api, "AddAndActivateConnection2") { m =>
      def setting(name: String)(body: => Unit): Unit = m.group('e', "sa{sv}") {
        m.put(name)
        m.group('a', "{sv}")(body)
      }
      def field(key: String, signature: String)(value: => Unit): Unit = m.group('e', "sv") {
        m.put(key)
        m.group('v', signature)(value)
      }
      m.group('a', "{sa{sv}}") {
        setting("connection") {
          field("type", "s")(m.put(wireless))
          field("permissions", "as")(m.group('a', "s")(m.put(s"user:$username:")))
          field("autoconnect", "b")(m.putBool(request.autoConnect))
        }
        setting(wireless) {
          field("mode", "s")(m.put("infrastructure"))
          field("ssid", "ay")(m.putBytes(request.ssid))
          if (request.point.isEmpty) field("hidden", "b")(m.putBool(true))
        }
        if (request.security != WifiSecurity.Open) setting(securitySetting) {
          field("key-mgmt", "s")(m.put(request.security.keyManagement))
          if (request.security.password) field("psk", "s")(m.put(request.secret.value))
        }
      }
      m.putString(request.device.path, 'o')
      m.putString(request.point.fold("/")(_.path), 'o')
      // NetworkManager discards unsuccessful attempts, including incorrect passphrases.
      m.group('a', "{sv}")(field("persist", "s")(m.put("volatile")))
    }(m => m.read('o') -> m.read('o'))
  }

  /** GetSettings omits secrets. Keep the other settings and their exact variant signatures,
   *  including IP routes, permissions and any agent ownership flags.
   */
  private def update(bus: Bus, saved: WifiSaved, section: String, key: String, signature: String)(
      value: Message => Unit
  ): Unit = {
    bus.query(api, saved.path, connectionApi, "GetSettings")(_ => ()) { source =>
      require(WifiDiscovery.readSettings(saved.path, source).contains(saved))
      source.rewind()
      bus.call(api, saved.path, connectionApi, "Update") { target =>
        var changed = false
        target.group('a', "{sa{sv}}") {
          source.array {
            source.enter('e') {
              val name = source.read()
              target.group('e', "sa{sv}") {
                target.put(name)
                if (name != section) target.copyValue(source)
                else
                  target.group('a', "{sv}") {
                    source.array {
                      source.enter('e') {
                        val field = source.read()
                        if (field == key) source.skip()
                        else
                          target.group('e', "sv") {
                            target.put(field)
                            target.copyValue(source)
                          }
                      }
                    }
                    target.group('e', "sv") {
                      target.put(key)
                      target.group('v', signature)(value(target))
                    }
                    changed = true
                  }
              }
            }
          }
        }
        require(changed)
      }
    }
  }

  private def activated(bus: Bus, active: String): IO[Unit] = {
    def check: IO[Unit] =
      IO.blocking(property(bus, active, activeApi, "State")(_.unsigned())).flatMap {
        case 2 => IO.unit
        case 1 => IO.sleep(350.millis) *> IO.defer(check)
        case _ => IO.raiseError(new java.io.IOException("Activation failed"))
      }
    check.timeout(65.seconds)
  }

  // Never propagate D-Bus error text from a request containing credentials to logs or toasts.
  def execute(command: WifiCommand): IO[Option[WifiError]] = {
    import WifiCommand.*
    val task = Bus.system.use { bus =>
      val operation = command match {
        case Scan(devices) => scan(bus, devices)
        case Connect(p) =>
          IO.blocking {
            require(WifiDiscovery.settings(bus, p.saved.path).exists(_.sameProfile(p.saved)))
            bus.query(api, path, api, "ActivateConnection") { m =>
              m.putString(p.saved.path, 'o')
              m.putString(p.device.path, 'o')
              m.putString("/", 'o')
            }(_.read('o'))
          }.flatMap(activated(bus, _))
        case Join(request) =>
          IO.blocking(join(bus, request)).flatMap { (profile, active) =>
            activated(bus, active) *>
              IO.blocking(bus.call(api, profile, connectionApi, "Save")(_ => ()))
                .adaptError { case _ => SaveFailed }
          }
        case Disconnect(p) =>
          IO.blocking {
            require(property(bus, p.active, activeApi, "Connection")(_.read('o')) == p.saved.path)
            bus.call(api, path, api, "DeactivateConnection")(_.putString(p.active, 'o'))
          }
        case SetAuto(s, enabled) =>
          IO.blocking(update(bus, s, "connection", "autoconnect", "b")(_.putBool(enabled)))
        case SetPassword(s, password) =>
          IO.blocking {
            require(s.security.password && s.security.accepts(password.value))
            update(bus, s, securitySetting, "psk", "s")(_.put(password.value))
          }
        case Forget(s) =>
          IO.blocking {
            require(WifiDiscovery.settings(bus, s.path).contains(s))
            bus.call(api, s.path, connectionApi, "Delete")(_ => ())
          }
      }
      operation.as(Option.empty[WifiError])
    }
    task.handleError { error =>
      val message = Option(error.getMessage).getOrElse("").toLowerCase(java.util.Locale.ROOT)
      Some(error match {
        case SaveFailed => WifiError.Save
        case _: java.util.concurrent.TimeoutException => WifiError.Timeout
        case _ if message.contains("denied") || message.contains("not authorized") =>
          WifiError.Denied
        case _ =>
          command match {
            case Scan(_) => WifiError.Scan
            case Disconnect(_) => WifiError.Disconnect
            case Forget(_) => WifiError.Forget
            case SetAuto(_, _) | SetPassword(_, _) => WifiError.Update
            case _ => WifiError.Connection
          }
      })
    }
  }

  private case object SaveFailed extends RuntimeException

  private def snapshot(bus: Bus, discovery: Option[WifiDiscovery]): IO[NetworkInfo] = IO.blocking {
    var current = "/"
    var wifi = false
    var radio = false
    var blocked = false
    bus.query(api, path, properties, "GetAll")(_.put(api)) { m =>
      m.fields {
        case ("WirelessEnabled", "b") => radio = m.bool()
        case ("WirelessHardwareEnabled", "b") => blocked = !m.bool()
        case ("PrimaryConnection", "o") => current = m.read('o')
        case ("PrimaryConnectionType", "s") => wifi = m.read() == wireless
      }
    }
    val label =
      if (current == "/") ""
      else Try(property(bus, current, activeApi, "Id")(_.read().take(128))).getOrElse("")
    val choices = discovery.filter(_ => radio && !blocked).map(_.snapshot())
    NetworkInfo(label, wifi, radio, blocked, choices)
  }

  private def changes(bus: Bus, fd: Readiness, discovery: Option[WifiDiscovery]): IO[Unit] = {
    def drain = IO {
      var dirty = false
      var left = 64
      while (
        left > 0 && bus.process { message =>
          if (message.kind == 4) {
            discovery.foreach(_.invalidate(message))
            dirty = true
          }
        }
      ) left -= 1
      // A burst may still be buffered inside sd-bus. Don't sleep on the fd in that case.
      dirty || left == 0
    }
    def poll: IO[Unit] = drain.flatMap { changed =>
      if (changed) IO.sleep(120.millis) *> drain.void else fd.readable *> IO.defer(poll)
    }
    poll
  }

  def events(details: Boolean): Stream[IO, Option[NetworkInfo]] = {
    val connection = for {
      bus <- Bus.system
      ready <- bus.watch
    } yield (bus, ready)
    val stream = Stream.resource(connection).flatMap { (bus, ready) =>
      val discovery = Option.when(details)(new WifiDiscovery(bus))
      val subscribe = IO.blocking {
        val signal = s"type='signal',sender='$api'"
        val changed = s"$signal,interface='$properties',member='PropertiesChanged'"
        bus.subscribe(s"$changed,path='$path'")
        if (details) {
          List(api + ".Device", wirelessApi, activeApi, api + ".AccessPoint", api + ".IP4Config")
            .foreach(iface => bus.subscribe(s"$changed,arg0='$iface'"))
          List(wirelessApi, api + ".Settings", connectionApi, api)
            .foreach(iface => bus.subscribe(s"$signal,interface='$iface'"))
        }
        bus.subscribe(
          s"type='signal',sender='org.freedesktop.DBus',interface='org.freedesktop.DBus',member='NameOwnerChanged',arg0='$api'"
        )
      }
      val fetch = snapshot(bus, discovery).map(Option(_)).handleError(_ => None)
      // A failed snapshot need not be followed by a signal. Keep listening for a restart
      // while scheduling a retry only for failed reads.
      val changed = changes(bus, ready, discovery)
      Stream.exec(subscribe) ++ Stream.eval(fetch).flatMap { initial =>
        Stream.iterateEval(initial) { previous =>
          val wait = if (previous.isEmpty) changed.timeoutTo(3.seconds, IO.unit) else changed
          wait *> fetch
        }
      }
    }
    (stream.handleErrorWith(_ => Stream.emit(None)) ++ Stream.sleep_[IO](30.seconds)).repeat
      .changesBy(identity)(using cats.Eq.fromUniversalEquals)
  }
}
