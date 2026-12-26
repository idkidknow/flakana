package waike.config

import java.nio.file.{Files, Path}
import java.util.Locale
import scala.util.Try

final case class FolderListing(
    path: String,
    images: Vector[Background.Image],
    children: Vector[String],
)

object PictureBrowser {
  private val formats = Set("jpg", "jpeg", "png", "webp", "svg", "avif", "bmp", "gif")

  def absolute(text: String): Path = {
    val home = sys.env.getOrElse("HOME", "/")
    val path = Path.of(if (text == "~" || text.startsWith("~/")) home + text.drop(1) else text)
    require(path.isAbsolute && !text.exists(Character.isISOControl(_)))
    path.normalize
  }

  def list(text: String): Option[FolderListing] = Try {
    val path = absolute(text)
    val files = Option(path.toFile.listFiles()).get.iterator.filterNot(_.getName.startsWith("."))
    val images = Vector.newBuilder[Background.Image]
    val folders = Vector.newBuilder[String]
    files.foreach { file =>
      val name = file.getName
      if (file.isDirectory) folders += name
      else if (
        formats.contains(name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT))
        && file.isFile && Files.isReadable(file.toPath)
      )
        images += Background.Image(file.toPath)
    }
    FolderListing(
      path.toString,
      images.result().sortBy(_.source),
      folders.result().sorted,
    )
  }.toOption
}
