package waike.desktop

import cats.effect.IO
import fs2.{Stream, text}
import fs2.io.process.{ProcessBuilder, Redirect}
import scala.concurrent.duration.*
import scala.util.control.NonFatal
import ujson.Value

/** A node ID is valid only while the node is in the PipeWire graph. Defaults are tracked by name
 *  because WirePlumber may publish them before the nodes.
 */
final case class AudioDevice(
    id: Int,
    name: String,
    label: String,
    input: Boolean,
    level: Int,
    muted: Boolean,
)

final case class Audio(
    devices: Vector[AudioDevice] = Vector.empty,
    sink: String = "",
    source: String = "",
) {
  def output: Option[AudioDevice] = devices.find(d => !d.input && d.name == sink)
  def microphone: Option[AudioDevice] = devices.find(d => d.input && d.name == source)
  def select(id: Int): Audio = devices.find(_.id == id).fold(this) { device =>
    if (device.input) copy(source = device.name) else copy(sink = device.name)
  }

  def adjust(target: Option[AudioDevice])(f: AudioDevice => AudioDevice): Audio =
    target.fold(this)(o => copy(devices = devices.map(d => if (o.id == d.id) f(d) else d)))
}

private[waike] object PipeWire {
  private def field(v: Value, name: String) = v.objOpt.flatMap(_.get(name)).getOrElse(ujson.Null)
  private def string(v: Value, name: String) = field(v, name).strOpt.getOrElse("")

  private def device(id: Int, info: Value, previous: Option[AudioDevice]): Option[AudioDevice] = {
    val props = field(info, "props")
    val name = string(props, "node.name")
    val kind = string(props, "media.class").split('/').take(2).mkString("/")
    if (kind != "Audio/Source" && kind != "Audio/Sink") None
    else {
      val label = List("node.description", "node.nick", "node.name").iterator
        .map(string(props, _))
        .find(_.nonEmpty)
        .getOrElse(name)
      val params =
        field(field(info, "params"), "Props").arrOpt.flatMap(_.headOption).getOrElse(ujson.Null)
      val volumes = field(params, "channelVolumes").arrOpt.iterator.flatten.flatMap(_.numOpt)
      // WirePlumber's UI volume is cubic, SPA channel gain is linear.
      val gain = volumes.maxOption.orElse(field(params, "volume").numOpt)
      val level = gain
        .filter(_.isFinite)
        .map(g => (100 * math.cbrt(g.max(0))).round.toInt)
        .orElse(previous.map(_.level))
        .getOrElse(0)
      val muted = field(params, "mute").boolOpt.orElse(previous.map(_.muted)).getOrElse(false)
      Some(AudioDevice(id, name, label, kind == "Audio/Source", level, muted))
    }
  }

  private[desktop] def update(audio: Audio, batch: Value): Audio =
    batch.arr.foldLeft(audio) { (current, event) =>
      val id = field(event, "id").numOpt.fold(-1)(_.toInt)
      val info = field(event, "info")
      string(event, "type") match {
        case "PipeWire:Interface:Node" =>
          val index = current.devices.indexWhere(_.id == id)
          val found = device(id, info, current.devices.lift(index))
          found match {
            case Some(d) if index < 0 => current.copy(devices = current.devices :+ d)
            case Some(d) => current.copy(devices = current.devices.updated(index, d))
            case None => current
          }
        case "PipeWire:Interface:Metadata"
            if string(field(event, "props"), "metadata.name") == "default" =>
          field(event, "metadata").arrOpt.iterator.flatten.foldLeft(current) { (state, entry) =>
            val name = string(field(entry, "value"), "name")
            string(entry, "key") match {
              case "default.audio.sink" => state.copy(sink = name)
              case "default.audio.source" => state.copy(source = name)
              case _ => state
            }
          }
        case "" if info == ujson.Null && current.devices.exists(_.id == id) =>
          current.copy(devices = current.devices.filterNot(_.id == id))
        case _ => current
      }
    }

  /** pw-dump --monitor streams an initial array followed by deltas. Only the outer array's
   *  closing bracket is unindented.
   */
  private[desktop] def decode(lines: Stream[IO, String]): Stream[IO, Audio] =
    lines
      .split(_ == "]")
      .filter(_.nonEmpty)
      .scan(Audio()) { (state, chunk) =>
        val frame = chunk.iterator.mkString("\n")
        if (
          !frame.contains("Interface:Node") && !frame.contains("Interface:Metadata") &&
          !frame.contains("\"info\": null")
        ) state
        else
          try update(state, ujson.read(frame + "\n]"))
          catch { case NonFatal(_) => state }
      }
      .drop(1)
      .changesBy(identity)(using cats.Eq.fromUniversalEquals)

  def events: Stream[IO, Audio] = {
    val monitor =
      ProcessBuilder("pw-dump", List("--monitor", "--no-colors")).withStderr(Redirect.Discard)
    val data = Stream.resource(monitor.spawn[IO]).flatMap { process =>
      decode(process.stdout.through(text.utf8.decode).through(text.lines))
    }
    (data.handleErrorWith(_ => Stream.empty) ++ Stream.emit(Audio()) ++ Stream.sleep_[IO](
      5.seconds
    )).repeat
      .changesBy(identity)(using cats.Eq.fromUniversalEquals)
  }
}
