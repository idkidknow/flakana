package waike.shell

import munit.FunSuite
import waike.{Cli, Operation}
import waike.config.{Fields, GaugeStyle, Language, Limits, Settings}
import waike.desktop.Control
import waike.desktop.bus.BusEvent
import waike.graphics.{Color, Font, Metrics, Size}

class OsdSuite extends FunSuite {
  private val output = "eDP-1"
  private val state = Preview.sample(Settings(language = Language.Chinese), output, None)
  private val settings = state.settings.services.indicators

  private def custom(kind: String, label: String, options: List[String]): Indicator = {
    val cli = Cli.parse(List("--osd", kind, "--label", label) ++ options)
    val event = cli.operation match {
      case Operation.ShowOsd(request) => BusEvent.ShowOsd(request, cli.output)
      case _ => fail("expected a custom OSD")
    }
    Controller.receive(state, Some(output), event, 50L).model.indicator.get
  }

  test("custom gauges match device feedback including mute and amplification") {
    val info = state.info
    val loud = info.copy(audio = info.audio.adjust(info.sound)(_.copy(level = 125)))
    val cases = List(
      (
        LevelSource.Speaker,
        loud,
        "扬声器",
        List("--value", "125", "--icon", "speaker", "--color", "warm"),
      ),
      (
        LevelSource.Speaker,
        loud.preview(Control.Mute),
        "扬声器",
        List("--value", "125", "--icon", "mute", "--muted"),
      ),
      (
        LevelSource.Microphone,
        info.preview(Control.MicVolume(35)),
        "麦克风",
        List("--value", "35", "--icon", "mic", "--color", "secondary"),
      ),
      (
        LevelSource.Microphone,
        info.preview(Control.MicVolume(35)).preview(Control.MuteMic),
        "麦克风",
        List("--value", "35", "--icon", "mic-off", "--muted", "--color", "secondary"),
      ),
      (
        LevelSource.Light,
        info.preview(Control.Brightness(70)),
        "亮度",
        List("--value", "70", "--icon", "sun", "--color", "warm"),
      ),
    )
    val keyboard = LevelSource.KeyboardBacklight
    assertEquals(cases.map(_._1).toSet + keyboard, LevelSource.values.toSet)
    assertEquals(
      custom(
        "gauge",
        "键盘背光",
        List("--value", "33", "--icon", "keyboard-light", "--color", "warm"),
      ).osd,
      keyboard.reading(state.labels, 33),
    )
    for ((source, sample, label, options) <- cases) {
      val live = Controller.readings(state, sample, Some(output), 50L).indicator.get
      assertEquals(live.source, source)
      val shown = custom("gauge", label, options)
      assertNotEquals(live.source.key, shown.source.key)
      assertEquals(live.copy(source = shown.source), shown)
    }
    assertEquals(Osd.Gauge(125).fraction, 1f)
    assertEquals(Osd.Gauge(125).caption, "125%")
  }

  test("custom choices and toggles reproduce every built-in device, input and system change") {
    val choices = List(
      (ChoiceSource.AudioOutput, "音频输出设备", "Headset", "headphones", "accent"),
      (ChoiceSource.AudioInput, "音频输入设备", "USB Mic", "mic", "secondary"),
      (ChoiceSource.KeyboardLayout, "键盘布局", "English (US)", "keyboard", "accent"),
      (ChoiceSource.InputMethod, "输入法", "中州韵", "globe", "secondary"),
    )
    assertEquals(choices.map(_._1).toSet, ChoiceSource.values.toSet)
    for ((source, label, value, icon, color) <- choices) {
      val args = List("--value", value, "--icon", icon, "--color", color)
      assertEquals(custom("choice", label, args).osd, source.reading(state.labels, value))
    }
    val toggles = List(
      (ToggleSource.Touchpad, "触控板", "touchpad", "accent"),
      (ToggleSource.DoNotDisturb, "勿扰模式", "moon", "secondary"),
    )
    assertEquals(toggles.map(_._1).toSet, ToggleSource.values.toSet)
    for ((source, label, icon, color) <- toggles; on <- List(true, false)) {
      val args = List(
        "--state",
        if (on) "on" else "off",
        "--icon",
        icon,
        "--color",
        if (on) color else "muted",
      )
      assertEquals(custom("toggle", label, args).osd, source.reading(state.labels, on))
    }
  }

  test("external device names fit the same single-line choice as scripts") {
    val long = "🎧" * 256
    for (
      (raw, value) <- List("USB\nAudio" -> "USB Audio", "\t\u2028" -> "—", (long + "!") -> long)
    ) {
      val args = List("--value", value, "--icon", "headphones")
      assertEquals(
        ChoiceSource.AudioOutput.reading(state.labels, raw),
        custom("choice", "音频输出设备", args).osd,
      )
    }
  }

