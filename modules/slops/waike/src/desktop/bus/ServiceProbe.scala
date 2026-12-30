package waike.desktop.bus

import cats.effect.IO

/** Query the broker only. Never acquire a name, activate a service or dispatch shell events. */
private[waike] object ServiceProbe {
  enum NotificationsOwner { case Waike, Other, Free }
  final case class SystemServices(network: Boolean, logind: Boolean)

  private val broker = "org.freedesktop.DBus"
  private val path = "/org/freedesktop/DBus"

  private def names(bus: Bus): Set[String] =
    bus.query(broker, path, broker, "ListNames", 500000L)(_ => ())(_.strings().toSet)

  def notifications: IO[NotificationsOwner] = Bus.open.use { bus =>
    IO.blocking {
      def owner(name: String) =
        bus.query(broker, path, broker, "GetNameOwner", 500000L)(_.put(name))(_.read())
      val active = names(bus)
      if (!active(Notifications.name)) NotificationsOwner.Free
      else if (active(DesktopBus.name) && owner(DesktopBus.name) == owner(Notifications.name))
        NotificationsOwner.Waike
      else NotificationsOwner.Other
    }
  }

  def system: IO[SystemServices] = Bus.system.use { bus =>
    IO.blocking {
      val active = names(bus)
      SystemServices(active(NetworkManager.api), active(Logind.name))
    }
  }
}
