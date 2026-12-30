package misete

import ujson.{Arr, Obj, Value}

final case class Failure(message: String) extends RuntimeException(message)

final case class Video(id: String, page: Option[Int]) {
  def platform: String = if (page.isDefined) "bilibili" else "youtube"
  def url: String = page match {
    case None => s"https://www.youtube.com/watch?v=$id"
    case Some(p) => s"https://www.bilibili.com/video/$id?p=$p"
  }
}

enum Action {
  case Metadata
  case Subtitles(language: Option[String], offset: Int)
  case Frames(times: Vector[Double])
  case Clip(start: Double, end: Double)
}

object Tools {
  val maxDuration = 6 * 3600
  val maxClip = 180
  val maxFrames = 6
  private val youtube = "[A-Za-z0-9_-]{11}"
  private val bilibili = "BV[A-Za-z0-9]{10}"
  private val av = "av[0-9]+"
  private val language = "[A-Za-z0-9][A-Za-z0-9_-]{0,31}"

  // Bilibili stores a 51-bit aid in the nine base-58 digits following BV1.
  // https://github.com/A-Archives-and-Forks/bilibili-API-collect-/blob/main/docs/misc/bvid_desc.md
  private val aidLimit = 1L << 51
  private val bvAlphabet = "FcwAPNKTMug3GV5Lj7EJnHpWsx4tb8haYeviqBz6rkCy12mUSDQX9RdoZf"
  private val bvPositions = Array(8, 7, 0, 5, 1, 3, 2, 4, 6) // Least significant digit first.

  private def avToBv(id: String): String = {
    val aid = id
      .substring(2)
      .toLongOption
      .filter(_ < aidLimit)
      .getOrElse(throw Failure("Bilibili av number exceeds the 51-bit range."))
    var value = (aid | aidLimit) ^ 23442827791579L
    val digits = new Array[Char](bvPositions.length)
    bvPositions.foreach { position =>
      digits(position) = bvAlphabet((value % 58).toInt)
      value /= 58
    }
    "BV1" + new String(digits)
  }

  def validLanguage(s: String): Boolean = s != "danmaku" && s.matches(language)

  private val common = Obj(
    "video_id" -> Obj(
      "type" -> "string",
      "pattern" -> s"^($av|$bilibili|$youtube)$$",
      "description" -> "YouTube ID (11 characters) or Bilibili BV or av number (e.g. av170001). No URLs.",
    ),
    "page" -> Obj(
      "type" -> "integer",
      "minimum" -> 1,
      "maximum" -> 1000,
      "description" -> "Bilibili part, starting at 1. Omit for YouTube.",
    ),
  )
  private val seconds = Obj("type" -> "number", "minimum" -> 0, "maximum" -> maxDuration)

  private def tool(name: String, description: String, fields: Obj, required: String*): Obj = {
    val properties = Obj.from(common.obj ++ fields.obj)
    Obj(
      "name" -> name,
      "description" -> description,
      "inputSchema" -> Obj(
        "type" -> "object",
        "properties" -> properties,
        "required" -> Arr.from(("video_id" +: required).map(ujson.Str(_))),
        "additionalProperties" -> false,
      ),
      "annotations" -> Obj("readOnlyHint" -> (name != "clip"), "openWorldHint" -> true),
    )
  }

  val list = Arr(
    tool(
      "metadata",
      "Get title, duration in seconds, uploader and available subtitle languages.",
      Obj(),
    ),
    tool(
      "subtitles",
      "Read timestamped subtitles in seconds. Prefer manual tracks. Pass next_offset as offset to continue.",
      Obj(
        "language" -> Obj(
          "type" -> "string",
          "pattern" -> s"^$language$$",
          "description" -> "Exact track code from metadata. Omit to auto-select.",
        ),
        "offset" -> Obj("type" -> "integer", "minimum" -> 0, "maximum" -> 1000000),
      ),
    ),
    tool(
      "frames",
      s"Return 1 to $maxFrames JPEG frames in timestamp order as supplied. Timestamps are seconds.",
      Obj(
        "timestamps" -> Obj(
          "type" -> "array",
          "minItems" -> 1,
          "maxItems" -> maxFrames,
          "items" -> seconds,
        )
      ),
      "timestamps",
    ),
    tool(
      "clip",
      s"Upload an MP4 excerpt (at most $maxClip seconds) to private R2. Returns a temporary signed GET URL. Use only when sharing this video is authorized.",
      Obj("start" -> seconds, "end" -> seconds),
      "start",
      "end",
    ),
  )

  def parse(name: String, args: Value): (Video, Action) = {
    val schema =
      list.arr.find(_("name").str == name).getOrElse(throw Failure("Unknown tool."))("inputSchema")
    val fields = args.objOpt.getOrElse(throw Failure("Expected an arguments object."))
    if (fields.keys.exists(!schema("properties").obj.contains(_)))
      throw Failure("Unexpected tool argument.")
    def string(key: String): String = fields
      .get(key)
      .flatMap(_.strOpt)
      .getOrElse(throw Failure(s"Expected a string for $key."))
    def integer(key: String, min: Int, max: Int): Int =
      fields(key).numOpt
        .filter(x => x.isValidInt && x >= min && x <= max)
        .getOrElse(throw Failure(s"Expected $key between $min and $max."))
        .toInt
    def time(value: Value): Double = value.numOpt
      .filter(t => t >= 0 && t <= maxDuration)
      .getOrElse(throw Failure(s"Expected seconds between 0 and $maxDuration."))

    val rawId = string("video_id")
    // An av number with nine digits also matches the YouTube ID pattern.
    val id = if (rawId.matches(av)) avToBv(rawId) else rawId
    val page =
      if (id.matches(bilibili)) Some(if (fields.contains("page")) integer("page", 1, 1000) else 1)
      else if (id.matches(youtube) && !fields.contains("page")) None
      else
        throw Failure(
          "Use a YouTube ID without page, or a Bilibili BV or av number with optional page."
        )
    val action = name match {
      case "metadata" => Action.Metadata
      case "subtitles" =>
        val lang = fields.get("language").map(_ => string("language"))
        if (!lang.forall(validLanguage)) throw Failure("Invalid subtitle language.")
        Action.Subtitles(lang, if (fields.contains("offset")) integer("offset", 0, 1000000) else 0)
      case "frames" =>
        val stamps = fields
          .get("timestamps")
          .flatMap(_.arrOpt)
          .filter(a => a.nonEmpty && a.size <= maxFrames)
          .getOrElse(throw Failure(s"Supply 1 to $maxFrames timestamps."))
        Action.Frames(stamps.iterator.map(time).toVector)
      case "clip" =>
        val start = time(fields.getOrElse("start", ujson.Null))
        val end = time(fields.getOrElse("end", ujson.Null))
        if (end <= start || end - start > maxClip)
          throw Failure(s"The end must follow the start by at most $maxClip seconds.")
        Action.Clip(start, end)
    }
    (Video(id, page), action)
  }
}
