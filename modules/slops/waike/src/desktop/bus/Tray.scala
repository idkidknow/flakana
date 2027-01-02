package waike.desktop.bus

import java.nio.file.{Files, Path}
import java.util.Locale
import scala.collection.mutable
import scala.util.Try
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
    appId: Option[String] = None,
) {
  def id: String = service + path
}
object TrayItem {
  // Several unrelated Chromium apps can all export chrome_status_icon_1.
  private val statusIcon = """(.+)_status_icon_[0-9]+""".r
  private[waike] def generic(id: String): Boolean = id.trim match {
    case statusIcon(prefix) => prefix.equalsIgnoreCase("chrome")
    case _ => false
  }

  private[waike] def program(file: String): Option[String] = {
    val base = file.stripSuffix(" (deleted)")
    val name =
      if (base.startsWith(".") && base.endsWith("-wrapped"))
        base.drop(1).stripSuffix("-wrapped")
      else base
    val key = name.toLowerCase(Locale.ROOT)
    val shared = Set("electron", "java", "node", "python", "python3", "flatpak", "bwrap")
    Option.when(
      !shared(key) && !key.contains('/') && key.exists(_.isLetter) &&
        waike.config.Fields.validText(key) && key == key.trim
    )(key)
  }

  // Titles can contain transient status. Unique bus names and PID-based services die with the owner.
  private[waike] def appId(identifier: String, service: String): Option[String] = {
    def usable(id: String) = waike.config.Fields.validText(id) &&
      !id.startsWith(":") && !id.startsWith("org.kde.StatusNotifierItem-") && !generic(id)
    Option(identifier.trim).filter(usable).orElse {
      val suffix = service.drop(service.lastIndexWhere(c => c == '-' || c == '_' || c == '.') + 1)
      Option.when(service.contains('.') && usable(service) && !suffix.forall(_.isDigit))(service)
    }
  }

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
      .map(_.trim match {
        case statusIcon(prefix) => if (prefix.equalsIgnoreCase("chrome")) "" else prefix
        case label => label
      })
      .find(s => s.exists(_.isLetter) && !s.startsWith(":"))
      .fold("")(_.take(128))
  }
}
enum MenuKind {
  case Command, Separator, Submenu, Checkmark, Radio
}

final case class MenuEntry(
    id: Int,
    label: String,
    kind: MenuKind = MenuKind.Command,
    enabled: Boolean = true,
    checked: Option[Boolean] = None,
) {
  def selectable: Boolean = enabled && kind != MenuKind.Separator
  def key: String = "entry-" + id
}

object MenuEntry {
  // A single underscore introduces a mnemonic. A pair denotes a literal underscore.
  private[waike] def caption(raw: String): String = {
    val result = new StringBuilder
    var i = 0
    while (i < raw.length && result.length < 128) {
      if (raw(i) == '_' && i + 1 < raw.length) i += 1
      result += raw(i)
      i += 1
    }
    result.result()
  }

  /** Visibility and the row limit can leave empty groups at either end of the menu. */
  private[waike] def normalize(rows: Vector[MenuEntry]): Vector[MenuEntry] = {
    val result = Vector.newBuilder[MenuEntry]
    var separator = Option.empty[MenuEntry]
    var count = 0
    rows.distinctBy(_.id).foreach { entry =>
      if (entry.kind == MenuKind.Separator) separator = Some(entry)
      else if (count < 80 && entry.label.nonEmpty) {
        if (count > 0) separator.foreach(result += _)
        separator = None
        result += entry
        count += 1
      }
    }
    result.result()
  }
}

private object Tray {
  private val dbus = "org.freedesktop.DBus"
  private final case class Program(cookie: Long, key: Option[String] = None)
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
  private val programs = mutable.Map.empty[String, Program]
  private val pending = mutable.LinkedHashMap.empty[Long, (String, Option[Int])]
  private val keys =
    Vector("RegisteredStatusNotifierItems", "IsStatusNotifierHostRegistered", "ProtocolVersion")

