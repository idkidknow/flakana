package waike.desktop

import cats.effect.IO
import java.nio.file.{Files, Paths}
import java.util.Locale
import scala.scalanative.unsafe.*
import waike.bindings.Gio.*
import waike.config.Shortcut

final case class Application(
    id: String,
    name: String,
    command: String,
    icon: Option[String],
    generic: String = "",
    startupClass: String = "",
    keywords: Vector[String] = Vector.empty,
    shortcut: Option[Shortcut] = None,
) {
  private[waike] val title = name.toLowerCase(Locale.ROOT)
  private val program = command.toLowerCase(Locale.ROOT)
  private val desktop = id.toLowerCase(Locale.ROOT).stripSuffix(".desktop")
  private val windowClass = startupClass.toLowerCase(Locale.ROOT)
  private val detail = {
    val desktopId = id.stripSuffix(".desktop")
    if (generic.isEmpty && startupClass.isEmpty && keywords.isEmpty && desktopId == name) title
    else
      (Vector(generic, desktopId, startupClass) ++ keywords)
        .mkString(" ")
        .toLowerCase(Locale.ROOT)
  }
  private val initials = {
    // Walk code points to preserve supplementary characters without a regex per entry.
    val out = new java.lang.StringBuilder
    var at = 0
    var first = true
    while (at < title.length) {
      val cp = title.codePointAt(at)
      val separator = Character.isWhitespace(cp) || cp == '.' || cp == '_' || cp == '-'
      if (first && !separator) out.appendCodePoint(cp)
      first = separator
      at += Character.charCount(cp)
    }
    out.toString
  }

  private[waike] def windowRank(app: String): Int =
    if (app.isEmpty) 0
    else if (desktop.equalsIgnoreCase(app) || id.equalsIgnoreCase(app)) 3
    else if (startupClass.equalsIgnoreCase(app)) 2
    else if (command.equalsIgnoreCase(app)) 1
    else 0

  def matchesWindow(app: String): Boolean = windowRank(app) > 0

  // A name fragment or an exact class / desktop ID can explain a query on its own.
  // Treat partial IDs like "github" in "io.github.…" as metadata.
  private[waike] def identityScore(word: String): Int =
    if (title == word) 160
    else if (title.startsWith(word)) 120
    else if (
      program == word || initials == word || desktop == word || windowClass == word ||
      id.equalsIgnoreCase(word)
    ) 110
    else if (title.contains(word)) 85
    else if (program.contains(word)) 65
    else -1

  private def matchWord(word: String): Int = {
    val identity = identityScore(word)
    if (identity >= 0) identity
    else if (detail.contains(word)) 40
    else if (word.length >= 2)
      Applications.fuzzy(word, title).max(Applications.fuzzy(word, program))
    else -1
  }

  def score(words: List[String]): Int = words.foldLeft(0) { (result, word) =>
    if (result < 0) result
    else {
      val weight = matchWord(word)
      if (weight < 0) -1 else result + weight
    }
  }
}

object Applications {
  private[waike] def fuzzy(word: String, text: String): Int = {
    var start = 0
    var first = -1
    var i = 0
    while (i < word.length) {
      val position = text.indexOf(word.charAt(i), start)
      if (position < 0) return -1
      if (i == 0) first = position
      start = position + 1
      i += 1
    }
    (24 - first - (start - first - word.length) * 2).max(1)
  }

  /** Exclude paths and arguments from search results because they can contain private data. */
  def shortcuts(entries: Vector[Shortcut]): Vector[Application] =
    entries.zipWithIndex.map { (entry, index) =>
      val program = entry.command.head.split("/").lastOption.getOrElse("")
      Application(
        s"/$index",
        entry.name,
        program,
        None,
        entry.description,
        keywords = entry.keywords,
        shortcut = Some(entry),
      )
    }

  def filter(apps: Vector[Application], input: String): Vector[Application] = {
    val words = input.toLowerCase(Locale.ROOT).split("\\s+").filter(_.nonEmpty).toList
    if (words.isEmpty) apps
    else apps.map(app => app -> app.score(words)).filter(_._2 >= 0).sortBy(-_._2).map(_._1)
  }

  def ordered(apps: Vector[Application], favorites: Vector[String]): Vector[Application] = {
    val order = favorites.zipWithIndex.toMap
    apps.sortBy(a => (order.getOrElse(a.id, Int.MaxValue), a.title))
  }

  private[desktop] lazy val roots = {
    val local = sys.env.getOrElse("XDG_DATA_HOME", sys.env.getOrElse("HOME", ".") + "/.local/share")
    val dirs = sys.env.getOrElse("XDG_DATA_DIRS", "/usr/local/share:/usr/share").split(":")
    (local +: dirs.toList).distinct.map(Paths.get(_)).filter(_.isAbsolute)
  }

