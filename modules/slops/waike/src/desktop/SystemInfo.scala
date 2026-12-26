package waike.desktop

import cats.effect.IO
import cats.syntax.all.*
import fs2.io.process.{ProcessBuilder, Redirect}
import fs2.text
import java.nio.file.{Path, Paths}
import java.time.LocalDate
import scala.concurrent.duration.*
import scala.io.Source
import scala.scalanative.posix.{time, timeOps}
import scala.scalanative.unsafe.*
import scala.util.Using
import waike.config.Services
import waike.desktop.bus.NetworkManager

final case class LocalClock(date: LocalDate, hour: Int, minute: Int) {
  def hours = f"$hour%02d"
  def minutes = f"$minute%02d"
  def clock = s"$hours:$minutes"
  def weekday = LocalClock.days(date.getDayOfWeek.getValue - 1)
  def month = LocalClock.months(date.getMonthValue - 1)
  def shortDate = s"${weekday.take(3)}, ${month.take(3)} ${date.getDayOfMonth}"
}
object LocalClock {
  val days = Vector("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
  val months = Vector(
    "January",
    "February",
    "March",
    "April",
    "May",
    "June",
    "July",
    "August",
    "September",
    "October",
    "November",
    "December",
  )
  def read: IO[LocalClock] = IO {
    import timeOps.*
    val now = stackalloc[time.time_t]()
    val local = stackalloc[time.tm]()
    time.time(now)
    require(time.localtime_r(now, local) != null, "cannot read local time")
    LocalClock(
      LocalDate.of(local.tm_year + 1900, local.tm_mon + 1, local.tm_mday),
      local.tm_hour,
      local.tm_min,
    )
  }
}

final case class Battery(level: Int, status: String) {
  def charging: Boolean = status == "Charging" || status == "Full"
}
final case class Machine(
    cpu: Int = 0,
    memory: Int = 0,
    memoryGiB: Float = 0,
    uptime: Long = 0,
    battery: Option[Battery] = None,
    light: Option[Int] = None,
)
final case class SystemInfo(
    machine: Machine = Machine(),
    audio: Audio = Audio(),
    network: Option[NetworkInfo] = None,
    track: Option[Track] = None,
) {
  def enabled(options: Services): SystemInfo = copy(
    machine = if (options.brightness) machine else machine.copy(light = None),
    audio = if (options.audio) audio else Audio(),
    network = network.filter(_ => options.network),
    track = track.filter(_ => options.media),
  )

  def sound: Option[AudioDevice] = audio.output
  def microphone: Option[AudioDevice] = audio.microphone

  def preview(control: Control): SystemInfo = control match {
    case Control.Volume(v) => copy(audio = audio.adjust(sound)(_.copy(level = v.max(0).min(100))))
    case Control.MicVolume(v) =>
      copy(audio = audio.adjust(microphone)(_.copy(level = v.max(0).min(100))))
    case Control.Brightness(v) => copy(machine = machine.copy(light = Some(v.max(1).min(100))))
    case Control.Mute => copy(audio = audio.adjust(sound)(a => a.copy(muted = !a.muted)))
    case Control.MuteMic => copy(audio = audio.adjust(microphone)(a => a.copy(muted = !a.muted)))
    case Control.DefaultDevice(id) => copy(audio = audio.select(id))
    case Control.Wifi(value) =>
      copy(network =
        network.map(n =>
          if (!value && n.wifi) n.copy(radio = false, wifi = false, name = "", details = None)
          else n.copy(radio = value, details = None)
        )
      )
  }
}

enum Control {
  case Volume(percent: Int)
  case MicVolume(percent: Int)
  case Brightness(percent: Int)
  case Mute, MuteMic
  case Wifi(enabled: Boolean)

  case DefaultDevice(id: Int)
}

object SystemInfo {
  private val sink = "@DEFAULT_AUDIO_SINK@"
  private val source = "@DEFAULT_AUDIO_SOURCE@"

  private def run(argv: List[String]): IO[String] =
    ProcessBuilder(argv.head, argv.tail)
      .withExtraEnv(Map("LC_ALL" -> "C"))
      .withStderr(Redirect.Discard)
      .spawn[IO]
      .use { process =>
        val output = process.stdout.through(text.utf8.decode).compile.string
        (output, process.exitValue).parTupled.flatMap { (s, code) =>
          if (code == 0) IO.pure(s.stripLineEnd)
          else IO.raiseError(new java.io.IOException(s"${argv.head} exited with $code"))
        }
      }
      .timeout(3.seconds)

