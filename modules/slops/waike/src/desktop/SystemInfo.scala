package waike.desktop

import cats.effect.IO
import fs2.io.process.{ProcessBuilder, Redirect}
import java.nio.file.{Path, Paths}
import java.time.LocalDate
import scala.concurrent.duration.*
import scala.io.Source
import scala.scalanative.posix.{time, timeOps}
import scala.scalanative.unsafe.*
import scala.util.Using
import waike.config.Services
import waike.desktop.bus.NetworkManager

final case class LocalClock(
    date: LocalDate,
    hour: Int,
    minute: Int,
    epochMinute: Long = 0,
    minuteStartNanos: Long = 0,
) {
  def minuteOfDay: Int = hour * 60 + minute
  lazy val localMinute: Long = date.toEpochDay * 1440 + minuteOfDay
  // Keep the countdown monotonic. Only project its deadline into local time for display.
  def atDeadline(nanos: Long): LocalClock = {
    val minutes = Math.floorDiv(nanos - minuteStartNanos, 60000000000L)
    LocalClock.at(epochMinute + minutes, minuteStartNanos + minutes * 60000000000L)
  }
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
    val millis = System.currentTimeMillis()
    at(millis / 60000, System.nanoTime() - millis % 60000 * 1000000L)
  }
  private def at(epochMinute: Long, minuteStartNanos: Long): LocalClock = {
    import timeOps.*
    val now = stackalloc[time.time_t]()
    val local = stackalloc[time.tm]()
    !now = (epochMinute * 60).toSize
    require(time.localtime_r(now, local) != null, "cannot read local time")
    LocalClock(
      LocalDate.of(local.tm_year + 1900, local.tm_mon + 1, local.tm_mday),
      local.tm_hour,
      local.tm_min,
      epochMinute,
      minuteStartNanos,
    )
  }
}

final case class Battery(level: Int, status: String) {
  def charging: Boolean = status == "Charging" || status == "Full"
}

/** All capacities use the KiB units reported by /proc/meminfo. */
final case class Memory(total: Long, available: Long, swapTotal: Long, swapFree: Long) {
  def used: Long = total - available
  def swapUsed: Long = swapTotal - swapFree
  val percent: Option[Int] = Option.when(total > 0)((used * 100f / total).round)
}

final case class Machine(
    cpu: Option[Int] = None,
    memory: Memory = Memory(0, 0, 0, 0),
    uptime: Long = 0,
    battery: Option[Battery] = None,
    light: Option[Int] = None,
    cores: Vector[Option[Int]] = Vector.empty,
)
object Machine {
  val historyLimit = 60
}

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

  private def run(argv: List[String], env: Map[String, String] = Map.empty): IO[Unit] =
    ProcessBuilder(argv.head, argv.tail)
      .withExtraEnv(env.updated("LC_ALL", "C"))
      .withStdout(Redirect.Discard)
      .withStderr(Redirect.Discard)
      .spawn[IO]
      .use(_.exitValue)
      .flatMap(code =>
        IO.raiseWhen(code != 0)(new java.io.IOException(s"${argv.head} exited with $code"))
      )
      .timeout(3.seconds)

  private def wpctl(args: String*): IO[Unit] = run("wpctl" :: args.toList, PipeWire.clientEnv)

  def execute(action: Control): IO[Unit] = action match {
    case Control.Volume(p) => wpctl("set-volume", sink, s"${p.max(0).min(100)}%")
    case Control.MicVolume(p) =>
      wpctl("set-volume", source, s"${p.max(0).min(100)}%")
    case Control.Mute => wpctl("set-mute", sink, "toggle")
    case Control.MuteMic => wpctl("set-mute", source, "toggle")
    case Control.DefaultDevice(id) => wpctl("set-default", id.toString)
    case Control.Brightness(p) =>
      IO.blocking(backlight).flatMap {
        case Some((name, _)) =>
          run(List("brightnessctl", "-q", "-d", name, "set", s"${p.max(1).min(100)}%"))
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
    def percent(prev: Times): Option[Int] = {
      val delta = total - prev.total
      Option.when(delta > 0)((100f * (delta - idle + prev.idle) / delta).round.min(100).max(0))
    }
  }

  private[desktop] def times(line: String): Times = {
    val counts = line.trim.split("\\s+").drop(1).take(8).map(_.toLong)
    Times(counts.sum, counts.slice(3, 5).sum)
  }

  private[desktop] final case class CpuTimes(total: Times, cores: Map[Int, Times]) {
    def loads(previous: Option[CpuTimes]): Vector[Option[Int]] =
      cores.keysIterator.toVector.sorted.map { id =>
        previous.flatMap(_.cores.get(id)).flatMap(cores(id).percent)
      }
  }

  private[desktop] def cpuTimes(lines: Iterator[String]): CpuTimes = {
    val total = times(lines.next())
    val cores = lines.takeWhile(_.startsWith("cpu")).map { line =>
      line.drop(3).takeWhile(_.isDigit).toInt -> times(line)
    }
    CpuTimes(total, cores.toMap)
  }

  private[desktop] def memory(lines: Iterator[String]): Memory = {
    val fields = lines.flatMap { line =>
      val key = line.takeWhile(_ != ':')
      key match {
        case "MemTotal" | "MemAvailable" | "SwapTotal" | "SwapFree" =>
          line.drop(key.length + 1).trim.takeWhile(_.isDigit).toLongOption.map(key -> _)
        case _ => None
      }
    }.toMap
    val total = fields.getOrElse("MemTotal", 0L)
    val swap = fields.getOrElse("SwapTotal", 0L)
    Memory(
      total,
      fields.getOrElse("MemAvailable", total).min(total),
      swap,
      fields.getOrElse("SwapFree", swap).min(swap),
    )
  }

  /** Serial use by the monitoring stream. Counters are relative to its last sample. */
  final class Sampler(options: Services) {
    private var previous = Option.empty[CpuTimes]

    def machine: IO[Machine] = IO.blocking {
      val counters =
        Using.resource(Source.fromFile("/proc/stat"))(src => cpuTimes(src.getLines()))
      val ram = Using.resource(Source.fromFile("/proc/meminfo"))(src => memory(src.getLines()))
      val uptime =
        read(Paths.get("/proc/uptime")).flatMap(_.takeWhile(_ != '.').toLongOption).getOrElse(0L)
      val result = Machine(
        previous.flatMap(p => counters.total.percent(p.total)),
        ram,
        uptime,
        power,
        if (options.brightness) backlight.map(_._2) else None,
        counters.loads(previous),
      )
      previous = Some(counters)
      result
    }
  }
}
