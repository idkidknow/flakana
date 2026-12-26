package waike.shell

import java.nio.charset.StandardCharsets.UTF_8
import waike.desktop.*
import waike.ui.Key

enum WifiEdit {
  case Back, Saved, Scan, Hidden, NextDevice, NextSecurity, ToggleAuto, Submit
  case Select(point: AccessPoint)
  case Name(value: String)
  case Password(value: WifiSecret)
  case Connect(profile: WifiProfile)
  case Details(saved: WifiSaved, device: Option[WifiDevice])
  case Disconnect, ChangePassword, AskForget, Forget
}

enum WifiPage {
  case Nearby, Saved
  case Details(saved: WifiSaved, device: Option[WifiDevice], confirm: Boolean)
  case Join(form: WifiForm)
  case Password(saved: WifiSaved, device: Option[WifiDevice], value: WifiSecret)
}

final case class WifiForm(
    device: WifiDevice,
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

enum WifiActivity {
  case Scanning, Connecting, Disconnecting, Forgetting, Updating
}

final case class WifiPicker(
    page: WifiPage = WifiPage.Nearby,
    pending: Option[(Long, WifiActivity)] = None,
    error: Option[WifiError] = None,
) {
  import WifiPage.*

  def busy = pending.exists(_._2 != WifiActivity.Scanning)
  def connecting = pending.exists(_._2 == WifiActivity.Connecting)

  def key(key: Key, editing: Boolean): Option[Message] = key match {
    case Key.Escape if page != Nearby => Some(Message.Wifi(WifiEdit.Back))
    case Key.Backspace if !editing && page != Nearby => Some(Message.Wifi(WifiEdit.Back))
    case Key.Enter if editing => Some(Message.Wifi(WifiEdit.Submit))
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

  def completed(token: Long, problem: Option[WifiError]): WifiPicker = pending match {
    case Some((`token`, WifiActivity.Scanning)) if page != Nearby => copy(pending = None)
    case Some((`token`, activity)) =>
      val next = (activity, page) match {
        case (WifiActivity.Connecting, Join(_))
            if problem.isEmpty || problem.contains(WifiError.Save) =>
          Nearby
        case (WifiActivity.Updating, Password(s, d, _)) if problem.isEmpty =>
          Details(s, d, false)
        case (WifiActivity.Forgetting, Details(_, device, _)) if problem.isEmpty =>
          if (device.isEmpty) Saved else Nearby
        case _ => page
      }
      WifiPicker(next, error = problem)
    case _ => this
  }

  def reconcile(network: Option[NetworkInfo]): WifiPicker = {
    val details = network.filter(n => n.radio && !n.blocked).flatMap(_.details)
    details match {
      case None => WifiPicker()
      case Some(n) =>
        page match {
          case Join(f) if !n.devices.contains(f.device) => WifiPicker()
          case Password(s, _, _) if !n.saved.contains(s) => WifiPicker()
          case Details(s, d, confirm) if !n.saved.contains(s) =>
            n.saved.find(_.sameProfile(s)) match {
              case Some(current) => copy(page = Details(current, d, confirm))
              case None => copy(page = if (d.isEmpty) Saved else Nearby)
            }
          case _ => this
        }
    }
  }

  def update(edit: WifiEdit, networks: WifiNetworks, now: Long): (WifiPicker, List[Effect]) = {
    val ignore = (this, List.empty[Effect])
    def show(next: WifiPage) = (copy(page = next, error = None), Nil)
    def perform(command: WifiCommand, activity: WifiActivity, next: WifiPage = page) =
      (WifiPicker(next, Some(now -> activity)), List(Effect.Wireless(now, command)))

    if (edit == WifiEdit.Back) page match {
      case Password(s, d, _) => show(Details(s, d, false))
      case Details(s, d, true) => show(Details(s, d, false))
      case Details(_, None, _) => show(Saved)
      case _ => show(Nearby)
    }
    else
      (page, edit) match {
        case (Nearby, WifiEdit.Details(s, Some(device)))
            if networks.profiles.exists(p =>
              p.saved == s && p.device == device && (!busy || (connecting && p.state == WifiState.Connecting))
            ) =>
          show(Details(s, Some(device), false))
        case (Details(s, d, false), WifiEdit.Disconnect) if !busy || connecting =>
          networks.profiles
            .find(p =>
              p.saved == s && d.forall(_ == p.device) &&
                p.state != WifiState.Available && p.active != "/"
            )
            .fold(ignore) { p =>
              perform(WifiCommand.Disconnect(p), WifiActivity.Disconnecting, Nearby)
            }
        case _ if busy => ignore
        case (Nearby, WifiEdit.Scan) if pending.isEmpty && networks.devices.nonEmpty =>
          perform(WifiCommand.Scan(networks.devices), WifiActivity.Scanning)
        case (Nearby, WifiEdit.Saved) => show(Saved)
        case (Nearby, WifiEdit.Hidden) if networks.devices.nonEmpty =>
          show(Join(WifiForm(networks.devices.head)))
        case (Nearby, WifiEdit.Select(point)) if networks.nearby.exists(_.sameNetwork(point)) =>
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
        case (Join(f), WifiEdit.Name(value)) if f.point.isEmpty => show(Join(f.copy(name = value)))
        case (Join(f), WifiEdit.NextDevice) if f.point.isEmpty && networks.devices.nonEmpty =>
          val i = (networks.devices.indexOf(f.device) + 1) % networks.devices.size
          show(Join(f.copy(device = networks.devices(i))))
        case (Join(f), WifiEdit.NextSecurity) if f.point.isEmpty =>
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
        case (Join(f), WifiEdit.Password(value)) if f.security.password =>
          show(Join(f.copy(password = value)))
        case (Join(f), WifiEdit.ToggleAuto) => show(Join(f.copy(autoConnect = !f.autoConnect)))
        case (Join(f), WifiEdit.Submit) =>
          f.request(networks).fold(ignore) { request =>
            perform(
              WifiCommand.Join(request),
              WifiActivity.Connecting,
              Join(f.copy(password = new WifiSecret(""))),
            )
          }
        case (Saved, WifiEdit.Details(s, None)) if networks.saved.contains(s) =>
          show(Details(s, None, false))
        case (from, WifiEdit.Connect(p))
            if p.state == WifiState.Available && networks.profiles.contains(p) &&
              (from == Nearby || from == Details(p.saved, None, false) || from == Details(
                p.saved,
                Some(p.device),
                false,
              )) =>
          perform(WifiCommand.Connect(p), WifiActivity.Connecting, Nearby)
        case (Details(s, _, false), WifiEdit.ToggleAuto) if networks.saved.contains(s) =>
          perform(WifiCommand.SetAuto(s, !s.autoConnect), WifiActivity.Updating)
        case (Details(s, d, false), WifiEdit.ChangePassword)
            if networks.saved.contains(s) && s.security.password =>
          show(Password(s, d, new WifiSecret("")))
        case (Password(s, d, _), WifiEdit.Password(value)) => show(Password(s, d, value))
        case (Password(s, d, value), WifiEdit.Submit)
            if networks.saved
              .contains(s) && s.security.password && s.security.accepts(value.value) =>
          perform(
            WifiCommand.SetPassword(s, value),
            WifiActivity.Updating,
            Password(s, d, new WifiSecret("")),
          )
        case (Details(s, d, false), WifiEdit.AskForget) if networks.saved.contains(s) =>
          show(Details(s, d, true))
        case (Details(s, d, true), WifiEdit.Forget) if networks.saved.contains(s) =>
          perform(WifiCommand.Forget(s), WifiActivity.Forgetting, Details(s, d, false))
        case _ => ignore
      }
  }
}
