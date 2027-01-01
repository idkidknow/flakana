package waike.desktop.bus

import scala.collection.mutable
import waike.desktop.Applications

final case class TrayItem(
    service: String,
    path: String,
    owner: String,
    title: String,
    icon: Option[String] = None,
    pixels: Option[Pixmap] = None,
    menu: Option[String] = None,
    passive: Boolean = false,
    menuOnly: Boolean = false,
    inputMethod: Option[String] = None,
) {
  def id: String = service + path
}
object TrayItem {
  // Fcitx5 repeats the generic, localized Title in ToolTip when there is no input context.
  private[desktop] def fcitxMethod(
      identifier: String,
      title: String,
      tooltip: String,
  ): Option[String] = {
    val label = tooltip.trim
    val fcitx = identifier.equalsIgnoreCase("Fcitx") || identifier.equalsIgnoreCase("Fcitx5")
    Option.when(fcitx && label.nonEmpty && label != title.trim)(label.take(128))
  }

  def name(service: String, labels: String*): String = {
    val fallback = if (service.startsWith(":")) "" else service.split('.').lastOption.getOrElse("")
    (labels :+ fallback).iterator
      .map(_.trim)
      .find(s => s.exists(_.isLetter) && !s.startsWith(":"))
      .fold("")(_.take(128))
  }
}
final case class MenuEntry(
    id: Int,
    label: String,
    enabled: Boolean,
    checked: Boolean,
    submenu: Boolean,
)

private object Tray {
  val name = "org.kde.StatusNotifierWatcher"
  val path = "/StatusNotifierWatcher"
  private val itemApi = "org.kde.StatusNotifierItem"
  private val properties = "org.freedesktop.DBus.Properties"
  private val menuApi = "com.canonical.dbusmenu"
  val xml = """<node><interface name="org.kde.StatusNotifierWatcher">
    <method name="RegisterStatusNotifierItem"><arg direction="in" type="s"/></method>
    <method name="RegisterStatusNotifierHost"><arg direction="in" type="s"/></method>
    <property name="RegisteredStatusNotifierItems" type="as" access="read"/>
    <property name="IsStatusNotifierHostRegistered" type="b" access="read"/>
    <property name="ProtocolVersion" type="i" access="read"/>
    <signal name="StatusNotifierItemRegistered"><arg type="s"/></signal>
    <signal name="StatusNotifierItemUnregistered"><arg type="s"/></signal>
    <signal name="StatusNotifierHostRegistered"/>
    <signal name="StatusNotifierHostUnregistered"/>
    </interface></node>"""
}

private final class Tray(bus: Bus, emit: BusEvent => Unit) {
  import Tray.*
  private val host = s"org.kde.StatusNotifierHost-waike-${scala.scalanative.posix.unistd.getpid()}"
  private var primary = false
  private var hostOwned = false
  private var listing = 0L
  private var delegate = ""
  def owner: Boolean = primary

  private val items = mutable.LinkedHashMap.empty[String, TrayItem]
  private val pending = mutable.LinkedHashMap.empty[Long, (String, Option[Int])]
  private val keys =
    Vector("RegisteredStatusNotifierItems", "IsStatusNotifierHostRegistered", "ProtocolVersion")

  def listen(): Unit = {
    bus.subscribe(s"type='signal',interface='$itemApi'")
    bus.subscribe(
      s"type='signal',interface='$properties',member='PropertiesChanged',arg0='$itemApi'"
    )
    bus.subscribe(s"type='signal',sender='$name',path='$path',interface='$name'")
    connect()
  }

  /** If a watcher is already running, join it as a host. Acquire the watcher name only when it is
   *  vacant, including after its previous owner exits.
   */
  private def connect(): Unit = {
    primary = bus.own(name)
    if (!primary) {
      if (!hostOwned) hostOwned = bus.own(host)
      if (hostOwned) bus.request(name, path, name, "RegisterStatusNotifierHost")(_.put(host))
      listing = bus.request(name, path, properties, "Get") { m =>
        m.put(name)
        m.put("RegisteredStatusNotifierItems")
      }
    }
  }

  def shutdown(): Unit = {
    if (primary) bus.release(name)
    if (hostOwned) bus.release(host)
  }

