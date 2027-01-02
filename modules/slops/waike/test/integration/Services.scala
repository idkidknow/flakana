//| extends: mill.script.ScalaModule.Raw
//| scalaVersion: 3.10.1
//| moduleDeps: [Bus.scala]

package integration

import Bus.*
import java.util.concurrent.ConcurrentLinkedQueue
import scala.util.Using
import scala.util.control.NonFatal
import Session.*

enum Service {
  case Player, Other, Watcher, Network
}

object Services {
  val notifications = "org.freedesktop.Notifications"
  val watcher = "org.kde.StatusNotifierWatcher"
  val player = "org.mpris.MediaPlayer2"
  val network = "org.freedesktop.NetworkManager"
  val properties = "org.freedesktop.DBus.Properties"
  val wireless = "802-11-wireless"
  val security = wireless + "-security"
  val active = network + ".Connection.Active"
  val radio = network + ".Device.Wireless"

  def apply(s: Session, service: Service)(test: Services => Unit): Unit =
    Using.resource(Bus.open(s)) { bus =>
      val peer = new Services(bus, service)
      peer.register()
      Using.resource(peer)(test)
    }
}

final class Services private (bus: Bus, service: Service) extends AutoCloseable {
  import Services.*
  private val events = new ConcurrentLinkedQueue[String]
  private def record(event: String): Unit = { events.add(event); () }
  def received(event: String): Boolean = events.contains(event)
  def expect(event: String): Unit = eventually(event, 4)(received(event))
  def count(event: String): Long = events.stream().filter(_ == event).count()

  @volatile private var running = true
  @volatile private var failure = Option.empty[Throwable]
  private var status = "Paused"
  private var position = 48000000L
  private var trayChecked = false
  private var wifi = true
  private var wired = "/Desk"
  private var vpn = false
  private var wiredAuto = true
  private val cable = "802-3-ethernet"
  private var connection = "/Atelier"
  private var state = 2
  private var scan = 100
  private var auto = true
  private var saved = false
  private var auth = Option.empty[(Long, Int)]

  private val worker = Thread
    .ofPlatform()
    .daemon()
    .unstarted(() => {
      try
        while (running) {
          bus.dispatch { m => if (m.kind == 1) handle(m) }
          auth.foreach { (due, result) =>
            if (System.nanoTime() >= due) {
              auth = None
              state = result
              changed("/Active", active)
              record(s"activation $state")
            }
          }
        }
      catch { case NonFatal(e) => failure = Some(e) }
    })

  private def register(): Unit = {
    service match {
      case Service.Watcher => bus.own(watcher)
      case Service.Network => bus.own(network)
      case Service.Other => bus.own(player + ".other")
      case Service.Player =>
        bus.own(player + ".Harbor")
        bus.call(
          watcher,
          "/StatusNotifierWatcher",
          watcher,
          "RegisterStatusNotifierItem",
          str("/Item"),
        )(_ => ())
    }
    worker.start()
  }
  def close(): Unit = {
    running = false
    worker.join()
    failure.foreach(e => throw e)
  }

