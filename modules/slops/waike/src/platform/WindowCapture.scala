package waike.platform

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import scala.collection.mutable
import scala.scalanative.posix.sys.mman
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*
import waike.desktop.Window
import waike.graphics.WindowImage
import wayland4s.cats.client.protocol.*
import wayland4s.protocols.cats.client.ext.foreign_toplevel_list.v1.*
import wayland4s.protocols.cats.client.ext.image_capture_source.v1.*
import wayland4s.protocols.cats.client.ext.image_copy_capture.v1.*

/** Confined to the display loop. Keep at most one full-sized buffer across all outputs. */
private final class WindowCapture(
    shm: W[WlShm],
    list: W[ExtForeignToplevelListV1],
    sources: W[ExtForeignToplevelImageCaptureSourceManagerV1],
    manager: W[ExtImageCopyCaptureManagerV1],
    pending: Slot[WindowCapture.Job],
    onRefresh: Long => Unit,
) {
  import WindowCapture.*
  private val handles = mutable.Map.empty[W[ExtForeignToplevelHandleV1], Long]
  private val requests = new Requests
  private var pictures = Map.empty[Long, WindowImage]

  def images: Map[Long, WindowImage] = pictures
  def deadline: Long = pending.current.fold(requests.deadline)(_.until)

  private def release(id: Long): Unit = {
    pictures.get(id).foreach(_.close())
    pictures -= id
  }

  private def finish(job: Job, image: Option[WindowImage]): IO[Unit] = IO.defer {
    image.foreach { value =>
      val old = pictures.get(job.id)
      pictures += job.id -> value
      old.foreach { previous =>
        previous.close()
        onRefresh(job.id)
      }
    }
    pending.clear
  }

  private def start(id: Long, handle: W[ExtForeignToplevelHandleV1]): Resource[IO, Job] = for {
    source <- sources.createSource(handle).managed
    session <- manager
      .createSession(source, ExtImageCopyCaptureManagerV1.Options.fromBits(0))
      .managed
    frame <- Slot.empty[Buffer]
  } yield new Job(id, session, frame)

  // Re-evaluate priority after every frame. Scrolling past rows must not queue stale work.
  def submit(windows: Vector[Request], now: Long): IO[Unit] =
    if (windows.isEmpty && requests.isEmpty) IO.unit
    else
      IO.defer {
        val due = requests.update(windows, now)
        pictures.keysIterator.filterNot(requests.contains).toList.foreach(release)
        val cancel = pending.current match {
          case Some(job) if !requests.started(job.id) => pending.clear
          case Some(job) if now >= job.until => finish(job, None)
          case _ => IO.unit
        }
        cancel *> IO.defer {
          if (pending.current.nonEmpty) IO.unit
          else {
            val next = due.iterator.flatMap(id => handles.find(_._2 == id)).nextOption()
            next.traverse_ { (handle, id) =>
              requests.start(id)
              pending.show(true)(start(id, handle)).handleErrorWith(_ => submit(windows, now))
            }
          }
        }
      }

  private def request(job: Job): IO[Unit] = IO.defer {
    if (job.frame.current.nonEmpty) IO.unit
    else if (!validSize(job.w, job.h) || job.format.isEmpty) finish(job, None)
    else
      job.frame
        .show(true)(buffer(shm, job, job.format.get))
        .handleErrorWith(_ => finish(job, None))
  }

  private val toplevels = list.events
    .collectMasked { case ExtForeignToplevelListV1.Event.Toplevel(handle) =>
      _ => IO { handles(handle) = -1L }
    }
    .orElse(ExtForeignToplevelHandleV1.events[IO].collect {
      case (handle, ExtForeignToplevelHandleV1.Event.Identifier(value)) =>
        // niri uses the decimal IPC window ID. Never guess from app ID, title or arrival order.
        IO {
          value.toLongOption
            .filter(id => id >= 0 && id.toString == value)
            .foreach(id => handles(handle) = id)
        }
      case (handle, ExtForeignToplevelHandleV1.Event.Closed()) =>
        IO.defer {
          val id = handles.remove(handle)
          id.foreach { value =>
            requests.remove(value)
            release(value)
          }
          pending.current
            .filter(j => id.contains(j.id))
            .traverse_(_ => pending.clear) *> handle.destroy
        }
    })

  private val sessions = ExtImageCopyCaptureSessionV1.events[IO].handle { (proxy, event) =>
    import ExtImageCopyCaptureSessionV1.Event.*
    pending.current.filter(_.session == proxy).traverse_ { job =>
      event match {
        case BufferSize(w, h) => IO { job.w = w; job.h = h }
        case ShmFormat(format) =>
          IO {
            if (
              format == WlShm.Format.Argb8888 ||
              (format == WlShm.Format.Xrgb8888 && job.format.isEmpty)
            ) job.format = Some(format)
          }
        case Done() => request(job)
        case Stopped() => finish(job, None)
        case _ => IO.unit
      }
    }
  }

  val events = toplevels
    .orElse(sessions)
    .orElse(
      ExtImageCopyCaptureFrameV1.events[IO].handle { (proxy, event) =>
        import ExtImageCopyCaptureFrameV1.Event.*
        pending.current.traverse_ { job =>
          job.frame.current.filter(_.frame == proxy).traverse_ { buffer =>
            event match {
              case Transform(t) => IO { buffer.normal = t == WlOutput.Transform.Normal }
              case Ready() if buffer.normal =>
                IO.uncancelable { _ =>
                  IO {
                    WindowImage.copy(
                      buffer.pixels,
                      buffer.width,
                      buffer.height,
                      buffer.opaque,
                      requests.maxHeight(job.id),
                    )
                  }.attempt.flatMap(result => finish(job, result.toOption))
                }
              case Ready() | Failed(_) => finish(job, None)
              case _ => IO.unit
            }
          }
        }
      }
    )

  private def close: IO[Unit] = IO.defer {
    pictures.valuesIterator.foreach(_.close())
    pending.clear *> handles.keysIterator.toList.traverse_(_.destroy)
  }
}

