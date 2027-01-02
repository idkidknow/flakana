package waike.shell.panels

import waike.desktop.*
import waike.graphics.*
import waike.shell.*
import waike.shell.Message.*
import waike.ui.View
import waike.ui.View.*

private final class NetworkPanel(ctx: PanelView) {
  import ctx.*
  private val picker = popup.network
  private val data = info.network.flatMap(_.details)
  private val back = keyButton("back", words("Back", "返回"), Icons.left, Network(NetworkEdit.Back))
  private val connect = words("Connect", "连接")
  private val saved = words("Saved networks", "已保存的网络")
  private val hidden = words("Hidden network", "隐藏网络")
  private val auto = words("Connect automatically", "自动连接")
  private val password = words("Password", "密码")
  private val changePassword = words("Change password", "更改密码")
  private val forget = words("Forget network", "忘记网络")

  private def security(s: WifiSecurity) = s match {
    case WifiSecurity.Open => words("Open", "开放")
    case WifiSecurity.EnhancedOpen => "OWE"
    case WifiSecurity.Personal => "WPA/WPA2"
    case WifiSecurity.Sae => "WPA3"
    case WifiSecurity.Enterprise => words("Enterprise", "企业网络")
    case WifiSecurity.Unsupported => words("Other security", "其他加密方式")
  }

  private def status(s: WifiState) = s match {
    case WifiState.Available => words("Saved", "已保存")
    case WifiState.Connecting => words("Connecting…", "正在连接…")
    case WifiState.Connected => words("Connected", "已连接")
  }

  private val links = new NetworkLinks(ctx)

  private def signal(point: Option[AccessPoint], tint: Color) = point match {
    case None => icon(Icons.wifi, 20, tint)
    case Some(p) =>
      paint(20, 20) { (c, r, _) =>
        for (i <- 0 until 4) {
          val h = 5f + 4 * i
          val color = if (i * 25 < p.strength) tint else tint.opacity(.22f)
          c.rect(Rect(r.x + i * 5, r.bottom - h - 1, 3.2f, h), color, 1.5f)
        }
      }.size(20, 20)
  }

  private def choice(
      key: String,
      name: String,
      device: InterfaceRef,
      kind: WifiSecurity,
      point: Option[AccessPoint],
      action: NetworkEdit,
      profile: Option[WifiProfile],
  ): View[Message] = {
    val method = kind match {
      case WifiSecurity.Personal | WifiSecurity.Sae => ""
      case _ => security(kind)
    }
    val detail = List(
      if (profile.nonEmpty) status(WifiState.Available) else "",
      method,
      point.fold("")(_.band),
      if (data.exists(_.devices.size > 1)) device.name else "",
    ).filter(_.nonEmpty).mkString(" · ")
    val stacked = metrics.width(name, body) + metrics.width(detail, small) > width - 2 * pad - 110
    val title =
      if (stacked)
        column(2)(label(name, body, palette.text), label(detail, small, palette.muted)).wrapHeight
          .grow()
      else
        row(6)(label(name, body, palette.text).grow(), label(detail, small, palette.muted)).grow()
    val content = Vector(signal(point, palette.muted), title)
    val hint = (Vector(name, security(kind)) ++ point.map(p => s"${p.strength}%")).mkString("  ·  ")
    val entry = profile match {
      case Some(p) =>
        val main = widgets
          .button("open-" + key, Network(action), fillRow = true)(row(10)(content*).pad(12, 0))
          .tip(hint)
          .grow()
        val more = widgets.iconButton(
          "details-" + key,
          Icons.info,
          Network(NetworkEdit.Details(p.saved, Some(device))),
          words("Network details", "网络详情"),
          palette.muted,
          side = 34,
          glyph = 17,
        )
        row(0)(main, more).pad(waike.ui.Insets(0, 0, 6, 0)).keyed(key)
      case None =>
        val glyph = if (kind.password || !kind.supported) Icons.lock else Icons.right
        widgets
          .button(key, Network(action), fillRow = true)(
            row(10)((content :+ icon(glyph, 16, palette.muted).width(22))*).pad(12, 0)
          )
          .tip(hint)
    }
    entry.height(if (stacked) 52 else 44).readOnly(picker.busy)
  }

