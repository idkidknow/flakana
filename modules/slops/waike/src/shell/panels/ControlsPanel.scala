package waike.shell.panels

import waike.shell.*
import waike.shell.Message.*
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*
import waike.desktop.{AudioDevice, Control}

private final class ControlsPanel(ctx: PanelView) {
  import ctx.*

  private val narrow = width - 2 * pad < 296

  def controls: View[Message] = {
    val sound = info.sound
    val light = state.controlLight(output)
    val battery = machine.battery.fold("")(b => s"   ·   ${b.level}% ${words.battery(b)}")
    val network = info.network.map { n =>
      val enabled = n.primary.isDefined || n.vpn
      val color = if (enabled) palette.accent else palette.muted
      val title = n.primary.fold(if (n.vpn) "VPN" else words.offline)(words.link)
      val glyph =
        n.primary.fold(if (n.vpn) Icons.shield else Icons.wifiOff)(l => Icons.link(l.kind))
      val tunnel = Option.when(n.vpn && glyph != Icons.shield)(icon(Icons.shield, 14, color))
      widgets
        .button(
          "network",
          Show(Panel.Network),
          if (enabled) color.opacity(.15f) else palette.surface,
          12,
        )(
          row(if (narrow) 5 else 8)(
            (Vector(icon(glyph, 17, color), label(title, body, color).grow()) ++
              tunnel :+ icon(Icons.right, 14, color))*
          ).pad(if (narrow) 7 else 13, 0)
        )
        .height(42)
        .tip(
          words.network,
          List(n.name, if (n.vpn) "VPN" else "").filter(_.nonEmpty).mkString("  ·  "),
        )
    }
    val mic = info.microphone.map(a =>
      keyButton(
        "mic",
        if (narrow) {
          if (a.muted) words("Muted", "已静音") else words("Mic", "麦克风")
        } else if (a.muted) words("Mic muted", "麦克风已静音")
        else words("Microphone", "麦克风"),
        if (a.muted) Icons.micOff else Icons.mic,
        Adjust(Control.MuteMic),
        !a.muted,
        palette.secondary,
      )
    )
    val switches = Vector(network, mic).flatten
    val quick = Option.when(switches.nonEmpty)(row(10)(switches.map(_.grow())*).height(42))

    def level(
        key: String,
        glyph: View[Message],
        percent: Int,
        tint: Color,
        update: Int => Control,
    ) =
      row(9)(
        glyph,
        widgets
          .slider(key, percent / 100f, tint)(v => Adjust(update((v * 100).round)))
          .tip(if (key == "light") words.brightness else words.volume)
          .grow(),
        label(s"$percent%", Font(12, 600), palette.text, Align.End).width(42),
      ).height(36)
    val volume = sound.map { s =>
      level(
        "volume",
        widgets.iconButton(
          "mute",
          if (s.muted) Icons.mute else Icons.speaker,
          Adjust(Control.Mute),
          if (s.muted) words("Unmute", "取消静音") else words("Mute", "静音"),
          if (s.muted) palette.warm else palette.accent,
          palette.base,
          34,
          17,
        ),
        s.level,
        if (s.muted) palette.muted else palette.accent,
        Control.Volume.apply,
      )
    }
    val brightness = light.map { b =>
      level(
        "light",
        stack(icon(Icons.sun, 18, palette.warm)).surface(palette.base, 17).size(34, 34),
        b,
        palette.warm,
        Control.Brightness.apply,
      )
    }
    val display = card(
      column(6)((brightness.toVector :+ new AppearancePanel(ctx).wallpaperRow)*)
        .pad(12, 9)
    ).keyed("display")
    val dnd = row(11)(
      icon(Icons.moon, 18, palette.secondary),
      label(words.quiet, body, palette.text).grow(),
      widgets.switch("dnd", state.inbox.quiet)(_ => DoNotDisturb),
    ).height(36)
    val bottom = row(10)(
      keyButton(
        "perf",
        if (narrow) words("Stats", "性能") else words.stats,
        Icons.pulse,
        Toggle(Panel.Performance),
      ).grow(),
      if (state.notificationServer)
        keyButton(
          "notices",
          if (narrow) words("Inbox", "通知")
          else s"${words("Inbox", "通知")}  ·  ${state.inbox.unread}",
          Icons.bell,
          Toggle(Panel.Notifications),
        ).grow()
      else keyButton("calendar", words.calendar, Icons.calendar, Toggle(Panel.Calendar)).grow(),
    ).height(42)

    val settingsButton = widgets.iconButton(
      "settings",
      Icons.gear,
      Show(Panel.Settings),
      words("Waike settings", "Waike 设置"),
      palette.text,
      palette.surface,
      32,
      18,
    )
    val rows = Vector(
      Some(
        heading(
          if (narrow) words("Controls", "快捷设置") else words.settings,
          Icons.sliders,
          if (compact) output else output + battery,
          Some(settingsButton),
        )
      ),
      quick,
      audioCard(volume),
      Some(display),
      Option.when(state.notificationServer)(dnd),
      Some(bottom),
    ).flatten
    column(12)(rows*)
  }

