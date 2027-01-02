package waike.shell

import munit.FunSuite
import waike.config.Settings
import waike.desktop.*
import waike.graphics.*
import waike.ui.Key

class NetworkSuite extends FunSuite {
  private val output = "DP-1"
  private val sample = Preview.sample(Settings(), output, Some(Panel.Network))
  private val wifi = sample.info.network.get
  private val desk = NetworkProfile("/desk", "A", "Desk", LinkKind.Ethernet, true, "auto", "auto")
  private val lab = desk.copy(path = "/lab", uuid = "B", name = "Lab")
  private val vpn = NetworkProfile("/work", "C", "Work", LinkKind.WireGuard, false)
  private val wired = NetworkLink(
    LinkRef("/wired", desk.path, desk.uuid),
    desk.name,
    desk.kind,
    default6 = true,
    ipv4 = IPConfig(
      Vector(Address("169.254.30.4", 16), Address("192.168.50.24", 24)),
      "192.168.50.1",
      Vector("192.168.50.1"),
    ),
    ipv6 = IPConfig(
      Vector(Address("fe80::2", 64), Address("2001:db8:1234:5678:abcd:1234:abcd:5678", 64))
    ),
  )
  private val tunnel = NetworkLink(
    LinkRef("/wg", vpn.path, vpn.uuid),
    vpn.name,
    vpn.kind,
    default4 = true,
    ipv4 = IPConfig(Vector(Address("10.42.0.2", 32))),
  )
  private val port = NetworkDevice(
    InterfaceRef("/pci", "enp5s0"),
    desk.kind,
    wired.ref.path,
    Vector(desk.path, lab.path),
    speed = 2500,
  )
  private val inv = wifi.inventory.get.copy(
    devices = wifi.inventory.get.devices :+ port,
    profiles = wifi.inventory.get.profiles ++ Vector(desk, lab, vpn),
  )
  private val multi = wifi.copy(
    primaryPath = wired.ref.path,
    links = Vector(tunnel, wired) ++ wifi.links,
    inventory = Some(inv),
  )
  private val local = multi.withRadio(false)
  private def state(network: NetworkInfo) =
    sample.copy(info = sample.info.copy(network = Some(network)))

  test(
    "the primary local address survives a VPN default route, radio changes and link-local addresses"
  ) {
    assert(local.vpn)
    assert(!local.wifi && !local.radio && local.details.isEmpty)
    assertEquals(local.links, Vector(tunnel, wired))
    assertEquals(local.primaryIPv4, Some("192.168.50.24"))
    assertEquals(wired.ipv6.preferred, Some("2001:db8:1234:5678:abcd:1234:abcd:5678"))
    assertEquals(IPConfig(Vector(Address("FEBF::1", 64))).preferred, None)
    assertEquals(
      Controller.update(state(local), output, Message.CopyPrimaryIPv4, 1).effects,
      List(Effect.CopyAddress(output, "network", "192.168.50.24")),
    )
    val missing = local.copy(primaryPath = "/")
    assertEquals(Controller.update(state(missing), output, Message.CopyPrimaryIPv4, 1).effects, Nil)
    assert(!sample.bar(output).networkAddress)
  }

  test("wired profile actions require the selected port, current UUID and a compatible profile") {
    import NetworkEdit.*
    val picker = NetworkPicker()
    val detail = picker.update(Inspect(wired.ref), local, 1)._1
    assertEquals(detail.key(Key.Escape, false), Some(Message.Network(Back)))
    def action(edit: NetworkEdit, n: NetworkInfo = local) = detail.update(edit, n, 2)._2
    assertEquals(
      action(Deactivate(wired.ref)),
      List(Effect.NetworkRequest(2, NetworkCommand.Deactivate(wired.ref, Some(port.ref)))),
    )
    assertEquals(action(Deactivate(tunnel.ref)), Nil)
    assertEquals(
      action(Auto(desk)),
      List(Effect.NetworkRequest(2, NetworkCommand.WiredAuto(desk, false))),
    )
    assertEquals(action(Auto(desk.copy(uuid = "changed"))), Nil)
    assertEquals(
      action(Activate(lab, Some(port.ref))),
      List(Effect.NetworkRequest(2, NetworkCommand.Activate(lab, Some(port.ref)))),
    )
    assertEquals(action(Activate(lab, Some(port.ref.copy(name = "enp7s0")))), Nil)
    assertEquals(action(Activate(lab, None)), Nil)
    val gone = local.copy(links = Vector(tunnel))
    assertEquals(action(Deactivate(wired.ref), gone), Nil)
    assertEquals(detail.reconcile(Some(gone)).page, NetworkPage.Overview)
    val stale = local.copy(inventory = Some(inv.copy(devices = Vector(port.copy(carrier = false)))))
    assertEquals(action(Activate(lab, Some(port.ref)), stale), Nil)
  }