  private def nearby(n: WifiNetworks): Vector[View[Message]] = {
    val existing = n.profiles.filter(_.state == WifiState.Available).map { p =>
      choice(
        p.key,
        p.saved.name,
        p.device,
        p.saved.security,
        p.point,
        NetworkEdit.Connect(p),
        Some(p),
      )
    }
    val others = n.nearby.map { ap =>
      choice(ap.path, ap.name, ap.device, ap.security, Some(ap), NetworkEdit.Select(ap), None)
    }
    val none = Option.when(existing.isEmpty && others.isEmpty)(
      label(words("No other networks found", "未发现其他网络"), small, palette.muted, Align.Center).height(
        42
      )
    )
    def shortcut(key: String, title: String, glyph: String, edit: NetworkEdit) =
      widgets
        .button(key, Network(edit), fillRow = true)(
          row(7)(icon(glyph, 16, palette.muted), label(title, body, palette.text)).wrapWidth
        )
        .grow()
        .enabled(!picker.busy)
    val manage = row(0)(
      shortcut("saved", words("Saved", "已保存"), Icons.list, NetworkEdit.Saved),
      shortcut("hidden", words("Hidden", "隐藏网络"), Icons.plus, NetworkEdit.Hidden),
    ).height(44)
    existing ++ others ++ none :+ manage
  }

  private def wireless(n: NetworkInfo, inv: NetworkInventory): Option[View[Message]] =
    Option.when(inv.wifi.devices.nonEmpty) {
      val expanded = picker.expanded(n)
      val hint =
        if (n.blocked) words("Hardware blocked", "硬件开关已禁用")
        else if (!n.radio) words("Off", "已关闭")
        else if (expanded) ""
        else
          n.links
            .find(_.kind == LinkKind.Wireless)
            .fold(words("On · Disconnected", "已开启 · 未连接"))(_.name)
      val title =
        if (hint.isEmpty) label("Wi-Fi", strong, palette.text).grow()
        else
          column(2)(
            label("Wi-Fi", strong, palette.text),
            label(hint, small, palette.muted),
          ).wrapHeight.grow()
      val left = row(9)(
        icon(Icons.wifi, 18, palette.text),
        title,
        icon(if (expanded) Icons.up else Icons.down, 15, palette.muted),
      ).pad(12, 0)
      val toggle =
        if (n.radio && !n.blocked)
          widgets.button("nearby", Network(NetworkEdit.ToggleWireless), fillRow = true)(left).grow()
        else row(9)(icon(Icons.wifiOff, 18, palette.muted), title).pad(12, 0).grow()
      val scan = Option.when(expanded)(
        widgets
          .iconButton(
            "scan",
            Icons.scan,
            Network(NetworkEdit.Scan),
            words("Scan again", "重新扫描"),
            palette.accent,
            side = 32,
            glyph = 17,
          )
          .enabled(picker.pending.isEmpty)
      )
      val radio = Option.when(!n.blocked)(
        widgets
          .switch("radio", n.radio)(enabled => Adjust(Control.Wifi(enabled)))
          .tip(if (n.radio) words("Turn Wi-Fi off", "关闭无线网络") else words("Turn Wi-Fi on", "开启无线网络"))
      )
      val header = row(4)((Vector(toggle) ++ scan ++ radio)*)
        .pad(waike.ui.Insets(0, 0, 10, 0))
        .height(if (expanded) 48 else 56)
      val rows = if (expanded) nearby(inv.wifi) else Vector.empty
      widgets.group(14, clipRows = true)((header +: rows)*)
    }

