package waike.desktop.bus

import scala.collection.mutable
import scala.util.Try
import waike.desktop.*

/** Only the open panel enumerates devices, saved profiles and nearby APs. Cache the latter two by
 *  object path, invalidating them on PropertiesChanged, Updated and Removed.
 */
private final class NetworkDiscovery(bus: Bus) {
  import NetworkManager.*
  import NetworkDiscovery.*

  private val saved = mutable.Map.empty[String, NetworkProfile]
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

  private case class Adapter(device: NetworkDevice, aps: Vector[String], activePoint: String)

  private def adapter(d: NetworkDevice): Adapter = {
    var point = "/"
    var aps = Vector.empty[String]
    Try {
      bus.query(api, d.ref.path, properties, "GetAll")(_.put(wirelessApi)) { m =>
        m.fields {
          case ("ActiveAccessPoint", "o") => point = m.read('o')
          case ("AccessPoints", "ao") => aps = m.strings('o')
        }
      }
    }
    Adapter(d, (point +: aps).distinct.filterNot(_ == "/"), point)
  }

  def snapshot(links: Vector[NetworkLink], radio: Boolean): NetworkInventory = {
    val devices = bus
      .query(api, path, api, "GetDevices")(_ => ())(_.strings('o'))
      .distinct
      .flatMap(p => Try(device(bus, p)).toOption)
      .sortBy(_.ref.name)
    val wifi = devices.filter(d => d.managed && d.kind == LinkKind.Wireless)
    val adapters = if (radio) wifi.map(adapter) else Vector.empty
    val all = Try(
      bus.query(api, path + "/Settings", api + ".Settings", "ListConnections")(_ => ())(
        _.strings('o')
      )
    ).getOrElse(Vector.empty)
    val paths =
      (all ++ devices.flatMap(_.available) ++ links.map(_.ref.profile)).distinct.filterNot(_ == "/")
    val visible = adapters.flatMap(_.aps).toSet
    val known = paths.toSet
    saved.filterInPlace((p, _) => known(p))
    points.filterInPlace((p, _) => visible(p))
    // Objects may disappear at any point between enumeration and GetAll/GetSettings.
    val profiles = paths
      .flatMap { p =>
        Try(saved.getOrElseUpdate(p, settings(bus, p))).toOption
      }
      .sortBy(_.name)
    val nearby = adapters.flatMap { a =>
      a.aps.flatMap { p =>
        points.get(p).filter(_.device == a.device.ref).orElse {
          Try(accessPoint(bus, a.device.ref, p)).toOption.flatten.map { ap =>
            points.update(p, ap)
            ap
          }
        }
      }
    }
    val choices = adapters.flatMap { a =>
      val active = links.find(_.ref.path == a.device.active)
      (active.map(_.ref.profile).toVector ++ a.device.available).distinct.flatMap { p =>
        saved.get(p).flatMap(_.wireless).map { s =>
          active.filter(_.ref.profile == s.path) match {
            case Some(link) =>
              val state = if (link.connecting) WifiState.Connecting else WifiState.Connected
              WifiProfile(s, a.device.ref, state, link.ref.path, points.get(a.activePoint))
            case None => WifiProfile(s, a.device.ref, WifiState.Available)
          }
        }
      }
    }
    NetworkInventory(
      devices,
      profiles,
      WifiNetworks.merge(wifi.map(_.ref), choices, nearby, profiles.flatMap(_.wireless)),
    )
  }
}

private object NetworkDiscovery {
  import NetworkManager.*

  def device(bus: Bus, address: String): NetworkDevice = {
    var name = ""
    var kind = LinkKind.Other
    var managed = true
    var current = "/"
    var mac = ""
    var mtu = 0
    var speed = 0
    var carrier = true
    var paths = Vector.empty[String]
    bus.query(api, address, properties, "GetAll")(_.put(api + ".Device")) { m =>
      m.fields {
        case ("DeviceType", "u") =>
          kind = m.unsigned() match {
            case 1 => LinkKind.Ethernet
            case 2 => LinkKind.Wireless
            case _ => LinkKind.Other
          }
        case ("Managed", "b") => managed = m.bool()
        case ("Interface", "s") => name = m.read()
        case ("HwAddress", "s") => mac = m.read()
        case ("Mtu", "u") => mtu = m.unsigned()
        case ("ActiveConnection", "o") => current = m.read('o')
        case ("AvailableConnections", "ao") => paths = m.strings('o')
      }
    }
    if (kind == LinkKind.Ethernet) Try {
      bus.query(api, address, properties, "GetAll")(_.put(api + ".Device.Wired")) { m =>
        m.fields {
          case ("Speed", "u") => speed = m.unsigned()
          case ("Carrier", "b") => carrier = m.bool()
          case ("HwAddress", "s") => mac = m.read()
        }
      }
    }
    NetworkDevice(
      InterfaceRef(address, name),
      kind,
      current,
      paths,
      managed,
      mac,
      mtu,
      speed,
      carrier,
    )
  }