  private def props(location: String, api: String): Map[String, Value] = api match {
    case "org.mpris.MediaPlayer2" =>
      Map("Identity" -> str(if (service == Service.Other) "Other" else "Harbor"))
    case "org.mpris.MediaPlayer2.Player" =>
      Map(
        "PlaybackStatus" -> str(status),
        "Position" -> number(position, 'x'),
        "CanSeek" -> bool(true),
        "CanGoPrevious" -> bool(false),
        "Metadata" -> fields(
          "xesam:title" -> str("Quiet morning"),
          "xesam:artist" -> strings("North", "South"),
          "mpris:length" -> number(180000000, 'x'),
          "mpris:trackid" -> path("/Tracks/One"),
        ),
      )
    case "org.kde.StatusNotifierItem" =>
      val argb = Array.fill(256)(Array(255, 32, 226, 76)).flatten.map(_.toByte)
      Map(
        "Title" -> str("Test tray"),
        "Menu" -> path("/Menu"),
        "IconPixmap" -> array("(iiay)", struct(number(16), number(16), bytes(argb))),
      )
    case `watcher` => Map("RegisteredStatusNotifierItems" -> strings(bus.unique + "/Item"))
    case `network` =>
      Map(
        "WirelessEnabled" -> bool(wifi),
        "PrimaryConnection" -> path(if (wifi) "/Active" else if (wired != "/") "/Lan" else "/"),
        "ActiveConnections" -> paths(
          (if (wifi) Seq("/Active")
           else
             Option.when(wired != "/")("/Lan").toSeq ++ Option.when(vpn)("/Tunnel"))*
        ),
      )
    case `active` if location == "/Lan" =>
      Map(
        "Connection" -> path(wired),
        "Id" -> str(wired.tail),
        "Uuid" -> str(wired.tail),
        "Type" -> str(cable),
        "Default" -> bool(!vpn),
        "Default6" -> bool(true),
        "State" -> uint(2),
        "Ip4Config" -> path("/IPv4"),
        "Ip6Config" -> path("/IPv6"),
      )
    case `active` if location == "/Tunnel" =>
      Map(
        "Connection" -> path("/Work"),
        "Id" -> str("Work VPN"),
        "Uuid" -> str("Work"),
        "Type" -> str("vpn"),
        "Default" -> bool(true),
        "State" -> uint(2),
        "Ip4Config" -> path("/VPNv4"),
      )
    case "org.freedesktop.NetworkManager.IP4Config" =>
      val ip = if (location == "/VPNv4") "10.42.0.6" else "192.168.50.24"
      Map(
        "AddressData" -> array("a{sv}", fields("address" -> str(ip), "prefix" -> uint(24))),
        "Gateway" -> str("192.168.50.1"),
        "NameserverData" -> array("a{sv}", fields("address" -> str("192.168.50.1"))),
      )
    case "org.freedesktop.NetworkManager.IP6Config" =>
      Map(
        "AddressData" -> array(
          "a{sv}",
          fields("address" -> str("fe80::42:39ff:fe7a:b021"), "prefix" -> uint(64)),
          fields("address" -> str("2001:db8:50::24"), "prefix" -> uint(64)),
        ),
        "Nameservers" -> array(
          "ay",
          bytes(Array[Byte](32, 1, 13, -72, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)),
        ),
      )
    case `active` =>
      Map(
        "Type" -> str(wireless),
        "Connection" -> path(connection),
        "State" -> uint(state),
        "Id" -> str(if (connection == "/Atelier") "Atelier:5G" else "Office"),
      )
    case "org.freedesktop.NetworkManager.Device.Wired" =>
      Map("Speed" -> uint(2500), "Carrier" -> bool(true))
    case "org.freedesktop.NetworkManager.Device" if location == "/Wired" =>
      Map(
        "Interface" -> str("enp5s0"),
        "DeviceType" -> uint(1),
        "Mtu" -> uint(1500),
        "HwAddress" -> str("02:42:39:7A:B0:21"),
        "ActiveConnection" -> path(if (wired == "/") "/" else "/Lan"),
        "AvailableConnections" -> paths("/Desk", "/Lab"),
      )
    case "org.freedesktop.NetworkManager.Device" =>
      Map(
        "Interface" -> str("wlan0"),
        "DeviceType" -> uint(2),
        "ActiveConnection" -> path("/Active"),
        "AvailableConnections" -> paths("/Hotspot", "/Office", "/Atelier", "/Vanished"),
      )
    case `radio` =>
      Map(
        "LastScan" -> number(scan, 'x'),
        "AccessPoints" ->
          (if (scan == 100) paths() else paths("/Secure", "/Weak", "/Open", "/BadAP")),
      )
    case "org.freedesktop.NetworkManager.AccessPoint" =>
      val secure = location != "/Open"
      val strength = Map("/Secure" -> 90, "/Weak" -> 27, "/Open" -> 60)(location)
      Map(
        "Strength" -> number(strength, 'y'),
        "Ssid" -> bytes((if (secure) "Café:5G" else "Guest").getBytes),
        "Flags" -> uint(if (secure) 1 else 0),
        "RsnFlags" -> uint(if (secure) 0x100 else 0),
        "Mode" -> uint(2),
      )
  }
  private def changed(location: String, api: String): Unit =
    bus.signal(
      location,
      properties,
      "PropertiesChanged",
      str(api),
      fields(props(location, api).toSeq*),
      strings(),
    )

