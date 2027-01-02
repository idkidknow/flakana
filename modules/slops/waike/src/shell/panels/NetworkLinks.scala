package waike.shell.panels

import waike.desktop.*
import waike.graphics.*
import waike.shell.*
import waike.shell.Message.*
import waike.ui.View
import waike.ui.View.*

private final class NetworkLinks(ctx: PanelView) {
  import ctx.*
  private val picker = popup.network
  private val narrow = width - pad * 2 < 300
  private val primary = words("Primary", "主连接")
  private val connecting = words("Connecting…", "正在连接…")
  private val muted = palette.muted
  private val tint = palette.accent.opacity(.12f)
  private val arrow = icon(Icons.right, 16, muted)
  private def joined(parts: String*) = parts.filter(_.nonEmpty).mkString("  ·  ")
  private def group(rows: Vector[View[Message]]) = widgets.group(14, clipRows = true)(rows*)
  private def headingText(title: String, hint: String) =
    if (hint.isEmpty) label(title, strong, palette.text).grow()
    else column(2)(label(title, strong, palette.text), label(hint, small, muted)).wrapHeight.grow()

  def routes(n: NetworkInfo): String = {
    def route(ip: String, link: NetworkLink) = {
      val medium = link.kind match {
        case LinkKind.Ethernet => words("Ethernet", "有线")
        case LinkKind.Wireless => "Wi-Fi"
        case LinkKind.WireGuard | LinkKind.Vpn => "VPN"
        case LinkKind.Other => link.name
      }
      words(s"$ip via $medium", s"$ip 经$medium")
    }
    val v4 = n.links.find(_.default4)
    val v6 = n.links.find(_.default6)
    if ((v4 ++ v6).forall(l => n.primary.contains(l))) ""
    else joined(v4.fold("")(route("IPv4", _)), v6.fold("")(route("IPv6", _)))
  }

  private def speed(device: NetworkDevice): String = {
    val rate = device.speed
    if (rate <= 0) ""
    else if (rate < 1000) s"$rate Mbps"
    else if (rate % 1000 == 0) s"${rate / 1000} Gbps"
    else s"${rate / 1000.0} Gbps"
  }

  private def feedback(id: String): (String, Color, String) =
    state.networkCopy.filter(f => f.output == output && f.id == id).map(_.ok) match {
      case Some(true) => (Icons.check, palette.accent, words("Copied", "已复制"))
      case Some(false) => (Icons.close, palette.danger, words("Could not copy", "复制失败"))
      case None => (Icons.copy, muted, words("Copy", "复制"))
    }

  private def valueRow(
      title: String,
      value: String,
      id: String = "",
      suffix: String = "",
      featured: Boolean = false,
  ): View[Message] = {
    val text = value + suffix
    val large = featured && title == "IPv4"
    val font = Font(
      if (large && !narrow) 17 else if (narrow) 12 else 13,
      if (large) 680 else 540,
      mono = true,
    )
    val color = if (large) palette.accent else palette.text
    val (glyph, ink, hint) = feedback(id)
    val copy = Option.when(id.nonEmpty)(icon(glyph, 15, ink))
    val max = width - pad * 2 - 28 - (if (copy.nonEmpty) 23 else 0)
    val stacked = metrics.width(text, font) + metrics.width(title, small) + 12 > max
    val key = label(title, small, muted)
    val lines = if (stacked) metrics.wrap(text, font, max, 3) else Vector.empty
    val height = if (stacked) 36f + lines.size * 20 else if (featured) 42f else 38f
    val content = if (stacked) {
      val values = lines.map(s => label(s, font, color))
      row(8)((Vector(column(3)((key +: values)*).wrapHeight.grow()) ++ copy)*)
        .pad(14, 8)
        .height(height)
    } else
      row(8)((Vector(key, label(text, font, color, Align.End).grow()) ++ copy)*)
        .pad(14, 0)
        .height(height)
    if (id.isEmpty) content
    else {
      val button = widgets
        .button(
          id,
          CopyNetwork(id, value),
          if (featured) tint else Color.Transparent,
          fillRow = true,
        )(content)
        .height(height)
      if (glyph == Icons.close) button.tip(hint) else button
    }
  }

  private def open(l: NetworkLink, inv: NetworkInventory): Message =
    inv.wifi.profiles
      .find(p => p.active == l.ref.path && p.state != WifiState.Available)
      .fold[Message](Network(NetworkEdit.Inspect(l.ref)))(p =>
        Network(NetworkEdit.Details(p.saved, Some(p.device)))
      )

