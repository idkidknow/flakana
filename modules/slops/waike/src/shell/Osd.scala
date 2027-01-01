package waike.shell

import waike.config.{Field, Fields, Limits, Preferences, Tone}
import waike.graphics.Color
import waike.ui.Palette

/** Everything a source can ask the OSD to display. The view never receives the source. */
final case class Osd(
    label: String,
    content: Osd.Content,
    icon: Osd.Icon | Osd.ThemeIcon = Osd.Icon.Info,
    tone: Tone | Osd.Solid = Tone.Accent,
    durationMs: Option[Int] = None,
) {
  require(durationMs.forall(Limits.osdDurationMs.contains), "invalid OSD duration")

  def tint(palette: Palette): Color = tone match {
    case t: Tone => t.get(palette)
    case Osd.Solid(color) => color
  }
}

object Osd {
  private[shell] def invalidLineChar(c: Char): Boolean =
    Character.isISOControl(c) || c == '\u2028' || c == '\u2029'

  final case class Solid(color: Color)

  sealed trait Content
  case object Text extends Content
  final case class Toggle(on: Boolean) extends Content
  final case class Choice(value: String) extends Content
  final case class Gauge(
      value: Int,
      maximum: Int = 100,
      unit: String = "%",
      muted: Boolean = false,
  ) extends Content {
    require(maximum > 0, "a gauge needs a positive maximum")

    // PipeWire can report amplified audio. Only the fill saturates at the maximum.
    def fraction: Float = (value.toFloat / maximum).max(0).min(1)
    def caption: String = s"$value$unit"
  }

  final case class ThemeIcon private[shell] (file: String)

  enum Icon(val name: String, val path: String) {
    case Info extends Icon("info", Icons.info)
    case Check extends Icon("check", Icons.check)
    case Copy extends Icon("copy", Icons.copy)
    case Speaker extends Icon("speaker", Icons.speaker)
    case Mute extends Icon("mute", Icons.mute)
    case Headphones extends Icon("headphones", Icons.headphones)
    case Mic extends Icon("mic", Icons.mic)
    case MicOff extends Icon("mic-off", Icons.micOff)
    case Music extends Icon("music", Icons.music)
    case Sun extends Icon("sun", Icons.sun)
    case Moon extends Icon("moon", Icons.moon)
    case Monitor extends Icon("monitor", Icons.monitor)
    case Keyboard extends Icon("keyboard", Icons.keyboard)
    case KeyboardLight extends Icon("keyboard-light", Icons.keyboardLight)
    case Globe extends Icon("globe", Icons.globe)
    case Touchpad extends Icon("touchpad", Icons.touchpad)
    case Lock extends Icon("lock", Icons.lock)
    case CapsLock extends Icon("caps-lock", Icons.capsLock)
    case NumLock extends Icon("num-lock", Icons.numLock)
    case ScrollLock extends Icon("scroll-lock", Icons.scrollLock)
    case Battery extends Icon("battery", Icons.battery)
    case Power extends Icon("power", Icons.power)
    case Wifi extends Icon("wifi", Icons.wifi)
    case Bell extends Icon("bell", Icons.bell)
    case Sliders extends Icon("sliders", Icons.sliders)
  }
  object Icon {
    val named: Map[String, Icon] = values.iterator.map(i => i.name -> i).toMap
  }
}

/** Source identity controls replacement and filtering, independently of the displayed value. */
sealed trait OsdSource {
  def key: String
  def enabled(prefs: Preferences): Boolean
}

object OsdSource {
  final case class Custom(id: String) extends OsdSource {
    def key: String = "custom:" + id
    def enabled(prefs: Preferences): Boolean = prefs.settings.services.osd
  }
}

sealed trait BuiltinSource extends OsdSource {
  def field: Field[Boolean]
  def enabled(prefs: Preferences): Boolean = prefs.settings.services.osd && field.get(prefs)
  def key: String = toString
  private[shell] def sample(words: Labels): Osd
}

