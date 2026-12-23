package imgv

import cats.effect.{ExitCode, IO, IOApp}
import cats.effect.std.Supervisor

object Main extends IOApp {
  override protected def computeWorkerThreadCount = 2

  private val help = """Usage: imgv [--layer] [IMAGE | DIRECTORY]
    |No argument   Start empty (use . to browse the current directory)
    |O / I / S     Open file / image details / settings
    |Ctrl+C        Copy the current image to the clipboard
    |--layer       Start in layer shell if supported
    |Left/Right    Previous/next image
    |Wheel         Zoom at pointer
    |Left drag     Pan with inertia, or move the layer if the image fits
    |Double-click  Toggle layer shell
    |Super+drag    Move layer directly
    |Drag across   Release on another display to move the layer
    |Right drag    Resize layer
    |Right click   Menu
    |F / 1 / R     Fit / actual size / rotate clockwise
    |Space         Pause/resume animation
    |, / .         Previous/next frame
    |Home / End    First/last frame
    |Esc           Quit""".stripMargin

  // Wayland surface roles are permanent. Keep the picture and view state
  // while replacing the entire surface and its EGL resources.
  private def display(
      viewer: Viewer,
      layer: Boolean,
      sizeToImage: Boolean = false,
  ): IO[Unit] =
    Window.open(viewer, layer, sizeToImage).use(_.run).evalOn(MainThread) *> IO
      .defer {
        if (viewer.exit) IO.unit
        else if (viewer.reconnect)
          display(viewer, viewer.view.layer)
        else if (viewer.switch) display(viewer, !viewer.view.layer)
        else IO.unit
      }

  private def view(path: Option[String], layer: Boolean): IO[ExitCode] =
    Picture.library
      .flatMap(_ => Supervisor[IO])
      .use { supervisor =>
        IO.blocking(new Viewer(Settings.load())).flatMap { viewer =>
          viewer.start(path, supervisor) *>
            display(viewer, layer, path.nonEmpty)
        }
      }
      .as(ExitCode.Success)
      .handleErrorWith { e =>
        IO(System.err.println(s"imgv: ${e.getMessage}")).as(ExitCode.Error)
      }

  def run(args: List[String]): IO[ExitCode] = args match {
    case "--layer" :: rest => start(rest, layer = true)
    case _ => start(args, layer = false)
  }

  private def start(args: List[String], layer: Boolean): IO[ExitCode] =
    args match {
      case List("-h" | "--help") => IO.println(help).as(ExitCode.Success)
      case Nil => view(None, layer)
      case List(path) => view(Some(path), layer)
      case List("--", path) => view(Some(path), layer)
      case _ => IO(System.err.println(help)).as(ExitCode.Error)
    }
}