  private def main(l: NetworkLink, inv: NetworkInventory) = {
    val device = inv.device(l)
    val ap = inv.wifi.profiles.find(_.active == l.ref.path).flatMap(_.point)
    val meta = joined(device.fold("")(speed), ap.fold("")(p => joined(p.band, s"${p.strength}%")))
    val full = joined(device.fold("")(_.ref.name), meta)
    val hint =
      if (
        meta.nonEmpty && metrics
          .width(full, small) > width - pad * 2 - 100 - metrics.width(primary, small)
      ) meta
      else full
    val header = widgets
      .button("link-" + l.ref.path, open(l, inv), tint, fillRow = true)(
        row(9)(
          icon(Icons.link(l.kind), 20, palette.accent),
          headingText(words.link(l), hint),
          label(if (l.connecting) connecting else primary, small, muted),
          arrow,
        ).pad(14, 0)
      )
      .height(62)
      .tip(l.name, full)
    group(
      Vector(header) ++ l.ipv4.preferred.map(valueRow("IPv4", _, "primary-v4", featured = true)) ++
        l.ipv6.preferred.map(valueRow("IPv6", _, "primary-v6", featured = true))
    )
  }

  private def secondary(l: NetworkLink, inv: NetworkInventory): View[Message] = {
    val id = "copy-" + l.ref.path
    val hint = joined(
      inv.device(l).fold("")(_.ref.name),
      if (l.connecting) connecting else l.address.getOrElse(""),
    )
    val button = widgets
      .button("link-" + l.ref.path, open(l, inv), fillRow = true)(
        row(10)(icon(Icons.link(l.kind), 18, muted), headingText(l.name, hint), arrow).pad(13, 0)
      )
      .grow()
      .tip(l.name, hint)
    val copy = l.address.map { ip =>
      val (glyph, ink, text) = feedback(id)
      widgets.iconButton(
        id,
        glyph,
        CopyNetwork(id, ip),
        text + "  ·  " + ip,
        ink,
        side = 36,
        glyph = 16,
      )
    }
    row(0)((Vector(button) ++ copy)*)
      .pad(waike.ui.Insets(0, 0, if (copy.isDefined) 6 else 0, 0))
      .height(54)
  }

  private def fold(
      id: String,
      title: String,
      glyph: String,
      edit: NetworkEdit,
      expanded: Boolean,
      rows: Vector[View[Message]],
  ) = {
    val button = widgets
      .button(id, Network(edit), fillRow = true)(
        row(10)(
          icon(glyph, 18, muted),
          label(title, body, palette.text).grow(),
          label(rows.size.toString, small, muted),
          icon(if (expanded) Icons.up else Icons.down, 16, muted),
        ).pad(13, 0)
      )
      .height(46)
    group(if (expanded) button +: rows else Vector(button))
  }

  private def activate(p: NetworkProfile, device: Option[InterfaceRef]) = {
    val caption = if (p.kind == LinkKind.WireGuard) "WireGuard" else words("Connect", "连接")
    widgets
      .button("activate-" + p.path, Network(NetworkEdit.Activate(p, device)), fillRow = true)(
        row(10)(
          label(p.name, body, palette.text).grow(),
          label(caption, small, palette.accent),
          arrow,
        ).pad(14, 0)
      )
      .tip(p.name)
      .height(44)
      .enabled(!picker.busy && p.uuid.nonEmpty)
  }

  def overview(
      n: NetworkInfo,
      inv: NetworkInventory,
      wifi: Option[View[Message]],
  ): View[Message] = {
    val (other, regular) =
      n.links.filterNot(l => n.primary.contains(l)).partition(_.kind == LinkKind.Other)
    val ports = inv.devices.filter(d => d.kind == LinkKind.Ethernet && d.managed && d.active == "/")
    val inactive = ports.map { d =>
      val hint = if (d.carrier) words.offline else words("Cable unplugged", "网线未连接")
      widgets
        .button("port-" + d.ref.path, Network(NetworkEdit.Port(d.ref)), fillRow = true)(
          row(10)(
            icon(Icons.network, 18, muted),
            headingText(words.wired, joined(d.ref.name, hint)),
            arrow,
          ).pad(13, 0)
        )
        .height(54)
    }
    val remaining = regular.map(secondary(_, inv)) ++ inactive
    val tunnels =
      inv.profiles.filter(p => p.kind.tunnel && !n.links.exists(_.ref.profile == p.path))
    val cards = n.primary.map(main(_, inv)).toVector ++
      Option.when(n.primary.isEmpty && regular.isEmpty && ports.isEmpty)(
        card(
          row(10)(icon(Icons.unchain, 20, muted), label(words.offline, strong, palette.text).grow())
            .pad(14, 0)
            .height(54)
        )
      ) ++
      Option.when(remaining.nonEmpty)(group(remaining)) ++ wifi ++
      Option.when(tunnels.nonEmpty)(
        fold(
          "vpn",
          words("Saved VPNs", "已配置的 VPN"),
          Icons.shield,
          NetworkEdit.ToggleTunnels,
          picker.tunnels,
          tunnels.map(activate(_, None)),
        )
      ) ++
      Option.when(other.nonEmpty)(
        fold(
          "interfaces",
          words("Other interfaces", "其他接口"),
          Icons.layers,
          NetworkEdit.ToggleInterfaces,
          picker.interfaces,
          other.map(secondary(_, inv)),
        )
      )
    column(12)(column(12)(cards*).scroll("networks").fadeEdges.grow(), controlsFooter())
      .grow()
      .keyed("overview")
  }