  def listen(): Unit = {
    bus.subscribe(s"type='signal',interface='$itemApi'")
    bus.subscribe(s"type='signal',interface='$menuApi',member='LayoutUpdated'")
    bus.subscribe(s"type='signal',interface='$menuApi',member='ItemsPropertiesUpdated'")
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
    programs.remove(id)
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
    programs.remove(item.id)
    refresh(item)
    items(item.id) = item
    bus.ack(m)
    bus.signal(path, name, "StatusNotifierItemRegistered")(_.put(item.id))
    publish()
  }

  // Ask the broker once per registration, without blocking dispatch or reading command lines.
  private def identify(item: TrayItem, identifier: String): Option[String] = {
    val key = TrayItem.appId(identifier, item.service)
    if (key.isEmpty && TrayItem.generic(identifier)) {
      programs
        .getOrElseUpdate(
          item.id, {
            val seq =
              bus.request(dbus, "/org/freedesktop/DBus", dbus, "GetConnectionUnixProcessID")(
                _.put(item.owner)
              )
            Program(seq)
          },
        )
        .key
    } else {
      programs.remove(item.id)
      key
    }
  }

  private def programReply(m: Message): Unit = {
    val cookie = m.cookie
    programs.collectFirst { case (id, p) if p.cookie == cookie => id }.foreach { id =>
      val pid = m.unsigned()
      val key = Try(
        Files.readSymbolicLink(Path.of(s"/proc/$pid/exe")).getFileName.toString
      ).toOption.flatMap(TrayItem.program)
      programs(id) = Program(cookie, key)
      if (key.nonEmpty) {
        items(id) = items(id).copy(appId = key)
        publish()
      }
    }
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
      appId = identify(item, identifier),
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
            var separator = false
            var toggle = ""
            var checked = Option.empty[Boolean]
            var submenu = false
            m.fields {
              case ("type", "s") => separator = m.read() == "separator"
              case ("label", "s") => label = MenuEntry.caption(m.read())
              case ("visible", "b") => visible = m.bool()
              case ("enabled", "b") => enabled = m.bool()
              case ("toggle-type", "s") => toggle = m.read()
              case ("toggle-state", "i") =>
                val state = m.int()
                checked = Option.when(state == 0 || state == 1)(state == 1)
              case ("children-display", "s") => submenu = m.read() == "submenu"
            }
            m.skip()
            if (visible && (separator || label.nonEmpty)) {
              val kind =
                if (separator) MenuKind.Separator
                else if (submenu) MenuKind.Submenu
                else if (toggle == "radio") MenuKind.Radio
                else if (toggle == "checkmark" || checked.contains(true)) MenuKind.Checkmark
                else MenuKind.Command
              entries += MenuEntry(id, label, kind, enabled, checked)
            }
          }
        }
      }
    }
    emit(BusEvent.Menu(item.id, parent, MenuEntry.normalize(entries.result())))
  }

  def menu(item: TrayItem, parent: Int, opening: Boolean): Unit = item.menu match {
    case None => activate(item, "ContextMenu")
    case Some(menuPath) =>
      // Only one menu can be visible. Don't let an older reply overwrite a newer selection.
      pending.filterInPlace((_, request) => request._2.isEmpty)
      if (opening) bus.request(item.service, menuPath, menuApi, "AboutToShow")(_.putInt(parent))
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
      programs.clear()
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
    case 2 if m.sender == dbus && m.hasSignature("u") => programReply(m)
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
    case 3 =>
      pending.remove(m.cookie).foreach { (id, parent) =>
        parent.foreach(n => emit(BusEvent.Menu(id, n, Vector.empty)))
      }
    case 2 =>
      pending.remove(m.cookie).foreach { (id, parent) =>
        items
          .get(id)
          .filter(i =>
            m.sender == i.owner || m.sender == i.service || (!primary && i.owner.isEmpty)
          )
          .foreach { item =>
            parent match {
              case Some(n) => layout(item, n, m)
              case None => update(item.copy(owner = m.sender), m)
            }
          }
      }
    case 4 if m.api == menuApi =>
      items.valuesIterator
        .filter(i => i.menu.contains(m.path) && i.owner == m.sender)
        .foreach(i => emit(BusEvent.MenuChanged(i.id)))
    case 4 if m.api == itemApi || m.api == properties =>
      items.valuesIterator.filter(i => i.path == m.path && i.owner == m.sender).foreach(refresh)
    case _ => ()
  }
}
