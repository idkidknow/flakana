package misete

import cats.effect.{ExitCode, IO, IOApp}
import fs2.text
import java.nio.file.{Files, Path, Paths}
import scala.scalanative.posix.sys.stat.umask
import scala.scalanative.unsigned.*
import scala.util.Try

object Config {
  def section(directory: Path, name: String): Option[ujson.Value] = {
    val file = directory.resolve("config.json")
    if (Files.notExists(file)) None
    else
      Try {
        require(Files.isRegularFile(file) && Files.size(file) <= 64 * 1024)
        ujson.read(Files.readAllBytes(file)).obj.get(name)
      }.getOrElse(throw Failure("Cannot read config.json. Check permissions and JSON format."))
  }
}

object Main extends IOApp {
  override protected def computeWorkerThreadCount = 2

  private def serve(config: Path): IO[ExitCode] = {
    val service = new VideoService(config.toAbsolutePath)
    // Serialize requests to bound network, disk and transcoder use.
    fs2.io
      .stdin[IO](8192)
      .through(text.utf8.decode)
      .through(text.linesLimited(65536))
      .filter(_.trim.nonEmpty)
      .evalMap(line => Protocol.handle(line)(service.run))
      .unNone
      .evalMap(reply =>
        IO.blocking {
          System.out.println(ujson.write(reply))
          System.out.flush()
        }
      )
      .compile
      .drain
      .as(ExitCode.Success)
  }

  private val usage =
    """Usage: misete [tunnel|doctor|stdio] [--config-dir DIR]
      |  tunnel   Start tunnel-client and serve MCP (default)
      |  doctor   Check the local tunnel configuration
      |  stdio    Serve MCP directly on stdin/stdout
      |Default directory: $XDG_CONFIG_HOME/misete or ~/.config/misete
      |Set tunnel.id and tunnel.api_key in config.json. The r2 section is optional.""".stripMargin

  private def defaultConfig: Path =
    sys.env
      .get("XDG_CONFIG_HOME")
      .filter(_.nonEmpty)
      .map(Paths.get(_))
      .getOrElse(Paths.get(sys.env("HOME"), ".config"))
      .resolve("misete")

  private def error(message: String): IO[ExitCode] =
    IO.blocking(System.err.println(message)).as(ExitCode.Error)

  def run(args: List[String]): IO[ExitCode] = IO(umask(63.toUInt)) *> IO
    .defer {
      args match {
        case List("--help") | List("-h") => IO.println(usage).as(ExitCode.Success)
        case List("--version") => IO.println(s"misete ${Protocol.version}").as(ExitCode.Success)
        case Nil | List("tunnel") => Tunnel.start(defaultConfig)
        case List("doctor") => Tunnel.start(defaultConfig, check = true)
        case List("stdio") =>
          serve(sys.env.get("MISETE_CONFIG_DIR").map(Paths.get(_)).getOrElse(defaultConfig))
        case List("tunnel", "--config-dir", dir) => Tunnel.start(Paths.get(dir))
        case List("doctor", "--config-dir", dir) => Tunnel.start(Paths.get(dir), check = true)
        // Profiles created before the tunnel launcher used just --config-dir.
        case List("--config-dir", dir) => serve(Paths.get(dir))
        case List("stdio", "--config-dir", dir) => serve(Paths.get(dir))
        case _ => error(usage)
      }
    }
    .recoverWith { case Failure(message) => error(s"misete: $message") }
}
