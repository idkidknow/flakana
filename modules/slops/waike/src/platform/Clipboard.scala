package waike.platform

import cats.effect.{IO, Resource}
import cats.effect.std.{NonEmptyHotswap, Supervisor}
import cats.syntax.all.*
import java.nio.charset.StandardCharsets.UTF_8
import scala.concurrent.duration.*
import scala.scalanative.posix.{signal, unistd}
import scala.scalanative.posix.errno.*
import scala.scalanative.posix.fcntl.*
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*
import waike.config.Fields
import waike.shell.{Panel, Popup}
import waike.ui.Key
import wayland4s.cats.client.protocol.*
import wayland4s.core.client.ObjectRef

/** Ordinary Wayland seat selection. We remember MIME offers, never read a clipboard until a paste
 *  gesture, and drop late replies on focus changes.
 */
private final class Clipboard private (
    device: Option[(W[WlDataDeviceManager], W[WlDataDevice])],
    source: NonEmptyHotswap[IO, Option[W[WlDataSource]]],
    reader: NonEmptyHotswap[IO, Option[Clipboard.Transfer]],
    writers: Supervisor[IO],
) {
  import Clipboard.*

  private var offers = Map.empty[W[WlDataOffer], Set[String]]
  private var selected = Option.empty[W[WlDataOffer]]
  private var own = Option.empty[W[WlDataSource]]
  private var contents = Array.emptyByteArray
  private var pending = Option.empty[Transfer]

  private def discard(offer: W[WlDataOffer]): IO[Unit] = IO.defer {
    if (offers.contains(offer)) {
      offers -= offer
      offer.destroy
    } else IO.unit
  }

  val events = WlDataDevice
    .events[IO]
    .collectMasked {
      case (_, WlDataDevice.Event.DataOffer(offer)) => _ => IO { offers += offer -> Set.empty }
      case (_, WlDataDevice.Event.Enter(_, _, _, _, ObjectRef.Known(offer))) => _ => discard(offer)
      case (_, WlDataDevice.Event.Selection(id)) =>
        _ =>
          val previous = selected
          selected = id match {
            case ObjectRef.Known(offer) => Some(offer)
            case _ => None
          }
          previous.filterNot(selected.contains).traverse_(discard)
    }
    .orElse(WlDataOffer.events[IO].collect {
      case (offer, WlDataOffer.Event.Offer(format)) if formats.contains(format) =>
        IO { offers = offers.updatedWith(offer)(_.map(_ + format)) }
    })
    .orElse(WlDataSource.events[IO].collectMasked {
      case (s, WlDataSource.Event.Cancelled()) if own.contains(s) =>
        _ =>
          own = None
          contents = Array.emptyByteArray
          source.clear
      case (s, WlDataSource.Event.Send(format, fd)) =>
        _ =>
          if (!own.contains(s) || !formats.contains(format) || contents.isEmpty) IO.unit
          else {
            // Transfer ownership before the dispatcher reclaims the fd. Each
            // recipient reads a snapshot, even if a new selection replaces it.
            val bytes = contents
            fd.take.allocated.flatMap { (n, release) =>
              val send = write(n, bytes).timeoutTo(2.seconds, IO.unit).guarantee(release)
              writers.supervise(send).void.onError(_ => release)
            }
          }
    })

  def select(serial: Int)(text: String): IO[Boolean] = device match {
    case None => IO.pure(false)
    case Some((manager, d)) =>
      source.swap(manager.createDataSource.managed.map(Some(_))) *>
        source.get
          .use(_.traverse_ { s =>
            IO {
              own = Some(s)
              contents = text.getBytes(UTF_8)
            } *> formats.traverse_(s.offer) *> d.setSelection(Some(s), serial)
          })
          .as(true)
  }

  def copy(m: Monitor, serial: Int, cut: Boolean): IO[Unit] = IO.defer {
    m.screen.sheet.selectedText.traverse_ { text =>
      select(serial)(text).flatMap(accepted => m.key(Key.Delete).whenA(accepted && cut))
    }
  }

  def paste(m: Monitor): IO[Unit] = IO.defer {
    val request = for {
      popup <- m.active if m.screen.sheet.editing
      field <- m.screen.sheet.focused
      offer <- selected
      mime <- formats.find(offers.getOrElse(offer, Set.empty))
    } yield transfer(offer, mime, popup, field)
    request.traverse_ { next =>
      reader.swap(next.map(Some(_))) *> reader.get.use(active => IO { pending = active })
    }
  }

  def deadline: Long = pending.fold(Long.MaxValue)(_.until)
  def interrupt(wait: IO[Unit]): IO[Unit] =
    pending.fold(wait)(t => IO.race(t.ready.readable, wait).void)

  def tick(active: Option[Monitor]): IO[Unit] = IO.defer {
    pending.traverse_ { t =>
      val owner = active.filter(m =>
        m.active.exists(_ eq t.popup) && m.screen.sheet.editing && m.screen.sheet.focused
          .contains(t.field)
      )
      val result = if (owner.isEmpty || System.nanoTime() >= t.until) Some("") else t.read()
      result.traverse_ { text =>
        pending = None
        reader.clear *> owner.filter(_ => text.nonEmpty).traverse_(_.key(Key.Text(text)))
      }
    }
  }

  private def close: IO[Unit] = IO.defer(offers.keysIterator.toList.traverse_(discard))
}

