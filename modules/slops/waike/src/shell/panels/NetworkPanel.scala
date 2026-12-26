package waike.shell.panels

import waike.desktop.*
import waike.graphics.*
import waike.shell.*
import waike.shell.Message.*
import waike.ui.View
import waike.ui.View.*

private final class NetworkPanel(ctx: PanelView) {
  import ctx.*
  private val picker = popup.wifi
  private val data = info.network.flatMap(_.details)
  private val back = keyButton("back", words("Back", "返回"), Icons.left, Wifi(WifiEdit.Back))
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

  private def band(p: AccessPoint) =
    if (p.frequency >= 5925) "6 GHz"
    else if (p.frequency >= 4900) "5 GHz"
    else if (p.frequency > 0) "2.4 GHz"
    else ""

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
      device: WifiDevice,
      kind: WifiSecurity,
      point: Option[AccessPoint],
      action: WifiEdit,
      profile: Option[WifiProfile],
  ): View[Message] = {
    val active = profile.exists(_.state != WifiState.Available)
    val tint = if (active) palette.accent else palette.muted
    val method =
      if (kind == WifiSecurity.Personal && point.exists(_.sae)) "WPA2/3" else security(kind)
    val detail = (profile.map(p => status(p.state)).toList ++ List(method) ++
      Option.when(!compact)(point.fold("")(band)) ++ Option.when(data.exists(_.devices.size > 1))(
        device.name
      ))
      .filter(_.nonEmpty)
      .mkString("  ·  ")
    val title = column(2)(
      label(name, strong, if (active) tint else palette.text),
      label(detail, small, palette.muted),
    ).wrapHeight.grow()
    val strength =
      point.filter(_ => !compact).map(p => label(s"${p.strength}%", small, tint).width(36))
    val content = Vector(signal(point, tint), title) ++ strength
    val background = if (active) palette.accent.opacity(.13f) else palette.surface
    val hint = name + "  ·  " + detail
    val entry = profile match {
      case Some(p) =>
        val main = widgets
          .button("open-" + key, Wifi(action), curve = 12)(
            row(9)(content*).pad(10, 0)
          )
          .tip(hint)
          .grow()
        val more = widgets.iconButton(
          "details-" + key,
          Icons.info,
          Wifi(WifiEdit.Details(p.saved, Some(device))),
          words("Network details", "网络详情"),
          tint,
          side = 34,
          glyph = 18,
        )
        row(0)(main, more).pad(waike.ui.Insets(0, 0, 6, 0)).surface(background, 13).keyed(key)
      case None =>
        val glyph = if (kind.password || !kind.supported) Icons.lock else Icons.right
        widgets
          .button(key, Wifi(action), background, 13)(
            row(9)((content :+ icon(glyph, 16, tint).width(26))*).pad(10, 0)
          )
          .tip(hint)
    }
    entry
      .height(58)
      .readOnly(
        picker.busy && !(picker.connecting && profile.exists(_.state == WifiState.Connecting))
      )
  }

  private def nearby(n: WifiNetworks): View[Message] = {
    val existing = n.profiles.map { p =>
      val action =
        if (p.state == WifiState.Available) WifiEdit.Connect(p)
        else WifiEdit.Details(p.saved, Some(p.device))
      choice(p.key, p.saved.name, p.device, p.saved.security, p.point, action, Some(p))
    }
    val others = n.nearby.map { ap =>
      choice(ap.path, ap.name, ap.device, ap.security, Some(ap), WifiEdit.Select(ap), None)
    }
    val list =
      if (existing.isEmpty && others.isEmpty)
        empty(
          Icons.wifi,
          words("No networks found", "未发现网络"),
          words("Scan again or join a hidden network", "请重新扫描或连接隐藏网络"),
        )
      else column(6)((existing ++ others)*).scroll("networks").grow()
    def shortcut(key: String, title: String, glyph: String, edit: WifiEdit) =
      if (compact)
        widgets
          .button(key, Wifi(edit), palette.surface)(label(title, body, palette.text, Align.Center))
          .grow()
      else keyButton(key, title, glyph, Wifi(edit)).grow()
    val controls = row(8)(
      widgets.iconButton(
        "back",
        Icons.left,
        Show(Panel.Controls),
        words.settings,
        palette.muted,
        palette.surface,
        40,
      ),
      shortcut("saved", words("Saved", "已保存"), Icons.list, WifiEdit.Saved).enabled(!picker.busy),
      shortcut("hidden", words("Hidden", "隐藏网络"), Icons.plus, WifiEdit.Hidden).enabled(!picker.busy),
    ).height(42)
    column(12)(list, controls).grow().keyed("nearby")
  }

  private def remembered(n: WifiNetworks): View[Message] = {
    val rows = n.saved.map { s =>
      val matching = n.profiles.find(_.saved == s)
      val hint = matching.fold(words("Out of range", "不在范围内"))(p =>
        if (p.state == WifiState.Available) words("Available", "可用") else status(p.state)
      )
      widgets
        .button("saved-" + s.path, Wifi(WifiEdit.Details(s, None)), palette.surface)(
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
      else column(6)(rows*).scroll("remembered").grow()
    column(12)(list, back).grow().keyed("known")
  }

  private def pair(title: String, value: String) = row(8)(
    label(title, small, palette.muted),
    label(value, body, palette.text, Align.End).grow(),
  ).height(26).tip(value)

  private def details(
      n: WifiNetworks,
      s: WifiSaved,
      device: Option[WifiDevice],
      confirm: Boolean,
  ): View[Message] = {
    val current = n.profiles.find(p => p.saved == s && device.forall(_ == p.device))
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
          keyButton("cancel", words.cancel, Icons.left, Wifi(WifiEdit.Back)).grow(),
          keyButton(
            "forget",
            words("Forget", "忘记"),
            Icons.clear,
            Wifi(WifiEdit.Forget),
            true,
            palette.danger,
          ).grow(),
        ).height(42),
      ).grow().keyed("confirm-forget")
    } else {
      val ssid = new String(s.ssid.toArray, java.nio.charset.StandardCharsets.UTF_8)
      val items = Vector(
        pair(words("Security", "安全性"), security(s.security)),
        autoSwitch(s.autoConnect).enabled(!picker.busy),
      ) ++ Option.when(ssid.nonEmpty && ssid != s.name)(pair("SSID", ssid)) ++ current.toList
        .flatMap { p =>
          List(pair(words("Device", "网卡"), p.device.name)) ++
            Option.when(p.address.nonEmpty)(pair("IPv4", p.address)) ++ p.point.toList.flatMap {
              ap =>
                List(pair(words("Signal", "信号"), s"${ap.strength}%")) ++
                  Option.when(ap.frequency > 0)(
                    pair(words("Frequency", "频率"), s"${ap.frequency} MHz")
                  ) ++
                  Option.when(ap.bssid.nonEmpty)(pair("BSSID", ap.bssid))
            }
        }
      val actions = current.map { p =>
        val title =
          if (p.state == WifiState.Connecting) words("Cancel connection", "取消连接")
          else words("Disconnect", "断开连接")
        if (p.state == WifiState.Available)
          keyButton("connect", connect, Icons.wifi, Wifi(WifiEdit.Connect(p)), true)
        else keyButton("disconnect", title, Icons.wifiOff, Wifi(WifiEdit.Disconnect), true)
      }.toList ++ Option.when(s.security.password)(
        keyButton("change-password", changePassword, Icons.lock, Wifi(WifiEdit.ChangePassword))
          .enabled(!picker.busy)
      ) :+ keyButton(
        "ask-forget",
        forget,
        Icons.clear,
        Wifi(WifiEdit.AskForget),
        true,
        palette.danger,
      ).enabled(!picker.busy)
      column(12)(
        column(10)((card(column(3)(items*).pad(14, 10)) +: actions)*)
          .scroll("wifi-details")
          .grow()
          .readOnly(picker.busy && !picker.connecting),
        back,
      ).grow().keyed("manage")
    }
  }

  private def autoSwitch(enabled: Boolean) =
    widgets
      .button("auto", Wifi(WifiEdit.ToggleAuto))(
        row(8)(label(auto, body, palette.text).grow(), widgets.switchTrack(enabled))
      )
      .height(36)

  private def field(id: String, value: String, title: String, secret: Boolean)(
      edit: String => WifiEdit
  ) =
    widgets
      .textField(id, value, title, body, secret)(s => Wifi(edit(s)))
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
      field("password", secret.value, password, true)(s => WifiEdit.Password(new WifiSecret(s))),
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
      keyButton("save-password", words("Save", "保存"), Icons.check, Wifi(WifiEdit.Submit), true)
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
            WifiEdit.Name.apply
          )
        ) ++
          Option.when(f.ssid.size > 32)(
            label(words("Maximum 32 bytes", "最长 32 字节"), small, palette.danger)
          ) ++
          Option.when(n.devices.size > 1)(
            keyButton("adapter", f.device.name, Icons.swap, Wifi(WifiEdit.NextDevice))
          ) :+
          keyButton("security", security(f.security), Icons.swap, Wifi(WifiEdit.NextSecurity))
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
      keyButton("join", connect, Icons.wifi, Wifi(WifiEdit.Submit), true)
        .enabled(!picker.busy && f.request(n).isDefined)
        .grow()
    )
    column(12)(
      column(10)(fields*).scroll("credentials").grow().readOnly(picker.busy),
      row(10)(buttons*).height(42),
    ).grow().keyed("join-form")
  }

  def networks: View[Message] = {
    val quick = keyButton("back", words.settings, Icons.left, Show(Panel.Controls))
    val radio = info.network.filterNot(_.blocked).map { n =>
      widgets
        .switch("radio", n.radio)(enabled => Adjust(Control.Wifi(enabled)))
        .tip(if (n.radio) words("Turn Wi-Fi off", "关闭无线网络") else words("Turn Wi-Fi on", "开启无线网络"))
    }
    val scan =
      data.filter(_.devices.nonEmpty).filter(_ => picker.page == WifiPage.Nearby).map { _ =>
        widgets
          .iconButton(
            "scan",
            Icons.scan,
            Wifi(WifiEdit.Scan),
            words("Scan again", "重新扫描"),
            palette.accent,
            palette.surface,
            32,
            17,
          )
          .enabled(picker.pending.isEmpty)
      }
    val actions = radio.map(r => row(9)((scan.toList :+ r)*).wrapWidth)
    val (title, subtitle) = picker.page match {
      case WifiPage.Nearby =>
        val hint = info.network.fold("") { n =>
          if (!n.wifi && n.name.nonEmpty) words("Wired", "有线网络") + "  ·  " + n.name
          else data.fold("")(_.devices.map(_.name).mkString("  ·  "))
        }
        (if (compact) "Wi-Fi" else words("Wi-Fi", "无线网络"), hint)
      case WifiPage.Saved => (saved, "")
      case WifiPage.Password(s, _, _) => (s.name, changePassword)
      case WifiPage.Join(f) =>
        (if (f.point.isEmpty) hidden else f.name, security(f.security) + "  ·  " + f.device.name)
      case WifiPage.Details(s, d, _) =>
        val hint = data.flatMap(_.profiles.find(p => p.saved == s && d.forall(_ == p.device)))
        (s.name, hint.fold(words("Out of range", "不在范围内"))(p => status(p.state)))
    }
    val progress = picker.pending.map(_._2 match {
      case WifiActivity.Scanning => words("Scanning…", "正在扫描…")
      case WifiActivity.Connecting => status(WifiState.Connecting)
      case WifiActivity.Disconnecting => words("Disconnecting…", "正在断开…")
      case WifiActivity.Updating => words("Saving…", "正在保存…")
      case WifiActivity.Forgetting => words("Removing…", "正在移除…")
    })
    val error = picker.error.map { problem =>
      paragraph(words.wifiError(problem), body, palette.danger, 2)
        .pad(10, 6)
        .surface(palette.danger.opacity(.1f), 10)
    }
    def unavailable(icon: String, title: String, hint: String = "") =
      column(12)(empty(icon, title, hint), quick).grow()
    val content = info.network match {
      case None =>
        unavailable(
          Icons.wifiOff,
          words("Wi-Fi unavailable", "无线网络不可用"),
          words("Check NetworkManager", "请检查 NetworkManager"),
        )
      case Some(n) if n.blocked =>
        unavailable(
          Icons.wifiOff,
          words("Wi-Fi is blocked", "无线网络已禁用"),
          words("Check the hardware switch", "请检查无线硬件开关"),
        )
      case Some(n) if !n.radio => unavailable(Icons.wifiOff, words("Wi-Fi is off", "无线网络已关闭"))
      case Some(_) =>
        data match {
          case None => unavailable(Icons.wifi, words("Checking networks…", "正在读取网络…"))
          case Some(n) if n.devices.isEmpty =>
            unavailable(Icons.wifiOff, words("No managed Wi-Fi adapter", "未发现可用的无线网卡"))
          case Some(n) =>
            picker.page match {
              case WifiPage.Nearby => nearby(n)
              case WifiPage.Saved => remembered(n)
              case WifiPage.Details(s, device, confirm) => details(n, s, device, confirm)
              case WifiPage.Join(f) => join(n, f)
              case WifiPage.Password(s, _, value) => replacePassword(s, value)
            }
        }
    }
    val header = heading(title, Icons.wifi, progress.getOrElse(subtitle), actions)
    column(12)((Vector(header) ++ error :+ content)*)
  }
}
