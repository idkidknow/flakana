package waike.shell

import munit.FunSuite
import waike.{Cli, Operation}
import waike.config.{Fields, Scheme, Settings, Tone}
import waike.desktop.bus.BusEvent
import waike.graphics.Color

class CustomOsdSuite extends FunSuite {
  private val focused = "DP-1"
  private val pinned = "DP-2"
  private val initial =
    Preview.sample(Settings(), focused, None).copy(connected = Vector(focused, pinned))
  private val request = CustomOsd("Layout", Osd.Choice("US"), Some("kbd"))

  test("all built-in OSD icons have a unique public name and take precedence over theme files") {
    val themed = Some(Osd.ThemeIcon("theme.png"))
    assertEquals(Osd.Icon.named.size, Osd.Icon.values.length)
    for (icon <- Osd.Icon.values) {
      val custom = request.copy(icon = Some(icon.name))
      assertEquals(custom.source, request.source)
      assertEquals(custom.osd(themed), Osd(request.label, request.content, icon))
    }
    val external = request.copy(icon = Some("org.waike.Test"))
    assertEquals(external.builtin, None)
    assertEquals(external.osd(themed), Osd(request.label, request.content, themed.get))
    assertEquals(external.osd(None), request.osd(None))
    assertEquals(request.osd(None).icon, Osd.Icon.Info)
  }

  test(
    "named colors follow the current palette and hex colors stay fixed without changing identity"
  ) {
    val fixed = request.copy(color = Some("#73b3FF"))
    val themed = request.copy(color = Some("secondary"))
    assertEquals(fixed.source, themed.source)
    assertEquals(themed.source, request.source)
    for (palette <- List(Scheme.Midnight.colors, Scheme.Dawn.colors)) {
      assertEquals(request.osd(None).tint(palette), palette.accent)
      assertEquals(fixed.osd(None).tint(palette), Color.rgb(0x73b3ff))
      for (tone <- Tone.values) {
        val custom = request.copy(color = Some(tone.key))
        assertEquals(custom.osd(None).tint(palette), tone.get(palette))
      }
    }
  }

  test("command generation preserves shell metacharacters, flag-like labels and empty units") {
    import waike.shell.preferences.{OsdDraft, OsdKind}
    val name = "--Joe's $HOME"
    val draft = OsdDraft(
      OsdKind.Gauge,
      name,
      "sun",
      "#ABCDEF",
      "7",
      unit = "",
      id = "a; b",
      output = Some(pinned),
    )
    val command =
      """waike --osd gauge --label='--Joe'\''s $HOME' --value 7 --unit '' --icon sun --color '#ABCDEF' --id 'a; b' --output DP-2"""
    assertEquals(draft.command, Some(command))
    val args = List(
      "--osd",
      "gauge",
      "--label=" + name,
      "--value",
      "7",
      "--unit",
      "",
      "--icon",
      "sun",
      "--color",
      "#ABCDEF",
      "--id",
      "a; b",
      "--output",
      pinned,
    )
    val parsed = Cli.parse(args)
    assertEquals(parsed.operation, Operation.ShowOsd(draft.request.toOption.get))
    assertEquals(parsed.output, Some(pinned))
    intercept[IllegalArgumentException](Cli.parse(args :+ "--muted=off"))
    intercept[IllegalArgumentException](Cli.parse(args :+ "--id=repeat"))
  }

  test("invalid composer fields cannot produce a command or a preview") {
    import waike.shell.preferences.{OsdDraft, OsdKind}
    val draft = OsdDraft(OsdKind.Gauge, "CPU", "info", value = "75")
    val invalid = List(
      draft.copy(label = "") -> "label",
      draft.copy(icon = "/etc/passwd") -> "icon",
      draft.copy(value = "2147483648") -> "value",
      draft.copy(maximum = "0") -> "max",
      draft.copy(unit = "  ") -> "unit",
      draft.copy(color = "#abc") -> "color",
      draft.copy(id = " ") -> "id",
      draft.copy(duration = "299") -> "duration-ms",
      draft.copy(output = Some("")) -> "output",
      draft.copy(kind = OsdKind.Choice, value = "") -> "value",
    )
    for ((form, field) <- invalid) {
      assertEquals(form.request.left.toOption, Some(field))
      assertEquals(form.command, None)
    }
  }

