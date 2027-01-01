package waike.desktop

import cats.effect.IO
import com.comcast.ip4s.UnixSocketAddress
import fs2.{Chunk, Stream, text}
import fs2.io.net.{Network, Socket}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import scala.concurrent.duration.*
import ujson.{Obj, Value}

final case class Workspace(
    id: Long,
    index: Int,
    name: String,
    output: String,
    active: Boolean,
    focused: Boolean,
    urgent: Boolean,
    window: Option[Long],
) {
  def title: String = if (name.nonEmpty) name else s"Workspace $index"
}

final case class WindowLayout(
    position: Option[(Int, Int)] = None,
    tileSize: Option[(Double, Double)] = None,
    windowSize: Option[(Double, Double)] = None,
    viewPosition: Option[(Double, Double)] = None,
) {
  def aspect: Option[Double] = windowSize.orElse(tileSize).map((w, h) => w / h)
}

final case class Window(
    id: Long,
    title: String,
    app: String,
    workspace: Option[Long],
    focused: Boolean,
    urgent: Boolean,
    lastFocus: Long = 0L,
    layout: WindowLayout = WindowLayout(),
    floating: Boolean = false,
)

final case class KeyboardLayouts(names: Vector[String] = Vector.empty, index: Int = -1) {
  def current: Option[String] = names.lift(index).filterNot(_.isBlank)

  def switchedFrom(previous: KeyboardLayouts): Option[String] =
    if (index != previous.index && names == previous.names && previous.current.nonEmpty) current
    else None
}

final case class Desktop(
    workspaces: Vector[Workspace] = Vector.empty,
    windows: Vector[Window] = Vector.empty,
    overview: Boolean = false,
    connected: Boolean = false,
    layouts: KeyboardLayouts = KeyboardLayouts(),
    touchpad: Option[Boolean] = None,
) {
  def on(output: String): Vector[Workspace] =
    workspaces.filter(_.output == output).sortBy(_.index)
  def focusedOutput: Option[String] = workspaces.find(_.focused).map(_.output)
  def occupied(id: Long): Boolean = windows.exists(_.workspace.contains(id))
  def workspace(w: Window): Option[Workspace] = workspaces.find(s => w.workspace.contains(s.id))
  def activeWindow(output: String): Option[Window] =
    on(output).find(_.active).flatMap(_.window).flatMap(id => windows.find(_.id == id))

  /** Apply full snapshots and incremental updates in socket order. A window and its workspace need
   *  not arrive (or disappear) in the same event.
   */
  def update(event: Value): Desktop = {
    import Niri.*
    event.objOpt.flatMap(_.headOption) match {
      case Some(("TouchpadToggled", data)) =>
        data.objOpt
          .flatMap(_.get("on"))
          .flatMap(_.boolOpt)
          .fold(this)(on => copy(touchpad = Some(on)))
      case Some(("KeyboardLayoutsChanged", data)) =>
        val layouts = data("keyboard_layouts")
        val names = layouts("names").arr.iterator.map(_.str.take(256)).toVector
        copy(layouts = KeyboardLayouts(names, layouts("current_idx").num.toInt))
      case Some(("KeyboardLayoutSwitched", data)) =>
        val idx = data("idx").num.toInt
        if (layouts.names.indices.contains(idx)) copy(layouts = layouts.copy(index = idx))
        else this
      case Some(("WorkspacesChanged", data)) =>
        copy(workspaces = data("workspaces").arr.iterator.map(space).toVector, connected = true)
      case Some(("WorkspaceActivated", data)) =>
        val id = data("id").num.toLong
        val focused = data("focused").bool
        val output = workspaces.find(_.id == id).map(_.output)
        copy(workspaces = workspaces.map { s =>
          s.copy(
            active = if (output.contains(s.output)) s.id == id else s.active,
            focused = if (focused) s.id == id else s.focused,
          )
        })
      case Some(("WorkspaceUrgencyChanged", data)) =>
        val id = data("id").num.toLong
        copy(workspaces =
          workspaces.map(s => if (s.id == id) s.copy(urgent = data("urgent").bool) else s)
        )
      case Some(("WorkspaceActiveWindowChanged", data)) =>
        val id = data("workspace_id").num.toLong
        copy(workspaces =
          workspaces.map(s =>
            if (s.id == id)
              s.copy(window = number(data, "active_window_id"))
            else s
          )
        )
      case Some(("WindowsChanged", data)) =>
        copy(windows = data("windows").arr.iterator.map(w => window(w)).toVector.distinctBy(_.id))
      case Some(("WindowLayoutsChanged", data)) =>
        val changes =
          data("changes").arr.iterator.map(pair => pair(0).num.toLong -> layout(pair(1))).toMap
        copy(windows = windows.map(w => changes.get(w.id).fold(w)(l => w.copy(layout = l))))
      case Some(("WindowOpenedOrChanged", data)) =>
        val record = data("window")
        val idx = windows.indexWhere(_.id == record("id").num.toLong)
        val next = window(record, windows.lift(idx))
        val others = if (next.focused) windows.map(_.copy(focused = false)) else windows
        copy(windows = if (idx < 0) others :+ next else others.updated(idx, next))
      case Some(("WindowClosed", data)) =>
        copy(windows = windows.filterNot(_.id == data("id").num.toLong))
      case Some(("WindowFocusChanged", data)) =>
        val id = number(data, "id")
        copy(windows = windows.map(w => w.copy(focused = id.contains(w.id))))
      case Some(("WindowFocusTimestampChanged", data)) =>
        val id = data("id").num.toLong
        copy(windows = windows.map(w => if (w.id == id) w.copy(lastFocus = focusTime(data)) else w))
      case Some(("WindowUrgencyChanged", data)) =>
        val id = data("id").num.toLong
        copy(windows =
          windows.map(w => if (w.id == id) w.copy(urgent = data("urgent").bool) else w)
        )
      case Some(("OverviewOpenedOrClosed", data)) => copy(overview = data("is_open").bool)
      case _ => this
    }
  }
}

