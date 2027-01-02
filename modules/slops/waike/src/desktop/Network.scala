package waike.desktop

final case class InterfaceRef(path: String, name: String)

enum LinkKind {
  case Ethernet, Wireless, Vpn, WireGuard, Other

  def tunnel: Boolean = this == Vpn || this == WireGuard
}

object LinkKind {
  def apply(kind: String): LinkKind = kind match {
    case "802-3-ethernet" => Ethernet
    case "802-11-wireless" => Wireless
    case "vpn" => Vpn
    case "wireguard" => WireGuard
    case _ => Other
  }
}

final case class Address(value: String, prefix: Int) {
  val local: Boolean = value.startsWith("169.254.") || (
    value.length >= 5 && value.regionMatches(true, 0, "fe", 0, 2) &&
      "89abAB".contains(value(2)) && value(4) == ':'
  )
}

final case class IPConfig(
    addresses: Vector[Address] = Vector.empty,
    gateway: String = "",
    dns: Vector[String] = Vector.empty,
) {
  def preferred: Option[String] = addresses.find(!_.local).map(_.value)
}

final case class NetworkProfile(
    path: String,
    uuid: String,
    name: String,
    kind: LinkKind,
    auto: Boolean,
    method4: String = "",
    method6: String = "",
    wireless: Option[WifiSaved] = None,
)

final case class NetworkDevice(
    ref: InterfaceRef,
    kind: LinkKind,
    active: String = "/",
    available: Vector[String] = Vector.empty,
    managed: Boolean = true,
    mac: String = "",
    mtu: Int = 0,
    speed: Int = 0,
    carrier: Boolean = true,
)

/** An active connection has its own address and route data. In particular a VPN's device may be its
 *  underlying Ethernet adapter, whose IP configuration belongs to a different link.
 */
final case class LinkRef(path: String, profile: String, uuid: String)
final case class NetworkLink(
    ref: LinkRef,
    name: String,
    kind: LinkKind,
    connecting: Boolean = false,
    default4: Boolean = false,
    default6: Boolean = false,
    ipv4: IPConfig = IPConfig(),
    ipv6: IPConfig = IPConfig(),
) {
  def address: Option[String] = ipv4.preferred.orElse(ipv6.preferred)
}

final case class NetworkInventory(
    devices: Vector[NetworkDevice],
    profiles: Vector[NetworkProfile],
    wifi: WifiNetworks,
) {
  def device(link: NetworkLink): Option[NetworkDevice] = devices.find(_.active == link.ref.path)
  def profile(link: NetworkLink): Option[NetworkProfile] =
    profiles.find(p => p.path == link.ref.profile && p.uuid == link.ref.uuid)
  def wired(device: NetworkDevice): Vector[NetworkProfile] =
    profiles.filter(p => p.kind == LinkKind.Ethernet && device.available.contains(p.path))
}

final case class NetworkInfo(
    radio: Boolean,
    blocked: Boolean,
    primaryPath: String,
    links: Vector[NetworkLink],
    inventory: Option[NetworkInventory] = None,
) {
  def details: Option[WifiNetworks] = inventory.filter(_ => radio && !blocked).map(_.wifi)
  def primary: Option[NetworkLink] = links.find(_.ref.path == primaryPath)
  def name: String = primary.fold("")(_.name)
  def wifi: Boolean = primary.exists(_.kind == LinkKind.Wireless)
  def vpn: Boolean = links.exists(l => l.kind.tunnel && !l.connecting)
  def primaryIPv4: Option[String] = primary.flatMap(_.ipv4.preferred)

  def withRadio(enabled: Boolean): NetworkInfo =
    if (enabled) copy(radio = true)
    else copy(radio = false, links = links.filterNot(_.kind == LinkKind.Wireless))
}

enum NetworkCommand {
  case Activate(profile: NetworkProfile, device: Option[InterfaceRef])
  case Deactivate(link: LinkRef, device: Option[InterfaceRef])
  case WiredAuto(profile: NetworkProfile, enabled: Boolean)
  case Scan(devices: Vector[InterfaceRef])
  case Connect(profile: WifiProfile)
  case Join(request: WifiJoin)
  case Disconnect(profile: WifiProfile)
  case SetAuto(saved: WifiSaved, enabled: Boolean)
  case SetPassword(saved: WifiSaved, password: WifiSecret)
  case Forget(saved: WifiSaved)
}

enum NetworkError {
  case Scan, Connection, Activation, Disconnect, Forget, Update, Save, Denied, Timeout
}