  test("all OSD kinds accept color, icon, duration and one-shot output options") {
    val cases = List(
      List("text") -> Osd.Text,
      List("toggle", "--state", "off") -> Osd.Toggle(false),
      List("choice", "--value", "中文") -> Osd.Choice("中文"),
      List("gauge", "--value", "125") -> Osd.Gauge(125),
    )
    val flag = List("--output", pinned)
    for ((kind, content) <- cases) {
      val args = List("--osd") ++ kind ++ List("--label", "Status", "--id", "custom")
      val cli = Cli.parse(args)
      assertEquals(cli.operation, Operation.ShowOsd(CustomOsd("Status", content, Some("custom"))))
      assertEquals(cli.output, None)
      assertEquals(Cli.parse(args ++ flag), cli.copy(output = Some(pinned)))
      assertEquals(Cli.parse(flag ++ args), cli.copy(output = Some(pinned)))
      val decorated =
        Cli.parse(
          args ++ List(
            "--icon",
            "audio-volume-high-symbolic",
            "--color",
            "warm",
            "--duration-ms",
            "5000",
          )
        )
      assertEquals(
        decorated.operation,
        Operation.ShowOsd(
          CustomOsd(
            "Status",
            content,
            Some("custom"),
            Some("audio-volume-high-symbolic"),
            Some("warm"),
            Some(5000),
          )
        ),
      )
    }
  }

  test("integer gauges preserve the reading and the exact unit, even above the maximum") {
    val fan = List("--osd", "gauge", "--label", "Fan", "--max", "2400")
    val rpm = Cli.parse(fan ++ List("--value", "1800", "--unit", " RPM"))
    val gauge = Osd.Gauge(1800, 2400, " RPM")
    assertEquals(rpm.operation, Operation.ShowOsd(CustomOsd("Fan", gauge)))
    assertEquals(gauge.caption, "1800 RPM")
    assertEquals(gauge.fraction, .75f)
    val bare = Cli.parse(fan ++ List("--muted", "--value", "2147483647", "--unit", ""))
    val over = Osd.Gauge(Int.MaxValue, 2400, "", muted = true)
    assertEquals(bare.operation, Operation.ShowOsd(CustomOsd("Fan", over)))
    assertEquals(over.caption, "2147483647")
    assertEquals(over.fraction, 1f)
  }

  test("a duration override expires independently and the next update uses the global duration") {
    val args = List("--osd", "choice", "--label", "Layout", "--value", "US", "--id", "kbd")
    val once = Cli.parse(args ++ List("--duration-ms", "300")).operation match {
      case Operation.ShowOsd(req) => req
      case _ => fail("expected a custom OSD")
    }
    assertEquals(once.source, request.source)
    val event = BusEvent.ShowOsd(once, None)
    val shown = Controller.receive(initial, Some(focused), event, 1L).model
    assertEquals(shown.indicator.get.until, 300000001L)
    val expired = Controller.tick(shown, Some(focused), 300000001L).model
    assertEquals(expired.indicator, None)
    assertEquals(
      show(expired).indicator.get.until,
      initial.settings.services.indicators.durationMs * 1000000L + 1L,
    )
  }