  test("tunnels can be activated and stopped independently of Wi-Fi, but never duplicated") {
    import NetworkEdit.*
    val idle = local.copy(links = Vector(wired))
    val picker = NetworkPicker()
    val (waiting, commands) = picker.update(Activate(vpn, None), idle, 3)
    assertEquals(commands, List(Effect.NetworkRequest(3, NetworkCommand.Activate(vpn, None))))
    assert(waiting.reconcile(Some(local)).busy)
    assertEquals(waiting.update(Activate(vpn, None), idle, 4)._2, Nil)
    assertEquals(picker.update(Activate(vpn, None), local, 4)._2, Nil)
    val detail = waiting.completed(3, None).update(Inspect(tunnel.ref), local, 5)._1
    assertEquals(
      detail.update(Deactivate(tunnel.ref), local, 6)._2,
      List(Effect.NetworkRequest(6, NetworkCommand.Deactivate(tunnel.ref, None))),
    )
  }

  private object Fixed extends Metrics {
    def width(s: String, font: Font): Float = s.length * font.size * .58f
  }

  test(
    "the overview follows the primary until manually expanded and keeps raw addresses on narrow outputs"
  ) {
    val picker = NetworkPicker()
    assert(picker.expanded(wifi))
    assert(!picker.expanded(multi))
    val expanded = picker.update(NetworkEdit.ToggleWireless, multi, 5)._1
    assert(expanded.reconcile(Some(multi)).expanded(multi))
    assert(!expanded.expanded(local))
    val model = state(multi)
    val screen = new Screen(output, model.bar(output), model.theme, Fixed)
    val size = Size(320, 380)
    def render(m: Model) = screen.update(m, size, size, Size(360, 100), 0L)
    render(model)
    val sheet = screen.sheet
    assert(sheet.bounds("scan").isEmpty)
    assert(sheet.bounds("primary-v6").exists(_.h > 42))
    assert(sheet.bounds("copy-/wg").isDefined)
    render(model.copy(popup = model.popup.map(_.copy(network = expanded))))
    assert(sheet.bounds("scan").isDefined)
    val missing =
      local.copy(inventory = Some(inv.copy(wifi = inv.wifi.copy(devices = Vector.empty))))
    render(state(missing))
    assert(sheet.bounds("radio").isEmpty)
    assert(sheet.bounds("primary-v4").isDefined)
  }

  test(
    "a scan preserves the first visible network and returning from details keeps the scroll position"
  ) {
    val model = state(wifi)
    val screen = new Screen(output, model.bar(output), model.theme, Fixed)
    val size = Size(360, 360)
    def render(m: Model) = screen.update(m, size, size, Size(360, 100), 0L)
    render(model)
    val sheet = screen.sheet
    val ap = wifi.details.get.nearby.head
    val top = sheet.bounds("networks").get.y
    sheet.scrollTo("networks", sheet.bounds(ap.path).get.y - top + 1)
    val before = sheet.bounds(ap.path).get.y
    val next = wifi.copy(inventory =
      wifi.inventory.map(i =>
        i.copy(wifi = i.wifi.copy(nearby = ap.copy(path = "/new") +: i.wifi.nearby))
      )
    )
    val updated = state(next)
    render(updated)
    assertEquals(sheet.bounds(ap.path).get.y, before)
    val offset = sheet.scrollOffset("networks")
    assert(offset > 0)
    render(Controller.update(updated, output, Message.Network(NetworkEdit.Saved), 7).model)
    render(updated)
    assertEquals(sheet.scrollOffset("networks"), offset)
  }
}