  def execute(action: Control): IO[Unit] = action match {
    case Control.Volume(p) => run(List("wpctl", "set-volume", sink, s"${p.max(0).min(100)}%")).void
    case Control.MicVolume(p) =>
      run(List("wpctl", "set-volume", source, s"${p.max(0).min(100)}%")).void
    case Control.Mute => run(List("wpctl", "set-mute", sink, "toggle")).void
    case Control.MuteMic => run(List("wpctl", "set-mute", source, "toggle")).void
    case Control.DefaultDevice(id) => run(List("wpctl", "set-default", id.toString)).void
    case Control.Brightness(p) =>
      IO.blocking(backlight).flatMap {
        case Some((name, _)) =>
          run(List("brightnessctl", "-q", "-d", name, "set", s"${p.max(1).min(100)}%")).void
        case None => IO.raiseError(new IllegalStateException("No backlight available"))
      }
    case Control.Wifi(enabled) => NetworkManager.radio(enabled)
  }

  private def read(path: Path): Option[String] =
    Using(Source.fromFile(path.toFile))(_.mkString.trim).toOption
  private def devices(kind: String): List[Path] =
    Option(Paths.get("/sys/class", kind).toFile.listFiles()).toList.flatten.map(_.toPath)

  /** Only weight batteries by full capacity when all packs report the same unit. */
  private[desktop] def systemBattery(supplies: List[String => Option[String]]): Option[Battery] = {
    val packs = supplies.flatMap { get =>
      for {
        kind <- get("type") if kind == "Battery"
        if !get("scope").contains("Device") && !get("present").contains("0")
        level <- get("capacity").flatMap(_.toIntOption) if level >= 0 && level <= 100
        status <- get("status")
      } yield Battery(level, status) -> get("energy_full").flatMap(_.toLongOption).filter(_ > 0)
    }
    packs match {
      case Nil => None
      case (pack, _) :: Nil => Some(pack)
      case _ =>
        val weighted = packs.forall(_._2.isDefined)
        val values = packs.map { (pack, energy) =>
          val weight = if (weighted) energy.getOrElse(1L).toDouble else 1.0
          (pack.level * weight, weight)
        }
        val percent = (values.map(_._1).sum / values.map(_._2).sum).round.toInt
        val statuses = packs.map(_._1.status)
        val status =
          if (statuses.contains("Discharging")) "Discharging"
          else if (statuses.contains("Charging")) "Charging"
          else if (statuses.forall(_ == "Full")) "Full"
          else "Not charging"
        Some(Battery(percent, status))
    }
  }

  private def power: Option[Battery] =
    systemBattery(devices("power_supply").map(dir => key => read(dir.resolve(key))))

  def brightness: IO[Option[Int]] = IO.blocking(backlight.map(_._2))

  private def backlight: Option[(String, Int)] =
    devices("backlight")
      .sortBy(_.toString)
      .iterator
      .flatMap { dir =>
        for {
          max <- read(dir.resolve("max_brightness")).flatMap(_.toLongOption) if max > 0
          level <- read(dir.resolve("brightness")).flatMap(_.toLongOption)
        } yield dir.getFileName.toString -> (level * 100f / max).round
      }
      .nextOption()

  private[desktop] final case class Times(total: Long, idle: Long) {
    def percent(prev: Times): Int = {
      val delta = total - prev.total
      if (delta <= 0) 0 else (100f * (delta - idle + prev.idle) / delta).round.min(100).max(0)
    }
  }

  private[desktop] def times(line: String): Times = {
    val counts = line.trim.split("\\s+").drop(1).take(8).map(_.toLong)
    Times(counts.sum, counts.slice(3, 5).sum)
  }

  /** Serial use by the monitoring stream. Counters are relative to its last sample. */
  final class Sampler(options: Services) {
    private var previous = Option.empty[Times]

    def machine: IO[Machine] = IO.blocking {
      val counters =
        Using.resource(Source.fromFile("/proc/stat"))(src => times(src.getLines().next()))
      val cpu = previous.fold(0)(counters.percent)
      previous = Some(counters)
      val memory = Using.resource(Source.fromFile("/proc/meminfo")) { src =>
        src
          .getLines()
          .take(4)
          .flatMap { line =>
            val fields = line.split("\\s+")
            fields.lift(1).flatMap(_.toLongOption).map(fields.head -> _)
          }
          .toMap
      }
      val total = memory.getOrElse("MemTotal:", 1L).max(1L)
      val used = total - memory.getOrElse("MemAvailable:", total)
      val uptime =
        read(Paths.get("/proc/uptime")).flatMap(_.takeWhile(_ != '.').toLongOption).getOrElse(0L)
      Machine(
        cpu,
        (used * 100f / total).round,
        used / 1048576f,
        uptime,
        power,
        if (options.brightness) backlight.map(_._2) else None,
      )
    }
  }
}
