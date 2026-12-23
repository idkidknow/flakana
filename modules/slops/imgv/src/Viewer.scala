package imgv

import cats.effect.IO
import java.io.IOException

enum Background(val rgb: Int) {
  case Dark extends Background(0x17191e)
  case Black extends Background(0x000000)
  case Light extends Background(0xf4f4f5)
}

final class Viewer(val album: Album, initial: Picture) {
  val view = new View
  val playback = new Playback
  private var picture = initial
  var brightness = 0
  var contrast = 0
  var smooth = true
  var background = Background.Dark
  var dirty = true
  var exit = false
  var switch = false
  var canLayer = false
  var titleChanged = true

  def title = s"${picture.file.getName}  ·  ${album.position}  —  imgv"
  def frame = picture.frames(playback.frame)
  def imageWidth = picture.width
  def imageHeight = picture.height
  def dimensions = s"${picture.width} × ${picture.height}"

  def reset(): Unit = {
    view.load(picture.width, picture.height)
    brightness = 0
    contrast = 0
  }

  private def show(photo: Picture): Unit = {
    picture = photo
    reset()
    playback.load(photo.frames.map(_.delay), System.nanoTime())
    dirty = true
    titleChanged = true
  }
  show(initial)

  def browse(step: Int): IO[Unit] =
    if (!album.hasNeighbors) IO.unit
    else
      IO.blocking(album.read(step)).map(show).recover { case _: IOException =>
        ()
      }

  def toggleLayer(): Unit =
    if (canLayer) switch = true
    else
      System.err.println(
        "imgv: this compositor does not support wlr-layer-shell"
      )

  def key(code: Int): IO[Unit] = code match {
    case 0xff51 => browse(-1)
    case 0xff53 => browse(1)
    case _ =>
      IO {
        dirty = true
        code match {
          case 0xff1b => exit = true
          case ' ' => playback.toggle(System.nanoTime())
          case ',' => playback.seek(playback.frame - 1)
          case '.' => playback.seek(playback.frame + 1)
          case 0xff50 => playback.seek(0)
          case 0xff57 => playback.seek(playback.count - 1)
          case 'r' => view.rotate(1)
          case 'f' => view.fit()
          case '1' =>
            view.zoom(1 / (view.pixelRatio * view.scale), view.window.center)
          case '-' => view.zoom(0.8, view.window.center)
          case '=' | '+' => view.zoom(1.25, view.window.center)
          case _ => ()
        }
      }
  }
}
