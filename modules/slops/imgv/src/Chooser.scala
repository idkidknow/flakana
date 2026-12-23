package imgv

import cats.effect.IO
import java.io.{File, IOException}
import java.util.Locale
import Palette.*

private object Chooser {
  case class Entry(file: File, directory: Boolean) {
    val name = file.getName
    val lower = name.toLowerCase(Locale.ROOT)
    val image = Album.supported(name)
    val kind =
      if (directory) "Folder"
      else if (!name.contains('.')) "File"
      else name.substring(name.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT)
  }

  def list(dir: File): Vector[Entry] = {
    val files = Option(dir.listFiles())
      .getOrElse(throw new IOException(s"Cannot read $dir"))
    files.iterator
      .map(f => Entry(f, f.isDirectory))
      .filter(e => e.directory || e.file.isFile)
      .toVector
      .sortBy(e => (!e.directory, e.lower, e.name))
  }
}

private final class Chooser(v: Viewer)
    extends DialogPanel(v, "Open image", 740, 554) {
  import Chooser.*
  private val home = new File(sys.env.getOrElse("HOME", sys.props("user.home")))
  private var folder = viewer.picture.fold(
    new File(sys.props("user.dir")).getAbsoluteFile
  )(_.file.getParentFile)
  private var entries = Vector.empty[Entry]
  private var visible = Vector.empty[Entry]
  private var filter = ""
  private var location = Option.empty[String]
  private var hidden = false
  private var all = false
  private var position = 0
  private var first = 0
  private var lastClick = Option.empty[(String, Int)]
  private var double = false
  private val rowHeight = 40
  private def rows = ((footer - 160) / rowHeight).toInt.max(1)
  private def selection = visible.lift(position)
  private def showSelection(): Unit = {
    position = position.min(visible.size - 1).max(0)
    first = first
      .min(position)
      .max(position - rows + 1)
      .min(visible.size - rows)
      .max(0)
  }

  private def refresh(): Unit = {
    val search = filter.toLowerCase(Locale.ROOT)
    visible = entries.filter(e =>
      (hidden || !e.name.startsWith(
        "."
      )) && (e.directory || all || e.image) && e.lower.contains(search)
    )
    first = 0
    position = 0
    message("")
  }

  private def enter(dir: File): Unit = {
    val previous = folder
    entries = list(dir)
    folder = dir
    filter = ""
    location = None
    refresh()
    val index = visible.indexWhere(_.file == previous)
    if (index >= 0) position = index
    showSelection()
  }

  try enter(folder)
  catch { case e: IOException => message(e.getMessage, true) }

  private def openFile(file: File): IO[Unit] =
    viewer.open(file.getPath).map(_ => close())

  private def visit(f: File): IO[Unit] = attempt(
    IO.blocking {
      val file = f.toPath.toAbsolutePath.normalize().toFile
      if (file.isDirectory) {
        enter(file)
        None
      } else if (!file.isFile)
        throw new IOException("File not found · " + file.getPath)
      else Some(file)
    }.flatMap(_.fold(IO.unit)(openFile))
  )

  override protected def accept: IO[Unit] = location match {
    case Some(s) =>
      val dest =
        if (s == "~") home
        else if (s.startsWith("~/")) new File(home, s.drop(2))
        else if (s.startsWith("/")) new File(s)
        else new File(folder, s)
      visit(dest)
    case _ =>
      selection.fold(IO.unit) { entry =>
        if (entry.directory) visit(entry.file)
        else attempt(openFile(entry.file))
      }
  }

  override def wheel(delta: Double): Unit = {
    first = (first + (delta / 4).round.toInt).min(visible.size - rows).max(0)
    dirty()
  }

  private def up = Option(folder.getParentFile).fold(IO.unit)(visit)
  private def edit(f: String => String): Unit = {
    location match {
      case Some(s) => location = Some(f(s))
      case None =>
        filter = f(filter)
        refresh()
    }
    message("")
  }
  private def select(i: Int): Unit = {
    location = None
    position = i
    showSelection()
  }
  override protected def shortcut(code: Int, ch: Int): IO[Unit] = {
    if (code == 0xff08 && location.isEmpty && filter.isEmpty) up
    else
      IO {
        code match {
          case 0xff52 => select(position - 1)
          case 0xff54 => select(position + 1)
          case 0xff55 => select(position - rows)
          case 0xff56 => select(position + rows)
          case 0xff50 => select(0)
          case 0xff57 => select(visible.size - 1)
          case 0xff08 =>
            edit(s =>
              if (s.isEmpty) "" else s.take(s.offsetByCodePoints(s.length, -1))
            )
          case 'l' if ch == 12 =>
            location = Some("")
            message("")
          case 'h' if ch == 8 =>
            hidden = !hidden
            refresh()
          case '/' if location.isEmpty => location = Some("/")
          case _ if ch >= 32 && ch != 127 =>
            edit(_ + new String(Character.toChars(ch)))
          case _ => ()
        }
      }
  }

  override protected def clicked(id: String, time: Int): Unit = {
    double = lastClick.exists((prev, t) =>
      id == prev && time - t >= 0 && time - t < 400
    )
    lastClick = if (double) None else Some((id, time))
  }

  protected def body(c: Canvas): Unit = {
    button(c, Box(22, 78, 40, 36), "↑", enabled = folder.getParentFile != null)(
      up
    )
    button(c, Box(70, 78, 68, 36), "Home")(visit(home))
    val path = Box(146, 78, width - 168, 36)
    hit("path", path)(IO {
      location = Some(folder.getPath.stripSuffix("/") + "/")
    })
    c.rect(
      path,
      if (location.nonEmpty) selected else if (hot(path)) control else card,
      8,
    )
    c.label(
      path.expand(-8),
      location.fold(folder.getPath)(_ + "│"),
      if (location.nonEmpty) accent else text,
    )
    val info = Box(28, 119, width - 238, 32)
    c.label(
      info,
      if (filter.isEmpty) "Name" else "Filter   " + filter + "│",
      if (filter.isEmpty) muted else accent,
      13,
      true,
    )
    if (filter.nonEmpty)
      button(c, Box(width - 208, 121, 68, 28), "Clear", flat = true)(IO {
        filter = ""; refresh()
      })
    c.label(
      Box(width - 128, 119, 94, 32),
      s"${visible.size} items",
      muted,
      13,
      end = true,
    )
    if (visible.isEmpty)
      c.label(
        Box(24, 150, width - 48, footer - 150),
        if (all) "No matching files or folders"
        else "No matching images or folders",
        muted,
        center = true,
      )
    visible.slice(first, first + rows).zipWithIndex.foreach { (entry, i) =>
      val index = first + i
      val b = Box(20, 152 + i * rowHeight, width - 40, rowHeight - 2)
      hit("entry-" + entry.file.getPath, b)(IO {
        select(index)
        message("")
      } *> IO.defer(if (double) accept else IO.unit))
      val active = location.isEmpty && index == position
      if (active || hot(b)) c.rect(b, if (active) selected else control, 7)
      val icon = Box(b.x + 12, b.y + 12, 18, 14)
      if (entry.directory) {
        c.rect(Box(icon.x, icon.y - 2, 9, 6), 0xeac28b, 2)
        c.rect(icon, 0xeac28b, 2)
      } else {
        c.rect(icon, if (active) accent else muted, 3)
        c.rect(icon.expand(-2), card, 2)
        c.rect(
          Box(icon.x + 4, icon.y + 4, 4, 4),
          if (active) accent else muted,
          2,
        )
      }
      c.label(
        Box(b.x + 42, b.y, b.w - 160, b.h),
        entry.name,
        if (active) accent else text,
      )
      c.label(
        Box(b.right - 112, b.y, 96, b.h),
        entry.kind,
        muted,
        12,
        end = true,
      )
    }
    if (visible.size > rows) {
      val length = rows * rowHeight.toDouble
      val size = (length * rows / visible.size).max(20)
      val track = Box(width - 18, 152, 14, length)
      hit(
        "scroll",
        track,
        Some(p =>
          first = (clamp(
            (p.y - 152 - size / 2) / (length - size),
            0,
            1,
          ) * (visible.size - rows)).round.toInt
        ),
      )(IO.unit)
      c.rect(
        Box(
          width - 13,
          152 + (length - size) * first / (visible.size - rows),
          4,
          size,
        ),
        if (hot(track)) accent else hover,
        2,
      )
    }
    if (notice.nonEmpty) status(c, Box(22, footer + 16, width - 266, 40), "")
    else {
      button(
        c,
        Box(22, footer + 16, 90, 40),
        if (all) "All files" else "Images",
        active = all,
      )(IO { all = !all; refresh() })
      button(
        c,
        Box(120, footer + 16, 82, 40),
        "Hidden",
        active = hidden,
        flat = true,
      )(IO { hidden = !hidden; refresh() })
      if (width > 630)
        c.label(
          Box(212, footer + 16, width - 450, 40),
          "Type to filter   ·   Ctrl L for path",
          muted,
          12,
        )
    }
    button(c, Box(width - 230, footer + 16, 96, 40), "Cancel")(IO(close()))
    button(
      c,
      Box(width - 122, footer + 16, 98, 40),
      "Open",
      primary = true,
      enabled = location.nonEmpty || selection.nonEmpty,
    )(accept)
  }
}
