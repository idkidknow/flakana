package imgv

import cats.effect.{Deferred, IO}
import cats.effect.std.{Queue, Supervisor}
import java.io.File

enum Background(val rgb: Int) {
  case Dark extends Background(0x17191e)
  case Black extends Background(0x000000)
  case Light extends Background(0xf4f4f5)
}

enum Dialog {
  case Open, Settings, Details
}

final case class Monitor(id: Int, name: String, bounds: Option[Box])
final case class Transfer(monitor: Monitor, origin: Option[Point])

private enum LoadEvent {
  case Header(size: Size)
  case Ready(album: Album, image: Picture)
  case Failed(error: Throwable)
}

private final class Opening(
    val name: String,
    val events: Queue[IO, LoadEvent],
    val startup: Option[Deferred[IO, Unit]] = None,
    val target: Option[Int] = None,
    val showAt: Long = Long.MinValue,
) {
  var preview = Option.empty[Size]
  var nextFrame = Long.MinValue
  var angle = Option.when(startup.nonEmpty)(0.0)

  def decode(read: IO[(Album, Picture)]): IO[Unit] = read.attempt.flatMap {
    case Right((album, photo)) => events.offer(LoadEvent.Ready(album, photo))
    case Left(error) => events.offer(LoadEvent.Failed(error))
  }
}

final class Viewer(var settings: Settings = Settings()) {
  val view = new View
  val playback = new Playback
  private var current = Option.empty[(Album, Picture)]
  private var requests = Option.empty[Queue[IO, IO[Unit]]]
  private var opening = Option.empty[Opening]
  private var captionUntil = Long.MaxValue
  private var notice = Option.empty[String]
  private var pendingCopy = Option.empty[ClipboardImage]
  var brightness = 0
  var contrast = 0
  var smooth = true
  var background = Background.Dark
  var dirty = true
  var exit = false
  var switch = false
  var canLayer = false
  var titleChanged = true
  var dialog = Option.empty[Dialog]
  var monitors = List.empty[Monitor]
  var output = Option.empty[Int]
  var transfer = Option.empty[Transfer]
  var reconnect = false

  def this(album: Album, initial: Picture) = {
    this(Settings())
    show(album, initial)
  }

  def picture: Option[Picture] = current.map(_._2)
  def empty = current.isEmpty
  def loading: Boolean = opening.nonEmpty
  private[imgv] def spin = opening.flatMap(_.angle)
  private[imgv] def imageSize: Option[Size] =
    picture.map(p => Size(p.width, p.height)).orElse(opening.flatMap(_.preview))
  def title = current match {
    case Some((album, image)) =>
      s"${image.file.getName}  ·  ${album.position}  —  imgv"
    case None => opening.fold("imgv")(job => s"${job.name}  —  imgv")
  }
  def style = settings.style(view.layer)
  def dimensions = picture.fold("")(p => s"${p.width} × ${p.height}")
  def captionDeadline = captionUntil
  def deadline: Long = playback.deadline
    .min(captionUntil)
    .min(opening.fold(Long.MaxValue)(_.nextFrame))
  def caption(hover: Boolean): Option[String] =
    notice.orElse {
      if (settings.filename && !empty && spin.nonEmpty) opening.map(_.name)
      else if (settings.filename && (hover || captionUntil != Long.MaxValue))
        picture.map(_.file.getName)
      else None
    }

  def requestCopy(): Unit = picture.foreach { photo =>
    pendingCopy = Some(new ClipboardImage(this, photo))
    dirty = true
  }

  private[imgv] def takeCopy(): Option[ClipboardImage] = {
    val next = pendingCopy
    pendingCopy = None
    next
  }

  private[imgv] def copyResult(result: Either[Throwable, Unit]): Unit = {
    notice = Some(result match {
      case Right(_) => "Image copied"
      case Left(e) =>
        System.err.println(s"imgv: could not copy image: ${e.getMessage}")
        "Could not copy image"
    })
    captionUntil = System.nanoTime() + 1600000000L
    dirty = true
  }

  def tick(now: Long): Unit = {
    opening.foreach { job =>
      if (now >= job.nextFrame) {
        if (now >= job.showAt)
          job.angle = Some((now % 1000000000L) * (2 * math.Pi / 1000000000L))
        job.nextFrame = now + 33333333L
        dirty = true
      }
    }
    if (playback.tick(now)) dirty = true
    if (now >= captionUntil) {
      notice = None
      captionUntil = Long.MaxValue
      dirty = true
    }
  }

  def reset(): Unit = {
    picture.foreach(p => view.load(p.width, p.height))
    brightness = 0
    contrast = 0
  }

  private def show(album: Album, photo: Picture): Unit = {
    opening = None
    current = Some((album, photo))
    reset()
    val now = System.nanoTime()
    playback.load(photo.frames.map(_.delay), now)
    notice = None
    captionUntil = now + 1800000000L
    dirty = true
    titleChanged = true
  }

  private def read(path: String): IO[(Album, Picture)] = IO
    .blocking {
      val album = Album.open(path)
      (album, album.read(0))
    }

