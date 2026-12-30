package waike

import java.nio.file.{Path, Paths}
import scala.annotation.tailrec
import waike.config.Settings
import waike.graphics.Size
import waike.shell.Panel
import waike.shell.preferences.Page

private[waike] enum Operation {
  case Start, Help, Version, Check, Doctor
  case Lock(waitReady: Boolean, notifyParent: Boolean)
  case Command(name: String)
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
    |       waike --lock [--wait-ready] [-c FILE]
    |       waike --check-config [-c FILE]
    |       waike --doctor [-c FILE]
    |       waike --preview FILE.png [--panel PANEL] [--page PAGE] [--output NAME]
    |             [--size WIDTHxHEIGHT] [--scale FACTOR] [-c FILE]
    |
    |Panels: ${Panel.names}
    |Pages for --panel settings: ${Page.values.map(_.id).mkString(", ")}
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
      case Preview(_) => ()
      case Command(panel) if Panel.parse(panel).nonEmpty => ()
      case _ => throw new IllegalArgumentException("--output needs --toggle or --preview")
    }
    if (c.file.nonEmpty) c.operation match {
      case Command(_) =>
        throw new IllegalArgumentException("the running process uses its original config path")
      case _ => ()
    }
    c
  }
}