private[waike] object WindowCapture {
  final case class Request(id: Long, title: String, size: Option[(Double, Double)], maxHeight: Int)

  object Request {
    def apply(w: Window, maxHeight: Int): Request =
      Request(w.id, w.title, w.layout.windowSize.orElse(w.layout.tileSize), maxHeight)
  }

  /** A new window is ready immediately. Coalesce title, size and scale changes until they settle.
   *  Each version gets one attempt, even on failure. The last good image stays visible meanwhile.
   */
  final class Requests {
    private case class Entry(request: Request, due: Option[Long])
    private var entries = Map.empty[Long, Entry]
    private var wake = Long.MaxValue

    def deadline: Long = if (entries.isEmpty) Long.MaxValue else wake
    def isEmpty: Boolean = entries.isEmpty
    def contains(id: Long): Boolean = entries.contains(id)
    def maxHeight(id: Long): Int = entries(id).request.maxHeight
    def remove(id: Long): Unit = entries -= id
    def started(id: Long): Boolean = entries.get(id).exists(_.due.isEmpty)
    def start(id: Long): Unit = entries += id -> entries(id).copy(due = None)

    def update(windows: Vector[Request], now: Long): Vector[Long] = {
      val ready = Vector.newBuilder[Long]
      val previous = entries
      wake = Long.MaxValue
      entries = windows.iterator
        .distinctBy(_.id)
        .take(24)
        .map { w =>
          val next = previous.get(w.id) match {
            case Some(old) if old.request == w => old
            case Some(_) => Entry(w, Some(now + 200000000L))
            case None => Entry(w, Some(now))
          }
          next.due.foreach { at =>
            if (at <= now) ready += w.id
            else wake = wake.min(at)
          }
          w.id -> next
        }
        .toMap
      ready.result()
    }
  }

  private[platform] final class Job(
      val id: Long,
      val session: W[ExtImageCopyCaptureSessionV1],
      val frame: Slot[Buffer],
  ) {
    val until = System.nanoTime() + 2000000000L
    var w = 0
    var h = 0
    var format = Option.empty[WlShm.Format]
  }

  private[platform] final class Buffer(
      val frame: W[ExtImageCopyCaptureFrameV1],
      val pixels: Ptr[Byte],
      val width: Int,
      val height: Int,
      val opaque: Boolean,
  ) {
    var normal = true
  }

  def validSize(w: Int, h: Int): Boolean = w > 0 && h > 0 && w.toLong * h <= 16L * 1024 * 1024

  private def buffer(shm: W[WlShm], job: Job, format: WlShm.Format): Resource[IO, Buffer] = {
    val w = job.w
    val h = job.h
    val bytes = w * h * 4
    for {
      fd <- SharedBuffer.file(bytes)
      pixels <- Resource.make(IO {
        val p = mman.mmap(null, bytes.toUSize, mman.PROT_READ, mman.MAP_SHARED, fd, 0.toSize)
        require(p != mman.MAP_FAILED, "cannot map capture buffer")
        p
      })(p => IO(mman.munmap(p, bytes.toUSize)).void)
      pool <- shm.createPool(fd, bytes).managed
      target <- pool.createBuffer(0, w, h, w * 4, format).managed
      frame <- job.session.createFrame.managed
      _ <- Resource.eval(
        frame.attachBuffer(target) *> frame.damageBuffer(0, 0, w, h) *> frame.capture
      )
    } yield new Buffer(frame, pixels, w, h, format == WlShm.Format.Xrgb8888)
  }

  private[platform] def open(g: Globals, memory: Option[W[WlShm]])(
      onRefresh: Long => Unit
  ): Resource[IO, Option[WindowCapture]] =
    (
      memory,
      g.optional(ExtForeignToplevelListV1),
      g.optional(ExtForeignToplevelImageCaptureSourceManagerV1),
      g.optional(ExtImageCopyCaptureManagerV1),
    ).tupled.traverse { (shm, l, sources, manager) =>
      for {
        list <- l.managed
        api <- sources.managed
        capture <- manager.managed
        slot <- Slot.empty[Job]
        service <- Resource.make(IO(new WindowCapture(shm, list, api, capture, slot, onRefresh)))(
          _.close
        )
      } yield service
    }
}
