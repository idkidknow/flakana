package myscripts

import cats.effect.ExitCode
import cats.effect.IO
import cats.effect.IOApp
import cats.effect.std.Console
import cats.syntax.all.*
import com.monovore.decline.Command
import com.monovore.decline.Opts
import cps.*
import cps.monads.catsEffect.given
import fs2.Stream
import fs2.io.file.CopyFlag
import fs2.io.file.CopyFlags
import fs2.io.file.Files
import fs2.io.file.Path

object main extends IOApp {
  private val command = Command(
    name = "my",
    header = "my scripts",
  ) {
    Opts.subcommand(
      name = "instantiate-symlink",
      help = "Replace a symbolic link with a copy of its target.",
    ) {
      Opts
        .argument[java.nio.file.Path](metavar = "path")
        .map(path => instantiateSymlink(Path.fromNioPath(path)))
    } orElse Opts.subcommand(
      name = "prune-qq",
      help = "Remove QQ cache directories.",
    ) {
      Opts.unit.as(pruneQQ)
    } orElse Opts.subcommand(
      name = "flakana",
      help = "Manage flakana repositories.",
    ) {
      val path = Opts
        .option[java.nio.file.Path](
          long = "path",
          help = "The parent path of flakana. (default: $HOME)",
        )
        .map(Path.fromNioPath)
        .orNone
        .map {
          case Some(path) => path.pure[IO]
          case None => home
        }

      Opts.subcommand(
        name = "setup",
        help = "Set up flakana.",
      ) {
        path.map(_.flatMap(Flakana.setup))
      } orElse Opts.subcommand(
        name = "sync-priv",
        help = "Sync flakana into flakana-priv.",
      ) {
        path.map(_.flatMap(Flakana.syncPriv))
      } orElse Opts.subcommand(
        name = "track",
        help = """Track "# track" comments in flakana's .nix files.""",
      ) {
        path.map(_.flatMap(Flakana.track))
      } orElse Opts.subcommand(
        name = "os",
        help = "Build and activate the NixOS configuration.",
      ) {
        Opts.subcommand(
          name = "build",
          help = "Build the NixOS configuration.",
        ) {
          path.map(_.flatMap(Flakana.osBuild).void)
        } orElse Opts.subcommand(
          name = "test",
          help = "Build and activate NixOS.",
        ) {
          path.map(_.flatMap(Flakana.osTest))
        } orElse Opts.subcommand(
          name = "switch",
          help = "Build, activate NixOS, and make it the boot default.",
        ) {
          path.map(_.flatMap(Flakana.osSwitch))
        } orElse Opts.subcommand(
          name = "boot",
          help = "Build NixOS and make it the boot default.",
        ) {
          path.map(_.flatMap(Flakana.osBoot))
        }
      } orElse Opts.subcommand(
        name = "home",
        help = "Build and activate the home-manager configuration.",
      ) {
        Opts.subcommand(
          name = "build",
          help = "Build the home-manager configuration.",
        ) {
          path.map(_.flatMap(Flakana.homeBuild).void)
        } orElse Opts.subcommand(
          name = "switch",
          help = "Build and activate home-manager configuration.",
        ) {
          val backupExt = Opts
            .option[String](
              long = "backup-ext",
              short = "b",
              help = "The home-manager backup extension.",
            )
            .orNone
          (path, backupExt).mapN { case (ioPath, ext) =>
            ioPath.flatMap { path => Flakana.homeSwitch(path, ext) }
          }
        }
      }
    } orElse Opts.subcommand(
      name = "niri-mark",
      help = "Mark and focus niri windows.",
    ) {
      val name = Opts.argument[String](metavar = "name")

      Opts.subcommand(
        name = "daemon",
        help = "Run the niri mark daemon.",
      ) {
        Opts.unit.as(NiriMark.daemon)
      } orElse Opts.subcommand(
        name = "mark",
        help = "Toggle a mark on the focused window.",
      ) {
        name.map(NiriMark.Client.mark)
      } orElse Opts.subcommand(
        name = "focus",
        help = "Focus the window with the given mark.",
      ) {
        name.map(NiriMark.Client.focus)
      } orElse Opts.subcommand(
        name = "show",
        help = "Show all marks.",
      ) {
        Opts.unit.as(NiriMark.Client.show)
      }
    }
  }

  override def run(args: List[String]): IO[ExitCode] =
    command.parse(args) match {
      case Left(help) if help.errors.isEmpty =>
        IO.println(help.toString).as(ExitCode.Success)
      case Left(help) =>
        Console[IO].errorln(help.toString).as(ExitCode.Error)
      case Right(action) =>
        action.as(ExitCode.Success)
    }
}

def instantiateSymlink(path: Path): IO[Unit] = async[IO] {
  val realPath = Files[IO].realPath(path).await
  Files[IO].copy(realPath, path, CopyFlags(CopyFlag.ReplaceExisting)).await
}

def pruneQQ: IO[Unit] = async[IO] {
  val bases = Files[IO]
    .list(home.await / ".config/QQ")
    .filter(_.fileName.toString.startsWith("nt_qq_"))
  val dirs = Stream(
    Path("Emoji/emoji-recv"),
    Path("log"),
    Path("Video"),
    Path("Pic"),
  )
  val prune = for {
    base <- bases
    dir <- dirs
    path = base / "nt_data" / dir
    _ <- Stream.exec(
      Files[IO].deleteRecursively(path).handleError(Console[IO].errorln)
    )
  } yield ()
  prune.compile.drain.await
}
