package waike.shell

import waike.config.{Limits, Services, Tone}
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
  def enabled(services: Services): Boolean
}

object OsdSource {
  final case class Custom(id: String) extends OsdSource {
    def key: String = "custom:" + id
    def enabled(services: Services): Boolean = services.osd
  }
}

enum LevelSource extends OsdSource {
  case Speaker, Microphone, Light

  def key: String = toString
  def enabled(services: Services): Boolean = services.osd && (this match {
    case Speaker => services.indicators.speaker
    case Microphone => services.indicators.microphone
    case Light => services.indicators.brightness
  })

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
    }
  }
}

final case class Indicator(output: String, source: OsdSource, osd: Osd, until: Long)
