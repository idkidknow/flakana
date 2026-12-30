package misete

import ujson.{Arr, Obj}

class ToolsSuite extends munit.FunSuite {
  private val yt = "abc12345678"
  private val bv = "BV1xx411c7mD"

  test("only canonical URLs are constructed, preserving page numbers") {
    assertEquals(
      Tools.parse("metadata", Obj("video_id" -> yt))._1.url,
      s"https://www.youtube.com/watch?v=$yt",
    )
    assertEquals(
      Tools.parse("metadata", Obj("video_id" -> bv))._1.url,
      s"https://www.bilibili.com/video/$bv?p=1",
    )
    assertEquals(Tools.parse("metadata", Obj("video_id" -> bv, "page" -> 5))._1.page, Some(5))
  }

  test("normalize av numbers before matching 11-character YouTube IDs") {
    def parse(id: String) = Tools.parse("metadata", Obj("video_id" -> id))._1
    List(
      "av2" -> bv,
      "av000170001" -> "BV17x411w7KC",
      "av455017605" -> "BV1Q541167Qg",
      "av111298867365120" -> "BV1L9Uoa9EUx",
      "av2251799813685247" -> "BV1aPPTfmvQq",
    ).foreach { (id, expected) =>
      assertEquals(parse(id), Video(expected, Some(1)))
    }
    assertEquals(parse("avabcdefghi"), Video("avabcdefghi", None))
    List("av", "av-1", "av1x", "av2251799813685248", "av" + "9" * 40).foreach { id =>
      intercept[Failure](parse(id))
    }
  }

  test("all tools accept av IDs and apply the same page rules as BV IDs") {
    val args = Map(
      "metadata" -> Obj(),
      "subtitles" -> Obj("language" -> "en"),
      "frames" -> Obj("timestamps" -> Arr(0)),
      "clip" -> Obj("start" -> 0, "end" -> 1),
    )
    Tools.list.arr.foreach { tool =>
      val name = tool("name").str
      val pattern = tool("inputSchema")("properties")("video_id")("pattern").str
      assert("av170001".matches(pattern))
      val fields = args(name)
      fields("video_id") = "av170001"
      fields("page") = 3
      assertEquals(Tools.parse(name, fields)._1, Video("BV17x411w7KC", Some(3)))
      fields("page") = 0
      intercept[Failure](Tools.parse(name, fields))
    }
  }

  test("reject URLs, extra arguments, ambiguous page and language patterns") {
    List(
      Obj("video_id" -> "https://localhost/"),
      Obj("video_id" -> "a&b12345678"),
      Obj("video_id" -> yt, "page" -> 1),
      Obj("video_id" -> bv, "page" -> 0),
      Obj("video_id" -> bv, "page" -> 1.5),
      Obj("video_id" -> bv, "language" -> ".*"),
      Obj("video_id" -> bv, "language" -> "../en"),
      Obj("video_id" -> yt, "cookies" -> "cookies.txt"),
      Obj("video_id" -> yt, "output" -> "/tmp/video"),
    ).foreach(args => intercept[Failure](Tools.parse("subtitles", args)))
  }

  test("bound frame count and clip length, accept fractional seconds") {
    def frames(times: Arr) = Tools.parse("frames", Obj("video_id" -> yt, "timestamps" -> times))
    def clip(a: Double, b: Double) =
      Tools.parse("clip", Obj("video_id" -> bv, "start" -> a, "end" -> b))
    List(Arr(), Arr(-1), Arr(1, 2, 3, 4, 5, 6, 7), Arr("1"), Arr(30000)).foreach { a =>
      intercept[Failure](frames(a))
    }
    intercept[Failure](clip(2, 2))
    intercept[Failure](clip(1, 182))
    assertEquals(clip(0.25, 2.5)._2, Action.Clip(0.25, 2.5))
    assertEquals(frames(Arr(0, 1.5))._2, Action.Frames(Vector(0d, 1.5)))
  }

  private def info = Obj(
    "_type" -> "video",
    "duration" -> 100,
    "title" -> "demo",
    "url" -> "secret",
    "http_headers" -> Obj("Cookie" -> "secret"),
    "subtitles" -> Obj("danmaku" -> Arr(), "zh-Hans" -> Arr(), "../path" -> Arr()),
    "automatic_captions" -> Obj("en" -> Arr(), "ja-orig" -> Arr()),
  )
  private def parse(json: Obj) = Media.parse(Video(bv, Some(1)), json)

  test("metadata is allowlisted and only valid caption codes can be selected") {
    val media = parse(info)
    assert(!media.metadata.toString.contains("secret"))
    assertEquals(media.manual, Vector("zh-Hans"))
    assertEquals(media.track(None), "zh-Hans")
    assertEquals(media.track(Some("en")), "en")
    assertEquals(media.copy(manual = Vector.empty).track(None), "ja-orig")
    intercept[Failure](media.track(Some("danmaku")))
    intercept[Failure](media.validate(Action.Frames(Vector(100d))))
    intercept[Failure](media.validate(Action.Clip(90, 101)))
  }

  test("reject live, scheduled, playlist, unknown and excessive duration") {
    List(
      Obj("_type" -> "playlist"),
      Obj("entries" -> Arr()),
      Obj("is_live" -> true),
      Obj("live_status" -> "is_upcoming"),
      Obj("duration" -> ujson.Null),
      Obj("duration" -> 21601),
    ).foreach { changes =>
      intercept[Failure](parse(Obj.from(info.obj ++ changes.obj)))
    }
  }

  test("SRT handles multiline cues, CRLF and pagination without skipping a cue") {
    val srt =
      (1 to 202).map(i => s"$i\r\n00:00:01,125 --> 00:00:03,500\r\n$i\r\n字幕\r\n").mkString("\r\n")
    val first = Captions.page(srt, "zh", 0)
    assertEquals(first("captions")(0), Obj("start" -> 1.125, "end" -> 3.5, "text" -> "1\n字幕"))
    val last = Captions.page(srt, "zh", first("next_offset").num.toInt)
    assertEquals(last("captions")(0)("text").str, "201\n字幕")
    assertEquals(last("next_offset"), ujson.Null)
    intercept[Failure](Captions.page(srt, "zh", 202))
  }
}
