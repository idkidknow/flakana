package waike.platform

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import wayland4s.cats.client.protocol.*
import wayland4s.protocols.cats.client.xdg.activation.v1.*
import waike.shell.Session

/** The event loop must keep pumping Wayland while the compositor prepares the token. */
private final class Activation(
    seat: W[WlSeat],
    manager: Option[W[XdgActivationV1]],
    token: Slot[W[XdgActivationTokenV1]],
) {
  private var pending = Option.empty[Option[String] => IO[Unit]]
  private var until = Long.MaxValue

  def deadline: Long = until
  def tick(now: Long): IO[Unit] = if (now >= until) finish(None) else IO.unit

  private def finish(value: Option[String]): IO[Unit] = IO.defer {
    val send = pending
    pending = None
    until = Long.MaxValue
    token.clear *>
      send.traverse_(_(value))
  }

  def request(serial: Int, surface: W[WlSurface]): Session.Activation = send =>
    manager match {
      case None => send(None)
      case Some(api) =>
        finish(None) *> IO.defer {
          pending = Some(send)
          until = System.nanoTime() + 500000000L
          token
            .show(true)(api.getActivationToken.managed.evalTap { t =>
              t.setSerial(serial, seat) *> t.setSurface(surface) *> t.commit
            })
            .handleErrorWith(_ => finish(None))
        }
    }

  val events = XdgActivationTokenV1.events[IO].collect {
    case (proxy, XdgActivationTokenV1.Event.Done(value)) if token.current.contains(proxy) =>
      finish(Option(value).filter(_.nonEmpty))
  }
}

private object Activation {
  def open(globals: Globals, seat: W[WlSeat]): Resource[IO, Activation] = for {
    manager <- globals.optional(XdgActivationV1).traverse(_.managed)
    token <- Slot.empty[W[XdgActivationTokenV1]]
  } yield new Activation(seat, manager, token)
}
