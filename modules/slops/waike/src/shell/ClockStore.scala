package waike.shell

import cats.effect.IO
import java.nio.file.{Files, Path, StandardCopyOption}
import scala.util.Try
import waike.config.PreferenceStore

/** User-created alarms and world clocks are independent of declarative shell preferences. */
private[waike] object ClockStore {
  val maxAlarms = 64
  val maxCities = 32

  def location(config: Path): Path = {
    val prefs = PreferenceStore.location(config)
    prefs.resolveSibling(prefs.getFileName.toString.replace("preferences-", "clocks-"))
  }

  def encode(book: ClockBook): String = ujson.write(
    ujson.Obj(
      "version" -> 1,
      "alarms" -> ujson.Arr.from(book.alarms.map { alarm =>
        ujson.Obj(
          "minute" -> alarm.minute,
          "label" -> alarm.name,
          "weekdays" -> ujson.Arr.from(alarm.weekdays.toList.sorted.map(i => ujson.Num(i))),
          "next" -> alarm.next.fold[ujson.Value](ujson.Null)(n => ujson.Num(n.toDouble)),
        )
      }),
      "zones" -> ujson.Arr.from(book.zones.map(ujson.Str.apply)),
    ),
    indent = 2,
  )

  def decode(text: String): ClockBook = {
    val data = ujson.read(text)
    require(data("version").num == 1, "unknown clock state version")
    val alarms = data("alarms").arr.iterator
      .take(maxAlarms)
      .flatMap { entry =>
        Try {
          val minute = entry("minute").num.toInt
          val label = entry("label").str.take(64)
          val days = entry("weekdays").arr.iterator.map(_.num.toInt).toSet
          val next = entry("next").numOpt.map(_.toLong)
          require(minute >= 0 && minute < 1440 && days.forall(d => d >= 1 && d <= 7))
          require(next.forall(t => t >= 0 && t % 1440 == minute))
          Alarm(minute, label, days, next)
        }.toOption
      }
      .toVector
    val zones = data("zones").arr.iterator
      .flatMap(_.strOpt)
      .filter(WorldTime.zones.contains)
      .toVector
      .distinct
      .take(maxCities)
    ClockBook(alarms, zones)
  }

  def load(path: Path): IO[ClockBook] = IO
    .blocking {
      val file = location(path)
      if (!Files.isRegularFile(file)) ClockBook()
      else {
        require(Files.size(file) < 256 * 1024, "clock state is too large")
        decode(Files.readString(file))
      }
    }
    .handleErrorWith(e =>
      IO(System.err.println(s"waike: cannot load clocks: ${e.getMessage}")).as(ClockBook())
    )

  def save(path: Path, book: ClockBook): IO[Unit] = IO.blocking {
    val file = location(path)
    val dir = Files.createDirectories(file.getParent)
    val tmp = Files.createTempFile(dir, ".clocks-", ".tmp")
    try {
      Files.writeString(tmp, encode(book))
      Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      ()
    } finally Files.deleteIfExists(tmp)
  }
}