enum LevelSource(val field: Field[Boolean]) extends BuiltinSource {
  case Speaker extends LevelSource(Fields.osdSpeaker)
  case Microphone extends LevelSource(Fields.osdMicrophone)
  case Light extends LevelSource(Fields.osdBrightness)
  case KeyboardBacklight extends LevelSource(Fields.osdKeyboardBacklight)

  private[shell] def sample(words: Labels): Osd = reading(words, 65)

  private[shell] def reading(words: Labels, level: Int, muted: Boolean = false): Osd = {
    import Osd.*
    def audio(label: String, icon: Icon, tone: Tone): Osd = {
      val gauge = Gauge(level, muted = muted)
      val amplified = !muted && level > gauge.maximum
      Osd(label, gauge, icon, if (amplified) Tone.Warm else tone)
    }
    this match {
      case Speaker =>
        audio(
          words("Speaker", "扬声器"),
          if (muted) Icon.Mute else Icon.Speaker,
          Tone.Accent,
        )
      case Microphone =>
        audio(
          words("Microphone", "麦克风"),
          if (muted) Icon.MicOff else Icon.Mic,
          Tone.Secondary,
        )
      case Light => Osd(words("Brightness", "亮度"), Gauge(level), Icon.Sun, Tone.Warm)
      case KeyboardBacklight =>
        Osd(words("Keyboard backlight", "键盘背光"), Gauge(level), Icon.KeyboardLight, Tone.Warm)
    }
  }
}

enum ChoiceSource(val field: Field[Boolean]) extends BuiltinSource {
  case AudioOutput extends ChoiceSource(Fields.osdAudioOutput)
  case AudioInput extends ChoiceSource(Fields.osdAudioInput)
  case KeyboardLayout extends ChoiceSource(Fields.osdKeyboardLayout)
  case InputMethod extends ChoiceSource(Fields.osdInputMethod)

  private[shell] def sample(words: Labels): Osd = reading(
    words,
    this match {
      case AudioOutput => words("Headphones", "耳机")
      case AudioInput => words("USB microphone", "USB 麦克风")
      case KeyboardLayout => words("English (US)", "英语（美国）")
      case InputMethod => words("Pinyin", "拼音")
    },
  )

  private[shell] def reading(words: Labels, name: String): Osd = {
    import Osd.*
    // Device labels come from other processes. Keep them within the custom choice contract.
    val length = name.codePointCount(0, name.length).min(256)
    val line = name
      .take(name.offsetByCodePoints(0, length))
      .map(c => if (invalidLineChar(c)) ' ' else c)
      .trim
    val value = Choice(if (line.isBlank) "—" else line)
    this match {
      case AudioOutput => Osd(words("Output device", "音频输出设备"), value, Icon.Headphones)
      case AudioInput => Osd(words("Input device", "音频输入设备"), value, Icon.Mic, Tone.Secondary)
      case KeyboardLayout => Osd(words("Keyboard layout", "键盘布局"), value, Icon.Keyboard)
      case InputMethod => Osd(words("Input method", "输入法"), value, Icon.Globe, Tone.Secondary)
    }
  }
}

enum ToggleSource(val field: Field[Boolean]) extends BuiltinSource {
  case Touchpad extends ToggleSource(Fields.osdTouchpad)
  case DoNotDisturb extends ToggleSource(Fields.osdDoNotDisturb)

  private[shell] def sample(words: Labels): Osd = reading(words, true)
  private[shell] def reading(words: Labels, on: Boolean): Osd = {
    import Osd.*
    this match {
      case Touchpad =>
        Osd(
          words("Touchpad", "触控板"),
          Toggle(on),
          Icon.Touchpad,
          if (on) Tone.Accent else Tone.Muted,
        )
      case DoNotDisturb =>
        Osd(words.quiet, Toggle(on), Icon.Moon, if (on) Tone.Secondary else Tone.Muted)
    }
  }
}

final case class Indicator(
    output: String,
    source: OsdSource,
    osd: Osd,
    until: Long,
    // A mute toggle and a gain adjustment can produce the same gauge.
    muteOnly: Boolean = false,
)
