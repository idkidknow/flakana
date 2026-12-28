package waike.platform

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.util.concurrent.atomic.AtomicBoolean
import wayland4s.cats.client.protocol.*
import wayland4s.protocols.cats.client.ext.idle_notify.v1.*
import waike.config.Settings
import waike.shell.Session

private[waike] enum IdleAction { case Lock, Off, On, Suspend }

private[waike] object IdleAction {
  def timers(s: Settings): List[(IdleAction, Int)] = {
    val idle = s.services.idle
    List(
      Lock -> (if (s.commands.lock.nonEmpty) idle.lockSeconds else 0),
      Off -> idle.offSeconds,
      Suspend -> (if (s.commands.suspend.nonEmpty) idle.suspendSeconds else 0),
    ).filter(_._2 > 0)
  }
}

private final class Idle(
    source: Option[(W[ExtIdleNotifierV1], W[WlSeat])],
    session: Session,
    timers: Slot[List[Idle.Timer]],
) {
  import Idle.*
  import IdleAction.*
  private var current = List.empty[(IdleAction, Int)]

  def sync: IO[Unit] = IO.defer {
    val next = IdleAction.timers(session.model.settings)
    if (next == current) IO.unit
    else {
      current = next
      source match {
        case None =>
          IO(System.err.println("waike: idle notifications unavailable")).whenA(next.nonEmpty)
        case Some((notifier, seat)) =>
          timers.show(next.nonEmpty, replace = true) {
            next.traverse { (action, seconds) =>
              notifier.getIdleNotification(seconds * 1000, seat).managed.flatMap { proxy =>
                Resource.make(IO(new Timer(proxy, action)))(t => IO(t.active.set(false)))
              }
            }
          }
      }
    }
  }

  val events = ExtIdleNotificationV1.events[IO].handle { (proxy, event) =>
    IO.defer {
      timers.current.flatMap(_.find(_.proxy == proxy)).traverse_ { timer =>
        event match {
          case ExtIdleNotificationV1.Event.Idled() =>
            timer.active = new AtomicBoolean(true)
            val token = timer.active
            session.idle(timer.action, IO(token.get()))
          case ExtIdleNotificationV1.Event.Resumed() =>
            timer.active.set(false)
            session.idle(On, IO.pure(true)).whenA(timer.action == Off)
        }
      }
    }
  }
}

private object Idle {
  final class Timer(val proxy: W[ExtIdleNotificationV1], val action: IdleAction) {
    var active = new AtomicBoolean(false)
  }
  def open(g: Globals, seat: Option[W[WlSeat]], session: Session): Resource[IO, Idle] =
    for {
      source <- (g.optional(ExtIdleNotifierV1), seat).tupled.traverse { (factory, input) =>
        factory.managed.map(_ -> input)
      }
      slot <- Slot.empty[List[Timer]]
    } yield new Idle(source, session, slot)
}