  test("malformed or ambiguous requests fail before connecting to the session bus") {
    val text = List("--osd", "text", "--label", "Done")
    val gauge = List("--osd", "gauge", "--label", "Speed", "--value", "0")
    val flag = List("--output", pinned)
    val invalid = List(
      text :+ "--output",
      text ++ List("--output", ""),
      text ++ List("--output", "  "),
      text ++ List("--output", "DP-1\n"),
      text ++ flag ++ flag,
      flag ++ text ++ flag,
      text ++ List("--state", "off"),
      text :+ "--muted",
      text ++ List("--unit", ""),
      text ++ List("--max", "1"),
      text ++ List("--duration-ms", "299"),
      text ++ List("--duration-ms", "5001"),
      text ++ List("--duration-ms", "500.0"),
      gauge ++ List("--max", "0"),
      gauge ++ List("--max", "-1"),
      gauge ++ List("--max", "1.5"),
      gauge ++ List("--unit", "RPM\n"),
      gauge ++ List("--unit", "--muted"),
      gauge ++ List("--muted", "--muted"),
      gauge ++ List("--muted", "off"),
      gauge ++ List("--max", "10", "--max", "20"),
      List("--osd", "gauge", "--label", "Speed", "--value", "2147483648"),
      text ++ List("--id", ""),
      text ++ List("--icon", ""),
      text ++ List("--icon", "/tmp/test.png"),
      text ++ List("--icon", "../test.svg"),
      text ++ List("--icon", "file:///tmp/test.svg"),
      text ++ List("--icon", "<svg/>"),
      text ++ List("--icon", "x" * 129),
      text ++ List("--icon", "sun", "--icon", "moon"),
      text :+ "--color",
      text ++ List("--color", ""),
      text ++ List("--color", "orange"),
      text ++ List("--color", "73B3FF"),
      text ++ List("--color", "#abc"),
      text ++ List("--color", "#11223344"),
      text ++ List("--color", "#GG3300"),
      text ++ List("--color", "warm", "--color", "danger"),
      text ++ List("--label", "again"),
      List("-c", "test.toml") ++ text,
      List("--toggle", "home") ++ text,
      List("--osd", "text", "--label", "first\nsecond"),
      List("--osd", "toggle", "--label", "Mic"),
      List("--osd", "choice", "--label", "Mode", "--value", ""),
      List("--osd", "gauge", "--label", "Speed", "--value", "-1"),
      List("--osd", "gauge", "--label", "Speed", "--value", "1.5"),
    )
    for (args <- invalid) intercept[IllegalArgumentException](Cli.parse(args))
  }

  private def show(state: Model, output: Option[String] = None): Model = {
    val target =
      Controller.output(state.connected, state.desktop, Some(focused), output.getOrElse(""))
    val update = Controller.receive(state, target, BusEvent.ShowOsd(request, output), 1L)
    assertEquals(update.effects, Nil)
    update.model
  }

  test("one-shot output overrides the global pin without changing preferences or source") {
    val prefs = Fields.osdOutput.set(initial.preferences, pinned)
    val start = initial.committed(prefs, true)
    val first = show(start)
    val hud = first.indicator.get
    assertEquals(hud.output, pinned)
    val once = show(first, Some(focused))
    assertEquals(once.indicator, Some(hud.copy(output = focused)))
    assertEquals(once.copy(indicator = None), start)
    assertEquals(show(once), first)
    assertEquals(show(once, Some("missing")), once)
    assertEquals(show(start.copy(connected = Vector(focused))).indicator, once.indicator)
    assertEquals(show(initial).indicator, once.indicator)
    assertEquals(show(initial, Some(pinned)).indicator, first.indicator)
  }

  test("master switch applies even with explicit output and custom source IDs stay distinct") {
    val off = initial.committed(Fields.osd.set(initial.preferences, false), true)
    assertEquals(show(off, Some(pinned)), off)
    val inferred = request.copy(id = None)
    assertEquals(inferred.source, inferred.copy(content = Osd.Choice("DE")).source)
    assertNotEquals(inferred.source, request.copy(id = Some(inferred.source.id)).source)
    assertNotEquals(request.copy(id = Some("Speaker")).source.key, LevelSource.Speaker.key)
  }
}