  private def handle(m: Message): Unit = {
    val loc = m.location
    def ack(): Unit = bus.reply(m)
    def log(text: String): Unit = { record(text); ack() }
    m.member match {
      case _ if loc == "/BadAP" || loc == "/Vanished" => bus.error(m, 2)
      case "GetAll" =>
        val iface = m.text()
        if (iface == network && !received("network snapshot failed")) {
          // A transient read failure with no subsequent change signal.
          record("network snapshot failed")
          bus.error(m, 5)
        } else {
          bus.reply(m, fields(props(loc, iface).toSeq*))
          if (iface == network) record("network snapshot")
        }
      case "Get" =>
        // Other clients on the audio bus can query optional MPRIS properties such as DesktopEntry.
        props(loc, m.text()).get(m.text()) match {
          case Some(value) => bus.reply(m, variant(value))
          case None => bus.error(m, 2)
        }
      case "Set" =>
        assert(m.text() == network && m.text() == "WirelessEnabled")
        wifi = m.group('v')(m.int('b') != 0)
        changed(loc, network)
        log(s"wifi $wifi")
      case "Previous" => log("unsupported previous")
      case "PlayPause" =>
        status = if (status == "Paused") "Playing" else "Paused"
        bus.signal(
          loc,
          properties,
          "PropertiesChanged",
          str(m.api),
          fields("PlaybackStatus" -> str(status)),
          strings(),
        )
        log(s"status $status")
      case "SetPosition" =>
        val track = m.text('o')
        position = m.long()
        log(s"seek $track")
      case "Activate" => log("activate")
      case "AboutToShow" => bus.reply(m, bool(false))
      case "GetLayout" =>
        val parent = m.int()
        def row(id: Int, props: (String, Value)*) =
          variant(struct(number(id), fields(props*), array("v")))
        val rows = parent match {
          case 0 =>
            Seq(
              row(5, "label" -> str("Status"), "enabled" -> bool(false)),
              row(
                6,
                "label" -> str("Alerts"),
                "toggle-type" -> str("checkmark"),
                "toggle-state" -> number(if (trayChecked) 1 else 0),
              ),
              row(8, "type" -> str("separator")),
              row(9, "label" -> str("Recent"), "children-display" -> str("submenu")),
              row(7, "label" -> str("_Inspect")),
            )
          case 9 => Seq(row(10, "label" -> str("Files"), "children-display" -> str("submenu")))
          case _ => Seq(row(11, "label" -> str("A__B.pdf")))
        }
        record(s"layout $parent")
        bus.reply(m, uint(1), struct(number(parent), fields(), array("v", rows*)))
      case "Event" =>
        val id = m.int()
        if (id == 6) trayChecked = !trayChecked
        log(s"menu $id ${m.text()}")
      case "RegisterStatusNotifierHost" =>
        assert(m.text().startsWith("org.kde."))
        log("external host")
      case "GetDevices" =>
        record("list devices")
        bus.reply(m, if (wifi) paths("/Wireless") else paths("/Wireless", "/Wired"))
      case "RequestScan" =>
        assert(m.properties().isEmpty)
        scan += 1
        changed(loc, radio)
        log("requested scan")
      case "ActivateConnection" if !wifi =>
        val profile = m.text('o')
        val tunnel = profile == "/Work"
        assert(m.text('o') == (if (tunnel) "/" else "/Wired") && m.text('o') == "/")
        if (tunnel) vpn = true else wired = profile
        changed("/org/freedesktop/NetworkManager", network)
        record(s"activate $profile")
        bus.reply(m, path(if (tunnel) "/Tunnel" else "/Lan"))
      case "Disconnect" =>
        assert(loc == "/Wired")
        wired = "/"
        changed("/org/freedesktop/NetworkManager", network)
        log("disconnect wired")
      case "DeactivateConnection" if !wifi =>
        assert(m.text('o') == "/Tunnel")
        vpn = false
        changed("/org/freedesktop/NetworkManager", network)
        log("disconnect vpn")
      case "ActivateConnection" =>
        assert(wifi && m.text('o') == "/Office" && m.text('o') == "/Wireless" && m.text('o') == "/")
        connection = "/Office"
        record("connect Office")
        changed("/Active", active)
        bus.reply(m, path("/Active"))
      case "AddAndActivateConnection2" => join(m)
      case "DeactivateConnection" =>
        assert(m.text('o') == "/Active")
        state = 4
        changed("/Active", active)
        log(s"disconnect $connection")
      case "ListConnections" if !wifi => bus.reply(m, paths("/Desk", "/Lab", "/Work"))
      case "GetSettings" if Set("/Desk", "/Lab", "/Work")(loc) =>
        bus.reply(
          m,
          profile(
            "connection" -> fields(
              "id" -> str(loc.tail),
              "uuid" -> str(loc.tail),
              "type" -> str(if (loc == "/Work") "vpn" else cable),
              "autoconnect" -> bool(loc != "/Desk" || wiredAuto),
            ),
            "ipv4" -> fields("method" -> str("auto")),
          ),
        )
      case "Update" if loc == "/Desk" =>
        val settings = m.settings()
        assert(settings("ipv4")("method").str == "auto")
        wiredAuto = settings("connection")("autoconnect").bool
        bus.signal(loc, m.api, "Updated")
        log(s"wired auto $wiredAuto")
      case "ListConnections" => bus.reply(m, paths("/Away", "/Atelier", "/Office", "/Hotspot"))
      case "GetSettings" =>
        val label = Map("/Atelier" -> "Atelier:5G", "/Hotspot" -> "AAA Personal hotspot")
          .getOrElse(loc, loc.tail)
        record(s"saved $label")
        val groups = Seq(
          "connection" -> fields(
            "id" -> str(label),
            "type" -> str(wireless),
            "autoconnect" -> bool(loc != "/Office" || auto),
          ),
          wireless -> fields(
            "mode" -> str(if (loc == "/Hotspot") "ap" else "infrastructure"),
            "ssid" -> bytes(label.getBytes),
          ),
          "ipv4" -> fields("method" -> str("auto")),
        )
        val extra = Option.when(loc == "/Office")(security -> fields("key-mgmt" -> str("wpa-psk")))
        bus.reply(m, profile((groups ++ extra)*))
      case "Update" =>
        val settings = m.settings()
        assert(loc == "/Office" && settings("connection")("id").str == "Office")
        assert(
          settings("ipv4")("method").str == "auto" && settings(wireless)("ssid").str == "Office"
        )
        assert(settings(security)("key-mgmt").str == "wpa-psk")
        auto = settings("connection")("autoconnect").bool
        assert(!auto)
        settings(security).get("psk") match {
          case Some(value) =>
            assert(value.str == " new-test ")
            record("updated password")
          case None => record("updated autoconnect")
        }
        bus.signal(loc, m.api, "Updated")
        ack()
      case "Save" =>
        assert(loc == "/New")
        if (saved) {
          record("save rejected")
          bus.error(m, 13)
        } else {
          saved = true
          log("save New")
        }
      case "Delete" =>
        assert(loc == "/Away")
        log("delete Away")
      case _ => bus.error(m, 38)
    }
  }

  private def join(m: Message): Unit = {
    val settings = m.settings()
    assert(wifi && m.text('o') == "/Wireless")
    val ap = m.text('o')
    assert(m.properties()("persist").str == "volatile")
    assert(settings("connection")("permissions")(0).str.startsWith("user:"))
    val radioSettings = settings(wireless)
    assert(radioSettings("mode").str == "infrastructure")
    if (ap == "/Secure") {
      assert(
        radioSettings("ssid").str == "Café:5G" && settings(security)("key-mgmt").str == "wpa-psk"
      )
      val key = settings(security)("psk").str
      assert(Set("bad-test", "good-test")(key))
      state = 1
      // The method returns before NetworkManager reports authentication success or failure.
      auth = Some((System.nanoTime() + 200000000L, if (key == "good-test") 2 else 4))
      record("protected join")
    } else {
      assert(ap == "/" && radioSettings("hidden").bool && radioSettings("ssid").str == "Hidden")
      assert(!settings.contains(security) && !settings("connection")("autoconnect").bool)
      state = 2
      changed("/Active", active)
      record("hidden join")
    }
    bus.reply(m, path("/New"), path("/Active"), fields())
  }
}
