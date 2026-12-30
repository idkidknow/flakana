package waike.desktop.bus

import cats.effect.{IO, Resource}
import cats.effect.std.NonEmptyHotswap
import cats.syntax.all.*
import scala.concurrent.duration.*
import scala.scalanative.posix.{fcntl, unistd}
import scala.util.Try
import waike.platform.Readiness
import waike.shell.Power

private[waike] object Logind {
  private[bus] val name = "org.freedesktop.login1"
  private val manager = name + ".Manager"
  private val session = name + ".Session"
  private val path = "/org/freedesktop/login1"

  def allowed(answer: String, interactive: Boolean = true): Boolean =
    answer == "yes" || (interactive && answer == "challenge")

  private def capability(b: Bus, power: Power): String =
    b.query(name, path, manager, "Can" + power.method)(_ => ())(_.read())

  private val actions = Set(Power.Suspend, Power.Hibernate, Power.Shutdown, Power.Restart)
  def unavailable(guardSleep: Boolean): IO[Set[Power]] = Bus.system
    .use { bus =>
      IO.blocking {
        actions.filterNot(p =>
          Try(capability(bus, p)).toOption.exists(allowed(_, !guardSleep || !p.sleep))
        )
      }
    }
    .handleError(_ => actions)

  def check(power: Power, interactive: Boolean): IO[Unit] = Bus.system.use { bus =>
    IO.blocking {
      val result = capability(bus, power)
      if (!allowed(result, interactive))
        throw new java.io.IOException(s"login1 Can${power.method}: $result")
    }
  }

  def execute(power: Power, interactive: Boolean): IO[Unit] = Bus.system.use { bus =>
    IO.blocking {
      bus.query(name, path, manager, power.method, 120000000L)(_.putBool(interactive))(_ => ())
    }
  }

  private def sessionPath(b: Bus): String = {
    def get(id: String) = b.query(name, path, manager, "GetSession")(_.put(id))(_.read('o'))
    sys.env
      .get("XDG_SESSION_ID")
      .filter(_.nonEmpty)
      .flatMap(id => Try(get(id)).toOption)
      .getOrElse {
        // A process started by the user manager can be outside the login session's scope.
        val current =
          b.query(name, path + "/session/auto", "org.freedesktop.DBus.Properties", "Get") { m =>
            m.put(session)
            m.put("Id")
          } { m =>
            var id = ""
            m.enter('v') { id = m.read() }
            id
          }
        get(current)
      }
  }

  def retain(fd: Int): Int = {
    val DupFdCloexec = 1030 // Linux F_DUPFD_CLOEXEC
    val copy = fcntl.fcntl(fd, DupFdCloexec, 3)
    require(copy >= 0, "cannot retain sleep inhibitor")
    copy
  }

  private def inhibit(b: Bus): Resource[IO, Unit] = Resource
    .make(IO.blocking {
      b.query(name, path, manager, "Inhibit") { m =>
        m.put("sleep")
        m.put("Waike")
        m.put("Lock the Wayland session")
        m.put("delay")
      } { m =>
        // The fd returned by sd_bus_message_read_basic belongs to the reply.
        retain(m.int('h'))
      }
    })(fd => IO(unistd.close(fd)).void)
    .void

  /** Subscribe before acquiring the inhibitor. A signal queued during a synchronous D-Bus call is
   *  drained before polling the fd. A logind restart invalidates both the session and the fd.
   */
  def listen(
      beforeSleep: Boolean,
      lock: Boolean => IO[Unit],
      report: Throwable => IO[Unit],
  ): IO[Unit] = {
    val resources = for {
      bus <- Bus.system
      ready <- Readiness.watch(bus.fd)
      lease <- NonEmptyHotswap.empty[IO, Unit]
      own <- Resource.eval(IO.blocking {
        val signal = s"type='signal',sender='$name'"
        bus.subscribe(s"$signal,path='$path',interface='$manager',member='PrepareForSleep'")
        bus.subscribe(
          s"type='signal',sender='org.freedesktop.DBus',interface='org.freedesktop.DBus',member='NameOwnerChanged',arg0='$name'"
        )
        val owner = bus.query(
          "org.freedesktop.DBus",
          "/org/freedesktop/DBus",
          "org.freedesktop.DBus",
          "GetNameOwner",
        )(_.put(name))(_.read())
        val sessionObject = Try(sessionPath(bus)).toOption.map { p =>
          bus.subscribe(s"$signal,path='$p',interface='$session',member='Lock'")
          p
        }
        (owner, sessionObject)
      })
    } yield (bus, ready, lease, own)

    val run = resources.use { (bus, ready, lease, own) =>
      val (owner, sessionObject) = own
      var retry = false
      // Missing permission to delay sleep must not disable the session Lock signal.
      def arm = lease
        .swap(inhibit(bus).as(Some(())))
        .void
        .handleErrorWith(e => lease.clear *> report(e))
        .whenA(beforeSleep)
      def handle(m: Message): IO[Unit] = IO.defer {
        if (m.kind != 4) IO.unit
        else if (
          m.sender == "org.freedesktop.DBus" && m.member == "NameOwnerChanged" && m.read() == name
        )
          IO.raiseError(new java.io.IOException("login1 restarted"))
        else if (m.sender != owner) IO.unit
        else if (m.api == session && sessionObject.contains(m.path) && m.member == "Lock")
          lock(false).handleErrorWith(report)
        else if (m.api == manager && m.path == path && m.member == "PrepareForSleep" && beforeSleep)
          if (m.bool()) lock(true).attempt.flatMap {
            case Right(_) => lease.clear
            // Keep the lease until logind's deadline. Retry on resume if locking failed.
            case Left(e) => IO { retry = true } *> report(e)
          }
          else
            arm *> IO.defer {
              val again = retry
              retry = false
              lock(false).handleErrorWith(report).whenA(again)
            }
        else IO.unit
      }
      val pump = bus.next.use(d => d.message.traverse_(handle).as(d.more)).flatMap {
        case true => IO.unit
        case false => ready.readable
      }
      arm *> pump.foreverM
    }
    (run.handleErrorWith(e => IO(System.err.println(s"waike: login1: ${e.getMessage}"))) *>
      IO.sleep(5.seconds)).foreverM
  }
}
