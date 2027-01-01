package waike.shell

import waike.config.{Limits, Tone}
import waike.graphics.Color

/** CLI and session bus requests share validation and the same content types as device readings. The
 *  destination is per call and never part of the source identity.
 */
final case class CustomOsd(
    label: String,
    content: Osd.Content,
    id: Option[String] = None,
    icon: Option[String] = None,
    color: Option[String] = None,
    durationMs: Option[Int] = None,
) {
  import CustomOsd.*
  check("label", line(label, 256), "a single line of 1–256 characters")
  check("id", id.forall(line(_, 128)), "a single line of 1–128 characters")
  check(
    "duration-ms",
    durationMs.forall(Limits.osdDurationMs.contains),
    s"a value in ${Limits.osdDurationMs.start}..${Limits.osdDurationMs.end}",
  )
  check(
    "icon",
    icon.forall(name =>
      line(name, 128) && name != "." && name != ".." &&
        name.forall(c => c.isLetterOrDigit || "-_.+@".contains(c))
    ),
    "an icon name of 1–128 characters",
  )
  val kind: String = content match {
    case Osd.Text => "text"
    case _: Osd.Toggle => "toggle"
    case Osd.Choice(value) =>
      check("value", line(value, 256), "a single line of 1–256 characters")
      "choice"
    case g: Osd.Gauge =>
      check("value", g.value >= 0, "a non-negative integer")
      check("unit", g.unit.isEmpty || line(g.unit, 256), "a single line or an empty string")
      "gauge"
  }
  def source: OsdSource.Custom = OsdSource.Custom(id.fold(s"$kind:$label")("id:" + _))
  val builtin = icon.flatMap(Osd.Icon.named.get)
  // Keep a named color symbolic until the shell paints with the active palette.
  private val tone: Tone | Osd.Solid = color match {
    case None => Tone.Accent
    case Some(name) =>
      Tone.values.find(_.key == name).getOrElse {
        val rgb = Color
          .parse(name)
          .getOrElse(
            throw new InvalidOption("color", s"#RRGGBB or one of $colors")
          )
        Osd.Solid(rgb)
      }
  }
  def osd(themed: Option[Osd.ThemeIcon]): Osd =
    Osd(label, content, builtin.getOrElse(themed.getOrElse(Osd.Icon.Info)), tone, durationMs)
}

object CustomOsd {

  /** Let the settings form identify the offending field without parsing CLI diagnostics. */
  private[shell] final class InvalidOption(val key: String, reason: String)
      extends IllegalArgumentException(s"--$key needs $reason")

  private def check(key: String, valid: Boolean, reason: => String): Unit =
    if (!valid) throw new InvalidOption(key, reason)

  val colors: String = Tone.values.map(_.key).mkString(", ")

  private def line(s: String, limit: Int): Boolean =
    s.length <= limit * 2 && s.codePointCount(0, s.length) <= limit && !s.isBlank &&
      !s.exists(Osd.invalidLineChar)

  def validateOutput(output: Option[String]): Unit =
    check("output", output.forall(line(_, 256)), "a display name")

  private val common = Set("id", "icon", "color", "duration-ms")

  def parse(kind: String, label: String, options: Map[String, String]): CustomOsd = {
    def allow(extra: String*): Unit =
      options.keysIterator.find(k => !common(k) && !extra.contains(k)).foreach { key =>
        throw new IllegalArgumentException(s"--$key is not valid for $kind")
      }
    def required(key: String): String = options.getOrElse(
      key,
      throw new IllegalArgumentException(s"$kind needs --$key"),
    )
    def integer(key: String): Int = required(key).toIntOption.getOrElse(
      throw new InvalidOption(key, "an integer")
    )
    def enabled(key: String): Boolean = required(key) match {
      case "on" => true
      case "off" => false
      case _ => throw new IllegalArgumentException(s"--$key needs on or off")
    }

    val content = kind match {
      case "text" =>
        allow()
        Osd.Text
      case "toggle" =>
        allow("state")
        Osd.Toggle(enabled("state"))
      case "choice" =>
        allow("value")
        Osd.Choice(required("value"))
      case "gauge" =>
        allow("value", "max", "unit", "muted")
        val maximum = if (options.contains("max")) integer("max") else 100
        check("max", maximum > 0, "a positive integer")
        Osd.Gauge(
          integer("value"),
          maximum,
          options.getOrElse("unit", "%"),
          options.contains("muted") && enabled("muted"),
        )
      case _ => throw new IllegalArgumentException("--osd needs text, toggle, choice or gauge")
    }
    CustomOsd(
      label,
      content,
      options.get("id"),
      options.get("icon"),
      options.get("color"),
      Option.when(options.contains("duration-ms"))(integer("duration-ms")),
    )
  }
}
