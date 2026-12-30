package waike.desktop.bus

import cats.effect.{Deferred, IO, Resource}
import cats.effect.std.NonEmptyHotswap
import cats.syntax.all.*
import java.io.IOException
import scala.concurrent.ExecutionContext
import scala.concurrent.duration.*
import waike.config.Services

/** A single broker connection survives graphics reloads. Only acquisition and release run on the
 *  worker. Once published, the connection is pumped exclusively by the display loop.
 */
private[waike] final class SessionBus private (
    lease: NonEmptyHotswap[IO, Option[Unit]],
    worker: ExecutionContext,
    first: SessionBus.Ticket,
) {
  import SessionBus.*
  private val ids = Iterator.iterate(1)(_ + 1).filter(_ != 0)
  private var state: Either[Ticket, DesktopBus] = Left(first)
  private def current = state.toOption

  def notifications: Boolean = current.exists(_.notifications)
  def configure(options: Services): IO[Unit] = IO.defer {
    current.traverse_ { bus =>
      bus.configure(options).handleErrorWith {
        // The broker can vanish between a reload and the next display session.
        // Let drain invalidate old targets before publishing the replacement.
        case _: IOException if !bus.connected => IO.unit
        case error => IO.raiseError(error)
      }
    }
  }
  def send(action: BusAction): IO[Unit] = IO.defer(current.traverse_(_.send(action)))

  private def connect(ticket: Ticket, delay: FiniteDuration): IO[Unit] = IO.uncancelable { _ =>
    val acquire = DesktopBus
      .open(ids)
      .use { bus =>
        ticket.complete(Right(bus)) *> IO.never[Unit]
      }
      .handleErrorWith(e => ticket.complete(Left(e)).void)
    lease.swap((IO.sleep(delay) *> acquire).evalOn(worker).background.as(Some(()))) *>
      IO { state = Left(ticket) }
  }

  private def retry: IO[Unit] =
    Deferred[IO, Either[Throwable, DesktopBus]].flatMap(connect(_, 2.seconds))

  private def accept(result: Either[Throwable, DesktopBus], initial: Boolean): IO[Unit] =
    result match {
      case Right(bus) => IO { state = Right(bus) }
      case Left(e: IOException) =>
        IO(System.err.println(s"waike: no session bus (${e.getMessage})")).whenA(initial) *>
          retry
      // In particular, never retry a conflict with an existing Waike instance.
      case Left(error) => IO.raiseError(error)
    }

  def await: IO[Unit] = IO.defer {
    state match {
      case Right(bus) =>
        bus.await.handleErrorWith {
          case _: IOException if !bus.connected => IO.unit // drain performs the handover
          case error => IO.raiseError(error)
        }
      case Left(ticket) => ticket.get.void
    }
  }

  def drain(options: Services)(handle: BusEvent => IO[Unit]): IO[Unit] = IO
    .defer {
      val attach = state.left.toOption.traverse_ { ticket =>
        ticket.tryGet.flatMap(_.traverse_ { result =>
          accept(result, initial = false) *> configure(options) *>
            IO.defer(handle(BusEvent.NotificationServer).whenA(notifications))
        })
      }
      attach *> IO.defer(current.traverse_(_.drain(handle)))
    }
    .handleErrorWith {
      case _: IOException if current.exists(!_.connected) =>
        retry *> handle(BusEvent.Disconnected)
      case error => IO.raiseError(error)
    }
}

private[waike] object SessionBus {
  private type Ticket = Deferred[IO, Either[Throwable, DesktopBus]]
  def open(worker: ExecutionContext): Resource[IO, SessionBus] = for {
    lease <- NonEmptyHotswap.empty[IO, Unit]
    first <- Resource.eval(Deferred[IO, Either[Throwable, DesktopBus]])
    link = new SessionBus(lease, worker, first)
    _ <- Resource.eval(
      link.connect(first, Duration.Zero) *> first.get.flatMap(link.accept(_, initial = true))
    )
  } yield link
}
