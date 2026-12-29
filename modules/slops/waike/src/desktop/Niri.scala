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

final case class Window(
    id: Long,
    title: String,
    app: String,
    workspace: Option[Long],
    focused: Boolean,
    urgent: Boolean,
    lastFocus: Long = 0L,
)

final case class Desktop(
    workspaces: Vector[Workspace] = Vector.empty,
    windows: Vector[Window] = Vector.empty,
    overview: Boolean = false,
    connected: Boolean = false,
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
        copy(windows = data("windows").arr.iterator.map(window).toVector)
      case Some(("WindowOpenedOrChanged", data)) =>
        val record = data("window")
        val incoming = window(record)
        val idx = windows.indexWhere(_.id == incoming.id)
        val next =
          if (idx < 0 || record.obj.contains("focus_timestamp")) incoming
          else incoming.copy(lastFocus = windows(idx).lastFocus)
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
  private[desktop] def window(d: Value) = Window(
    d("id").num.toLong,
    string(d, "title").take(512),
    string(d, "app_id").take(128),
    number(d, "workspace_id"),
    flag(d, "is_focused"),
    flag(d, "is_urgent"),
    focusTime(d),
  )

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
    socket.reads.through(text.utf8.decode).through(text.lines).filter(_.nonEmpty)

  def events: Stream[IO, Desktop] =
    sys.env.get("NIRI_SOCKET").fold(Stream.emit(Desktop()).covary[IO]) { path =>
      val stream = messages(path, ujson.Str("EventStream"))
        .scan(Desktop())(_.update(_))
        .changesBy(identity)(using cats.Eq.fromUniversalEquals)
      (stream.handleErrorWith(_ => Stream.emit(Desktop())) ++ Stream.sleep_[IO](2.seconds)).repeat
    }

  /** niri owns the spawned process but may have a different PATH from our wrapper. Resolve just the
   *  program name, without shell interpretation.
   */
  private[desktop] def resolve(action: Action, path: String): Action = action match {
    case Action.Spawn(command :: args) =>
      val paths =
        if (command.contains('/')) Iterator(Path.of(command))
        else path.split(':').iterator.filter(_.nonEmpty).map(Path.of(_, command))
      val executable = paths
        .find(p => Files.isRegularFile(p) && Files.isExecutable(p))
        .getOrElse(throw new java.io.IOException(s"command not found: $command"))
      Action.Spawn(executable.toAbsolutePath.toString :: args)
    case other => other
  }

  def send(action: Action): IO[Unit] = sys.env.get("NIRI_SOCKET") match {
    case Some(path) =>
      IO.blocking(resolve(action, sys.env.getOrElse("PATH", ""))).flatMap { command =>
        messages(path, command.request).take(1).compile.lastOrError.timeout(2.seconds).void
      }
    case None => IO.raiseError(new IllegalStateException("NIRI_SOCKET not set"))
  }
}
