package waike.shell.panels

import waike.shell.*
import waike.shell.Message.*
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*
import waike.desktop.Control

private final class ControlsPanel(ctx: PanelView) {
  import ctx.*

  def controls: View[Message] = {
    val sound = info.sound
    val light = machine.light.filter(_ => bar.showLight)
    val battery = machine.battery.fold("")(b => s"   ·   ${b.level}% ${words.battery(b)}")
    val wifi = info.network.map { n =>
      val enabled = n.radio && !n.blocked
      val color = if (enabled) palette.accent else palette.muted
      val title =
        if (n.wifi && n.name.nonEmpty) n.name
        else if (enabled) words("Wi-Fi on", "无线已开启")
        else words("Wi-Fi off", "无线已关闭")
      widgets
        .button(
          "wifi",
          Show(Panel.Network),
          if (enabled) color.opacity(.15f) else palette.surface,
          12,
        )(
          row(8)(
            icon(if (enabled) Icons.wifi else Icons.wifiOff, 17, color),
            label(title, body, color).grow(),
            icon(Icons.right, 14, color),
          ).pad(13, 0)
        )
        .height(42)
        .tip(words("Wi-Fi networks", "无线网络"))
    }
    val mic = info.microphone.map(a =>
      keyButton(
        "mic",
        if (a.muted) words("Mic muted", "麦克风已静音") else words("Microphone", "麦克风"),
        if (a.muted) Icons.micOff else Icons.mic,
        Adjust(Control.MuteMic),
        !a.muted,
        palette.secondary,
      )
    )
    val switches = Vector(wifi, mic).flatten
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
    val levels = Vector(
      sound.map { s =>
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
      },
      light.map { b =>
        level(
          "light",
          stack(icon(Icons.sun, 18, palette.warm)).surface(palette.base, 17).size(34, 34),
          b,
          palette.warm,
          Control.Brightness.apply,
        )
      },
    ).flatten
    val sliders =
      Option.when(levels.nonEmpty)(card(column(10)(levels*).pad(12)).height(14 + levels.size * 46f))
    val device = sound.orElse(info.microphone).map { selected =>
      widgets
        .button("devices", Show(Panel.Audio), palette.surface, 12)(
          row(10)(
            icon(if (selected.input) Icons.mic else Icons.speaker, 16, palette.muted),
            label(selected.label, body, palette.text).grow(),
            icon(Icons.right, 15, palette.muted),
          ).pad(13, 0)
        )
        .height(38)
        .tip(words("Audio devices", "音频设备"))
    }
    val audio = info.track.map(t => new MediaPanel(ctx).track(t).height(100))
    val dnd = row(11)(
      icon(Icons.moon, 18, palette.secondary),
      label(words.quiet, body, palette.text).grow(),
      widgets.switch("dnd", state.inbox.quiet)(_ => DoNotDisturb),
    ).height(36)
    val bottom = row(10)(
      keyButton("perf", words.stats, Icons.pulse, Toggle(Panel.Performance)).grow(),
      if (state.notificationServer)
        keyButton(
          "notices",
          s"${words("Inbox", "通知")}  ·  ${state.inbox.unread}",
          Icons.bell,
          Toggle(Panel.Notifications),
        ).grow()
      else keyButton("calendar", words.calendar, Icons.calendar, Toggle(Panel.Calendar)).grow(),
    ).height(42)
    val appearance = widgets.iconButton(
      "appearance",
      Icons.picture,
      Show(Panel.Appearance),
      words("Appearance", "外观"),
      palette.accent,
      palette.surface,
      32,
      17,
    )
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
    val actions = row(8)(settingsButton, appearance).size(72, 32)
    val rows = Vector(
      Some(
        heading(
          words.settings,
          Icons.sliders,
          if (compact) output else output + battery,
          Some(actions),
        )
      ),
      quick,
      sliders,
      device,
      audio,
      Option.when(audio.isEmpty)(summary.height(68)),
      Option.when(state.notificationServer)(dnd),
      Some(bottom),
    ).flatten
    column(12)(rows*)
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
      keyButton("back", words.settings, Icons.left, Show(Panel.Controls)),
    )
  }

  private def summary: View[Message] = {
    def metric(labelText: String, level: Int, tint: Color) =
      row(10)(
        widgets.ring(level / 100f, 34, tint, 3.5f),
        column(1)(
          label(labelText, small, palette.muted),
          label(s"$level%", strong, palette.text),
        ).wrapHeight.grow(),
      ).grow()
    widgets.button("summary", Toggle(Panel.Performance), palette.surface)(
      row(12)(
        metric("CPU", machine.cpu, palette.accent),
        metric(words("Memory", "内存"), machine.memory, palette.secondary),
      ).pad(14)
    )
  }

  def performance: View[Message] = {
    def graph(name: String, tint: Color, stat: waike.desktop.Machine => Int) = {
      val history = state.history.map(stat)
      val chart = paint(280, 50) { (c, r, _) =>
        val step = r.w / 36
        history.takeRight(36).reverse.zipWithIndex.foreach { (value, index) =>
          val x = r.right - step * (index + 1)
          val height = (value * r.h / 100).max(3)
          c.rect(Rect(x, r.bottom - height, step * .7f, height), tint.fade(1 - index * .019f), 3)
        }
      }.grow()
      card(
        column(12)(
          row()(
            label(name, body, palette.text).grow(),
            label(s"${stat(machine)}%", Font(18, 650), tint, Align.End),
          ).height(26),
          chart,
        ).pad(14)
      ).grow()
    }
    val ram = f"${machine.memoryGiB}%.1f GiB"
    column(12)(
      heading(words.stats, Icons.pulse, words.uptime(machine.uptime)),
      graph(words("Processor", "处理器"), palette.accent, _.cpu),
      graph(s"${words("Memory", "内存")}  ·  $ram", palette.secondary, _.memory),
      keyButton("settings", words.settings, Icons.sliders, Toggle(Panel.Controls)),
    )
  }
}
