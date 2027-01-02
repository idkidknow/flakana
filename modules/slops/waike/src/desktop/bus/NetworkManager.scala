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

  private def scan(bus: Bus, devices: Vector[InterfaceRef]): IO[Unit] = {
    def last(d: InterfaceRef) = property(bus, d.path, wirelessApi, "LastScan")(_.long())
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
    def waitFor(pending: Vector[(InterfaceRef, Long)]): IO[Unit] =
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
      require(NetworkDiscovery.accessPoint(bus, p.device, p.path).exists(_.sameNetwork(p)))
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
  private def update(
      bus: Bus,
      saved: WifiSaved | NetworkProfile,
      section: String,
      key: String,
      signature: String,
  )(
      value: Message => Unit
  ): Unit = {
    val path = saved match {
      case w: WifiSaved => w.path
      case p: NetworkProfile => p.path
    }
    bus.query(api, path, connectionApi, "GetSettings")(_ => ()) { source =>
      val current = NetworkDiscovery.readSettings(path, source)
      require(saved match {
        case w: WifiSaved => current.wireless.contains(w)
        case p: NetworkProfile => p.kind == LinkKind.Ethernet && p.uuid.nonEmpty && current == p
      })
      source.rewind()
      bus.call(api, path, connectionApi, "Update") { target =>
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

  private def activate(bus: Bus, profile: String, device: String): String =
    bus.query(api, path, api, "ActivateConnection") { m =>
      m.putString(profile, 'o')
      m.putString(device, 'o')
      m.putString("/", 'o')
    }(_.read('o'))

  private def ethernet(bus: Bus, ref: InterfaceRef): NetworkDevice = {
    val current = NetworkDiscovery.device(bus, ref.path)
    require(current.ref == ref && current.managed && current.kind == LinkKind.Ethernet)
    current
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
  def execute(command: NetworkCommand): IO[Option[NetworkError]] = {
    import NetworkCommand.*
    val task = Bus.system.use { bus =>
      val operation = command match {
        case Scan(devices) => scan(bus, devices)
        case Activate(p, device) =>
          IO.blocking {
            require(p.uuid.nonEmpty && NetworkDiscovery.settings(bus, p.path) == p)
            device match {
              case Some(ref) =>
                val port = ethernet(bus, ref)
                require(
                  p.kind == LinkKind.Ethernet && port.carrier && port.available.contains(p.path)
                )
              case None => require(p.kind.tunnel)
            }
            activate(bus, p.path, device.fold("/")(_.path))
          }.flatMap(activated(bus, _))
        case Deactivate(ref, device) =>
          IO.blocking {
            val link = NetworkDiscovery.active(bus, ref.path, false, false).get
            require(ref.uuid.nonEmpty && link.ref == ref)
            device match {
              case Some(port) =>
                require(link.kind == LinkKind.Ethernet && ethernet(bus, port).active == ref.path)
                // Suppress immediate automatic reconnection until the next manual activation.
                bus.call(api, port.path, api + ".Device", "Disconnect")(_ => ())
              case None =>
                require(link.kind.tunnel)
                bus.call(api, path, api, "DeactivateConnection")(_.putString(ref.path, 'o'))
            }
          }
        case WiredAuto(p, enabled) =>
          IO.blocking(update(bus, p, "connection", "autoconnect", "b")(_.putBool(enabled)))
        case Connect(p) =>
          IO.blocking {
            require(
              NetworkDiscovery.settings(bus, p.saved.path).wireless.exists(_.sameProfile(p.saved))
            )
            activate(bus, p.saved.path, p.device.path)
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
            require(NetworkDiscovery.settings(bus, s.path).wireless.contains(s))
            bus.call(api, s.path, connectionApi, "Delete")(_ => ())
          }
      }
      operation.as(Option.empty[NetworkError])
    }
    task.handleError { error =>
      val message = Option(error.getMessage).getOrElse("").toLowerCase(java.util.Locale.ROOT)
      Some(error match {
        case SaveFailed => NetworkError.Save
        case _: java.util.concurrent.TimeoutException => NetworkError.Timeout
        case _ if message.contains("denied") || message.contains("not authorized") =>
          NetworkError.Denied
        case _ =>
          command match {
            case Scan(_) => NetworkError.Scan
            case Disconnect(_) | Deactivate(_, _) => NetworkError.Disconnect
            case Activate(_, _) => NetworkError.Activation
            case Forget(_) => NetworkError.Forget
            case SetAuto(_, _) | SetPassword(_, _) | WiredAuto(_, _) => NetworkError.Update
            case _ => NetworkError.Connection
          }
      })
    }
  }

  private case object SaveFailed extends RuntimeException

  private def snapshot(bus: Bus, discovery: Option[NetworkDiscovery]): IO[NetworkInfo] =
    IO.blocking {
      var current = "/"
      var paths = Vector.empty[String]
      var radio = false
      var blocked = false
      bus.query(api, path, properties, "GetAll")(_.put(api)) { m =>
        m.fields {
          case ("WirelessEnabled", "b") => radio = m.bool()
          case ("WirelessHardwareEnabled", "b") => blocked = !m.bool()
          case ("PrimaryConnection", "o") => current = m.read('o')
          case ("ActiveConnections", "ao") => paths = m.strings('o')
        }
      }
      val links = (current +: paths).distinct.filterNot(_ == "/").flatMap { p =>
        Try(NetworkDiscovery.active(bus, p, p == current, discovery.isDefined)).toOption.flatten
      }
      val inventory = discovery.map(_.snapshot(links, radio && !blocked))
      NetworkInfo(radio, blocked, current, links, inventory)
    }

  private def changes(bus: Bus, fd: Readiness, discovery: Option[NetworkDiscovery]): IO[Unit] = {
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
      val discovery = Option.when(details)(new NetworkDiscovery(bus))
      val subscribe = IO.blocking {
        val signal = s"type='signal',sender='$api'"
        val changed = s"$signal,interface='$properties',member='PropertiesChanged'"
        bus.subscribe(s"$changed,path='$path'")
        List(activeApi, api + ".IP4Config")
          .foreach(iface => bus.subscribe(s"$changed,arg0='$iface'"))
        if (details) {
          List(
            api + ".Device",
            api + ".Device.Wired",
            wirelessApi,
            api + ".AccessPoint",
            api + ".IP6Config",
          )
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