  private def addresses(l: NetworkLink, inv: NetworkInventory): Vector[View[Message]] = {
    def family(ip: IPConfig, title: String, method: String) = {
      val source = method match {
        case "manual" => words("Manual", "手动")
        case "auto" if title == "IPv4" => "DHCP"
        case "auto" => words("Automatic", "自动")
        case "dhcp" => "DHCP"
        case _ => ""
      }
      val values = ip.addresses.sortBy(_.local).zipWithIndex.map { (addr, i) =>
        val label = if (addr.local) words("Link-local", "链路本地") else title
        val suffix = if (addr.prefix < 0) "" else "/" + addr.prefix
        valueRow(label, addr.value, s"address-$title-$i", suffix)
      } ++ Option.when(ip.gateway.nonEmpty)(
        valueRow(words("Gateway", "网关"), ip.gateway, "gateway-" + title)
      ) ++
        ip.dns.zipWithIndex.map((s, i) => valueRow("DNS", s, s"dns-$title-$i"))
      Option.when(values.nonEmpty) {
        val mode =
          Option.when(source.nonEmpty)(valueRow(words(s"$title method", s"$title 配置"), source))
        group(mode.toVector ++ values)
      }
    }
    val p = inv.profile(l)
    Vector(
      family(l.ipv4, "IPv4", p.fold("")(_.method4)),
      family(l.ipv6, "IPv6", p.fold("")(_.method6)),
    ).flatten
  }

  def details(
      link: Option[NetworkLink],
      device: Option[NetworkDevice],
      inv: NetworkInventory,
      extra: Vector[View[Message]] = Vector.empty,
  ): Vector[View[Message]] = {
    val routes = link.toVector.flatMap(l =>
      Option.when(l.default4)("IPv4").toVector ++ Option.when(l.default6)("IPv6")
    )
    val rows = device.toVector.flatMap { d =>
      Vector(valueRow(words("Interface", "接口"), d.ref.name, "interface")) ++
        Option.when(d.mac.nonEmpty)(valueRow("MAC", d.mac, "mac")) ++
        Option.when(d.speed > 0)(valueRow(words("Link speed", "协商速率"), speed(d))) ++
        Option.when(d.mtu > 0)(valueRow("MTU", d.mtu.toString))
    } ++ Option.when(routes.nonEmpty)(
      valueRow(words("Default route", "默认路由"), routes.mkString(", "))
    ) ++ extra
    link.toVector.flatMap(addresses(_, inv)) ++ Option.when(rows.nonEmpty)(group(rows))
  }

  def connection(
      l: Option[NetworkLink],
      device: Option[NetworkDevice],
      inv: NetworkInventory,
      back: View[Message],
  ): View[Message] = {
    val wired = device.filter(d => d.managed && d.kind == LinkKind.Ethernet)
    val current = l.flatMap(inv.profile)
    val profiles =
      wired.toVector.flatMap(inv.wired).filterNot(p => l.exists(_.ref.profile == p.path))
    val options = wired.toVector.flatMap { d =>
      if (!d.carrier) Vector(label(words("Cable unplugged", "网线未连接"), body, muted))
      else if (profiles.nonEmpty)
        Vector(
          label(
            if (l.isDefined) words("Switch profile", "切换配置") else words("Saved profiles", "已保存的配置"),
            small,
            muted,
          ),
          group(profiles.map(activate(_, Some(d.ref)))),
        )
      else if (l.isEmpty)
        Vector(label(words("No compatible saved profile", "没有可用的有线配置"), body, muted))
      else Vector.empty
    }
    val auto =
      current.filter(p => p.kind == LinkKind.Ethernet && wired.nonEmpty && p.uuid.nonEmpty).map {
        p =>
          widgets
            .button("wired-auto", Network(NetworkEdit.Auto(p)), palette.surface)(
              row(8)(
                label(words("Connect automatically", "自动连接"), body, palette.text).grow(),
                widgets.switchTrack(p.auto),
              ).pad(14, 0)
            )
            .height(44)
            .enabled(!picker.busy)
      }
    val disconnect = l
      .filter(v =>
        v.ref.uuid.nonEmpty && (v.kind.tunnel || (v.kind == LinkKind.Ethernet && wired.nonEmpty))
      )
      .map { v =>
        keyButton(
          "disconnect",
          if (v.connecting) words("Cancel connection", "取消连接") else words("Disconnect", "断开连接"),
          Icons.unchain,
          Network(NetworkEdit.Deactivate(v.ref)),
          true,
          palette.danger,
        ).enabled(!picker.busy || picker.connecting)
      }
    val items = details(l, device, inv) ++ auto ++ options ++ disconnect
    column(12)(column(10)(items*).scroll("connection").fadeEdges.grow(), back).grow()
  }

  def bssid(value: String): View[Message] = valueRow("BSSID", value, "bssid")
}
