package misete

import cats.effect.IO
import cats.syntax.all.*
import java.nio.file.{Files, Path}
import java.util.Base64
import ujson.{Arr, Obj}
import Workspace.MiB

final class VideoService(config: Path) {
  def run(video: Video, action: Action): IO[Arr] = Workspace.open.use { work =>
    val source = new Source(work, video)
    def inspect = source.inspect(action)
    action match {
      case Action.Metadata => inspect.map(media => Arr(Protocol.text(media.metadata)))
      case Action.Subtitles(lang, offset) =>
        inspect.flatMap(media => source.subtitles(media.track(lang), offset))
      case Action.Frames(times) =>
        inspect.flatMap { media =>
          times.zipWithIndex
            .traverse { (t, i) =>
              source.frame(t, math.min(media.duration, t + 1), i)
            }
            .map { images =>
              val labels = Protocol.text(Obj("timestamps" -> Arr.from(times.map(ujson.Num(_)))))
              Arr.from(labels +: images)
            }
        }
      case Action.Clip(start, end) =>
        for {
          r2 <- R2.load(config)
          _ <- inspect
          _ <- source.clip(start, end)
          result <- r2.publish(work, start, end)
        } yield Arr(Protocol.text(result))
    }
  }

  private final class Source(work: Workspace, video: Video) {
    private val cookie = config.resolve(s"${video.platform}.cookies.txt")
    private val options = List(
      "yt-dlp",
      "--ignore-config",
      "--no-plugin-dirs",
      "--no-cache-dir",
      "--no-playlist",
      "--flat-playlist",
      "--no-progress",
      "--socket-timeout",
      "15",
      "--retries",
      "2",
      "--extractor-retries",
      "2",
      "--use-extractors",
      video.platform,
    )
    private val saved = List("--load-info-json", "info.json")
    private val captionOptions = List("--write-subs", "--write-auto-subs")

    private def ytdlp(
        args: List[String],
        limit: Int,
        failure: String,
        output: Option[String] = None,
    ): IO[Unit] =
      IO.blocking {
        if (Files.exists(work.file("cookies.txt"))) List("--cookies", "cookies.txt") else Nil
      }.flatMap { cookies =>
        work.exec(
          options ++ cookies ++ args,
          120,
          limit,
          failure,
          output,
          diagnose = Some(diagnose),
        )
      }

    // Logs may contain signed stream URLs. Only return predefined diagnostics.
    private def diagnose(log: String): Option[String] = {
      val reason = log.toLowerCase(java.util.Locale.ROOT)
      if (reason.contains("netscape"))
        Some(s"Check the Netscape format of ${video.platform}.cookies.txt on the server.")
      else if (
        List("sign in", "login required", "log in", "cookies are no longer valid").exists(
          reason.contains
        )
      )
        Some(s"Login or verification required. Check ${video.platform}.cookies.txt on the server.")
      else if (List("http error 403", "http error 412", "http error 429").exists(reason.contains))
        Some("The platform refused or rate-limited the request. Check access before retrying.")
      else None
    }

    def inspect(action: Action): IO[Media] = {
      val subs = action match {
        case Action.Metadata | Action.Subtitles(_, _) =>
          captionOptions ++ List("--extractor-args", "youtube:skip=translated_subs")
        case _ => Nil
      }
      for {
        // yt-dlp rewrites its cookie jar on exit. Keep the original untouched.
        _ <- IO.blocking {
          if (Files.exists(cookie)) {
            if (!Files.isRegularFile(cookie) || Files.size(cookie) > 2 * MiB)
              throw Failure("Invalid cookies file.")
            Files.copy(cookie, work.file("cookies.txt"))
          }
        }
        _ <- ytdlp(
          subs ++ List("--simulate", "--dump-single-json", "--", video.url),
          16 * MiB,
          "Cannot inspect video. Check ID, login and platform availability.",
          Some("info.json"),
        )
        raw <- work.read("info.json", 16 * MiB)
        media <- IO(Media.parse(video, ujson.read(raw)))
        _ <- IO(media.validate(action))
      } yield media
    }

    def subtitles(language: String, offset: Int): IO[Arr] = for {
      _ <- ytdlp(
        saved ++ captionOptions ++ List(
          "--skip-download",
          "--sub-langs",
          language,
          "--sub-format",
          "srt/vtt/best",
          "--convert-subs",
          "srt",
          "-o",
          "captions.%(ext)s",
        ),
        8 * MiB,
        "Could not download or convert the requested subtitle track.",
      )
      srt <- work.read(s"captions.$language.srt", 8 * MiB)
    } yield Arr(Protocol.text(Captions.page(srt, language, offset)))

    // Let yt-dlp pass the selected streams and their site-specific headers to FFmpeg.
    private def section(
        start: Double,
        end: Double,
        format: String,
        ffmpeg: String,
        name: String,
        limit: Int,
    ): IO[Unit] =
      ytdlp(
        saved ++ List(
          "-f",
          format,
          "--download-sections",
          s"*$start-$end",
          "--force-keyframes-at-cuts",
          "--fixup",
          "never",
          "--downloader-args",
          s"ffmpeg_o:$ffmpeg",
          "-o",
          name,
        ),
        limit,
        "Cannot extract this range. Check format, timestamp and size limits.",
      )

    def frame(start: Double, end: Double, index: Int): IO[Obj] = {
      val file = s"frame-$index.jpg"
      section(
        start,
        end,
        "bv*[height<=720]",
        "-an -frames:v 1 -vf scale=960:720:force_original_aspect_ratio=decrease -c:v mjpeg -q:v 4 -f image2 -update 1",
        file,
        MiB,
      ) *> work.bytes(file, MiB).map { bytes =>
        Obj(
          "type" -> "image",
          "mimeType" -> "image/jpeg",
          "data" -> Base64.getEncoder.encodeToString(bytes),
        )
      }
    }

    def clip(start: Double, end: Double): IO[Unit] =
      section(
        start,
        end,
        "bv*[height<=720]+ba/b[height<=720]",
        "-map_metadata -1 -c:v libx264 -pix_fmt yuv420p -preset veryfast -c:a aac -movflags +faststart -f mp4",
        "clip.mp4",
        R2.limit,
      )
  }
}