  private def remembered(n: WifiNetworks): View[Message] = {
    val rows = n.saved.map { s =>
      val matching = n.profiles.find(_.saved == s)
      val hint = matching.fold(words("Out of range", "不在范围内"))(p =>
        if (p.state == WifiState.Available) words("Available", "可用") else status(p.state)
      )
      widgets
        .button("saved-" + s.path, Network(NetworkEdit.Details(s, None)), fillRow = true)(
          row(12)(
            icon(Icons.wifi, 18, palette.muted),
            column(2)(
              label(s.name, strong, palette.text),
              label(hint + "  ·  " + security(s.security), small, palette.muted),
            ).wrapHeight.grow(),
            icon(Icons.right, 16, palette.muted),
          ).pad(12, 0)
        )
        .height(56)
        .tip(s.name)
    }
    val list =
      if (rows.isEmpty) empty(Icons.wifi, words("No saved networks", "没有已保存的网络"))
      else widgets.group(14, clipRows = true)(rows*).scroll("remembered").fadeEdges.grow()
    column(12)(list, back).grow().keyed("known")
  }

  private def pair(title: String, value: String) = row(8)(
    label(title, small, palette.muted),
    label(value, body, palette.text, Align.End).grow(),
  ).pad(14, 0).height(38).tip(value)

  private def details(
      inv: NetworkInventory,
      s: WifiSaved,
      device: Option[InterfaceRef],
      confirm: Boolean,
  ): View[Message] = {
    val current = inv.wifi.profiles.find(p => p.saved == s && device.forall(_ == p.device))
    if (confirm) {
      column(14)(
        space,
        icon(Icons.clear, 30, palette.danger),
        label(forget + words("?", "？"), strong, palette.text, Align.Center),
        paragraph(
          words(
            "This removes the saved connection and its credentials from NetworkManager.",
            "将从 NetworkManager 中移除此连接及其保存的凭据。",
          ),
          body,
          palette.muted,
          3,
          Align.Center,
        ),
        space,
        row(10)(
          keyButton("cancel", words.cancel, Icons.left, Network(NetworkEdit.Back)).grow(),
          keyButton(
            "forget",
            words("Forget", "忘记"),
            Icons.clear,
            Network(NetworkEdit.Forget),
            true,
            palette.danger,
          ).grow(),
        ).height(42),
      ).grow().keyed("confirm-forget")
    } else {
      val ssid = new String(s.ssid.toArray, java.nio.charset.StandardCharsets.UTF_8)
      val link = current.flatMap(p => info.network.flatMap(_.links.find(_.ref.path == p.active)))
      val deviceInfo = current.flatMap(p => inv.devices.find(_.ref == p.device))
      val rows = Vector(pair(words("Security", "安全性"), security(s.security))) ++
        Option.when(ssid.nonEmpty && ssid != s.name)(pair("SSID", ssid)) ++ current
          .flatMap(_.point)
          .toVector
          .flatMap { ap =>
            Vector(pair(words("Signal", "信号"), s"${ap.strength}%")) ++
              Option.when(ap.frequency > 0)(
                pair(words("Frequency", "频率"), s"${ap.frequency} MHz")
              ) ++
              Option.when(ap.bssid.nonEmpty)(links.bssid(ap.bssid))
          }
      val items = links.details(link, deviceInfo, inv, rows) :+ autoSwitch(s.autoConnect).enabled(
        !picker.busy
      )
      val actions = current.map { p =>
        val title =
          if (p.state == WifiState.Connecting) words("Cancel connection", "取消连接")
          else words("Disconnect", "断开连接")
        if (p.state == WifiState.Available)
          keyButton("connect", connect, Icons.wifi, Network(NetworkEdit.Connect(p)), true)
        else keyButton("disconnect", title, Icons.wifiOff, Network(NetworkEdit.Disconnect), true)
      }.toList ++ Option.when(s.security.password)(
        keyButton(
          "change-password",
          changePassword,
          Icons.lock,
          Network(NetworkEdit.ChangePassword),
        )
          .enabled(!picker.busy)
      ) :+ keyButton(
        "ask-forget",
        forget,
        Icons.clear,
        Network(NetworkEdit.AskForget),
        true,
        palette.danger,
      ).enabled(!picker.busy)
      column(12)(
        column(10)((items ++ actions)*)
          .scroll("wifi-details")
          .fadeEdges
          .grow()
          .readOnly(picker.busy && !picker.connecting),
        back,
      ).grow().keyed("manage")
    }
  }

