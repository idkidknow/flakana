package waike

import cats.effect.{ExitCode, IO, IOApp}
import java.nio.file.Path
import scala.concurrent.ExecutionContext
import waike.config.{PreferenceStore, Preferences, Settings}
import waike.desktop.{LocalClock, PowerManager, SystemInfo}
import waike.desktop.bus.{DesktopBus, SessionBus}
import waike.graphics.Size
import waike.platform.Wayland
import waike.shell.{Doctor, ClockStore, ClockTools, Model, Preview, Session}

object Main extends IOApp {
  override protected def computeWorkerThreadCount = 2

  private def start(path: Path, prefs: Preferences, worker: ExecutionContext): IO[Unit] = {
    // Preserve the D-Bus connection (including live notification IDs) when
    // replacing the graphics and polling resources after a config change.
    val services = for {
      bus <- SessionBus.open(worker)
      power <- PowerManager.open(path, prefs.settings, worker)
    } yield (bus, power)
    services.use { (bus, power) =>
      def serve(model: Model): IO[Unit] = {
        val options = model.settings.services
        val display = for {
          _ <- power.configure(model.settings)
          _ <- bus.configure(options)
          live = model.copy(notificationServer = bus.notifications)
          next <- Session.open(live, path, bus, worker, power).use { session =>
            Wayland.open(session, worker).use(_.run).map { _ =>
              val state = session.model
              val loaded = session.reloaded.getOrElse(state.preferences)
              val updated = state.reloaded(loaded)
              updated.copy(
                connected = Vector.empty,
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
        clock <- LocalClock.read
        book <- ClockStore.load(path)
        _ <- serve(
          Model(
            prefs.settings,
            clock,
            ClockTools(book = book),
            baseConfig = Some(prefs.base),
            declared = prefs.declared,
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
    case Operation.ShowOsd(request) => DesktopBus.showOsd(request, cli.output)
    case Operation.Lock(waitReady, notify) =>
      if (waitReady) waike.desktop.Launcher.lock(cli.config).void
      else
        Settings
          .load(cli.config, optional = cli.config == Settings.defaultPath)
          .flatMap(PreferenceStore.load(cli.config, _))
          .map(_.settings)
          .handleErrorWith(e =>
            IO(System.err.println(s"waike: using default lock theme (${e.getMessage})"))
              .as(Settings())
          )
          .flatMap(settings => waike.platform.Locker.run(settings, notify).evalOn(MainThread))
    case Operation.Check =>
      Settings.load(cli.config, optional = false).flatMap(_ => IO.println(s"OK  ${cli.config}"))
    case Operation.Doctor =>
      PreferenceStore
        .open(cli.config, optional = cli.file.isEmpty)
        .flatMap(prefs => Doctor.run(prefs.settings, cli.config))
        .flatMap(report => IO.println(report.text))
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
        config <- PreferenceStore.open(cli.config, optional = cli.file.isEmpty)
        worker <- IO.executionContext
        _ <- start(cli.config, config, worker).evalOn(MainThread)
      } yield ()
  }

  def run(args: List[String]): IO[ExitCode] =
    if (args == List("--pam-helper"))
      IO.blocking(ExitCode(waike.platform.PamHelper.run()))
    else
      IO(Cli.parse(args)).flatMap(execute).as(ExitCode.Success).handleErrorWith { e =>
        IO {
          System.err.println(s"waike: ${Option(e.getMessage).getOrElse(e.toString)}")
          if (sys.env.contains("WAIKE_DEBUG")) e.printStackTrace()
        }.as(ExitCode.Error)
      }
}
