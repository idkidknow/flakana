package misete

import ujson.{Arr, Obj, Value}

final case class Media(
    video: Video,
    duration: Double,
    title: String,
    uploader: String,
    manual: Vector[String],
    automatic: Vector[String],
) {
  def metadata: Obj = Obj(
    "video_id" -> video.id,
    "url" -> video.url,
    "title" -> title,
    "uploader" -> uploader,
    "duration" -> duration,
    "subtitles" -> Arr.from(manual.map(ujson.Str(_))),
    "automatic_captions" -> Arr.from(automatic.map(ujson.Str(_))),
  )

  def track(language: Option[String]): String = {
    val tracks = manual ++ automatic
    language match {
      case Some(code) if tracks.contains(code) => code
      case Some(_) =>
        throw Failure("Subtitle track unavailable. Check metadata for exact language codes.")
      case None =>
        manual.headOption
          .orElse(automatic.find(_.endsWith("-orig")))
          .orElse(automatic.headOption)
          .getOrElse(
            throw Failure("No subtitles available. Check the platform login or request frames.")
          )
    }
  }

  def validate(action: Action): Unit = action match {
    case Action.Frames(times) if times.exists(_ >= duration) =>
      throw Failure("All timestamps must be before the end of the video.")
    case Action.Clip(_, end) if end > duration => throw Failure("Clip exceeds video duration.")
    case _ => ()
  }
}

object Media {
  def parse(video: Video, json: Value): Media = {
    def string(field: String) = json.obj.get(field).flatMap(_.strOpt).getOrElse("")
    def tracks(field: String) = json.obj
      .get(field)
      .flatMap(_.objOpt)
      .toVector
      .flatMap(_.keys)
      .filter(Tools.validLanguage)

    if (
      string("_type") != "video" || json.obj.contains("entries") ||
      json.obj.get("is_live").flatMap(_.boolOpt).contains(true) ||
      !Set("", "not_live", "was_live").contains(string("live_status"))
    )
      throw Failure("Only individual, non-live videos are supported.")

    val duration = json.obj
      .get("duration")
      .flatMap(_.numOpt)
      .filter(t => t > 0 && t <= Tools.maxDuration)
      .getOrElse(throw Failure("Expected a known video duration of at most 6 hours."))
    Media(
      video,
      duration,
      string("title").take(512),
      string("uploader").take(256),
      tracks("subtitles"),
      tracks("automatic_captions"),
    )
  }
}

object Captions {
  private val timing =
    raw"""(\d+):(\d\d):(\d\d)[,.](\d{3})\s+-->\s+(\d+):(\d\d):(\d\d)[,.](\d{3}).*""".r
  private def seconds(h: String, m: String, s: String, ms: String): Double =
    h.toDouble * 3600 + m.toDouble * 60 + s.toDouble + ms.toDouble / 1000

  private def cue(block: String): Option[Obj] = {
    val lines = block.linesIterator.dropWhile(!_.contains("-->"))
    lines
      .nextOption()
      .collect { case timing(h, m, s, ms, eh, em, es, ems) =>
        Obj(
          "start" -> seconds(h, m, s, ms),
          "end" -> seconds(eh, em, es, ems),
          "text" -> lines.mkString("\n").trim.take(2048),
        )
      }
      .filter(_("text").str.nonEmpty)
  }

  def page(srt: String, language: String, offset: Int): Obj = {
    val captions = srt.replace("\r", "").split("\n[ \t]*\n+").iterator.flatMap(cue)
    val items = Arr()
    var chars = 0
    val rest = captions.drop(offset)
    while (rest.hasNext && items.arr.size < 200 && chars < 16000) {
      val item = rest.next()
      chars += item("text").str.length
      items.arr += item
    }
    if (items.arr.isEmpty) throw Failure("No readable captions at this offset.")
    Obj(
      "language" -> language,
      "captions" -> items,
      "next_offset" -> (if (rest.hasNext) ujson.Num(offset + items.arr.size) else ujson.Null),
    )
  }
}
