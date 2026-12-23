package imgv

import java.io.IOException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path, Paths, StandardCopyOption}
import scala.util.control.NonFatal

final case class Style(
    border: Int = 0,
    color: Int = 0x59606c,
    shadow: Int = 0,
    opacity: Int = 40,
) {
  def padding: Int = if (opacity == 0) 0 else shadow
}

final case class Settings(
    window: Style = Style(),
    layer: Style = Style(border = 1, shadow = 20),
    filename: Boolean = true,
) {
  def style(floating: Boolean): Style = if (floating) layer else window

  def encode: String = {
    def group(name: String, s: Style) =
      f"""[$name]
         |border=${s.border}
         |color=#${s.color}%06x
         |shadow=${s.shadow}
         |opacity=${s.opacity}
         |""".stripMargin
    s"[viewer]\nfilename=$filename\n\n" + group("window", window) + "\n" +
      group("layer", layer)
  }
}

object Settings {
  private val root = sys.env
    .get("XDG_CONFIG_HOME")
    .map(Paths.get(_))
    .filter(_.isAbsolute)
    .getOrElse(Paths.get(sys.props("user.home"), ".config"))
  val path: Path = root.resolve("imgv/config.ini")
  val mimePath: Path = root.resolve("mimeapps.list")

  def parse(text: String): Settings = {
    var section = ""
    val fields = scala.collection.mutable.Map.empty[(String, String), String]
    text.linesIterator.map(_.trim).foreach { line =>
      if (line.startsWith("[") && line.endsWith("]"))
        section = line.drop(1).dropRight(1)
      else if (line.contains('=') && !line.startsWith("#")) {
        val Array(key, value) = line.split("=", 2)
        fields((section, key.trim)) = value.trim
      }
    }
    def read(group: String, fallback: Style): Style = {
      def number(key: String, max: Int, default: Int) =
        fields
          .get((group, key))
          .flatMap(_.toIntOption)
          .filter(v => v >= 0 && v <= max)
          .getOrElse(default)
      val color = fields
        .get((group, "color"))
        .filter(_.matches("#[a-fA-F0-9]{6}"))
        .map(s => Integer.parseInt(s.tail, 16))
      Style(
        number("border", 12, fallback.border),
        color.getOrElse(fallback.color),
        number("shadow", 48, fallback.shadow),
        number("opacity", 100, fallback.opacity),
      )
    }
    val defaults = Settings()
    Settings(
      read("window", defaults.window),
      read("layer", defaults.layer),
      fields
        .get(("viewer", "filename"))
        .flatMap(_.toBooleanOption)
        .getOrElse(defaults.filename),
    )
  }

  private def read(file: Path): String =
    if (Files.notExists(file)) ""
    else new String(Files.readAllBytes(file), UTF_8)

  def load(): Settings =
    try parse(read(path))
    catch {
      case NonFatal(e) =>
        System.err.println(s"imgv: $path: ${e.getMessage}")
        Settings()
    }

  def write(file: Path, text: String): Unit = {
    Files.createDirectories(file.getParent)
    if (
      Files
        .isSymbolicLink(file) || (Files.exists(file) && !Files.isWritable(file))
    )
      throw new IOException(s"Cannot replace linked or read-only file $file")
    val tmp = Files.createTempFile(file.getParent, ".imgv-", ".tmp")
    try {
      Files.write(tmp, text.getBytes(UTF_8))
      Files.move(
        tmp,
        file,
        StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING,
      )
    } finally Files.deleteIfExists(tmp)
  }

  def setDefault(layer: Boolean, file: Path = mimePath): Unit = {
    val desktop = if (layer) "imgv-layer.desktop" else "imgv.desktop"
    write(file, MimeApps.updated(read(file), desktop))
  }
}

object MimeApps {
  // Must match both desktop entries in _package.nix.
  val types =
    "png apng jpeg gif webp bmp tiff avif heif heic jxl svg+xml x-icon"
      .split(" ")
      .toList
      .map("image/" + _)

  /** Make desktop the default for supported types, preserving fallback order. */
  def updated(text: String, desktop: String): String = {
    val newline = if (text.contains("\r\n")) "\r\n" else "\n"
    val defaults = "[Default Applications]"
    val missing = scala.collection.mutable.LinkedHashSet.from(types)
    val result = List.newBuilder[String]
    var section = ""
    def finish(): Unit = if (section == defaults) {
      missing.foreach(key => result += s"$key=$desktop;")
      missing.clear()
    }
    text.linesIterator.foreach { line =>
      val stripped = line.trim
      val sep = line.indexOf('=')
      val key = line.take(sep).trim
      if (stripped.startsWith("[") && stripped.endsWith("]")) {
        finish()
        section = stripped
        result += line
      } else if (
        sep > 0 && types.contains(key) &&
        (section == defaults || section == "[Removed Associations]")
      ) {
        val other = line
          .drop(sep + 1)
          .split(";")
          .map(_.trim)
          .filter(s => s.nonEmpty && s != desktop)
          .toList
        val apps = if (section == defaults) {
          missing -= key
          desktop :: other
        } else other
        if (apps.nonEmpty) result += s"$key=${apps.mkString(";")};"
      } else result += line
    }
    finish()
    if (missing.nonEmpty) {
      result += defaults
      section = defaults
      finish()
    }
    result.result().mkString("", newline, newline)
  }
}
