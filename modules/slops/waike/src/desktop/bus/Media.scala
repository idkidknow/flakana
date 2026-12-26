package waike.desktop.bus

import scala.collection.mutable
import waike.desktop.{Track, Transport}

private object Media {
  val path = "/org/mpris/MediaPlayer2"
  val api = "org.mpris.MediaPlayer2.Player"
  private val prefix = "org.mpris.MediaPlayer2."
  private val properties = "org.freedesktop.DBus.Properties"
  private val dbus = "org.freedesktop.DBus"
}

private final class Media(bus: Bus, emit: BusEvent => Unit) {
  import Media.*

  private val players = mutable.LinkedHashMap.empty[String, (String, Option[Track])]
  private val pending = mutable.Map.empty[Long, String]
  private val dirty = mutable.Set.empty[String]
  private var listing = 0L
  private var current = Option.empty[Track]
  private var preferred = Option.empty[String]

  def listen(): Unit = {
    bus.subscribe(
      s"type='signal',path='$path',interface='$properties',member='PropertiesChanged',arg0='$api'"
    )
    bus.subscribe(s"type='signal',path='$path',interface='$api',member='Seeked'")
    listing = bus.request(dbus, "/org/freedesktop/DBus", dbus, "ListNames")(_ => ())
  }

  private def query(name: String): Unit =
    if (pending.valuesIterator.contains(name)) dirty += name
    else if (players.contains(name)) {
      val cookie = bus.request(name, path, properties, "GetAll")(_.put(api))
      pending(cookie) = name
    }

  private def available = players.valuesIterator.flatMap(_._2).toVector.sortBy(_.service)

  private def select(): Unit = {
    val tracks = available
    // A PropertiesChanged signal should not steal transport controls from a
    // player the user picked. Drop the preference when that player goes away.
    val pinned = tracks.find(t => preferred.contains(t.service))
    preferred = pinned.map(_.service)
    val previous = tracks.find(t => current.exists(_.service == t.service))
    val selected = pinned
      .orElse(previous.filter(_.playing))
      .orElse(tracks.find(_.playing))
      .orElse(previous)
      .orElse(tracks.headOption)
    val next = selected.map(t => t.copy(playerIndex = tracks.indexOf(t), playerCount = tracks.size))
    if (current != next) {
      current = next
      emit(BusEvent.Playing(next))
    }
  }

  def ownerChanged(name: String, owner: String): Unit = if (name.startsWith(prefix)) {
    dirty -= name
    pending.filterInPlace((_, p) => p != name)
    players.remove(name)
    if (owner.nonEmpty && players.size < 48) {
      players(name) = (owner, None)
      query(name)
    }
    select()
  }

  private def read(name: String, reply: Message): Option[Track] = {
    var title = ""
    var album = ""
    var artist = ""
    var status = ""
    var id = ""
    var art = Option.empty[String]
    var position = 0L
    var length = 0L
    var rate = 1d
    var seek = false
    // Some lightweight players omit properties. Respect explicit refusals
    // and retain basic controls for older peers.
    var control = true
    var play = true
    var pause = true
    var previous = true
    var next = true
    reply.fields {
      case ("CanControl", "b") => control = reply.bool()
      case ("CanPlay", "b") => play = reply.bool()
      case ("CanPause", "b") => pause = reply.bool()
      case ("CanGoPrevious", "b") => previous = reply.bool()
      case ("CanGoNext", "b") => next = reply.bool()
      case ("PlaybackStatus", "s") => status = reply.read()
      case ("CanSeek", "b") => seek = reply.bool()
      case ("Position", "x") => position = reply.long().max(0L)
      case ("Rate", "d") =>
        val value = reply.double()
        if (value.isFinite && value > 0 && value <= 100) rate = value
      case ("Metadata", "a{sv}") =>
        reply.fields {
          case ("xesam:title", "s") => title = reply.read().trim.take(256)
          case ("xesam:album", "s") => album = reply.read().take(128)
          case ("xesam:artist", "as") => artist = reply.strings().mkString(", ").take(160)
          case ("xesam:artist", "s") => artist = reply.read().take(160)
          case ("mpris:trackid", "o") => id = reply.read('o')
          case ("mpris:length", "x") => length = reply.long().max(0L)
          case ("mpris:artUrl", "s") => art = Track.artwork(reply.read())
        }
    }
    val player = name.stripPrefix(prefix).takeWhile(_ != '.')
    Option.when(title.nonEmpty && (status == "Playing" || status == "Paused")) {
      Track(
        title,
        if (artist.nonEmpty) artist else album,
        status == "Playing",
        player,
        art,
        length,
        position,
        System.nanoTime(),
        rate,
        seekable = control && seek && id.nonEmpty,
        service = name,
        id = id,
        canToggle = control && (if (status == "Playing") pause else play),
        canGoBack = control && previous,
        canGoNext = control && next,
      )
    }
  }

  def receive(m: Message): Unit = m.kind match {
    case 2 if m.cookie == listing =>
      listing = 0
      m.strings().filter(_.startsWith(prefix)).take(48).foreach { name =>
        if (!players.contains(name)) {
          players(name) = ("", None)
          query(name)
        }
      }
    case 2 | 3 =>
      pending.remove(m.cookie).foreach { name =>
        players
          .get(name)
          .filter { (owner, _) =>
            m.kind == 2 && (owner.isEmpty || owner == m.sender)
          }
          .foreach { _ =>
            val track = read(name, m)
            players(name) = (m.sender, track)
            select()
          }
        if (dirty.remove(name)) query(name)
      }
    case 4 if m.path == path && (m.api == api || m.api == properties) =>
      players.iterator.filter(_._2._1 == m.sender).foreach((name, _) => query(name))
    case _ => ()
  }

  def send(track: Track, request: Transport): Unit =
    if (
      current.exists(t => t.service == track.service && t.id == track.id && t.supports(request))
    ) {
      val player = track.service
      request match {
        case Transport.CyclePlayer =>
          val tracks = available
          val i = tracks.indexWhere(_.service == player)
          if (i >= 0) preferred = Some(tracks((i + 1) % tracks.size).service)
          select()
        case Transport.AutoPlayer =>
          preferred = None
          select()
        case Transport.Seek(fraction) if track.seekable && track.duration > 0 =>
          val position = (track.duration * fraction.toDouble.max(0).min(1)).toLong
          bus.request(player, path, api, "SetPosition") { m =>
            m.putString(track.id, 'o')
            m.putLong(position)
          }
        case Transport.Seek(_) => ()
        case button => bus.request(player, path, api, button.toString)(_ => ())
      }
      current.foreach(t => query(t.service))
    }
}
