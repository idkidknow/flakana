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

  private def monitor(subsystem: CString) = for {
    context <- acquire(udev_new())(udev_unref)
    monitor <- acquire(udev_monitor_new_from_netlink(context, c"udev"))(udev_monitor_unref)
    fd <- Resource.eval(IO {
      require(udev_monitor_filter_add_match_subsystem_devtype(monitor, subsystem, null) >= 0)
      require(udev_monitor_enable_receiving(monitor) >= 0)
      udev_monitor_get_fd(monitor)
    })
    ready <- Readiness.watch(fd)
  } yield (monitor, ready)

  private def events(subsystem: CString, initial: Boolean)(
      matches: Handle => Boolean
  ): Stream[IO, Unit] =
    Stream
      .resource(monitor(subsystem))
      .flatMap { (ptr, ready) =>
        val notifications = Stream
          .repeatEval(ready.readable *> IO {
            var changed = false
            var event = udev_monitor_receive_device(ptr)
            while (event != null) {
              try changed ||= matches(event)
              finally udev_device_unref(event)
              event = udev_monitor_receive_device(ptr)
            }
            changed
          })
          .collect { case true => () }
        if (initial) Stream.emit(()) ++ notifications else notifications
      }

  def changes: Stream[IO, Option[Int]] =
    (events(c"backlight", initial = false)(_ => true)
      .evalMap(_ => SystemInfo.brightness)
      .handleErrorWith(_ => Stream.empty) ++ Stream.sleep_[IO](30.seconds)).repeat

  // Keep monitoring existing keyboards even where udev is unavailable.
  def keyboardDevices: Stream[IO, Unit] =
    events(c"leds", initial = true) { device =>
      val action = udev_device_get_action(device)
      val name = udev_device_get_sysname(device)
      name != null && KeyboardBacklight.matches(fromCString(name)) &&
      action != null && (fromCString(action) match {
        case "add" | "remove" => true
        case _ => false
      })
    }.handleErrorWith(_ => Stream.emit(()) ++ Stream.never[IO])
}
