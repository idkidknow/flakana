package waike.desktop.bus

import scala.collection.mutable
import scala.util.Try
import waike.desktop.*

/** Owned by a single visible picker. Invalidate the changed objects instead of fetching every saved
 *  profile and access point on every signal strength change.
 */
private final class WifiDiscovery(bus: Bus) {
  import NetworkManager.*
  import WifiDiscovery.*

  private val saved = mutable.Map.empty[String, Option[WifiSaved]]
  private val points = mutable.Map.empty[String, AccessPoint]

  def invalidate(message: Message): Unit = {
    if (message.member == "NameOwnerChanged") {
      saved.clear()
      points.clear()
    } else {
      points.remove(message.path)
      saved.remove(message.path)
    }
  }

  private def ipv4(address: String): String =
    bus.query(api, address, properties, "GetAll")(_.put(api + ".IP4Config")) { m =>
      var ip = ""
      m.fields { case ("AddressData", "aa{sv}") =>
        m.array {
          m.fields { case ("address", "s") if ip.isEmpty => ip = m.read() }
        }
      }
      ip
    }

  private case class Adapter(
      device: WifiDevice,
      paths: Vector[String],
      aps: Vector[String],
      current: String,
      active: String,
      state: WifiState,
      activePoint: String,
      ip: String,
  )

  private def adapter(path: String): Option[Adapter] = {
    var name = ""
    var wifi = false
    var managed = true
    var current = "/"
    var ip = "/"
    var paths = Vector.empty[String]
    bus.query(api, path, properties, "GetAll")(_.put(api + ".Device")) { m =>
      m.fields {
        case ("DeviceType", "u") => wifi = m.unsigned() == 2
        case ("Managed", "b") => managed = m.bool()
        case ("Interface", "s") => name = m.read()
        case ("ActiveConnection", "o") => current = m.read('o')
        case ("AvailableConnections", "ao") => paths = m.strings('o')
        case ("Ip4Config", "o") => ip = m.read('o')
      }
    }
    Option.when(wifi && managed) {
      var active = "/"
      var state = WifiState.Available
      if (current != "/") Try {
        bus.query(api, current, properties, "GetAll")(_.put(activeApi)) { m =>
          m.fields {
            case ("Connection", "o") => active = m.read('o')
            case ("State", "u") =>
              state = m.unsigned() match {
                case 1 => WifiState.Connecting
                case 2 => WifiState.Connected
                case _ => WifiState.Available
              }
          }
        }
      }
      var point = "/"
      var aps = Vector.empty[String]
      Try {
        bus.query(api, path, properties, "GetAll")(_.put(wirelessApi)) { m =>
          m.fields {
            case ("ActiveAccessPoint", "o") => point = m.read('o')
            case ("AccessPoints", "ao") => aps = m.strings('o')
          }
        }
      }
      val available = (active +: paths).distinct.filterNot(_ == "/")
      val address = if (ip == "/") "" else Try(ipv4(ip)).getOrElse("")
      Adapter(
        WifiDevice(path, name),
        available,
        (point +: aps).distinct.filterNot(_ == "/"),
        current,
        active,
        state,
        point,
        address,
      )
    }
  }

  def snapshot(): WifiNetworks = {
    val adapters = bus
      .query(api, path, api, "GetDevices")(_ => ())(_.strings('o'))
      .distinct
      .flatMap(p => Try(adapter(p)).toOption.flatten)
    val all = Try(
      bus.query(api, path + "/Settings", api + ".Settings", "ListConnections")(_ => ())(
        _.strings('o')
      )
    ).getOrElse(Vector.empty)
    val paths = (all ++ adapters.flatMap(_.paths)).distinct
    val visible = adapters.flatMap(_.aps).toSet
    val known = paths.toSet
    saved.filterInPlace((p, _) => known(p))
    points.filterInPlace((p, _) => visible(p))
    // An object may disappear at any point between enumeration and GetAll/GetSettings.
    val profiles = paths.flatMap { p =>
      Try(saved.getOrElseUpdate(p, settings(bus, p))).toOption.flatten
    }
    val nearby = adapters.flatMap { a =>
      a.aps.flatMap { p =>
        points.get(p).filter(_.device == a.device).orElse {
          Try(accessPoint(bus, a.device, p)).toOption.flatten.map { ap =>
            points.update(p, ap)
            ap
          }
        }
      }
    }
    val choices = adapters.flatMap { a =>
      a.paths.flatMap(p =>
        saved.get(p).flatten.map { s =>
          if (s.path == a.active)
            WifiProfile(s, a.device, a.state, a.current, points.get(a.activePoint), a.ip)
          else WifiProfile(s, a.device, WifiState.Available)
        }
      )
    }
    WifiNetworks.merge(adapters.map(_.device), choices, nearby, profiles)
  }
}

private object WifiDiscovery {
  import NetworkManager.*

  def settings(bus: Bus, address: String): Option[WifiSaved] =
    bus.query(api, address, connectionApi, "GetSettings")(_ => ())(readSettings(address, _))

  def readSettings(address: String, m: Message): Option[WifiSaved] = {
    var id = ""
    var uuid = ""
    var wifi = false
    var client = true
    var ssid = Vector.empty[Byte]
    var auto = true
    var security = WifiSecurity.Open
    m.array {
      m.enter('e') {
        m.read() match {
          case "connection" =>
            m.fields {
              case ("type", "s") => wifi = m.read() == wireless
              case ("uuid", "s") => uuid = m.read()
              case ("id", "s") => id = m.read().take(128)
              case ("autoconnect", "b") => auto = m.bool()
            }
          case `wireless` =>
            m.fields {
              case ("mode", "s") => client = m.read() == "infrastructure"
              case ("ssid", "ay") => ssid = m.bytes()
            }
          case `securitySetting` =>
            security = WifiSecurity.Unsupported
            m.fields { case ("key-mgmt", "s") => security = WifiSecurity.saved(m.read()) }
          case _ => m.skip()
        }
      }
    }
    Option.when(client && wifi && id.nonEmpty)(WifiSaved(address, id, ssid, security, auto, uuid))
  }

  def accessPoint(bus: Bus, device: WifiDevice, address: String): Option[AccessPoint] =
    bus.query(api, address, properties, "GetAll")(_.put(api + ".AccessPoint")) { m =>
      var mode = 0
      var flags = -1
      var wpa = 0
      var rsn = 0
      var strength = 0
      var frequency = 0
      var bssid = ""
      var ssid = Vector.empty[Byte]
      m.fields {
        case ("Mode", "u") => mode = m.unsigned()
        case ("Flags", "u") => flags = m.unsigned()
        case ("WpaFlags", "u") => wpa = m.unsigned()
        case ("RsnFlags", "u") => rsn = m.unsigned()
        case ("Strength", "y") => strength = m.int('y').min(100)
        case ("Frequency", "u") => frequency = m.unsigned()
        case ("HwAddress", "s") => bssid = m.read()
        case ("Ssid", "ay") => ssid = m.bytes()
      }
      Option.when(mode == 2 && ssid.size <= 32 && ssid.exists(_ != 0))(
        AccessPoint(
          address,
          device,
          ssid,
          WifiSecurity.advertised(flags, wpa, rsn),
          strength,
          frequency,
          bssid,
          (rsn & 0x400) != 0,
        )
      )
    }

}
