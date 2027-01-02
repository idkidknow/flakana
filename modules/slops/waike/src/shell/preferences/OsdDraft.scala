package waike.shell.preferences

import waike.config.{Limits, Preferences}
import waike.shell.{
  BuiltinSource,
  ChoiceSource,
  CustomOsd,
  Labels,
  LevelSource,
  Model,
  ToggleSource,
}

/** Show every layout even with its sources off. Only enabled sources can play on screen. */
enum OsdSample(val kind: OsdKind, sources: Vector[BuiltinSource]) {
  case Gauge extends OsdSample(OsdKind.Gauge, LevelSource.values.toVector)
  case Toggle extends OsdSample(OsdKind.Toggle, ToggleSource.values.toVector)
  case Choice extends OsdSample(OsdKind.Choice, ChoiceSource.values.toVector)

  def source(prefs: Preferences): BuiltinSource =
    sources.find(_.field.get(prefs)).getOrElse(sources.head)
}

/** Switching kinds restores the last edit for that example, including incomplete input. */
final case class OsdComposer(
    kind: OsdKind = OsdKind.Gauge,
    drafts: Map[OsdKind, OsdDraft] = Map.empty,
    advanced: Boolean = false,
    icons: Boolean = false,
) {
  private[shell] def current(words: Labels): OsdDraft = drafts.getOrElse(kind, kind.example(words))
  def updated(draft: OsdDraft): OsdComposer = copy(drafts = drafts.updated(draft.kind, draft))
}

enum OsdKind(val key: String) {
  case Text extends OsdKind("text")
  case Toggle extends OsdKind("toggle")
  case Choice extends OsdKind("choice")
  case Gauge extends OsdKind("gauge")

  private[preferences] def title(words: Labels): String = this match {
    case Text => words("Text", "文字")
    case Toggle => words("Toggle", "开关")
    case Choice => words("Choice", "选项")
    case Gauge => words("Gauge", "数值")
  }

  private[preferences] def example(words: Labels): OsdDraft = this match {
    case Text => OsdDraft(this, words("Copied", "已复制"), "copy")
    case Toggle => OsdDraft(this, words("Touchpad", "触控板"), "touchpad")
    case Choice =>
      OsdDraft(this, words("Input method", "输入法"), "globe", "secondary", words("Pinyin", "拼音"))
    case Gauge =>
      OsdDraft(this, words("Fan speed", "风扇转速"), "sliders", "warm", "1800", "2400", " RPM")
  }
}

/** Keep partial text edits out of preferences. The preview and the command consume the same
 *  options.
 */
final case class OsdDraft(
    kind: OsdKind,
    label: String,
    icon: String,
    color: String = "accent",
    value: String = "",
    maximum: String = "100",
    unit: String = "%",
    muted: Boolean = false,
    on: Boolean = true,
    id: String = "",
    duration: String = "",
    output: Option[String] = None,
) {
  private lazy val options = {
    val content = kind match {
      case OsdKind.Text => Vector.empty
      case OsdKind.Toggle => Vector("state" -> (if (on) "on" else "off"))
      case OsdKind.Choice => Vector("value" -> value)
      case OsdKind.Gauge =>
        Vector("value" -> value) ++ Option.when(maximum != "100")("max" -> maximum) ++
          Option.when(unit != "%")("unit" -> unit) ++ Option.when(muted)("muted" -> "on")
    }
    content ++ Option.when(icon.nonEmpty)("icon" -> icon) ++
      Option.when(color.nonEmpty && color != "accent")("color" -> color) ++
      Option.when(id.nonEmpty)("id" -> id) ++ Option.when(duration.nonEmpty)(
        "duration-ms" -> duration
      )
  }

  lazy val request: Either[String, CustomOsd] = try {
    CustomOsd.validateOutput(output)
    Right(CustomOsd.parse(kind.key, label, options.toMap))
  } catch {
    case e: CustomOsd.InvalidOption => Left(e.key)
  }

  private[shell] def destination(state: Model): Option[String] = output match {
    case None => state.popup.map(p => state.osdOutput(p.output))
    case Some(name) => Option.when(state.connected.contains(name) && state.bar(name).enabled)(name)
  }

  private[preferences] def problem(key: String, words: Labels): String = key match {
    case "label" => words("Enter a label of 1–256 characters", "请输入 1–256 个字符的名称")
    case "value" if kind == OsdKind.Choice =>
      words("Enter a choice of 1–256 characters", "请输入 1–256 个字符的选项")
    case "value" => words("Value must be an integer from 0 to 2147483647", "数值须为 0–2147483647 的整数")
    case "max" => words("Maximum must be an integer from 1 to 2147483647", "上限须为 1–2147483647 的整数")
    case "unit" =>
      words("Use a unit of up to 256 characters or leave it empty", "单位最多 256 个字符，也可留空")
    case "icon" => words("Enter an icon name of up to 128 characters", "请输入图标名称，最多 128 个字符")
    case "color" => words("Choose a theme color or enter #RRGGBB", "请选择主题色或输入 #RRGGBB")
    case "id" => words("ID must be 1–128 characters", "ID 长度须为 1–128 个字符")
    case "duration-ms" =>
      val range = Limits.osdDurationMs
      words(
        s"Duration must be ${range.start}–${range.end} ms",
        s"时长须为 ${range.start}–${range.end} 毫秒",
      )
    case _ => words("Check the output name", "请检查屏幕名称")
  }

  /** A single POSIX shell word, including empty units, leading spaces and apostrophes. */
  private def quote(s: String): String =
    if (s.nonEmpty && s.forall(c => c < 128 && (c.isLetterOrDigit || "_.,/+:%-".contains(c)))) s
    else "'" + s.replace("'", "'\\''") + "'"

  lazy val command: Option[String] = request.toOption.map { _ =>
    val args = ("label" -> label) +: (options ++ output.map("output" -> _))
    val flags = args.map {
      case ("muted", _) => "--muted"
      case (key, text) if text.startsWith("--") => s"--$key=${quote(text)}"
      case (key, text) => s"--$key ${quote(text)}"
    }
    (s"waike --osd ${kind.key}" +: flags).mkString(" ")
  }
}