  private def external(address: String): Unit = {
    val (service, suffix) = address.span(_ != '/')
    val itemPath = if (suffix.isEmpty) "/StatusNotifierItem" else suffix
    val sender = if (service.startsWith(":")) service else ""
    val item = TrayItem(service, itemPath, sender, TrayItem.name(service))
    if (service.nonEmpty && items.size < 64 && !items.contains(item.id)) {
      refresh(item)
      items(item.id) = item
    }
  }

  private def remove(id: String): Unit = {
    pending.filterInPlace((_, p) => p._1 != id)
    if (items.remove(id).nonEmpty && primary)
      bus.signal(path, name, "StatusNotifierItemUnregistered")(_.put(id))
  }

  private def publish(): Unit = emit(
    BusEvent.Items(items.valuesIterator.filterNot(_.passive).toVector)
  )

  private def property(name: String, out: Message): Unit = name match {
    case "RegisteredStatusNotifierItems" =>
      out.group('v', "as") { out.group('a', "s") { items.keysIterator.foreach(out.put) } }
    case "IsStatusNotifierHostRegistered" => out.group('v', "b")(out.putBool(true))
    case "ProtocolVersion" => out.group('v', "i")(out.putInt(0))
    case _ => throw new IllegalArgumentException("unknown property")
  }

  private def waitFor(cookie: Long, item: TrayItem, menu: Option[Int] = None): Unit = {
    if (pending.size >= 128) pending.remove(pending.head._1)
    pending(cookie) = (item.id, menu)
  }

  private def refresh(item: TrayItem): Unit = {
    val seq = bus.request(item.service, item.path, properties, "GetAll")(_.put(itemApi))
    waitFor(seq, item)
  }

  private def register(m: Message): Unit = {
    val address = m.read()
    val service = if (address.startsWith("/")) m.sender else address
    val itemPath = if (address.startsWith("/")) address else "/StatusNotifierItem"
    val item =
      TrayItem(service, itemPath, m.sender, TrayItem.name(service))
    require(items.size < 64 || items.contains(item.id), "too many tray items")
    refresh(item)
    items(item.id) = item
    bus.ack(m)
    bus.signal(path, name, "StatusNotifierItemRegistered")(_.put(item.id))
    publish()
  }

  private def update(item: TrayItem, m: Message): Unit = {
    var title = ""
    var tooltip = ""
    var identifier = ""
    var iconName = ""
    var menu = Option.empty[String]
    var menuOnly = false
    var icon = Option.empty[String]
    var pixels = Option.empty[Pixmap]
    var passive = false
    m.fields {
      case ("Title", "s") => title = m.read()
      case ("Id", "s") => identifier = m.read()
      case ("ToolTip", "(sa(iiay)ss)") =>
        m.enter('r') {
          m.skip()
          m.skip()
          tooltip = m.read()
          m.skip()
        }
      case ("IconName", "s") =>
        iconName = m.read()
        icon = Applications.iconPath(iconName)
      case ("Status", "s") => passive = m.read() == "Passive"
      case ("Menu", "o") => menu = Some(m.read('o')).filterNot(_ == "/NO_DBUSMENU")
      case ("ItemIsMenu", "b") => menuOnly = m.bool()
      case ("IconPixmap", "a(iiay)") =>
        m.array {
          m.enter('r') {
            val w = m.int()
            val h = m.int()
            if (pixels.forall(p => math.abs(p.width - 40) > math.abs(w - 40))) {
              m.pixels(w, h).foreach(data => pixels = Some(Pixmap(w, h, data)))
            } else m.skip()
          }
        }
    }
    items(item.id) = item.copy(
      title = TrayItem.name(
        item.service,
        title,
        tooltip,
        identifier,
        iconName.split('/').lastOption.getOrElse("").stripSuffix("-symbolic").stripSuffix("-panel"),
      ),
      icon = icon,
      pixels = pixels,
      menu = menu,
      passive = passive,
      menuOnly = menuOnly,
      inputMethod = TrayItem.fcitxMethod(identifier, title, tooltip),
    )
    publish()
  }