enum Action {
  case FocusWorkspace(id: Long)
  case FocusWindow(id: Long)
  case Overview, PowerOffMonitors, PowerOnMonitors
  case Spawn(argv: List[String])

  def request: Value = Obj("Action" -> (this match {
    case FocusWorkspace(id) => Obj("FocusWorkspace" -> Obj("reference" -> Obj("Id" -> id.toDouble)))
    case FocusWindow(id) => Obj("FocusWindow" -> Obj("id" -> id.toDouble))
    case PowerOffMonitors => Obj("PowerOffMonitors" -> Obj())
    case PowerOnMonitors => Obj("PowerOnMonitors" -> Obj())
    case Overview => Obj("ToggleOverview" -> Obj())
    case Spawn(argv) => Obj("Spawn" -> Obj("command" -> ujson.Arr.from(argv)))
  }))
}

object Niri {
  // A full WindowsChanged snapshot shares one line. Bound unfinished messages, too.
  private val maxLine = 8 * 1024 * 1024
  final case class ProgramUnavailable(program: String)
      extends java.io.IOException(s"command not found or not executable: $program")

  private[desktop] def number(data: Value, field: String): Option[Long] =
    data.obj.get(field).flatMap(_.numOpt).map(_.toLong)
  private def string(data: Value, field: String): String =
    data.obj.get(field).flatMap(_.strOpt).getOrElse("")
  private def flag(data: Value, field: String): Boolean =
    data.obj.get(field).exists(_.boolOpt.contains(true))

  private[desktop] def focusTime(data: Value): Long =
    data.obj.get("focus_timestamp").filter(_.objOpt.isDefined).fold(0L) { time =>
      number(time, "secs").getOrElse(0L) * 1000000000L + number(time, "nanos").getOrElse(0L)
    }

  private[desktop] def space(d: Value) = Workspace(
    d("id").num.toLong,
    d("idx").num.toInt,
    string(d, "name"),
    string(d, "output"),
    flag(d, "is_active"),
    flag(d, "is_focused"),
    flag(d, "is_urgent"),
    number(d, "active_window_id"),
  )
  private[desktop] def layout(data: Value): WindowLayout = {
    def pair(key: String) = for {
      obj <- data.objOpt
      value <- obj.get(key)
      items <- value.arrOpt if items.size == 2
      x <- items(0).numOpt if x.isFinite
      y <- items(1).numOpt if y.isFinite
    } yield (x, y)
    WindowLayout(
      pair("pos_in_scrolling_layout").collect {
        case (x, y) if x.isValidInt && y.isValidInt && x >= 0 && y >= 0 => (x.toInt, y.toInt)
      },
      pair("tile_size").filter((x, y) => x > 0 && y > 0),
      pair("window_size").filter((x, y) => x > 0 && y > 0),
      pair("tile_pos_in_workspace_view"),
    )
  }