  private def ip(bus: Bus, path: String, family: Int): IPConfig = {
    if (path == "/") return IPConfig()
    Try(bus.query(api, path, properties, "GetAll")(_.put(api + s".IP${family}Config")) { m =>
      val addresses = Vector.newBuilder[Address]
      var gateway = ""
      val dns = Vector.newBuilder[String]
      m.fields {
        case ("AddressData", "aa{sv}") =>
          m.array {
            var ip = ""
            var prefix = -1
            m.fields {
              case ("address", "s") => ip = m.read()
              case ("prefix", "u") => prefix = m.unsigned()
            }
            if (ip.nonEmpty) addresses += Address(ip, prefix)
          }
        case ("Gateway", "s") => gateway = m.read()
        case ("NameserverData", "aa{sv}") =>
          m.array { m.fields { case ("address", "s") => dns += m.read() } }
        case ("Nameservers", "aay") =>
          m.array {
            val bytes = m.bytes()
            if (bytes.size == 16) dns += ipv6(bytes)
          }
      }
      IPConfig(addresses.result().distinct, gateway, dns.result().filter(_.nonEmpty).distinct)
    }).getOrElse(IPConfig())
  }

  // IP6Config.Nameservers is an array of 16-byte addresses in network byte order.
  private def ipv6(bytes: Vector[Byte]): String = {
    val words = bytes
      .grouped(2)
      .map(pair => (((pair.head & 255) << 8) | (pair.last & 255)).toHexString)
      .toVector
    val (at, count) =
      words.indices.map(i => i -> words.drop(i).takeWhile(_ == "0").size).maxBy(_._2)
    if (count < 2) words.mkString(":")
    else words.take(at).mkString(":") + "::" + words.drop(at + count).mkString(":")
  }

  def active(bus: Bus, address: String, primary: Boolean, details: Boolean): Option[NetworkLink] = {
    var id = ""
    var uuid = ""
    var profile = "/"
    var kind = ""
    var state = 0
    var default4 = false
    var default6 = false
    var v4 = "/"
    var v6 = "/"
    bus.query(api, address, properties, "GetAll")(_.put(activeApi)) { m =>
      m.fields {
        case ("Id", "s") => id = m.read().take(128)
        case ("Uuid", "s") => uuid = m.read()
        case ("Type", "s") => kind = m.read()
        case ("Connection", "o") => profile = m.read('o')
        case ("State", "u") => state = m.unsigned()
        case ("Default", "b") => default4 = m.bool()
        case ("Default6", "b") => default6 = m.bool()
        case ("Ip4Config", "o") => v4 = m.read('o')
        case ("Ip6Config", "o") => v6 = m.read('o')
      }
    }
    Option.when((state == 1 || state == 2) && kind != "loopback") {
      NetworkLink(
        LinkRef(address, profile, uuid),
        id,
        LinkKind(kind),
        state == 1,
        default4,
        default6,
        if (primary || details) ip(bus, v4, 4) else IPConfig(),
        if (details) ip(bus, v6, 6) else IPConfig(),
      )
    }
  }

  def settings(bus: Bus, address: String): NetworkProfile =
    bus.query(api, address, connectionApi, "GetSettings")(_ => ())(readSettings(address, _))

  def readSettings(address: String, m: Message): NetworkProfile = {
    var id = ""
    var uuid = ""
    var kind = LinkKind.Other
    var method4 = ""
    var method6 = ""
    var client = true
    var ssid = Vector.empty[Byte]
    var auto = true
    var security = WifiSecurity.Open
    m.array {
      m.enter('e') {
        m.read() match {
          case "connection" =>
            m.fields {
              case ("type", "s") => kind = LinkKind(m.read())
              case ("uuid", "s") => uuid = m.read()
              case ("id", "s") => id = m.read().take(128)
              case ("autoconnect", "b") => auto = m.bool()
            }
          case "ipv4" => m.fields { case ("method", "s") => method4 = m.read() }
          case "ipv6" => m.fields { case ("method", "s") => method6 = m.read() }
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
    val wifi = Option.when(client && kind == LinkKind.Wireless && id.nonEmpty)(
      WifiSaved(address, id, ssid, security, auto, uuid)
    )
    NetworkProfile(address, uuid, id, kind, auto, method4, method6, wifi)
  }

  def accessPoint(bus: Bus, device: InterfaceRef, address: String): Option[AccessPoint] =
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
