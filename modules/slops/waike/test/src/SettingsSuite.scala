package waike.config

import munit.FunSuite
import java.nio.file.{Files, Paths}

class SettingsSuite extends FunSuite {
  test("settings reads count bytes, accept the exact limit and reject malformed UTF-8") {
    val file = Files.createTempFile("waike-bounded", ".toml")
    try {
      Files.writeString(file, "应用")
      assertEquals(Settings.readUtf8(file, 6), "应用")
      intercept[IllegalArgumentException](Settings.readUtf8(file, 5))
      Files.write(file, Array(0xe5.toByte, 0xba.toByte))
      intercept[java.nio.charset.CharacterCodingException](Settings.readUtf8(file, 6))
    } finally Files.deleteIfExists(file)
  }

  test("sample is valid and tracks defaults") {
    assertEquals(Settings.parse(Files.readString(Paths.get(sys.env("WAIKE_EXAMPLE")))), Settings())
  }
  test("OSD settings have a master switch and reject invalid values") {
    val off = Settings.parse("[osd]\nenabled = false").services
    assertEquals(off, Services(osd = false))
    assertEquals(off.indicators.gaugeStyle, GaugeStyle.Value)
    val options = Settings
      .parse("""[osd]
      |position = "top"
      |gauge_style = "card"
      |duration_ms = 925
      |width = 220
      |margin = 160
      |microphone = false
      |audio_output = false
      |audio_input = false
      |keyboard_backlight = false
      |touchpad = false
      |do_not_disturb = false
      |keyboard_layout = false
      |input_method = false
      |""".stripMargin)
      .services
      .indicators
    assertEquals(
      options,
      OsdSettings(
        position = OsdPosition.Top,
        gaugeStyle = GaugeStyle.Card,
        durationMs = 925,
        width = 220,
        margin = 160,
        microphone = false,
        audioOutput = false,
        audioInput = false,
        keyboardBacklight = false,
        touchpad = false,
        doNotDisturb = false,
        keyboardLayout = false,
        inputMethod = false,
      ),
    )
    for (
      entry <- List(
        "speaker=0",
        "microphone=1",
        "brightness='yes'",
        "keyboard_layout=2",
        "input_method='true'",
        "output=''",
        "position='left'",
        "gauge_style='dots'",
        "margin=-1",
        "margin=161",
        "width=219",
        "width=481",
        "duration_ms=299",
        "duration_ms=5001",
        "percentage=2",
      )
    ) {
      val error = intercept[IllegalArgumentException](Settings.parse("[osd]\n" + entry))
      assert(error.getMessage.contains("osd." + entry.takeWhile(_ != '=')))
    }
  }
  test("notification mutes and per-rule sounds are independent and validated") {
    val s = Settings
      .parse("""[notifications]
      |muted_apps = ["org.example.Chat.desktop", "ORG.EXAMPLE.CHAT"]
      |rules = [{app="Mail", sound=false}]
      |""".stripMargin)
      .services
    assert(s.muted("org.example.chat"))
    assertEquals(s.mutedApps.size, 1)
    assert(s.notificationSound && !s.notificationRules.head.sound)
    intercept[IllegalArgumentException](Settings.parse("[notifications]\nmuted_apps=[\"*\"]"))
  }
  test("outputs inherit unspecified keys, including module order") {
    val settings = Settings.parse("""[bar]
      |margin=5
      |[bar.modules]
      |start=["workspaces"]
      |center=[]
      |end=[]
      |[outputs.DP-1.bar]
      |side="right"
      |[outputs.eDP-1.bar]
      |enabled=false
      |""".stripMargin)
    assertEquals(settings.display("DP-1"), settings.bar.copy(side = Side.Right))
    assert(!settings.display("eDP-1").enabled)
    assertEquals(settings.display("DP-2"), settings.bar)
  }
  test("legacy dock settings and locks retire without discarding other preferences") {
    val s = Settings.parse("""[bar.modules]
      |start=["launcher", "workspaces"]
      |center=["dock"]
      |end=[]
      |[modules]
      |dock_limit=6
      |[gui]
      |fixed=["modules.dock_running", "bar.width"]
      |[outputs.DP-1.modules]
      |dock_running=false
      |[outputs.DP-1.bar.modules]
      |start=[]
      |center=["Dock"]
      |end=[]
      |""".stripMargin)
    assertEquals(s.bar.start, Vector(Module.Launcher, Module.Workspaces))
    assertEquals(s.bar.center, Vector.empty)
    assertEquals(s.gui.fixed, Set("bar.width"))
    assertEquals(s.display("DP-1").center, Vector(Module.Workspaces))
  }
  test("invalid and conflicting keys fail validation") {
    List("width=9", "margin=42", "side='top'", "start=['clock']", "unknown=3", "start=['unicorn']")
      .foreach { kv =>
        intercept[IllegalArgumentException](Settings.parse(s"[bar]\n$kv"))
      }
    intercept[IllegalArgumentException](Settings.parse("[outputs.DP-1.bar]\nenabled=3"))
    intercept[IllegalArgumentException](Settings.parse("[theme]\naccent='#zzzzzz'"))
  }

