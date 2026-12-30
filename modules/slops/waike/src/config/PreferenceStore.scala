package waike.config

import cats.effect.IO
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path, StandardCopyOption}
import scala.util.control.NonFatal

/** Store each override with its TOML baseline so a reload can discard stale fields individually. */
private[waike] object PreferenceStore {
  private val maxBytes = 512 * 1024
  private val version = 3

  private def folder: Path = sys.env
    .get("XDG_STATE_HOME")
    .map(Path.of(_))
    .filter(_.isAbsolute)
    .getOrElse(Path.of(sys.env.getOrElse("HOME", "."), ".local/state"))
    .resolve("waike")

  private def absolute(config: Path) = config.toAbsolutePath.normalize.toString

  def location(config: Path): Path = {
    // Resolving symlinks here would give each Home Manager generation a new state file.
    val id =
      absolute(config).foldLeft(0xcbf29ce484222325L)((n, c) => (n ^ c.toLong) * 0x100000001b3L)
    folder.resolve(s"preferences-${id.toHexString}.json")
  }

  private def entries(fields: Vector[Field[?]], prefs: Preferences): ujson.Obj =
    ujson.Obj.from(fields.flatMap(f => f.entry(prefs).map(f.key -> _)))

  def encode(config: Path, prefs: Preferences): String = {
    val outputs = ujson.Obj()
    prefs.allOutputs.toVector.sorted.foreach { name =>
      val changed = entries(Fields.output(name).all, prefs)
      if (changed.obj.nonEmpty) outputs(name) = changed
    }
    val data = ujson.Obj(
      "config" -> absolute(config),
      "version" -> version,
      "settings" -> entries(Fields.global ++ Fields.defaults.all, prefs),
      "outputs" -> outputs,
    )
    // With remember off in both places there is no field override to carry its TOML baseline.
    // Distinguish an explicit UI snapshot from old state predating a switch to session-only TOML.
    if (!prefs.base.gui.remember && !prefs.settings.gui.remember) data("rememberBase") = false
    ujson.write(data, indent = 2)
  }

  private def applyEntries(initial: Preferences, data: ujson.Value, fields: Vector[Field[?]]) =
    fields.foldLeft(initial) { (p, f) =>
      data.objOpt.flatMap(_.get(f.key)).fold(p)(f.restoreEntry(p, _))
    }

  def decode(config: Path, base: Settings, text: String): Preferences = {
    val defaults = Preferences.from(base)
    val data = ujson.read(text)
    if (
      data("config").str != absolute(config) || !data.obj
        .get("version")
        .flatMap(_.numOpt)
        .contains(version.toDouble)
    ) defaults
    else {
      val fields = data.obj.getOrElse("settings", ujson.Obj())
      val policy = applyEntries(defaults, fields, Fields.policy)
      val frozen = data.obj.get("rememberBase").contains(ujson.False)
      if (!base.gui.remember && !policy.settings.gui.remember && !frozen) defaults
      else {
        val global = applyEntries(
          policy,
          fields,
          Fields.global.filterNot(Fields.policy.contains) ++ Fields.defaults.all,
        )
        data.obj.get("outputs").flatMap(_.objOpt).toVector.flatMap(_.iterator).foldLeft(global) {
          case (p, (name, values)) if Fields.connector(name) =>
            applyEntries(p, values, Fields.output(name).all)
          case (p, _) => p
        }
      }
    }
  }

  def open(config: Path, optional: Boolean): IO[Preferences] =
    Settings.loadFile(config, optional).flatMap { file =>
      load(config, file.settings).map(_.copy(declared = file.declared))
    }

  def load(config: Path, base: Settings): IO[Preferences] =
    IO.blocking {
      val source = location(config)
      try {
        if (!Files.isRegularFile(source)) Preferences.from(base)
        else {
          require(Files.size(source) <= maxBytes, "settings file too large")
          decode(config, base, new String(Files.readAllBytes(source), UTF_8))
        }
      } catch {
        case NonFatal(e) =>
          System.err.println(s"waike: ignoring $source: ${e.getMessage}")
          Preferences.from(base)
      }
    }

  def save(config: Path, prefs: Preferences): IO[Unit] =
    IO.blocking {
      val data = encode(config, prefs).getBytes(UTF_8)
      require(data.length <= maxBytes, "settings file too large")
      val file = location(config)
      val dir = Files.createDirectories(file.getParent)
      val tmp = Files.createTempFile(dir, ".settings-", ".tmp")
      try {
        Files.write(tmp, data)
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        ()
      } finally Files.deleteIfExists(tmp)
    }
}