private object Clipboard {
  private val formats = List("text/plain;charset=utf-8", "UTF8_STRING", "text/plain")

  private def nonblocking(fd: Int): Boolean = {
    val flags = fcntl(fd, F_GETFL, 0)
    flags >= 0 && fcntl(fd, F_SETFL, flags | O_NONBLOCK) >= 0
  }

  // A long list of favorites can exceed the capacity of a clipboard
  // pipe. Backpressure belongs to this transfer, never to the UI thread.
  private def write(fd: Int, bytes: Array[Byte]): IO[Unit] = {
    def loop(at: Int): IO[Unit] = IO.defer {
      val n = unistd.write(fd, bytes.at(at), (bytes.length - at).toUSize).toInt
      if (n > 0 && at + n < bytes.length) loop(at + n)
      else if (n < 0 && errno == EINTR) loop(at)
      else if (n < 0 && errno == EAGAIN) Readiness.watch(fd).use(_.writable) *> loop(at)
      else IO.unit
    }
    IO(nonblocking(fd)).ifM(loop(0), IO.unit)
  }

  private final class Transfer(fd: Int, val ready: Readiness, val popup: Popup, val field: String) {
    val until = System.nanoTime() + 2000000000L
    // A settings draft can be a long UTF-8 path or a literal command argument.
    private val settings = popup.panel == Panel.Settings
    private val buf = new Array[Byte](if (settings) 4 * Fields.lineLimit else 1024)
    private var pos = 0

    def read(): Option[String] = {
      while (pos < buf.length) {
        val n = unistd.read(fd, buf.at(pos), (buf.length - pos).toUSize)
        if (n > 0) pos += n
        else if (n == 0) return Some(text)
        else if (errno == EAGAIN) return None
        else if (errno != EINTR) return Some("")
      }
      Some(text)
    }
    private def text: String = {
      val value = new String(buf, 0, pos, UTF_8)
      // Spaces at either end of a command argument, SSID or passphrase are significant.
      if (popup.panel == Panel.Network || settings) value.stripSuffix("\n").stripSuffix("\r")
      else value.replace("\r\n", " ").map(c => if (c.isControl) ' ' else c).strip
    }
  }

  private def transfer(
      offer: W[WlDataOffer],
      format: String,
      popup: Popup,
      field: String,
  ): Resource[IO, Transfer] = {
    val acquire = IO {
      val fds = stackalloc[Int](2)
      if (unistd.pipe2(fds, O_CLOEXEC) < 0)
        throw new java.io.IOException("cannot open clipboard pipe")
      (fds(0), fds(1))
    }.flatMap { (read, write) =>
      offer
        .receive(format, write)
        .guarantee(IO(unistd.close(write)).void)
        .as(read)
        .onError(_ => IO(unistd.close(read)).void)
    }
    for {
      fd <- Resource.make(acquire)(n => IO(unistd.close(n)).void)
      _ <- Resource.eval(IO(require(nonblocking(fd), "cannot set clipboard nonblocking")))
      ready <- Readiness.watch(fd)
    } yield new Transfer(fd, ready, popup, field)
  }

  def open(g: Globals, seat: W[WlSeat]): Resource[IO, Clipboard] = for {
    device <- g.optional(WlDataDeviceManager, 3).traverse { factory =>
      factory.managed.flatMap(m => m.getDataDevice(seat).managed.map(m -> _))
    }
    // A recipient may close its pipe before requesting the selection.
    _ <- Resource.eval(IO(signal.signal(signal.SIGPIPE, signal.SIG_IGN)))
    source <- NonEmptyHotswap.empty[IO, W[WlDataSource]]
    reader <- NonEmptyHotswap.empty[IO, Transfer]
    writers <- Supervisor[IO](await = true)
    clipboard <- Resource.make(IO(new Clipboard(device, source, reader, writers)))(_.close)
  } yield clipboard
}
