package waike

import java.nio.file.{Path, Paths}
import scala.annotation.tailrec
import waike.config.{Limits, Settings}
import waike.graphics.Size
import waike.shell.{CustomOsd, Osd, Panel}
import waike.shell.preferences.Page

private[waike] enum Operation {
  case Start, Help, Version, Check, Doctor
  case Lock(waitReady: Boolean, notifyParent: Boolean)
  case Command(name: String)
  case ShowOsd(request: CustomOsd)
  case Preview(path: String)
}

private[waike] final case class Cli(
    operation: Operation = Operation.Start,
    file: Option[Path] = None,
    output: Option[String] = None,
    size: Option[Size] = None,
    panel: Option[Panel] = None,
    page: Option[Page] = None,
    scale: Option[Float] = None,
) {
  def config: Path = file.getOrElse(Settings.defaultPath)
}

private[waike] object Cli {
  import Operation.*
  val help = s"""Usage: waike [-c FILE]
    |       waike --toggle PANEL [--output NAME] | --close | --reload
    |       waike --osd text --label TEXT [OSD OPTIONS]
    |       waike --osd toggle --label NAME --state on|off [OSD OPTIONS]
    |       waike --osd choice --label NAME --value TEXT [OSD OPTIONS]
    |       waike --osd gauge --label NAME --value INTEGER [--max INTEGER]
    |             [--unit TEXT] [--muted] [OSD OPTIONS]
    |       waike --lock [--wait-ready] [-c FILE]
    |       waike --check-config [-c FILE]
    |       waike --doctor [-c FILE]
    |       waike --preview FILE.png [--panel PANEL] [--page PAGE] [--output NAME]
    |             [--size WIDTHxHEIGHT] [--scale FACTOR] [-c FILE]
    |
    |Panels: ${Panel.names}
    |Pages for --panel settings: ${Page.values.map(_.id).mkString(", ")}
    |OSD options: --id ID (update in place), --output NAME (override for this call)
    |             --icon NAME (built-in, then icon theme, then info)
    |             --color NAME|'#RRGGBB' (default accent)
    |             --duration-ms MS (${Limits.osdDurationMs.start}..${Limits.osdDurationMs.end}, this call only)
    |Gauges use a non-negative integer, default maximum 100 and unit '%'.
    |Use --unit '' to omit the unit. Values above the maximum fill the bar.
    |Theme colors: ${CustomOsd.colors}
    |Built-in OSD icons: ${Osd.Icon.values.map(_.name).mkString(", ")}
    |
    |Start a vertical shell on enabled Wayland outputs. The default configuration
    |is $$XDG_CONFIG_HOME/waike/config.toml. Preview uses sample data without a
    |Wayland connection. Running-shell commands use the session D-Bus.
    |""".stripMargin

  private def panel(name: String): Panel = Panel
    .parse(name)
    .getOrElse(
      throw new IllegalArgumentException(s"unknown panel '$name' (choose from ${Panel.names})")
    )

  private def size(name: String): Size = name.split("x", -1).toList match {
    case w :: h :: Nil
        if w.toIntOption.exists(n => n >= 320 && n <= 8192) &&
          h.toIntOption.exists(n => n >= 320 && n <= 8192) =>
      Size(w.toInt.toFloat, h.toInt.toFloat)
    case _ => throw new IllegalArgumentException("expected WIDTHxHEIGHT in the range 320..8192")
  }

  def parse(args: List[String]): Cli = {
    def action(c: Cli, op: Operation): Cli = {
      require(c.operation == Start, "choose only one operation")
      c.copy(operation = op)
    }
    def osd(c: Cli, kind: String, args: List[String]): Cli = {
      @tailrec def collect(rest: List[String], acc: Map[String, String]): Map[String, String] =
        rest match {
          case Nil => acc
          case flag :: tail if flag.startsWith("--") =>
            val (name, attached) = flag.span(_ != '=')
            val key = name.drop(2)
            require(!acc.contains(key), s"repeated OSD option '$name'")
            if (key == "muted") {
              require(attached.isEmpty, "--muted takes no value")
              collect(tail, acc.updated(key, "on"))
            }
            // --label=--foo is unambiguous even when the value looks like a flag.
            else if (attached.nonEmpty) collect(tail, acc.updated(key, attached.tail))
            else
              tail match {
                case value :: more if !value.startsWith("--") =>
                  collect(more, acc.updated(key, value))
                case _ => throw new IllegalArgumentException(s"missing value for $flag")
              }
          case arg :: _ => throw new IllegalArgumentException(s"unexpected OSD argument '$arg'")
        }
      val options = collect(args, c.output.map("output" -> _).toMap)
      val output = options.get("output")
      CustomOsd.validateOutput(output)
      val request = CustomOsd.parse(
        kind,
        options.getOrElse("label", ""),
        options - "label" - "output",
      )
      action(c.copy(output = output), ShowOsd(request))
    }
    @tailrec def loop(rest: List[String], c: Cli): Cli = rest match {
      case Nil => c
      case ("--help" | "-h") :: tail => loop(tail, action(c, Help))
      case "--version" :: tail => loop(tail, action(c, Version))
      case "--lock" :: "--wait-ready" :: tail => loop(tail, action(c, Lock(true, false)))
      case "--lock" :: "--notify-parent" :: tail => loop(tail, action(c, Lock(false, true)))
      case "--lock" :: tail => loop(tail, action(c, Lock(false, false)))
      case "--check-config" :: tail => loop(tail, action(c, Check))
      case "--doctor" :: tail => loop(tail, action(c, Doctor))
      case ("-c" | "--config") :: file :: tail if c.file.isEmpty =>
        loop(tail, c.copy(file = Some(Paths.get(file))))
      case "--toggle" :: name :: tail => loop(tail, action(c, Command(panel(name).toString)))
      case "--osd" :: kind :: tail => osd(c, kind, tail)
      case "--reload" :: tail => loop(tail, action(c, Command("reload")))
      case "--close" :: tail => loop(tail, action(c, Command("close")))
      case "--preview" :: file :: tail => loop(tail, action(c, Preview(file)))
      case "--output" :: output :: tail if output.nonEmpty && c.output.isEmpty =>
        loop(tail, c.copy(output = Some(output)))
      case "--panel" :: name :: tail if c.panel.isEmpty =>
        loop(tail, c.copy(panel = Some(panel(name))))
      case "--page" :: name :: tail if c.page.isEmpty =>
        val page = Page
          .parse(name)
          .getOrElse(throw new IllegalArgumentException(s"unknown settings page '$name'"))
        loop(tail, c.copy(page = Some(page)))
      case "--size" :: value :: tail if c.size.isEmpty =>
        loop(tail, c.copy(size = Some(size(value))))
      case "--scale" :: value :: tail if c.scale.isEmpty =>
        val scale = value.toFloatOption
          .filter(n => n >= .5 && n <= 4)
          .getOrElse(throw new IllegalArgumentException("expected --scale between 0.5 and 4"))
        loop(tail, c.copy(scale = Some(scale)))
      case flag :: _ =>
        throw new IllegalArgumentException(s"invalid or incomplete option '$flag', see --help")
    }
    val c = loop(args, Cli())
    require(c.page.isEmpty || c.panel.contains(Panel.Settings), "--page needs --panel settings")
    c.operation match {
      case Preview(_) =>
        val dims = c.size.getOrElse(Size(1440, 900))
        val factor = c.scale.getOrElse(1f)
        require(dims.w * dims.h * factor * factor <= 36000000, "preview exceeds 36 megapixels")
      case _ =>
        require(
          c.panel.isEmpty && c.size.isEmpty && c.scale.isEmpty,
          "preview options need --preview",
        )
    }
    if (c.output.nonEmpty) c.operation match {
      case Preview(_) | ShowOsd(_) => ()
      case Command(panel) if Panel.parse(panel).nonEmpty => ()
      case _ => throw new IllegalArgumentException("--output needs --toggle, --osd or --preview")
    }
    if (c.file.nonEmpty) c.operation match {
      case Command(_) | ShowOsd(_) =>
        throw new IllegalArgumentException("the running process uses its original config path")
      case _ => ()
    }
    c
  }
}
