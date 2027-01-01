package waike.desktop

import cats.effect.{IO, Resource}
import fs2.Stream
import java.nio.file.Path
import scala.io.Source
import scala.scalanative.posix.{fcntl, unistd}
import scala.scalanative.posix.errno.*
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*
import scala.util.Using
import waike.bindings.Inotify.*
import waike.platform.Readiness

/** The brightness file receives userspace writes. Drivers with hardware hotkeys also notify
 *  brightness_hw_changed. Treat either as a wakeup and compare the actual level per keyboard.
 */
private[waike] object KeyboardBacklight {
  enum Event {
    case Devices(available: Option[Boolean])
    case Changed(level: Int)
  }

  private val modify = 0x00000002.toUInt // IN_MODIFY
  private[desktop] final case class Led(dir: Path, maximum: Int) {
    def percent: Option[Int] = number(dir.resolve("brightness"))
      .filter(n => n >= 0 && n <= maximum)
      .map(n => (100.0 * n / maximum).round.toInt)
  }

  private def number(path: Path) =
    Using(Source.fromFile(path.toFile))(_.mkString.trim.toInt).toOption

  def matches(name: String): Boolean = name.endsWith(":kbd_backlight")

  // An unreadable sysfs entry cannot establish that the device is absent.
  private[desktop] def discover(root: Path): Option[Vector[Led]] =
    Option(root.toFile.listFiles()).flatMap { files =>
      val candidates = files.iterator
        .filter(file => matches(file.getName))
        .map(_.toPath)
        .map(dir => dir -> number(dir.resolve("max_brightness")))
        .toVector
      val leds = candidates.collect { case (dir, Some(max)) if max > 0 => Led(dir, max) }
      Option.when(leds.nonEmpty || candidates.forall(_._2.isDefined))(leds)
    }

  private val descriptor = Resource.make(IO {
    val fd = inotify_init1(fcntl.O_CLOEXEC | fcntl.O_NONBLOCK)
    if (fd < 0) throw new java.io.IOException(s"inotify: errno $errno")
    fd
  })(fd => IO(unistd.close(fd)).void)

  private def watch(fd: Int, leds: Vector[Led]): IO[Unit] = IO.blocking {
    Zone {
      for (led <- leds; field <- List("brightness", "brightness_hw_changed")) {
        // The hardware attribute is optional, and a device can vanish during registration.
        inotify_add_watch(fd, toCString(led.dir.resolve(field).toString), modify)
      }
    }
  }

  private def drain(fd: Int): IO[Unit] = IO {
    val buffer = stackalloc[Byte](1024)
    var n = unistd.read(fd, buffer, 1024.toUSize)
    while (n > 0 || (n < 0 && errno == EINTR)) n = unistd.read(fd, buffer, 1024.toUSize)
    if (n < 0 && errno != EAGAIN) throw new java.io.IOException(s"inotify read: errno $errno")
  }

  private[desktop] def samples(leds: Vector[Led]): Stream[IO, Map[Led, Int]] = {
    val listener = for {
      fd <- descriptor
      _ <- Resource.eval(watch(fd, leds))
      ready <- Readiness.watch(fd)
    } yield ready.readable *> drain(fd)
    Stream.resource(listener).flatMap { changed =>
      val read = IO.blocking(leds.flatMap(led => led.percent.map(led -> _)).toMap)
      Stream.eval(read) ++ Stream.repeatEval(changed *> read)
    }
  }

  private[desktop] def difference(before: Map[Led, Int], after: Map[Led, Int]): Vector[Int] =
    after.collect { case (led, n) if before.get(led).exists(_ != n) => n }.toVector.distinct

  def changes: Stream[IO, Event] = Backlight.keyboardDevices.switchMap { _ =>
    Stream
      .eval(IO.blocking(discover(Path.of("/sys/class/leds"))))
      .flatMap { found =>
        // Each hotplug starts a fresh baseline. Discovery itself never triggers an OSD.
        val status = Stream.emit(Event.Devices(found.map(_.nonEmpty)))
        found match {
          case Some(leds) if leds.nonEmpty =>
            status ++ samples(leds).zipWithPrevious.flatMap {
              case (Some(before), after) =>
                Stream.emits(difference(before, after)).map(Event.Changed.apply)
              case _ => Stream.empty
            }
          case _ => status
        }
      }
      .handleErrorWith(_ => Stream.emit(Event.Devices(None)))
  }
}