  private def autoSwitch(enabled: Boolean) =
    widgets
      .button("auto", Network(NetworkEdit.ToggleAuto), palette.surface)(
        row(8)(label(auto, body, palette.text).grow(), widgets.switchTrack(enabled)).pad(14, 0)
      )
      .height(36)

  private def field(id: String, value: String, title: String, secret: Boolean)(
      edit: String => NetworkEdit
  ) =
    widgets
      .textField(id, value, title, body, secret)(s => Network(edit(s)))
      .height(44)
      .behind { (c, r, state) =>
        c.rect(r, palette.surface, 11)
        if (state.focused) c.rect(r.inset(1), palette.accent, 11, 1.5f)
      }

  private def passwordFields(kind: WifiSecurity, secret: WifiSecret) = {
    val hint =
      if (kind == WifiSecurity.Personal)
        words("8–63 bytes or 64 hexadecimal digits", "8–63 字节或 64 位十六进制密钥")
      else words("Enter the WPA3 passphrase", "请输入 WPA3 密码")
    Vector(
      label(password, body, palette.text),
      field("password", secret.value, password, true)(s => NetworkEdit.Password(new WifiSecret(s))),
      label(
        hint,
        small,
        if (secret.value.isEmpty || kind.accepts(secret.value))
          palette.muted
        else palette.warm,
      ),
    )
  }

  private def replacePassword(s: WifiSaved, value: WifiSecret): View[Message] = {
    val hint = paragraph(
      words("This replaces the saved password. Reconnect to use it.", "将替换已保存的密码，重新连接后生效。"),
      body,
      palette.muted,
      2,
    )
    val save =
      keyButton(
        "save-password",
        words("Save", "保存"),
        Icons.check,
        Network(NetworkEdit.Submit),
        true,
      )
        .enabled(!picker.busy && s.security.accepts(value.value))
    column(12)(
      column(10)((passwordFields(s.security, value) :+ hint)*)
        .scroll("new-password")
        .grow()
        .readOnly(picker.busy),
      row(10)(back.grow(), save.grow()).height(42),
    ).grow().keyed("password-form")
  }

  private def join(n: WifiNetworks, f: WifiForm): View[Message] = {
    val name =
      if (f.point.isDefined) Vector.empty
      else {
        Vector(
          field("ssid", f.name, words("Network name (SSID)", "网络名称 (SSID)"), false)(
            NetworkEdit.Name.apply
          )
        ) ++
          Option.when(f.ssid.size > 32)(
            label(words("Maximum 32 bytes", "最长 32 字节"), small, palette.danger)
          ) ++
          Option.when(n.devices.size > 1)(
            keyButton("adapter", f.device.name, Icons.swap, Network(NetworkEdit.NextDevice))
          ) :+
          keyButton("security", security(f.security), Icons.swap, Network(NetworkEdit.NextSecurity))
      }
    val prompt = if (f.security.password) {
      passwordFields(f.security, f.password)
    } else {
      val text = f.security match {
        case WifiSecurity.Open =>
          words(
            "This network is open. Your wireless traffic will be unencrypted.",
            "这是开放网络，无线传输不会加密。",
          )
        case WifiSecurity.EnhancedOpen =>
          words("Encrypted network without a password.", "此网络提供免密加密连接。")
        case _ =>
          words(
            "Set up this security type in NetworkManager first, then select the saved connection.",
            "请先在 NetworkManager 中配置此类网络，再从已保存的连接中选择。",
          )
      }
      Vector(paragraph(text, body, palette.warm, 3))
    }
    val gone = f.point.exists(ap => !n.nearby.exists(_.sameNetwork(ap))) && !picker.busy
    val fields = name ++ prompt ++ Option.when(f.security.supported)(autoSwitch(f.autoConnect)) ++
      Option.when(gone)(label(words("Network no longer available", "此网络已不可用"), body, palette.warm))
    val buttons = Vector(back.grow()) ++ Option.when(f.security.supported)(
      keyButton("join", connect, Icons.wifi, Network(NetworkEdit.Submit), true)
        .enabled(!picker.busy && f.request(n).isDefined)
        .grow()
    )
    column(12)(
      column(10)(fields*).scroll("credentials").grow().readOnly(picker.busy),
      row(10)(buttons*).height(42),
    ).grow().keyed("join-form")
  }

