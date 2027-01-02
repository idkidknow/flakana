package waike.desktop

import java.nio.charset.StandardCharsets.UTF_8

enum WifiState {
  case Available, Connecting, Connected
}

enum WifiSecurity(val keyManagement: String) {
  case Open extends WifiSecurity("")
  case Personal extends WifiSecurity("wpa-psk")
  case Sae extends WifiSecurity("sae")
  case EnhancedOpen extends WifiSecurity("owe")
  case Enterprise extends WifiSecurity("wpa-eap")
  case Unsupported extends WifiSecurity("")

  def password: Boolean = this == Personal || this == Sae
  def supported: Boolean = this != Enterprise && this != Unsupported

  def accepts(secret: String): Boolean = !secret.exists(_.isControl) && (this match {
    case Personal =>
      val n = secret.getBytes(UTF_8).length
      (n >= 8 && n <= 63) || (secret.length == 64 && secret
        .forall(c => "0123456789abcdefABCDEF".contains(c)))
    case Sae => secret.nonEmpty
    case _ => supported && secret.isEmpty
  })
}

object WifiSecurity {
  // NM80211ApSecurityFlags. A mixed WPA2/WPA3 AP also works with a saved SAE profile.
  def advertised(flags: Int, wpa: Int, rsn: Int): WifiSecurity = {
    val keys = wpa | rsn
    if ((keys & 0x100) != 0) Personal
    else if ((keys & 0x400) != 0) Sae
    else if ((keys & 0x2200) != 0) Enterprise
    else if ((keys & 0x1800) != 0) EnhancedOpen
    else if ((flags & 1) == 0 && keys == 0) Open
    else Unsupported
  }

  def saved(method: String): WifiSecurity = method match {
    case "" => Open
    case "sae" => Sae
    case "wpa-psk" => Personal
    case "owe" => EnhancedOpen
    case "wpa-eap" | "wpa-eap-suite-b-192" | "ieee8021x" => Enterprise
    case _ => Unsupported
  }
}

final case class AccessPoint(
    path: String,
    device: InterfaceRef,
    ssid: Vector[Byte],
    security: WifiSecurity,
    strength: Int,
    frequency: Int,
    bssid: String,
    sae: Boolean = false,
) {
  def name: String = new String(ssid.toArray, UTF_8).map(c => if (c.isControl) '�' else c)
  def band: String =
    if (frequency >= 5925) "6 GHz"
    else if (frequency >= 4900) "5 GHz"
    else if (frequency > 0) "2.4 GHz"
    else ""
  def matches(saved: WifiSaved): Boolean = ssid == saved.ssid &&
    (security == saved.security || (sae && saved.security == WifiSecurity.Sae))
  def sameNetwork(other: AccessPoint): Boolean =
    device == other.device && ssid == other.ssid && security == other.security
}

final case class WifiSaved(
    path: String,
    name: String,
    ssid: Vector[Byte],
    security: WifiSecurity,
    autoConnect: Boolean,
    uuid: String = "",
) {
  def sameProfile(other: WifiSaved): Boolean = path == other.path && uuid == other.uuid &&
    ssid == other.ssid && security == other.security && name == other.name
}

final case class WifiProfile(
    saved: WifiSaved,
    device: InterfaceRef,
    state: WifiState,
    active: String = "/",
    point: Option[AccessPoint] = None,
) {
  def key: String = device.path + ":" + saved.path
}

final case class WifiNetworks(
    devices: Vector[InterfaceRef],
    profiles: Vector[WifiProfile],
    nearby: Vector[AccessPoint],
    saved: Vector[WifiSaved],
)

object WifiNetworks {
  def merge(
      devices: Vector[InterfaceRef],
      profiles: Vector[WifiProfile],
      points: Vector[AccessPoint],
      saved: Vector[WifiSaved],
  ): WifiNetworks = {
    // Keep raw SSIDs. Different byte sequences can render as the same string.
    val sorted = points.sortBy(p => (-p.strength, p.path))
    val available = profiles
      .map { profile =>
        val point = profile.point.orElse(
          sorted.find(p => p.device == profile.device && p.matches(profile.saved))
        )
        profile.copy(point = point)
      }
      .sortBy(p => (-p.state.ordinal, -p.point.fold(0)(_.strength), p.saved.name, p.device.name))
    val other = sorted
      .filterNot(p => available.exists(a => a.device == p.device && p.matches(a.saved)))
      .distinctBy(p => (p.device, p.ssid, p.security))
    WifiNetworks(devices, available, other, saved.sortBy(_.name))
  }
}

/** Never include a passphrase in the string representation of a message, effect or model. */
final class WifiSecret(val value: String) {
  override def toString: String = "<redacted>"
}

final case class WifiJoin(
    device: InterfaceRef,
    ssid: Vector[Byte],
    security: WifiSecurity,
    point: Option[AccessPoint],
    secret: WifiSecret,
    autoConnect: Boolean,
) {
  def valid: Boolean = ssid.nonEmpty && ssid.size <= 32 &&
    security.accepts(secret.value) && point.forall(p =>
      p.device == device && p.ssid == ssid && p.security == security
    )
}
