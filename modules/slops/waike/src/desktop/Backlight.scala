package waike.desktop

import cats.effect.{IO, Resource}
import fs2.Stream
import scala.concurrent.duration.*
import scala.scalanative.unsafe.*
import waike.bindings.Udev.*
import waike.platform.Readiness

/** Backlight hotkeys can bypass the shell entirely. Hardware that does not emit change events is
 *  still covered by the periodic system sample.
 */
private[waike] object Backlight {
  private def acquire(make: => Handle)(free: Handle => Handle): Resource[IO, Handle] =
    Resource.make(IO {
      val ptr = make
      require(ptr != null, "cannot open udev monitor")
      ptr
    })(p => IO(free(p)).void)

  private val monitor = for {
    context <- acquire(udev_new())(udev_unref)
    monitor <- acquire(udev_monitor_new_from_netlink(context, c"udev"))(udev_monitor_unref)
    fd <- Resource.eval(IO {
      require(udev_monitor_filter_add_match_subsystem_devtype(monitor, c"backlight", null) >= 0)
      require(udev_monitor_enable_receiving(monitor) >= 0)
      udev_monitor_get_fd(monitor)
    })
    ready <- Readiness.watch(fd)
  } yield (monitor, ready)

  def changes: Stream[IO, Option[Int]] =
    (Stream
      .resource(monitor)
      .flatMap { (ptr, ready) =>
        Stream.repeatEval(ready.readable *> IO {
          var event = udev_monitor_receive_device(ptr)
          while (event != null) {
            udev_device_unref(event)
            event = udev_monitor_receive_device(ptr)
          }
        } *> SystemInfo.brightness)
      }
      .handleErrorWith(_ => Stream.empty) ++ Stream.sleep_[IO](30.seconds)).repeat
}
