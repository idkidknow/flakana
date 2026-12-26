//| extends: mill.script.ScalaModule.Raw
//| scalaVersion: 3.10.1
//| mvnDeps: [com.lihaoyi::os-lib:0.11.10, com.lihaoyi::ujson:4.4.3]

package integration

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

object Support {
  val binary = os.Path(sys.env.getOrElse("WAIKE_BIN", "out/nativeLink.dest/waike"), os.pwd)
  val examples = os.Path(sys.env.getOrElse("WAIKE_EXAMPLES", "."), os.pwd)
  val accent = 0x9ce1dc
  val dawn = 0x405ca0
  val surface = 0x252d3b
  val background = 0x181e29
  val lavender = 0xc6bbfa

  extension (image: BufferedImage) {
    def size = (image.getWidth, image.getHeight)
    def rgb(x: Int, y: Int): Int = image.getRGB(x, y) & 0xffffff
    def near(x: Int, y: Int, color: Int, tolerance: Int = 12): Boolean = {
      val pixel = image.getRGB(x, y)
      def close(shift: Int) =
        math.abs(((pixel >> shift) & 255) - ((color >> shift) & 255)) <= tolerance
      close(0) && close(8) && close(16)
    }
  }

  def png(bytes: Array[Byte]): BufferedImage = {
    assert(bytes.startsWith(Array[Byte](-119, 80, 78, 71, 13, 10, 26, 10)), "expected PNG")
    ImageIO.read(new ByteArrayInputStream(bytes))
  }

  def isolated(test: (os.Path, Map[String, String]) => Unit): Unit = {
    val root = os.temp.dir(prefix = "waike-test-")
    val remove = Set(
      "NIRI_SOCKET",
      "NIRI_CONFIG",
      "WAYLAND_DISPLAY",
      "WAYLAND_SOCKET",
      "WAYLAND_DEBUG",
      "DISPLAY",
      "SWAYSOCK",
      "I3SOCK",
      "DBUS_SESSION_BUS_ADDRESS",
    )
    val env = sys.env.filterNot { case (key, _) =>
      remove(key) || Seq("PIPEWIRE_", "WIREPLUMBER_", "PULSE_").exists(key.startsWith)
    } ++ Map(
      "XDG_RUNTIME_DIR" -> root.toString,
      "HOME" -> root.toString,
      "LC_ALL" -> "C.UTF-8",
      "XDG_CACHE_HOME" -> s"$root/cache",
      "XDG_CONFIG_HOME" -> s"$root/config",
      "XDG_STATE_HOME" -> s"$root/state",
      "XDG_DATA_HOME" -> s"$root/share",
      "XDG_DATA_DIRS" -> s"$root/share",
      "DBUS_SYSTEM_BUS_ADDRESS" -> s"unix:path=$root/no-system-bus",
    )
    try test(root, env)
    catch {
      case scala.util.control.NonFatal(e) =>
        os.list(root).filter(_.ext == "log").foreach { log =>
          System.err.println(s"--- ${log.last} ---\n${os.read(log).takeRight(2000)}")
        }
        throw e
    } finally os.remove.all(root)
  }
}