  private[desktop] def window(d: Value, previous: Option[Window] = None): Window = {
    // Missing fields in an incremental event preserve the last snapshot. Explicit nulls clear it.
    def field[A](key: String, get: Window => A)(read: => A): A =
      if (d.obj.contains(key)) read else previous.fold(read)(get)
    Window(
      d("id").num.toLong,
      field("title", _.title)(string(d, "title").take(512)),
      field("app_id", _.app)(string(d, "app_id").take(128)),
      field("workspace_id", _.workspace)(number(d, "workspace_id")),
      field("is_focused", _.focused)(flag(d, "is_focused")),
      field("is_urgent", _.urgent)(flag(d, "is_urgent")),
      field("focus_timestamp", _.lastFocus)(focusTime(d)),
      field("layout", _.layout)(d.obj.get("layout").fold(WindowLayout())(layout)),
      field("is_floating", _.floating)(flag(d, "is_floating")),
    )
  }

  private def messages(path: String, request: Value): Stream[IO, Value] =
    Stream.resource(Network[IO].connect(UnixSocketAddress(path))).flatMap { s =>
      val send = s.write(Chunk.array((ujson.write(request) + "\n").getBytes(UTF_8)))
      Stream.exec(send) ++ lines(s).map { line =>
        val value = ujson.read(line)
        value.objOpt.flatMap(_.get("Err")).foreach(err => throw new java.io.IOException(err.str))
        value
      }
    }

  private def lines(socket: Socket[IO]): Stream[IO, String] =
    socket.reads.through(text.utf8.decode).through(text.linesLimited(maxLine)).filter(_.nonEmpty)

  private[waike] def probe(path: String): IO[Boolean] =
    messages(path, ujson.Str("Version"))
      .take(1)
      .compile
      .lastOrError
      .map(_.objOpt.exists(_.contains("Ok")))

  // A clean EOF is also a disconnect. Never keep actionable window IDs during backoff.
  private[desktop] def snapshots[F[_]](events: Stream[F, Value]): Stream[F, Desktop] =
    events.scan(Desktop())(_.update(_)) ++ Stream.emit(Desktop())

  def events: Stream[IO, Desktop] =
    sys.env.get("NIRI_SOCKET").fold(Stream.emit(Desktop()).covary[IO]) { path =>
      val stream = snapshots(messages(path, ujson.Str("EventStream")))
      (stream.handleErrorWith(_ => Stream.emit(Desktop())) ++ Stream.sleep_[IO](2.seconds)).repeat
        .changesBy(identity)(using cats.Eq.fromUniversalEquals)
    }

  private[waike] def executable(command: String, path: String): Option[Path] = {
    val paths =
      if (command.contains('/')) Iterator(Path.of(command))
      else path.split(':').iterator.filter(_.nonEmpty).map(Path.of(_, command))
    paths.find(p => Files.isRegularFile(p) && Files.isExecutable(p))
  }

  /** niri owns the spawned process but may have a different PATH from our wrapper. Resolve just the
   *  program name, without shell interpretation.
   */
  private[desktop] def resolve(action: Action, path: String): Action = action match {
    case Action.Spawn(command :: args) =>
      val program = executable(command, path)
        .getOrElse(throw ProgramUnavailable(command))
      Action.Spawn(program.toAbsolutePath.toString :: args)
    case other => other
  }

  def send(action: Action): IO[Unit] = sys.env.get("NIRI_SOCKET") match {
    case Some(path) =>
      IO.blocking(resolve(action, sys.env.getOrElse("PATH", ""))).flatMap { command =>
        messages(path, command.request).take(1).compile.lastOrError.timeout(2.seconds).flatMap {
          reply =>
            IO.raiseUnless(reply.objOpt.exists(_.contains("Ok")))(
              new java.io.IOException("unexpected niri reply")
            )
        }
      }
    case None => IO.raiseError(new IllegalStateException("NIRI_SOCKET not set"))
  }
}