  private def layout(item: TrayItem, parent: Int, m: Message): Unit = {
    val entries = Vector.newBuilder[MenuEntry]
    m.unsigned()
    m.enter('r') {
      m.int()
      m.skip()
      m.array {
        m.enter('v') {
          m.enter('r') {
            val id = m.int()
            var label = ""
            var enabled = true
            var visible = true
            var checked = false
            var submenu = false
            m.fields {
              case ("label", "s") => label = m.read().replace("_", "").take(128)
              case ("visible", "b") => visible = m.bool()
              case ("enabled", "b") => enabled = m.bool()
              case ("toggle-state", "i") => checked = m.int() == 1
              case ("children-display", "s") => submenu = m.read() == "submenu"
            }
            m.skip()
            if (visible && label.nonEmpty)
              entries += MenuEntry(id, label, enabled, checked, submenu)
          }
        }
      }
    }
    emit(BusEvent.Menu(item.id, parent, entries.result().distinctBy(_.id).take(80)))
  }

  def menu(item: TrayItem, parent: Int): Unit = item.menu match {
    case None => activate(item, "ContextMenu")
    case Some(menuPath) =>
      bus.request(item.service, menuPath, menuApi, "AboutToShow")(_.putInt(parent))
      val cookie = bus.request(item.service, menuPath, menuApi, "GetLayout") { m =>
        m.putInt(parent)
        m.putInt(1)
        m.group('a', "s") { () }
      }
      waitFor(cookie, item, Some(parent))
  }

  def choose(item: TrayItem, id: Int): Unit = item.menu.foreach { path =>
    bus.request(item.service, path, menuApi, "Event") { m =>
      m.putInt(id)
      m.put("clicked")
      m.group('v', "i")(m.putInt(0))
      m.putUnsigned(0)
    }
  }
  def activate(item: TrayItem, member: String): Unit = {
    bus.request(item.service, item.path, itemApi, member) { m =>
      m.putInt(0)
      m.putInt(0)
    }
    ()
  }

  def ownerChanged(service: String, oldOwner: String, nextOwner: String): Unit = {
    if (service == name && !primary && oldOwner.nonEmpty) {
      delegate = ""
      listing = 0L
      pending.clear()
      items.clear()
      publish()
      connect()
    } else if (oldOwner.nonEmpty && oldOwner != nextOwner) {
      val gone =
        items.valuesIterator.filter(i => i.service == service || i.owner == service).toVector
      gone.foreach(i => remove(i.id))
      if (gone.nonEmpty) publish()
    }
  }

  def receive(m: Message): Unit = m.kind match {
    case 1 =>
      (m.api, m.member) match {
        case ("org.freedesktop.DBus.Introspectable", "Introspect") => bus.reply(m)(_.put(xml))
        case (`name`, "RegisterStatusNotifierItem") => register(m)
        case (`name`, "RegisterStatusNotifierHost") =>
          bus.ack(m)
          bus.signal(path, name, "StatusNotifierHostRegistered")(_ => ())
        case (`properties`, "Get") if m.read() == name =>
          val key = m.read()
          bus.reply(m)(property(key, _))
        case (`properties`, "GetAll") if m.read() == name =>
          bus.reply(m) { out =>
            out.group('a', "{sv}") {
              keys.foreach { key => out.group('e', "sv") { out.put(key); property(key, out) } }
            }
          }
        case _ => bus.reject(m, "unknown watcher method")
      }
    case 2 if !primary && m.cookie == listing =>
      listing = 0L
      delegate = m.sender
      m.enter('v') { m.strings().take(64).foreach(external) }
    case 4 if !primary && m.api == name && m.sender == delegate =>
      m.member match {
        case "StatusNotifierItemRegistered" => external(m.read())
        case "StatusNotifierItemUnregistered" =>
          val address = m.read()
          remove(if (address.contains('/')) address else address + "/StatusNotifierItem")
          publish()
        case _ => ()
      }
    case 2 | 3 =>
      pending.remove(m.cookie).foreach { (id, parent) =>
        items
          .get(id)
          .filter(i =>
            m.kind == 2 && (m.sender == i.owner || m.sender == i.service || (!primary && i.owner.isEmpty))
          )
          .foreach { item =>
            parent match {
              case Some(n) => layout(item, n, m)
              case None => update(item.copy(owner = m.sender), m)
            }
          }
      }
    case 4 if m.api == itemApi || m.api == properties =>
      items.valuesIterator.filter(i => i.path == m.path && i.owner == m.sender).foreach(refresh)
    case _ => ()
  }
}
