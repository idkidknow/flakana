package waike

import cats.effect.{ExitCode, IO, IOApp}
import cats.syntax.all.*
import java.nio.file.Path
import scala.concurrent.ExecutionContext
import waike.config.{PreferenceStore, Settings}
import waike.desktop.{LocalClock, SystemInfo}
import waike.desktop.bus.DesktopBus
import waike.graphics.Size
import waike.platform.Wayland
import waike.shell.{Model, Preview, Session, Timer}

object Main extends IOApp {
  override protected def computeWorkerThreadCount = 2

  private def start(path: Path, initial: Settings, worker: ExecutionContext): IO[Unit] = {
    // Preserve the D-Bus connection (including live notification IDs) when
    // replacing the graphics and polling resources after a config change.
    DesktopBus.open.use { bus =>
      def serve(model: Model): IO[Unit] = {
        val options = model.settings.services
        val display = for {
          _ <- bus.traverse_(_.configure(options))
          live = model.copy(notificationServer = bus.exists(_.notifications))
          next <- Session.open(live, path, bus, worker).use { session =>
            Wayland.open(session, worker).use(_.run).map { _ =>
              val state = session.model
              val prefs = session.reloaded.getOrElse(state.preferences)
              val updated = state.committed(prefs, live.notificationServer)
              updated.copy(
                connected = Vector.empty,
                saveError = None,
                toasts = waike.shell.ToastQueue(),
                indicator = None,
                info = SystemInfo(track = updated.info.track),
              )
            }
          }
        } yield next
        display.flatMap(serve)
      }
      for {
        prefs <- PreferenceStore.load(path, initial)
        clock <- LocalClock.read
        _ <- serve(
          Model(
            prefs.settings,
            clock,
            Timer(prefs.settings.services.focusMinutes * 60),
            baseConfig = Some(initial),
            configPath = Some(path.toAbsolutePath.normalize.toString),
            statePath = Some(PreferenceStore.location(path).toString),
          )
        )
      } yield ()
    }
  }

  private def execute(cli: Cli): IO[Unit] = cli.operation match {
    case Operation.Help => IO.println(Cli.help)
    case Operation.Version => IO.println("waike 0.1.0")
    case Operation.Command(name) => DesktopBus.command(name, cli.output.getOrElse(""))
    case Operation.Check =>
      Settings.load(cli.config, optional = false).flatMap(_ => IO.println(s"OK  ${cli.config}"))
    case Operation.Preview(file) =>
      Settings.load(cli.config, optional = cli.file.isEmpty).flatMap { settings =>
        Preview
          .render(
            file,
            settings,
            cli.output.getOrElse("DP-1"),
            cli.panel,
            cli.size.getOrElse(Size(1440, 900)),
            cli.scale.getOrElse(1f),
            cli.page,
          )
          .evalOn(MainThread)
      }
    case Operation.Start =>
      for {
        config <- Settings.load(cli.config, optional = cli.file.isEmpty)
        worker <- IO.executionContext
        _ <- start(cli.config, config, worker).evalOn(MainThread)
      } yield ()
  }

  def run(args: List[String]): IO[ExitCode] =
    IO(Cli.parse(args)).flatMap(execute).as(ExitCode.Success).handleErrorWith { e =>
      IO {
        System.err.println(s"waike: ${Option(e.getMessage).getOrElse(e.toString)}")
        if (sys.env.contains("WAIKE_DEBUG")) e.printStackTrace()
      }.as(ExitCode.Error)
    }
}
