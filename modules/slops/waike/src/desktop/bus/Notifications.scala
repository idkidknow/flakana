package waike.desktop.bus

import scala.collection.mutable
import waike.config.{NotificationRule, Urgency}
import waike.desktop.NotificationSound

enum CloseReason(val code: Int) {
  case Expired extends CloseReason(1)
  case Dismissed extends CloseReason(2)
  case Withdrawn extends CloseReason(3)
  case Other extends CloseReason(4)
}

final case class Notice(
    id: Int,
    app: String,
    summary: String,
    body: String,
    actions: Vector[(String, String)] = Vector.empty,
    urgency: Urgency = Urgency.Normal,
    transient: Boolean = false,
    resident: Boolean = false,
    timeout: Int = -1,
    desktopEntry: String = "",
    progress: Option[Int] = None,
    category: String = "",
    appIcon: String = "",
    imagePath: String = "",
    image: Option[Pixmap] = None,
    sound: Option[NotificationSound] = Some(NotificationSound()),
) {
  def critical: Boolean = urgency == Urgency.Critical
  lazy val source: String = {
    val id = desktopEntry.trim.stripSuffix(".desktop")
    if (id.nonEmpty) id else app.trim
  }
  lazy val groupId: String = NotificationRule.appKey(source)
  def configurable: Boolean = NotificationRule.validSource(source)
  def sourceLabel: String = if (app.isBlank) source else app
}

private object Notifications {
  val name = "org.freedesktop.Notifications"
  val path = "/org/freedesktop/Notifications"
  val xml = """<node><interface name="org.freedesktop.Notifications">
    <method name="GetCapabilities"><arg direction="out" type="as"/></method>
    <method name="GetServerInformation">
      <arg direction="out" type="s"/><arg direction="out" type="s"/>
      <arg direction="out" type="s"/><arg direction="out" type="s"/>
    </method>
    <method name="Notify">
      <arg direction="in" type="s"/><arg direction="in" type="u"/>
      <arg direction="in" type="s"/><arg direction="in" type="s"/>
      <arg direction="in" type="s"/><arg direction="in" type="as"/>
      <arg direction="in" type="a{sv}"/><arg direction="in" type="i"/>
      <arg direction="out" type="u"/>
    </method>
    <method name="CloseNotification"><arg direction="in" type="u"/></method>
    <signal name="NotificationClosed"><arg type="u"/><arg type="u"/></signal>
    <signal name="ActivationToken"><arg type="u"/><arg type="s"/></signal>
    <signal name="ActionInvoked"><arg type="u"/><arg type="s"/></signal>
    </interface></node>"""
}

private final class Notifications(bus: Bus, emit: BusEvent => Unit) {
  import Notifications.*
  private var nextId = 0
  private val active = mutable.Map.empty[Int, String]

  private def notify(m: Message): Unit = {
    val app = m.read().take(128)
    val previous = m.unsigned()
    val appIcon = m.read()
    var desktopEntry = ""
    var category = ""
    var imagePath = ""
    var image = Option.empty[Pixmap]
    var progress = Option.empty[Int]
    val heading = m.read().take(256)
    val body = m.read().take(1024)
    val actions = m
      .strings()
      .grouped(2)
      .collect { case Vector(key, label) =>
        key -> label.take(64)
      }
      .toVector
    var urgency = Urgency.Normal
    var transient = false
    var resident = false
    var suppressSound = false
    var soundName = ""
    var soundFile = ""
    m.fields {
      case ("desktop-entry", "s") => desktopEntry = m.read().take(256)
      case ("value", "i") =>
        val v = m.int()
        progress = Option.when(v >= 0 && v <= 100)(v)
      case ("urgency", "y") => urgency = Urgency.values.lift(m.int('y')).getOrElse(Urgency.Normal)
      case ("category", "s") => category = m.read().take(256)
      case ("image-path" | "image_path", "s") => imagePath = m.read()
      case ("image-data" | "image_data" | "icon_data", "(iiibiiay)") =>
        val next = m.notificationImage()
        image = next.orElse(image)
      case ("transient", "b") => transient = m.bool()
      case ("resident", "b") => resident = m.bool()
      case ("suppress-sound", "b") => suppressSound = m.bool()
      case ("sound-name", "s") => soundName = m.read().take(128)
      case ("sound-file", "s") => soundFile = m.read().take(4097)
    }
    val timeout = m.int()
    val id =
      if (active.contains(previous)) previous
      else {
        nextId += 1
        while (nextId == 0 || active.contains(nextId)) nextId += 1
        nextId
      }
    active(id) = m.sender
    bus.reply(m)(_.putUnsigned(id))
    emit(
      BusEvent.Post(
        Notice(
          id,
          app,
          if (heading.isBlank) app else heading,
          body,
          actions,
          urgency,
          transient,
          resident,
          timeout,
          desktopEntry,
          progress,
          category,
          appIcon,
          imagePath,
          image,
          Option.unless(suppressSound)(NotificationSound(soundName, soundFile)),
        )
      )
    )
  }

  def close(id: Int, reason: CloseReason): Unit =
    if (active.remove(id).isDefined) bus.signal(path, name, "NotificationClosed") { m =>
      m.putUnsigned(id)
      m.putUnsigned(reason.code)
    }

  def shutdown(): Unit = active.keysIterator.toList.foreach(close(_, CloseReason.Other))

  def invoke(id: Int, key: String, token: Option[String]): Unit =
    active.get(id).foreach { sender =>
      token.foreach { value =>
        bus.signal(path, name, "ActivationToken") { m =>
          m.destination(sender)
          m.putUnsigned(id)
          m.put(value)
        }
      }
      bus.signal(path, name, "ActionInvoked") { m =>
        m.putUnsigned(id)
        m.put(key)
      }
    }

  def receive(m: Message): Unit = (m.api, m.member) match {
    case ("org.freedesktop.DBus.Introspectable", "Introspect") => bus.reply(m)(_.put(xml))
    case (`name`, "GetCapabilities") =>
      bus.reply(m) { out =>
        out.group('a', "s") {
          List("body", "actions", "persistence", "icon-static", "sound").foreach(out.put)
        }
      }
    case (`name`, "GetServerInformation") =>
      bus.reply(m)(out => List("Waike", "Waike", "0.1.0", "1.3").foreach(out.put))
    case (`name`, "Notify") => notify(m)
    case (`name`, "CloseNotification") =>
      val id = m.unsigned()
      if (active.contains(id)) {
        bus.ack(m)
        close(id, CloseReason.Withdrawn)
        emit(BusEvent.Withdraw(id))
      } else bus.reject(m, "unknown notification")
    case _ => bus.reject(m, "unknown notification method")
  }
}