  private def audioCard(volume: Option[View[Message]]): Option[View[Message]] = {
    val selected = info.sound.orElse(info.microphone)
    val stackPlayer = width - 2 * pad < 270
    val slot = if (stackPlayer) 72f else 48f
    def device(id: String, d: AudioDevice) = {
      val glyph = if (d.input) Icons.mic else Icons.headphones
      val tint = if (d.input) palette.secondary else palette.accent
      widgets
        .button(id, Show(Panel.Audio), curve = 9)(
          row(9)(
            stack(icon(glyph, 16, tint)).width(34),
            label(d.label, body, palette.text).grow(),
            icon(Icons.right, 15, palette.muted),
          ).pad(Insets(0, 0, 7, 0))
        )
        .tip(words("Audio devices", "音频设备"), d.label)
    }
    val primary = selected.map(d => device("devices", d).height(36))
    // Keep the output picker and volume slider still as a player appears or disappears.
    val extra = info.track
      .map(t => new MediaPanel(ctx).controlsTrack(t, stackPlayer))
      .orElse(
        state.controlInput.filterNot(d => selected.contains(d)).map(d => device("input-device", d))
      )
      .orElse(Option.when(state.settings.services.media) {
        row(9)(
          stack(icon(Icons.music, 16, palette.muted)).width(34),
          label(words("Nothing playing", "暂无播放内容"), body, palette.muted).grow(),
        )
      })
    val rows = Vector(volume, primary, extra.map(_.height(slot))).flatten
    Option.when(rows.nonEmpty)(card(column(4)(rows*).pad(12, 9)).keyed("audio"))
  }

  def audioDevices: View[Message] = {
    def group(input: Boolean): Option[View[Message]] = {
      val list = info.audio.devices.filter(_.input == input)
      val selected = if (input) info.microphone else info.sound
      val tint = if (input) palette.secondary else palette.accent
      val title = if (input) words("Input", "输入") else words("Output", "输出")
      val glyph = if (input) Icons.mic else Icons.speaker
      val muted = if (input) Icons.micOff else Icons.mute
      val mute = if (input) Control.MuteMic else Control.Mute
      val volume = if (input) Control.MicVolume.apply else Control.Volume.apply
      val controls = selected.map { device =>
        row(8)(
          widgets.iconButton(
            "mute",
            if (device.muted) muted else glyph,
            Adjust(mute),
            if (device.muted) words("Unmute", "取消静音") else words("Mute", "静音"),
            tint,
            palette.base,
            34,
            17,
          ),
          widgets
            .slider("gain", device.level / 100f, if (device.muted) palette.muted else tint)(v =>
              Adjust(volume((v * 100).round))
            )
            .grow(),
          label(s"${device.level}%", small, palette.text, Align.End).width(42),
        ).height(36)
      }
      val choices = list.map { device =>
        val active = selected.exists(_.id == device.id)
        val marker = if (active) icon(Icons.check, 17, tint) else box(17, 17)
        widgets
          .button(
            "device-" + device.id,
            Adjust(Control.DefaultDevice(device.id)),
            if (active) tint.opacity(.12f) else Color.Transparent,
            11,
          )(
            row(9)(marker, label(device.label, body, if (active) tint else palette.text).grow())
              .pad(10, 0)
          )
          .height(38)
          .tip(device.label)
      }
      Option.when(list.nonEmpty) {
        val content = Vector(label(title, small, palette.muted).pad(8, 0)) ++ choices ++ controls
        card(column(6)(content*).pad(12)).keyed(if (input) "inputs" else "outputs")
      }
    }
    val sections = Vector(group(false), group(true)).flatten
    val deviceList =
      if (sections.isEmpty)
        empty(
          Icons.speaker,
          words("No audio devices", "暂无音频设备"),
          words("Check PipeWire and WirePlumber", "检查 PipeWire 和 WirePlumber"),
        )
      else column(12)(sections*).scroll("devices").grow()
    column(14)(
      heading(words("Audio devices", "音频设备"), Icons.speaker),
      deviceList,
      controlsFooter(),
    )
  }

}
