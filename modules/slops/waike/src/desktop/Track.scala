package waike.desktop

import java.net.URI
import java.nio.file.{Files, Paths}
import scala.util.Try

enum Transport {
  case PlayPause, Previous, Next, CyclePlayer, AutoPlayer
  case Seek(fraction: Float)
}

/** MPRIS reports microseconds. Only a visible player needs a ticking clock. Never fetch remote
 *  artwork, even if the player advertises a URL.
 */
final case class Track(
    title: String,
    artist: String,
    playing: Boolean,
    player: String,
    art: Option[String],
    duration: Long = 0,
    position: Long = 0,
    sampled: Long = 0,
    rate: Double = 1,
    seekable: Boolean = false,
    service: String = "",
    id: String = "",
    playerIndex: Int = 0,
    playerCount: Int = 1,
    canToggle: Boolean = true,
    canGoBack: Boolean = true,
    canGoNext: Boolean = true,
) {
  def supports(command: Transport): Boolean = command match {
    case Transport.PlayPause => canToggle
    case Transport.Previous => canGoBack
    case Transport.Next => canGoNext
    case Transport.Seek(position) => seekable && seconds > 0 && position.isFinite
    case Transport.CyclePlayer | Transport.AutoPlayer => playerCount > 1
  }

  def seconds: Long = duration / 1000000L
  def elapsed(now: Long): Long = {
    val step = if (playing) (now - sampled).max(0) / 1000d * rate else 0d
    ((position + step) / 1000000d).toLong.max(0L).min(seconds)
  }
  def deadline(elapsed: Long): Long = {
    if (!playing || elapsed >= seconds || rate <= 0) Long.MaxValue
    else sampled + (((elapsed + 1) * 1000000L - position) * 1000d / rate).ceil.toLong
  }
}

object Track {
  def time(s: Long): String = {
    val hours = if (s >= 3600) s"${s / 3600}:" else ""
    val minutes = if (hours.isEmpty) (s / 60).toString else f"${s / 60 % 60}%02d"
    f"$hours$minutes:${s % 60}%02d"
  }

  private[desktop] def artwork(url: String): Option[String] =
    Option
      .when(url.startsWith("file:///") && url.length <= 4096)(url)
      .flatMap(uri => Try(Paths.get(URI.create(uri))).toOption)
      .filter(Files.isRegularFile(_))
      .map(_.toString)
}
