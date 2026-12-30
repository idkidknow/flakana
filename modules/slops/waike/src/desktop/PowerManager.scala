package waike.desktop

import cats.effect.{IO, Resource}
import cats.effect.std.{Mutex, Queue}
import cats.syntax.all.*
import fs2.Stream
import fs2.concurrent.SignallingRef
import fs2.io.process.{ProcessBuilder, Redirect}
import java.nio.file.Path
import scala.concurrent.ExecutionContext
import scala.concurrent.duration.*
import waike.config.Settings
import waike.desktop.bus.Logind
import waike.shell.Power

/** One owner for sleep preparation and for the locker PID across graphics reloads. */
private[waike] final class PowerManager private (
    path: Path,
    settings: SignallingRef[IO, Settings],
    gate: Mutex[IO],
    errors: Queue[IO, Throwable],
    started: Queue[IO, Unit],
) {
  import PowerManager.*
  private var child = Option.empty[Launcher.Child]

  def configure(s: Settings): IO[Unit] = settings.set(s)
  def failure: IO[Throwable] = errors.take

  private def prune(): Unit = child.foreach { process =>
    if (Launcher.reaped(process.pid)) {
      process.release()
      child = None
    }
  }
  private def close: IO[Unit] = gate.lock.surround(IO(child.foreach(_.release())))
  private def reap: IO[Unit] = {
    val done = gate.lock.surround(IO { prune(); child.isEmpty })
    (started.take *> (IO.sleep(2.seconds) *> done).iterateUntil(identity)).foreverM
  }

  private def lock(s: Settings, needReady: Boolean): IO[Unit] = gate.lock.surround {
    IO.uncancelable { _ =>
      IO { prune(); child }
        .flatMap {
          case Some(process) => IO(process.confirmed)
          case None =>
            val (command, reports) = locker(path, s.commands.lock)
            Launcher.start(command, reports).flatMap { process =>
              started.offer(()) *> IO {
                child = Some(process)
                prune()
                val ready = child.exists(_.confirmed)
                if (reports && !ready)
                  throw new java.io.IOException("locker did not confirm session lock")
                ready
              }
            }
        }
        .flatMap { ready =>
          IO.raiseWhen(needReady && !ready)(
            new java.io.IOException("Sleep cancelled. The locker has not confirmed a secure lock.")
          )
        }
    }
  }

  def perform(
      power: Power,
      interactive: Boolean = true,
      valid: IO[Boolean] = IO.pure(true),
  ): IO[Unit] = settings.get.flatMap { s =>
    val args = power.command(s)
    val guard = power.sleep && s.services.idle.lockBeforeSleep
    if (args.isEmpty) IO.raiseError(new java.io.IOException(s"$power is disabled"))
    else if (power == Power.Lock) lock(s, false)
    else {
      val native = power.viaLogind(s)
      // A polkit prompt behind the lock screen cannot be answered.
      val prompt = interactive && !guard
      val action = if (native) Logind.execute(power, prompt) else execute(args)
      val prepare = valid.ifM(lock(s, true), IO.unit).whenA(guard)
      Logind.check(power, prompt).whenA(native) *> prepare *> valid.ifM(action, IO.unit)
    }
  }

  private def monitor: IO[Unit] = settings.discrete
    .map(s => (s.services.idle.lockBeforeSleep, s.commands.lock.nonEmpty))
    .changes
    .switchMap { (beforeSleep, enabled) =>
      if (!enabled) Stream.empty
      else
        Stream.eval(
          Logind.listen(beforeSleep, ready => settings.get.flatMap(lock(_, ready)), errors.offer)
        )
    }
    .compile
    .drain
}

private[waike] object PowerManager {
  def open(path: Path, initial: Settings, worker: ExecutionContext): Resource[IO, PowerManager] =
    for {
      state <- Resource.eval(SignallingRef[IO, Settings](initial))
      gate <- Resource.eval(Mutex[IO])
      errors <- Resource.eval(Queue.circularBuffer[IO, Throwable](8))
      started <- Resource.eval(Queue.circularBuffer[IO, Unit](1))
      manager = new PowerManager(path, state, gate, errors, started)
      _ <- Resource.onFinalize(manager.close)
      _ <- manager.monitor.evalOn(worker).background
      _ <- manager.reap.evalOn(worker).background
    } yield manager

  private[waike] def expanded(args: List[String]): List[String] = {
    val home = sys.env.getOrElse("HOME", ".")
    args.map {
      case "~" => home
      case s if s.startsWith("~/") => home + s.tail
      case s => s
    }
  }

  private[waike] def locker(path: Path, args: List[String]): (List[String], Boolean) =
    expanded(args) match {
      case Nil => throw new java.io.IOException("No lock command configured")
      case List("waike", "--lock") => Launcher.builtin(path) -> true
      case exe :: rest if Path.of(exe).getFileName.toString == "swaylock" =>
        require(
          !rest.exists(s =>
            s == "--daemonize" || s.startsWith("--ready-fd") || s.matches("-[^-]*[fR].*")
          ),
          "swaylock must run in the foreground without --ready-fd",
        )
        (exe :: "--ready-fd" :: "1" :: rest) -> true
      case custom => custom -> false
    }

  private def execute(command: List[String]): IO[Unit] = {
    val args = expanded(command)
    ProcessBuilder(args.head, args.tail)
      .withStdout(Redirect.Discard)
      .withStderr(Redirect.Discard)
      .spawn[IO]
      .use(_.exitValue)
      .flatMap { code =>
        IO.raiseWhen(code != 0)(new java.io.IOException(s"${args.head} exited with $code"))
      }
  }
}