  def networks: View[Message] = {
    val network = info.network
    val inv = network.flatMap(_.inventory)
    val link = picker.page match {
      case NetworkPage.Connection(ref) => network.flatMap(_.links.find(_.ref == ref))
      case _ => None
    }
    val device = picker.page match {
      case NetworkPage.Ethernet(ref) => inv.flatMap(_.devices.find(_.ref == ref))
      case _ => link.flatMap(l => inv.flatMap(_.device(l)))
    }
    val (title, subtitle) = picker.page match {
      case NetworkPage.Overview => (words.network, network.fold("")(links.routes))
      case NetworkPage.Connection(_) =>
        (
          link.fold(words.network)(words.link),
          link.filter(_.kind == LinkKind.Ethernet).fold("")(_.name),
        )
      case NetworkPage.Ethernet(_) => (words.wired, device.fold("")(_.ref.name))
      case NetworkPage.Saved => (saved, "")
      case NetworkPage.Password(s, _, _) => (s.name, changePassword)
      case NetworkPage.Join(f) =>
        (if (f.point.isEmpty) hidden else f.name, security(f.security) + "  ·  " + f.device.name)
      case NetworkPage.Details(s, d, _) =>
        val hint = data.flatMap(_.profiles.find(p => p.saved == s && d.forall(_ == p.device)))
        (s.name, hint.fold(words("Out of range", "不在范围内"))(p => status(p.state)))
    }
    val progress = picker.pending.map(_._2 match {
      case NetworkActivity.Scanning => words("Scanning…", "正在扫描…")
      case NetworkActivity.Connecting => status(WifiState.Connecting)
      case NetworkActivity.Disconnecting => words("Disconnecting…", "正在断开…")
      case NetworkActivity.Updating => words("Saving…", "正在保存…")
      case NetworkActivity.Forgetting => words("Removing…", "正在移除…")
    })
    val error = picker.error.map { problem =>
      column()(paragraph(words.networkError(problem), body, palette.danger, 3))
        .pad(10, 6)
        .surface(palette.danger.opacity(.1f), 10)
    }
    def unavailable(icon: String, title: String, hint: String = "") =
      column(12)(empty(icon, title, hint), controlsFooter()).grow()
    val content = (network, inv) match {
      case (None, _) =>
        unavailable(
          Icons.unchain,
          words("Network unavailable", "网络不可用"),
          words("Check NetworkManager", "请检查 NetworkManager"),
        )
      case (Some(n), Some(i)) =>
        picker.page match {
          case NetworkPage.Overview => links.overview(n, i, wireless(n, i))
          case NetworkPage.Connection(_) | NetworkPage.Ethernet(_) =>
            links.connection(link, device, i, back)
          case NetworkPage.Saved => remembered(i.wifi)
          case NetworkPage.Details(s, d, confirm) => details(i, s, d, confirm)
          case NetworkPage.Join(f) => join(i.wifi, f)
          case NetworkPage.Password(s, _, value) => replacePassword(s, value)
        }
      case _ => unavailable(Icons.network, words("Checking networks…", "正在读取网络…"))
    }
    val glyph = picker.page match {
      case NetworkPage.Overview | NetworkPage.Ethernet(_) => Icons.network
      case NetworkPage.Connection(_) => link.fold(Icons.network)(l => Icons.link(l.kind))
      case _ => Icons.wifi
    }
    val header = heading(title, glyph, progress.getOrElse(subtitle))
    column(12)((Vector(header) ++ error :+ content)*)
  }
}