  test("custom style and timing are independent of built-in source switches") {
    val speed = Osd.Gauge(3, maximum = 4, unit = "×")
    assertEquals(speed.fraction, .75f)
    assertEquals(speed.caption, "3×")
    val color = Color.rgb(0x73b3ff)
    val osd = Osd("Speed", speed, tone = Osd.Solid(color), durationMs = Some(700))
    val visible = state.showOsd(output, OsdSource.Custom("Speaker"), osd, 1L)
    val shown = visible.indicator.get
    assertEquals(shown.until, 700000001L)
    assertEquals(shown.osd.tint(state.theme.colors), color)
    val quiet = visible.committed(Fields.osdSpeaker.set(visible.preferences, false), true)
    assertEquals(quiet.indicator, Some(shown))
    assertEquals(quiet.showOsd(output, LevelSource.Speaker, osd, 2L).indicator, Some(shown))
    val off = quiet.committed(Fields.osd.set(quiet.preferences, false), true)
    assertEquals(off.indicator, None)
    assertEquals(off.showOsd(output, shown.source, osd, 3L).indicator, None)
    intercept[IllegalArgumentException](osd.copy(durationMs = Some(Limits.osdDurationMs.end + 1)))
    intercept[IllegalArgumentException](speed.copy(maximum = 0))
  }

  test("explicit repeats renew the current OSD but unchanged device samples do not") {
    val id = OsdSource.Custom("copy")
    val osd = Osd("已复制", Osd.Text, durationMs = Some(600))
    val first = state.showOsd(output, id, osd, 0L)
    val repeated = first.showOsd(output, id, osd, 500000000L)
    val expected = Some(Indicator(output, id, osd, 1100000000L))
    assertEquals(repeated.indicator, expected)
    val tick = Controller.tick(repeated, Some(output), first.indicator.get.until).model
    assertEquals(tick.indicator, expected)
    val sample = Controller.readings(tick, tick.info, Some(output), 700000000L)
    assertEquals(sample.indicator, expected)
    assertEquals(Controller.tick(sample, Some(output), 1100000000L).model.indicator, None)
  }

  test("a shorter replacement expires without restoring a displaced device or custom OSD") {
    val id = OsdSource.Custom("Speaker")
    val original = state.showOsd(output, id, Osd("自定义", Osd.Text), 0L)
    val volume =
      Controller.readings(original, state.info.preview(Control.Volume(27)), Some(output), 1L)
    assertEquals(volume.indicator.map(_.source), Some(LevelSource.Speaker))
    val short = Osd("已复制", Osd.Text, durationMs = Some(300))
    val latest = volume.showOsd(output, id, short, 2L)
    val expiry = 300000002L
    assertEquals(latest.indicator, Some(Indicator(output, id, short, expiry)))
    assert(volume.indicator.get.until > expiry)
    val done = Controller.tick(latest, Some(output), expiry).model
    assertEquals(done.indicator, None)
    assertEquals(
      Controller.tick(done, Some(output), volume.indicator.get.until).model.indicator,
      None,
    )
  }

  private class Layout(pixels: Int = Limits.osdWidth.start, language: Language = Language.Chinese)
      extends Metrics {
    def width(text: String, font: Font): Float = text.length * font.size * .65f
    val overlay = new OsdOverlay(this)
    val area = Size(pixels.toFloat, Chrome.osdHeight.toFloat)
    def scene = overlay.scene
    def show(
        content: Osd.Content,
        style: GaugeStyle = GaugeStyle.Value,
        percentage: Boolean = true,
        label: String = "非常长的自定义屏显提示名称",
        now: Long = 0L,
        motion: Boolean = false,
        id: String = "sample",
    ): Unit = {
      val osd = Osd(label, content)
      val options = settings.copy(width = pixels, gaugeStyle = style, percentage = percentage)
      val model = state.copy(settings =
        state.settings.copy(
          language = language,
          theme = state.theme.copy(motion = motion),
          services = state.settings.services.copy(indicators = options),
        )
      )
      val shown = model.showOsd(output, OsdSource.Custom(id), osd, now)
      overlay.update(shown.indicator.get, area, shown, now)
    }
    def panel = overlay.paintedFrame(0)
    def bounds(key: String) = scene.bounds(key).getOrElse(fail("missing " + key))
  }

  test("only a different source triggers a crossfade") {
    val layout = new Layout(304)
    import layout.*
    show(Osd.Choice("US"), label = "布局", motion = true)
    val mounted = scene
    show(Osd.Choice("Japanese"), label = "布局", now = 200000000L, motion = true)
    assert(scene eq mounted)
    show(Osd.Toggle(true), label = "触控板", now = 300000000L, motion = true)
    show(Osd.Toggle(false), label = "触控板", now = 400000000L, motion = true)
    assert(scene eq mounted)
    show(Osd.Toggle(false), label = "触控板", now = 500000000L, motion = true, id = "other")
    assert(scene ne mounted)
  }