  private def enqueue(
      name: String,
      target: Option[Int],
  )(load: IO[(Album, Picture)]): IO[Unit] = for {
    queue <- IO.fromOption(requests)(
      new IllegalStateException("Loader is not running")
    )
    events <- Queue.unbounded[IO, LoadEvent]
    job <- IO {
      val showAt =
        if (empty) Long.MinValue
        else opening.fold(System.nanoTime() + 120000000L)(_.showAt)
      val job = new Opening(name, events, target = target, showAt = showAt)
      opening = Some(job)
      notice = None
      dirty = true
      if (empty) titleChanged = true
      job
    }
    _ <- queue.offer(job.decode(load))
  } yield ()

  def open(path: String): IO[Unit] =
    IO.defer(enqueue(new File(path).getName, None)(read(path)))

  private[imgv] def start(
      path: Option[String],
      supervisor: Supervisor[IO],
  ): IO[Unit] =
    for {
      // Keep at most one native decode in flight and only the latest pending request.
      queue <- Queue.circularBuffer[IO, IO[Unit]](1)
      _ <- IO { requests = Some(queue) }
      _ <- supervisor.supervise(queue.take.flatten.foreverM)
      _ <- path.fold(IO.unit)(file => startImage(file, queue))
    } yield ()

  private def startImage(path: String, queue: Queue[IO, IO[Unit]]): IO[Unit] =
    for {
      events <- Queue.unbounded[IO, LoadEvent]
      mapped <- Deferred[IO, Unit]
      file = new File(path)
      job = new Opening(file.getName, events, startup = Some(mapped))
      _ <- IO { opening = Some(job) }
      header = IO
        .blocking {
          if (file.isFile) Picture.dimensions(file) else None
        }
        .handleError(_ => None)
        .flatMap {
          case Some(size) =>
            // Large pixel allocations can stall EGL initialization on a cold start.
            events.offer(LoadEvent.Header(size)) *>
              IO.whenA(size.width.toLong * size.height >= 4_000_000)(mapped.get)
          case None => IO.unit
        }
      _ <- queue.offer(header *> job.decode(read(path)))
    } yield ()

  private[imgv] def presented: IO[Unit] =
    opening.flatMap(_.startup).fold(IO.unit)(_.complete(()).void)

  private[imgv] def pollLoading: IO[Unit] = IO.defer {
    opening match {
      case None => IO.unit
      case Some(job) =>
        job.events.tryTake.flatMap {
          case None => IO.unit
          case Some(LoadEvent.Header(size)) =>
            IO {
              job.preview = Some(size)
              view.load(size.width, size.height)
            } *> pollLoading
          case Some(LoadEvent.Ready(album, photo)) => IO(show(album, photo))
          case Some(LoadEvent.Failed(_)) if job.startup.isEmpty =>
            IO {
              opening = None
              notice = Some(s"Could not load ${job.name}")
              captionUntil = System.nanoTime() + 1800000000L
              dirty = true
              if (empty) titleChanged = true
            }
          case Some(LoadEvent.Failed(error)) => IO.raiseError(error)
        }
    }
  }

  def browse(step: Int): IO[Unit] = IO.defer {
    (current, requests) match {
      case (Some((album, _)), Some(queue)) if album.hasNeighbors =>
        val previous = opening.flatMap(_.target)
        album.target(previous, step) match {
          case None =>
            opening = None
            dirty = true
            queue.tryTake.void
          case Some(index) =>
            enqueue(album.name(index), Some(index)) {
              IO.blocking(album.neighbor(index, step))
            }
        }
      case _ => IO.unit
    }
  }

  def toggleLayer(): Unit =
    if (canLayer) switch = true
    else
      System.err.println(
        "imgv: this compositor does not support wlr-layer-shell"
      )

  def request(d: Dialog): Unit = {
    dialog = Some(d)
    dirty = true
  }

  def dragTarget(pointer: Point, grab: Point): Option[Transfer] = for {
    source <- monitors.find(m => output.contains(m.id))
    bounds <- source.bounds
    if !Box(0, 0, bounds.w, bounds.h).contains(pointer)
    global = bounds.origin + pointer
    target <- monitors.find(m =>
      m.id != source.id && m.bounds.exists(_.contains(global))
    )
    dest <- target.bounds
  } yield Transfer(target, Some(global - dest.origin - grab))

  def key(code: Int): IO[Unit] = code match {
    case 0xff51 => browse(-1)
    case 0xff53 => browse(1)
    case _ =>
      IO {
        dirty = true
        code match {
          case 0xff1b => exit = true
          case 'o' => request(Dialog.Open)
          case 's' => request(Dialog.Settings)
          case 'i' if !empty => request(Dialog.Details)
          case _ if empty => ()
          case ' ' => playback.toggle(System.nanoTime())
          case ',' => playback.seek(playback.frame - 1)
          case '.' => playback.seek(playback.frame + 1)
          case 0xff50 => playback.seek(0)
          case 0xff57 => playback.seek(playback.count - 1)
          case 'r' => view.rotate(1)
          case 'f' => view.fit()
          case '1' =>
            view.zoom(1 / (view.pixelRatio * view.scale), view.window.center)
          case '-' => view.zoom(0.8, view.window.center)
          case '=' | '+' => view.zoom(1.25, view.window.center)
          case _ => ()
        }
      }
  }
}
