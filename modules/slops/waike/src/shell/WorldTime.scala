package waike.shell

import java.nio.file.{Files, Path}
import java.util.Locale
import scala.scalanative.unsafe.*
import scala.util.Try
import waike.bindings.Gio
import waike.desktop.LocalClock

private[waike] object WorldTime {
  private val common = Map(
    "Asia/Shanghai" -> "上海",
    "Asia/Hong_Kong" -> "香港",
    "Asia/Taipei" -> "台北",
    "Asia/Tokyo" -> "东京",
    "Asia/Seoul" -> "首尔",
    "Asia/Singapore" -> "新加坡",
    "Asia/Bangkok" -> "曼谷",
    "Asia/Kolkata" -> "加尔各答",
    "Asia/Dubai" -> "迪拜",
    "Europe/London" -> "伦敦",
    "Europe/Paris" -> "巴黎",
    "Europe/Berlin" -> "柏林",
    "Europe/Moscow" -> "莫斯科",
    "Europe/Amsterdam" -> "阿姆斯特丹",
    "America/New_York" -> "纽约",
    "America/Toronto" -> "多伦多",
    "America/Los_Angeles" -> "洛杉矶",
    "America/Chicago" -> "芝加哥",
    "America/Vancouver" -> "温哥华",
    "Australia/Sydney" -> "悉尼",
    "Pacific/Auckland" -> "奥克兰",
    "Africa/Cairo" -> "开罗",
  )
  private def title(zone: String) = zone.substring(zone.lastIndexOf('/') + 1).replace('_', ' ')
  def city(zone: String, words: Labels): String =
    words(title(zone), common.getOrElse(zone, title(zone)))
  private val aliases =
    Map("Asia/Shanghai" -> "北京 Beijing", "America/Los_Angeles" -> "旧金山 San Francisco")

  lazy val zones: Vector[String] = {
    val roots = sys.env.get("TZDIR").toList ++ List("/usr/share/zoneinfo", "/etc/zoneinfo")
    val all = roots.iterator
      .flatMap { root =>
        Try(Files.readString(Path.of(root, "zone.tab"))).toOption
      }
      .nextOption()
      .toVector
      .flatMap(
        _.linesIterator
          .filterNot(_.startsWith("#"))
          .flatMap(_.split("\t").lift(2))
      )
    (Vector("UTC") ++ common.keys.toVector ++ all).distinct.sorted
  }
  def results(search: String, added: Vector[String]): Vector[String] = {
    val needle = search.trim.toLowerCase(Locale.ROOT)
    zones
      .filter { id =>
        !added.contains(id) && (needle.isEmpty ||
          List(id, title(id), common.getOrElse(id, ""), aliases.getOrElse(id, ""))
            .exists(_.toLowerCase(Locale.ROOT).contains(needle)))
      }
      .sortBy(id => if (common.contains(id) || id == "UTC") 0 else 1)
  }

  // Look up the interval at the requested instant, without changing the process-wide TZ.
  def offset(id: String, epochMinute: Long): Option[Int] = Zone {
    val zone = Gio.g_time_zone_new_identifier(toCString(id))
    if (zone == null) None
    else
      try {
        val index = Gio.g_time_zone_find_interval(zone, 2, epochMinute * 60)
        Option.when(index >= 0)(Gio.g_time_zone_get_offset(zone, index) / 60)
      } finally Gio.g_time_zone_unref(zone)
  }

  final case class Reading(time: String, detail: String, tooltip: String)

  def describe(id: String, now: LocalClock, words: Labels): Reading =
    offset(id, now.epochMinute) match {
      case None => Reading("—", words("Time zone unavailable", "时区不可用"), id)
      case Some(offset) =>
        val minute = now.epochMinute + offset
        val local = Math.floorMod(minute, 1440L).toInt
        val date = words.relativeDay(Math.floorDiv(minute, 1440L), now)
        val difference = minute - now.localMinute
        val span = words.hoursMinutes(difference.abs)
        val relative =
          if (difference == 0) words("Same time", "与本地相同")
          else if (difference > 0) words(s"$span ahead", s"快 $span")
          else words(s"$span behind", s"慢 $span")
        val sign = if (offset < 0) "−" else "+"
        val zone =
          if (offset == 0) "UTC" else f"UTC$sign%s${offset.abs / 60}%02d:${offset.abs % 60}%02d"
        Reading(
          f"${local / 60}%02d:${local % 60}%02d",
          date + "  ·  " + relative,
          id + "  ·  " + zone,
        )
    }
}