  test("pills use their measured content width regardless of gauge style") {
    val layout = new Layout(304, Language.English)
    import layout.*
    for (style <- GaugeStyle.values) {
      show(Osd.Text, style, label = "Wi-Fi")
      val text = panel
      assertEquals(text.cx, area.w / 2)
      assertEquals(bounds("osd-title").w, width("Wi-Fi", Font(14, 600)).ceil)
      show(Osd.Toggle(false), style, label = "Wi-Fi")
      val toggle = panel
      assert(toggle.w > text.w && toggle.w < area.w - 24)
      assert(bounds("osd-title").right < bounds("osd-status").x)
      show(Osd.Toggle(true), style, label = "Wi-Fi")
      assertEquals(panel, toggle)
      show(Osd.Choice("Home network"), style, label = "Wi-Fi")
      assertEquals(bounds("osd-choice").w, width("Home network", Font(16, 650)).ceil)
      assert(bounds("osd-title").bottom <= bounds("osd-choice").y)
      show(Osd.Choice("US"), style, label = "Keyboard layout")
      assertEquals(bounds("osd-choice").w, width("Keyboard layout", Font(12, 550)).ceil)
    }
  }

  test("long titles and choice values stay within the configured maximum") {
    for (pixels <- List(220, 304, 480)) {
      val layout = new Layout(pixels)
      import layout.*
      val long = "很长的设备名" * 20
      for (content <- List(Osd.Text, Osd.Toggle(false), Osd.Choice("短"))) {
        show(content, label = long)
        assertEquals(panel, area.bounds.center(area.w - 24, 58))
        assert(bounds("osd-title").right < panel.w)
      }
      show(Osd.Choice(long), label = "输出")
      assertEquals(panel.w, area.w - 24)
      assert(bounds("osd-choice").right < panel.w)
    }
  }

  test("a replacement resizes around the center and a reversal starts at the current width") {
    val layout = new Layout(304)
    import layout.*
    show(Osd.Text, label = "完成", motion = true)
    val small = panel
    val t = 250000000L
    show(Osd.Gauge(70), now = t, motion = true, id = "volume")
    assertEquals(overlay.paintedFrame(t), small)
    val track = bounds("osd-meter")
    val turn = t + 32000000L
    val midway = overlay.paintedFrame(turn)
    assert(midway.w > small.w && midway.w < area.w - 24)
    assertEqualsDouble(midway.cx.toDouble, area.w / 2.0, .001)
    show(Osd.Gauge(71), now = turn, motion = true, id = "volume")
    assertEquals(bounds("osd-meter"), track)
    show(Osd.Text, label = "完成", now = turn, motion = true)
    assertEquals(overlay.paintedFrame(turn), midway)
    assertEquals(overlay.paintedFrame(turn + 400000000L), small)
  }

  test("hidden, expired and motion-disabled panels do not inherit an old width") {
    val layout = new Layout(304)
    import layout.*
    val wide = area.bounds.center(area.w - 24, 56)
    show(Osd.Text, label = "完成", motion = true)
    val small = panel
    overlay.clear(1L)
    assert(!overlay.needsFrame(1L))
    assertEquals(overlay.deadline(1L), Long.MaxValue)
    show(Osd.Gauge(1), now = 2L, motion = true)
    assertEquals(overlay.paintedFrame(2L), wide)

    val expired = settings.durationMs * 1000000L + 2L
    show(Osd.Text, label = "完成", now = expired, motion = true)
    assertEquals(overlay.paintedFrame(expired), small)
    show(Osd.Gauge(1), now = expired + 1, motion = false)
    assertEquals(overlay.paintedFrame(expired + 1), wide)
    assertEquals(overlay.deadline(expired + 1), Long.MaxValue)
  }

  test("gauges reserve a stable track across digit changes, mute and overdrive") {
    for (pixels <- List(220, 304, 480); style <- GaugeStyle.values) {
      val layout = new Layout(pixels)
      import layout.*
      show(Osd.Gauge(9), style)
      val inset = if (style == GaugeStyle.Card) 10 else 12
      assertEquals(panel.w, area.w - 2 * inset)
      assertEquals(panel.cx, area.w / 2)
      val track = bounds("osd-meter")
      val value = bounds("osd-value")
      assert(track.w >= 50)
      assert(value.right < pixels.toFloat)
      for (n <- List(0, 10, 99, 100, 125)) {
        show(Osd.Gauge(n, muted = true), style)
        assertEquals(bounds("osd-meter"), track)
        assertEquals(bounds("osd-value"), value)
      }
      style match {
        case GaugeStyle.Value =>
          assert(bounds("osd-title").bottom < track.y && track.right < value.x)
        case GaugeStyle.Card =>
          assert(bounds("osd-title").right < value.x && value.bottom < track.y)
          assertEquals(track.right, value.right)
        case GaugeStyle.Capsule =>
          assertEquals(scene.bounds("osd-title"), None)
          assertEquals(track.cy, value.cy)
      }
      show(Osd.Gauge(1800, 2400, " RPM"), style, percentage = false)
      assertEquals(scene.bounds("osd-value"), None)
      if (style == GaugeStyle.Card) assertEquals(bounds("osd-meter"), track)
      else assert(bounds("osd-meter").w > track.w)
      show(Osd.Gauge(1800, 2400, " revolutions per minute"), style)
      assert(bounds("osd-meter").w >= 50)
      assert(bounds("osd-value").right <= panel.w)
    }
  }
}
