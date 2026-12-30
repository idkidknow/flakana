package waike.desktop

import cats.effect.IO
import fs2.io.process.{ProcessBuilder, Redirect}
import java.nio.file.{Files, Path, Paths}
import scala.concurrent.duration.*
import scala.util.Try

final case class NotificationSound(name: String = "", file: String = "") {
  private def playable(path: Path): Boolean =
    path.isAbsolute && Files.isRegularFile(path) && Try(Files.size(path)).toOption.exists(size =>
      size > 0 && size <= 8 * 1024 * 1024
    )

  private def local: Option[Path] =
    Option
      .when(file.nonEmpty && file.length <= 4096)(file)
      .flatMap(f => if (f.startsWith("file:///")) Track.artwork(f) else Some(f))
      .filter(f => NotificationSound.formats.exists(f.toLowerCase(java.util.Locale.ROOT).endsWith))
      .flatMap(f => Try(Paths.get(f)).toOption)
      .filter(playable)

  private def themed(event: String): Option[Path] =
    Option
      .when(event.nonEmpty && event.forall(c => c.isLetterOrDigit || c == '-' || c == '_')) {
        for {
          dir <- NotificationSound.directories.iterator
          ext <- NotificationSound.formats.iterator
        } yield dir.resolve(event + ext)
      }
      .flatMap(_.find(playable))

  private[waike] def resolve: Option[Path] =
    local.orElse(themed(name)).orElse(themed("message"))

  def play: IO[Unit] = IO.blocking(resolve).flatMap {
    case None => IO.unit
    case Some(path) =>
      ProcessBuilder(
        "pw-play",
        List("--media-role", "Notification", "--volume", "0.45", path.toString),
      )
        .withExtraEnv(PipeWire.clientEnv)
        .withStderr(Redirect.Discard)
        .spawn[IO]
        .use(_.exitValue.void)
        .timeout(3.seconds)
  }
}

object NotificationSound {
  private val formats = List(".oga", ".ogg", ".wav", ".flac")
  private lazy val directories =
    Applications.roots.map(_.resolve("sounds/freedesktop/stereo")) ++
      sys.env.get("WAIKE_SOUND_DIR").map(Paths.get(_))
}
