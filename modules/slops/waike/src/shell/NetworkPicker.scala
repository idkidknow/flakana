package waike.shell

import java.nio.charset.StandardCharsets.UTF_8
import waike.desktop.*
import waike.ui.Key

enum NetworkEdit {
  case ToggleWireless, ToggleInterfaces, ToggleTunnels
  case Inspect(link: LinkRef)
  case Port(device: InterfaceRef)
  case Activate(profile: NetworkProfile, device: Option[InterfaceRef])
  case Deactivate(link: LinkRef)
  case Auto(profile: NetworkProfile)
  case Back, Saved, Scan, Hidden, NextDevice, NextSecurity, ToggleAuto, Submit
  case Select(point: AccessPoint)
  case Name(value: String)
  case Password(value: WifiSecret)
  case Connect(profile: WifiProfile)
  case Details(saved: WifiSaved, device: Option[InterfaceRef])
  case Disconnect, ChangePassword, AskForget, Forget
}

enum NetworkPage {
  case Overview, Saved
  case Connection(link: LinkRef)
  case Ethernet(device: InterfaceRef)
  case Details(saved: WifiSaved, device: Option[InterfaceRef], confirm: Boolean)
  case Join(form: WifiForm)
  case Password(saved: WifiSaved, device: Option[InterfaceRef], value: WifiSecret)
}

final case class WifiForm(
    device: InterfaceRef,
    point: Option[AccessPoint] = None,
    name: String = "",
    security: WifiSecurity = WifiSecurity.Personal,
    password: WifiSecret = new WifiSecret(""),
    autoConnect: Boolean = true,
) {
  def ssid = point.fold(name.getBytes(UTF_8).toVector)(_.ssid)
  def request(networks: WifiNetworks): Option[WifiJoin] = {
    val visible = point.flatMap(p => networks.nearby.find(_.sameNetwork(p)))
    val join = WifiJoin(device, ssid, security, visible, password, autoConnect)
    Option.when(
      point.isDefined == visible.isDefined && networks.devices.contains(device) && join.valid
    )(join)
  }
}

enum NetworkActivity {
  case Scanning, Connecting, Disconnecting, Forgetting, Updating
}

