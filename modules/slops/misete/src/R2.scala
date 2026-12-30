package misete

import cats.effect.{IO, Resource}
import java.nio.file.{Files, Path}
import java.io.{DataInputStream, FileInputStream}
import java.util.Base64
import scala.util.Try
import ujson.Obj

final class R2 private (account: String, bucket: String, credentials: Map[String, String]) {
  private val endpoint = s"https://$account.r2.cloudflarestorage.com"
  private val aws = List("aws", "--region", "auto", "--endpoint-url", endpoint)
  private val ttl = 600

  def publish(work: Workspace, start: Double, end: Double): IO[Obj] = for {
    size <- IO.blocking(Files.size(work.file("clip.mp4")))
    _ <- IO.raiseWhen(size <= 0 || size > R2.limit)(
      Failure("Invalid clip size. Try a shorter range.")
    )
    key <- R2.objectKey
    _ <- work.exec(
      aws ++ List(
        "s3api",
        "put-object",
        "--bucket",
        bucket,
        "--key",
        key,
        "--body",
        "clip.mp4",
        "--content-type",
        "video/mp4",
        "--cache-control",
        "private, no-store",
      ),
      90,
      Workspace.MiB,
      "R2 upload failed. Check bucket, credentials and write permission.",
      env = credentials,
    )
    _ <- work.exec(
      aws ++ List("s3", "presign", s"s3://$bucket/$key", "--expires-in", ttl.toString),
      15,
      Workspace.MiB,
      "R2 URL signing failed.",
      Some("url"),
      credentials,
    )
    url <- work.read("url", 8192).map(_.trim)
    _ <- IO.raiseUnless(
      url.startsWith(s"$endpoint/$bucket/$key?") &&
        url.contains("X-Amz-Signature=") && url.contains(s"X-Amz-Expires=$ttl&")
    )(Failure("Unexpected R2 signing response."))
  } yield Obj(
    "url" -> url,
    "expires_in" -> ttl,
    "mimeType" -> "video/mp4",
    "bytes" -> size.toInt,
    "start" -> start,
    "end" -> end,
  )
}

object R2 {
  val limit = 96 * Workspace.MiB

  private def objectKey: IO[String] = Resource
    .fromAutoCloseable(
      IO.blocking(new DataInputStream(new FileInputStream("/dev/urandom")))
    )
    .use { in =>
      IO.blocking {
        val bytes = new Array[Byte](18)
        in.readFully(bytes)
        s"misete/${Base64.getUrlEncoder.encodeToString(bytes)}.mp4"
      }
    }

  def load(config: Path): IO[R2] = IO.blocking {
    val json = Config
      .section(config, "r2")
      .getOrElse(
        throw Failure("clip requires the r2 section in config.json on the server.")
      )
    Try {
      def value(key: String): String = {
        val s = json(key).str
        require(s.nonEmpty && !s.exists(_.isControl))
        s
      }
      val account = value("account_id")
      val bucket = value("bucket")
      require(account.matches("[a-f0-9]{32}"))
      require(bucket.matches("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]"))
      new R2(
        account,
        bucket,
        Map(
          "AWS_ACCESS_KEY_ID" -> value("access_key_id"),
          "AWS_SECRET_ACCESS_KEY" -> value("secret_access_key"),
          "AWS_EC2_METADATA_DISABLED" -> "true",
          "AWS_REQUEST_CHECKSUM_CALCULATION" -> "when_required",
          "AWS_PAGER" -> "",
        ),
      )
    }.getOrElse(throw Failure("Invalid r2 in config.json. Check account ID, bucket and key pair."))
  }
}