  test("both shipped profiles parse with expected output overrides") {
    val dir = Paths.get(sys.env("WAIKE_EXAMPLE")).getParent.resolve("examples")
    val dawn = Settings.parse(Files.readString(dir.resolve("dawn.toml")))
    assertEquals(dawn.display("eDP-1").side, Side.Right)
    assertEquals(dawn.language, Language.Chinese)
    val fjord = Settings.parse(Files.readString(dir.resolve("fjord.toml")))
    assertEquals(fjord.display("DP-1").center, Vector(Module.Workspaces))
    assert(!fjord.display("DP-1").showLight)
    assert(fjord.display("eDP-1").showLight)
    assertEquals(fjord.display("eDP-1").clockDate, ClockDate.MonthDay)
  }

  test("custom shortcuts decode as argument vectors, preserve order and reject typos") {
    val sample = """[launcher]
      |favorites = ["terminal.desktop"]
      |[[launcher.shortcuts]]
      |name = "Projects"
      |command = ["xdg-open", "~/a b"]
      |icon = "files"
      |keywords = ["项目"]
      |[[launcher.shortcuts]]
      |name = "Monitor"
      |command = ["termi", "-e", "btop"]
      |[notifications]
      |output = "DP-1"
      |""".stripMargin
    val settings = Settings.parse(sample)
    assertEquals(settings.shortcuts.map(_.name), Vector("Projects", "Monitor"))
    assertEquals(settings.shortcuts.head.command, List("xdg-open", "~/a b"))
    assertEquals(settings.services.notificationOutput, "DP-1")
    intercept[IllegalArgumentException](Settings.parse(sample.replace("command =", "commnad =")))
    intercept[IllegalArgumentException](
      Settings.parse("[[launcher.shortcuts]]\nname = 'Empty'\ncommand = []")
    )
  }

  test("gallery combines allowed paths without duplicates, and custom colors override a preset") {
    val data = """[theme]
      |preset="custom"
      |[theme.palettes.custom]
      |preset="plum"
      |accent="#00ddff"
      |[wallpaper]
      |source="/opt/pictures/夏.png"
      |playlist=["/opt/pictures/夏.png", "/opt/pictures/海.jpg", "/opt/pictures/海.jpg"]
      |""".stripMargin
    val settings = Settings.parse(data)
    assertEquals(
      settings.theme.colors,
      Scheme.Plum.colors.copy(accent = waike.graphics.Color.rgb(0x00ddff)),
    )
    assertEquals(
      settings.backgrounds("DP-1").drop(4).map(_.source),
      Vector("/opt/pictures/夏.png", "/opt/pictures/海.jpg"),
    )
    intercept[IllegalArgumentException](Settings.parse("[theme]\npreset='unknown'"))
    intercept[IllegalArgumentException](
      Settings.parse("[wallpaper]\nplaylist=['./unknown.png']")
    )
  }