final case class NetworkPicker(
    page: NetworkPage = NetworkPage.Overview,
    pending: Option[(Long, NetworkActivity)] = None,
    error: Option[NetworkError] = None,
    wireless: Option[Boolean] = None,
    interfaces: Boolean = false,
    tunnels: Boolean = false,
) {
  import NetworkPage.*

  def expanded(info: NetworkInfo): Boolean =
    info.radio && !info.blocked && wireless.getOrElse(info.primary.isEmpty || info.wifi)

  def busy = pending.exists(_._2 != NetworkActivity.Scanning)
  def connecting = pending.exists(_._2 == NetworkActivity.Connecting)

  def key(key: Key, editing: Boolean): Option[Message] = key match {
    case Key.Escape if page != Overview => Some(Message.Network(NetworkEdit.Back))
    case Key.Backspace if !editing && page != Overview => Some(Message.Network(NetworkEdit.Back))
    case Key.Enter if editing => Some(Message.Network(NetworkEdit.Submit))
    case _ => None
  }

  def focus: Option[String] = page match {
    case Join(f) if !busy && f.point.isEmpty && error.isEmpty => Some("ssid")
    case Join(f) if !busy && f.security.password => Some("password")
    case Join(f) if !busy && f.security.supported => Some("join")
    case Password(_, _, _) if !busy => Some("password")
    case Details(_, _, true) => Some("cancel")
    case _ => None
  }

  def completed(token: Long, problem: Option[NetworkError]): NetworkPicker = pending match {
    case Some((`token`, NetworkActivity.Scanning)) if page != Overview => copy(pending = None)
    case Some((`token`, activity)) =>
      val next = (activity, page) match {
        case (NetworkActivity.Connecting, Join(_))
            if problem.isEmpty || problem.contains(NetworkError.Save) =>
          Overview
        case (NetworkActivity.Updating, Password(s, d, _)) if problem.isEmpty =>
          Details(s, d, false)
        case (NetworkActivity.Forgetting, Details(_, device, _)) if problem.isEmpty =>
          if (device.isEmpty) Saved else Overview
        case _ => page
      }
      copy(page = next, pending = None, error = problem)
    case _ => this
  }

  def reconcile(network: Option[NetworkInfo]): NetworkPicker = {
    if (network.isEmpty) return NetworkPicker()
    page match {
      case Overview => return this
      case Connection(ref) =>
        return if (network.exists(_.links.exists(_.ref == ref))) this else copy(page = Overview)
      case Ethernet(ref) =>
        return if (
          network
            .flatMap(_.inventory)
            .exists(_.devices.exists(d => d.ref == ref && d.managed && d.active == "/"))
        ) this
        else copy(page = Overview)
      case _ => ()
    }
    val details = network.flatMap(_.details)
    details match {
      case None => NetworkPicker()
      case Some(n) =>
        page match {
          case Join(f) if !n.devices.contains(f.device) => NetworkPicker()
          case Password(s, _, _) if !n.saved.contains(s) => NetworkPicker()
          case Details(s, d, confirm) if !n.saved.contains(s) =>
            n.saved.find(_.sameProfile(s)) match {
              case Some(current) => copy(page = Details(current, d, confirm))
              case None => copy(page = if (d.isEmpty) Saved else Overview)
            }
          case _ => this
        }
    }
  }

  def update(edit: NetworkEdit, info: NetworkInfo, now: Long): (NetworkPicker, List[Effect]) = {
    val ignore = (this, List.empty[Effect])
    def show(next: NetworkPage) = (copy(page = next, error = None), Nil)
    def perform(command: NetworkCommand, activity: NetworkActivity, next: NetworkPage = page) =
      (
        copy(page = next, pending = Some(now -> activity), error = None),
        List(Effect.NetworkRequest(now, command)),
      )

    def dispatch(): (NetworkPicker, List[Effect]) = {
      if (edit == NetworkEdit.Back) page match {
        case Password(s, d, _) => show(Details(s, d, false))
        case Details(s, d, true) => show(Details(s, d, false))
        case Details(_, None, _) => show(Saved)
        case _ => show(Overview)
      }
      else
        info.inventory.fold(ignore) { inventory =>
          val link = page match {
            case Connection(ref) => info.links.find(_.ref == ref)
            case _ => None
          }
          val port = page match {
            case Ethernet(ref) => inventory.devices.find(_.ref == ref)
            case _ => link.flatMap(inventory.device)
          }
          val wired = port.filter(d => d.kind == LinkKind.Ethernet && d.managed)
          (page, edit) match {
            case (Overview, NetworkEdit.ToggleWireless) if info.radio && !info.blocked =>
              (copy(wireless = Some(!expanded(info))), Nil)
            case (Overview, NetworkEdit.ToggleInterfaces) => (copy(interfaces = !interfaces), Nil)
            case (Overview, NetworkEdit.ToggleTunnels) => (copy(tunnels = !tunnels), Nil)
            case (Overview, NetworkEdit.Inspect(ref)) if info.links.exists(_.ref == ref) =>
              show(Connection(ref))
            case (Overview, NetworkEdit.Port(ref))
                if inventory.devices.exists(d =>
                  d.kind == LinkKind.Ethernet && d.managed && d.ref == ref && d.active == "/"
                ) =>
              show(Ethernet(ref))
            case (_, NetworkEdit.Activate(p, device))
                if !busy && inventory.profiles.contains(p) && p.uuid.nonEmpty =>
              val valid = device match {
                case None =>
                  page == Overview && p.kind.tunnel && !info.links.exists(_.ref.profile == p.path)
                case Some(ref) =>
                  wired.exists(d => d.ref == ref && d.carrier && inventory.wired(d).contains(p)) &&
                  !link.exists(_.ref.profile == p.path)
              }
              if (valid)
                perform(NetworkCommand.Activate(p, device), NetworkActivity.Connecting, Overview)
              else ignore
            case (_, NetworkEdit.Deactivate(ref))
                if (!busy || connecting) && link.exists(l =>
                  l.ref == ref && ref.uuid.nonEmpty && (l.kind.tunnel || (l.kind == LinkKind.Ethernet && wired.isDefined))
                ) =>
              perform(
                NetworkCommand.Deactivate(
                  ref,
                  wired.filter(_ => link.exists(_.kind == LinkKind.Ethernet)).map(_.ref),
                ),
                NetworkActivity.Disconnecting,
                Overview,
              )
            case (_, NetworkEdit.Auto(p))
                if !busy && wired.nonEmpty && p.kind == LinkKind.Ethernet &&
                  link.flatMap(inventory.profile).contains(p) =>
              perform(NetworkCommand.WiredAuto(p, !p.auto), NetworkActivity.Updating)
            case _ if info.details.isEmpty => ignore
            case _ => wirelessEdit(inventory.wifi)
          }
        }
    }

    def wirelessEdit(networks: WifiNetworks): (NetworkPicker, List[Effect]) = {
      (page, edit) match {
        case (Overview, NetworkEdit.Details(s, Some(device)))
            if networks.profiles.exists(p =>
              p.saved == s && p.device == device && (!busy || (connecting && p.state == WifiState.Connecting))
            ) =>
          show(Details(s, Some(device), false))
        case (Details(s, d, false), NetworkEdit.Disconnect) if !busy || connecting =>
          networks.profiles
            .find(p =>
              p.saved == s && d.forall(_ == p.device) &&
                p.state != WifiState.Available && p.active != "/"
            )
            .fold(ignore) { p =>
              perform(NetworkCommand.Disconnect(p), NetworkActivity.Disconnecting, Overview)
            }
        case _ if busy => ignore
        case (Overview, NetworkEdit.Scan) if pending.isEmpty && networks.devices.nonEmpty =>
          perform(NetworkCommand.Scan(networks.devices), NetworkActivity.Scanning)
        case (Overview, NetworkEdit.Saved) => show(Saved)
        case (Overview, NetworkEdit.Hidden) if networks.devices.nonEmpty =>
          show(Join(WifiForm(networks.devices.head)))
        case (Overview, NetworkEdit.Select(point))
            if networks.nearby.exists(_.sameNetwork(point)) =>
          show(
            Join(
              WifiForm(
                point.device,
                Some(point),
                point.name,
                point.security,
                autoConnect = point.security.password,
              )
            )
          )
        case (Join(f), NetworkEdit.Name(value)) if f.point.isEmpty =>
          show(Join(f.copy(name = value)))
        case (Join(f), NetworkEdit.NextDevice) if f.point.isEmpty && networks.devices.nonEmpty =>
          val i = (networks.devices.indexOf(f.device) + 1) % networks.devices.size
          show(Join(f.copy(device = networks.devices(i))))
        case (Join(f), NetworkEdit.NextSecurity) if f.point.isEmpty =>
          val choices = Vector(
            WifiSecurity.Personal,
            WifiSecurity.Sae,
            WifiSecurity.Open,
            WifiSecurity.EnhancedOpen,
          )
          val security = choices((choices.indexOf(f.security) + 1) % choices.size)
          show(
            Join(
              f.copy(
                security = security,
                password = new WifiSecret(""),
                autoConnect = security.password,
              )
            )
          )
        case (Join(f), NetworkEdit.Password(value)) if f.security.password =>
          show(Join(f.copy(password = value)))
        case (Join(f), NetworkEdit.ToggleAuto) => show(Join(f.copy(autoConnect = !f.autoConnect)))
        case (Join(f), NetworkEdit.Submit) =>
          f.request(networks).fold(ignore) { request =>
            perform(
              NetworkCommand.Join(request),
              NetworkActivity.Connecting,
              Join(f.copy(password = new WifiSecret(""))),
            )
          }
        case (Saved, NetworkEdit.Details(s, None)) if networks.saved.contains(s) =>
          show(Details(s, None, false))
        case (from, NetworkEdit.Connect(p))
            if p.state == WifiState.Available && networks.profiles.contains(p) &&
              (from == Overview || from == Details(p.saved, None, false) || from == Details(
                p.saved,
                Some(p.device),
                false,
              )) =>
          perform(NetworkCommand.Connect(p), NetworkActivity.Connecting, Overview)
        case (Details(s, _, false), NetworkEdit.ToggleAuto) if networks.saved.contains(s) =>
          perform(NetworkCommand.SetAuto(s, !s.autoConnect), NetworkActivity.Updating)
        case (Details(s, d, false), NetworkEdit.ChangePassword)
            if networks.saved.contains(s) && s.security.password =>
          show(Password(s, d, new WifiSecret("")))
        case (Password(s, d, _), NetworkEdit.Password(value)) => show(Password(s, d, value))
        case (Password(s, d, value), NetworkEdit.Submit)
            if networks.saved
              .contains(s) && s.security.password && s.security.accepts(value.value) =>
          perform(
            NetworkCommand.SetPassword(s, value),
            NetworkActivity.Updating,
            Password(s, d, new WifiSecret("")),
          )
        case (Details(s, d, false), NetworkEdit.AskForget) if networks.saved.contains(s) =>
          show(Details(s, d, true))
        case (Details(s, d, true), NetworkEdit.Forget) if networks.saved.contains(s) =>
          perform(NetworkCommand.Forget(s), NetworkActivity.Forgetting, Details(s, d, false))
        case _ => ignore
      }
    }
    dispatch()
  }
}
