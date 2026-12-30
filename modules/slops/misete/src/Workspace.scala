package misete

import cats.effect.{IO, Resource}
import fs2.io.file.{Path as FsPath}
import fs2.io.process.{ProcessBuilder, Redirect}
import java.nio.file.{Files, Path}
import java.nio.charset.StandardCharsets.UTF_8
import scala.jdk.CollectionConverters.*

final class Workspace private (val dir: Path) {
  def file(name: String): Path = dir.resolve(name)

  def read(name: String, limit: Int): IO[String] =
    bytes(name, limit).map(data => new String(data, UTF_8))

  def bytes(name: String, limit: Int): IO[Array[Byte]] = IO.blocking {
    val path = file(name)
    val size = Files.size(path)
    if (size == 0 || size > limit) throw Failure("Unexpected output file size.")
    Files.readAllBytes(path)
  }

  // Do not inherit tunnel credentials, user configuration or unrelated cookies.
  // GNU timeout supervises the whole process group, including yt-dlp's FFmpeg.
  def exec(
      command: List[String],
      seconds: Int,
      maxBytes: Int,
      failure: String,
      output: Option[String] = None,
      env: Map[String, String] = Map.empty,
      diagnose: Option[String => Option[String]] = None,
  ): IO[Unit] = IO.defer {
    val base =
      sys.env.filter((k, _) => Set("PATH", "SSL_CERT_FILE", "NIX_SSL_CERT_FILE").contains(k)) ++
        Map("HOME" -> dir.toString, "TMPDIR" -> dir.toString, "LANG" -> "C.UTF-8")
    val args =
      List(
        "--kill-after=5s",
        s"${seconds}s",
        "prlimit",
        "--core=0",
        s"--fsize=$maxBytes",
        "--",
      ) ++ command
    def redirect(name: String): Redirect = Redirect.toPath(FsPath.fromNioPath(file(name)))
    ProcessBuilder("timeout", args)
      .withInheritEnv(false)
      .withExtraEnv(base ++ env)
      .withWorkingDirectory(FsPath.fromNioPath(dir))
      .withStdin(Redirect.fromPath(FsPath("/dev/null")))
      .withStderr(if (diagnose.isDefined) redirect("command.log") else Redirect.Discard)
      .withStdout(output.fold[Redirect](Redirect.Discard)(redirect))
      .spawn[IO]
      .use(_.exitValue)
      .flatMap {
        case 0 => IO.unit
        case 124 | 137 =>
          IO.raiseError(Failure("Command timed out. Try a shorter range or fewer timestamps."))
        case _ =>
          val detail = diagnose match {
            case Some(classify) =>
              read("command.log", 64 * 1024).map(classify).handleError(_ => None)
            case None => IO.pure(None)
          }
          detail.flatMap(message => IO.raiseError(Failure(message.getOrElse(failure))))
      }
  }
}

object Workspace {
  val MiB = 1024 * 1024

  def open: Resource[IO, Workspace] = Resource.make(
    IO.blocking(new Workspace(Files.createTempDirectory("misete-").toAbsolutePath))
  )(workspace =>
    Resource.fromAutoCloseable(IO.blocking(Files.walk(workspace.dir))).use { paths =>
      IO.blocking(paths.iterator().asScala.toVector.reverse.foreach(Files.deleteIfExists))
    }
  )
}