  private[waike] final class Icons(theme: String) {
    private val dirs = {
      val folder = List(
        "48x48",
        "64x64",
        "scalable",
        "96x96",
        "128x128",
        "32x32",
        "256x256",
        "24x24",
        "22x22",
        "16x16",
      )
      val legacy = sys.env.get("HOME").map(Paths.get(_).resolve(".icons")).toList
      val iconRoots = legacy ++ roots.map(_.resolve("icons"))
      val candidates = for {
        name <- List(theme, "hicolor").distinct
        root <- iconRoots.map(_.resolve(name)) if Files.isDirectory(root)
        category <- List("apps", "status", "devices", "mimetypes")
        size <- folder
        dir <- List(
          root.resolve(size).resolve(category),
          root.resolve(category).resolve(size.takeWhile(_ != 'x')),
        )
        if Files.isDirectory(dir)
      } yield dir
      (candidates ++ roots.map(_.resolve("pixmaps")).filter(Files.isDirectory(_))).distinct
    }

    def notification(source: String): Option[String] = scala.util
      .Try {
        if (source.isBlank || source.length > 4096) None
        else {
          val file = if (source.startsWith("file:///")) Track.artwork(source) else resolve(source)
          file.filter { path =>
            val name = path.toLowerCase(Locale.ROOT)
            (List(".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp").exists(name.endsWith) ||
              (!source.contains("/") && name.endsWith(".svg"))) &&
            Files.size(Paths.get(path)) <= 16L * 1024 * 1024
          }
        }
      }
      .toOption
      .flatten

    def resolve(name: String): Option[String] = {
      if (name.isBlank || name.length > 4096) None
      else if (name.startsWith("/")) Option.when(Files.isRegularFile(Paths.get(name)))(name)
      else if (name.contains("/")) None
      else {
        val base = name.stripSuffix(".png").stripSuffix(".svg")
        dirs.iterator
          .flatMap(d => Iterator(d.resolve(base + ".png"), d.resolve(base + ".svg")))
          .find(Files.isRegularFile(_))
          .map(_.toString)
      }
    }
  }

  private lazy val defaultIcons = new Icons("hicolor")
  private[desktop] def iconPath(name: String): Option[String] = defaultIcons.resolve(name)

  /** The catalogue is private to one refresh worker. Cache only hits, so a newly installed icon
   *  becomes available on the next refresh.
   */
  final class Catalog(theme: String) {
    private lazy val icons = if (theme == "hicolor") defaultIcons else new Icons(theme)
    private val resolved = scala.collection.mutable.Map.empty[String, String]

    private def resolve(name: String): Option[String] =
      resolved.get(name).filter(path => Files.isRegularFile(Paths.get(path))).orElse {
        icons.resolve(name).map { path =>
          if (resolved.size > 2048) resolved.clear()
          resolved(name) = path
          path
        }
      }

    private def strings(ptr: Ptr[CString]): Vector[String] = {
      val values = Vector.newBuilder[String]
      var i = 0
      while (ptr != null && i < 128 && ptr(i) != null) {
        values += fromCString(ptr(i))
        i += 1
      }
      values.result()
    }

    def load: IO[Vector[Application]] = IO.blocking {
      val apps = Vector.newBuilder[Application]
      val all = g_app_info_get_all()
      def string(c: CString) = if (c == null) "" else fromCString(c)
      var node = all
      try {
        while (node != null) {
          val info = node._1
          val id = string(g_app_info_get_id(info))
          if (id.nonEmpty && g_app_info_should_show(info) != 0) {
            val name = string(g_app_info_get_display_name(info))
            val executable =
              string(g_app_info_get_executable(info)).split('/').lastOption.getOrElse("")
            val icon = g_app_info_get_icon(info)
            val path =
              if (icon == null) None
              else if (g_type_check_instance_is_a(icon, g_themed_icon_get_type()) != 0)
                strings(g_themed_icon_get_names(icon)).iterator.flatMap(resolve).nextOption()
              else {
                val value = g_icon_to_string(icon)
                try resolve(string(value))
                finally g_free(value)
              }
            val image = path.orElse(resolve(id.stripSuffix(".desktop"))).orElse(resolve(executable))
            val app = Application(id, name, executable, image)
            if (g_type_check_instance_is_a(info, g_desktop_app_info_get_type()) != 0)
              apps += app.copy(
                generic = string(g_desktop_app_info_get_generic_name(info)),
                startupClass = string(g_desktop_app_info_get_startup_wm_class(info)),
                keywords = strings(g_desktop_app_info_get_keywords(info)),
              )
            else apps += app
          }
          node = node._2.asInstanceOf[Ptr[GList]]
        }
        apps.result().distinctBy(_.id)
      } finally {
        node = all
        while (node != null) {
          g_object_unref(node._1)
          node = node._2.asInstanceOf[Ptr[GList]]
        }
        g_list_free(all)
      }
    }
  }

  def launch(id: String): IO[Unit] = IO.blocking {
    Zone {
      val app = g_desktop_app_info_new(toCString(id))
      require(app != null, s"application no longer installed: $id")
      try {
        val error = stackalloc[Ptr[Error]]()
        !error = null
        if (g_app_info_launch(app, null, null, error) == 0) {
          val reason =
            if (!error == null) s"cannot launch $id"
            else
              try fromCString((!error)._3)
              finally g_error_free(!error)
          throw new java.io.IOException(reason)
        }
      } finally g_object_unref(app)
    }
  }
}