  test("named palettes inherit a built-in and keep their identity") {
    val settings = Settings.parse("""[theme]
      |preset = "夜航"
      |[theme.palettes."夜航"]
      |preset = "lagoon"
      |accent = "#88EDBB"
      |[theme.palettes.paper]
      |preset = "linen"
      |""".stripMargin)
    val night = Scheme.Lagoon.colors.copy(accent = waike.graphics.Color.rgb(0x88edbb))
    assertEquals(
      settings.theme.palettes,
      Vector(Scheme("paper", Scheme.Linen.colors), Scheme("夜航", night)),
    )
    assertEquals(settings.theme.colors, night)
    assertEquals(settings.theme.selected.id, "夜航")
    assertEquals(
      Settings.parse("[theme]\npreset='config'\n[theme.palettes.config]").theme.selected.id,
      "config",
    )
    for (
      entry <- List(
        "[theme.palettes.dawn]",
        "[theme.palettes.' bad ']",
        "[theme.palettes.x]\npreset='x'",
        "[theme.palettes.x]\naccent='112233'",
        "[theme.palettes.x]\nacccent='#112233'",
        "[theme.palettes.x]\nfont='sans'",
      )
    )
      intercept[IllegalArgumentException](Settings.parse(entry))
    for (s <- Scheme.values)
      assertEquals(Settings.parse(s"[theme]\npreset='${s.id}'").theme.colors, s.colors)
  }

  test("playlist colors are canonical and a directory cannot be configured") {
    val parsed = Settings.parse("""[wallpaper]
      |playlist=["aurora","#0aabB3","/tmp/Moon.png","#0AABB3"]
      |order="shuffle"
      |playing=true
      |transitions=["fireflies","opal","fireflies"]
      |""".stripMargin)
    assertEquals(parsed.bar.wallpaperPlaylist.sources, Vector("aurora", "#0AABB3", "/tmp/Moon.png"))
    assertEquals(parsed.bar.wallpaperOrder, PlayOrder.Shuffle)
    assertEquals(
      parsed.bar.wallpaperTransitions,
      Transitions(Set(Transition.Fireflies, Transition.Opal)),
    )
    assertEquals(
      Settings.parse("[wallpaper]\ntransitions=[]").bar.wallpaperTransitions,
      Transitions.none,
    )
    for (
      line <- List(
        "folder='/tmp'",
        "playlist=['none']",
        "playlist=['#ffff']",
        "transitions=['random']",
        "transitions=['mist','invalid']",
        "duration_ms=0",
        "minutes=0",
        "order='bad'",
      )
    )
      intercept[IllegalArgumentException](Settings.parse("[wallpaper]\n" + line))
  }

  test("the entire example and both profiles round trip including explicit connector keys") {
    val file = Paths.get(sys.env("WAIKE_EXAMPLE"))
    for (
      path <- List(
        file,
        file.getParent.resolve("examples/dawn.toml"),
        file.getParent.resolve("examples/fjord.toml"),
      )
    ) {
      val settings = Settings.parse(Files.readString(path))
      val full = Overrides.toml(Preferences.from(settings), full = true)
      assertEquals(Settings.parse(full), settings)
    }
  }

  test("strict scalar, nested and connector validation") {
    for (
      input <- List(
        "[bar]\nwidth=50.5",
        "[theme]\nicon_theme='../icons'",
        "[general]\nlanguage='es'",
        "[outputs.abc.osd]\nenabled=true",
        "[bar.modules]\nstart=[]\ncenter=[]\nend=[]",
        "[bar.modules]\nstart=['clock']\ncenter=['clock']\nend=[]",
        "[notifications]\nrules=[{app='abc', typo=true}]",
        "[commands]\nlogout=['']",
        "[wallpaper]\nduration_ms=299",
        "[services]\nosd=true",
        "language='zh'",
      )
    )
      intercept[IllegalArgumentException](Settings.parse(input))
  }
}
