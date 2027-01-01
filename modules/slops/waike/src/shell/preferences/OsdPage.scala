package waike.shell.preferences

import waike.config.{Background, Field, Fields, GaugeStyle, Limits, OsdPosition}
import waike.graphics.*
import waike.shell.{
  BuiltinSource,
  ChoiceSource,
  Chrome,
  Icons,
  Indicator,
  LevelSource,
  Osd,
  OsdOverlay,
  OsdSource,
  ToggleSource,
}
import waike.ui.{Insets, View}
import waike.ui.View.*
import waike.shell.preferences.Edit.*

private[preferences] final class OsdPage(form: Form, metrics: Metrics) {
  import form.*
  private val services = prefs.settings.services
  private val osd = services.indicators
  private val spacing = if (short) 9f else 12f
  private val edge = Insets(0, 0, 9, 0)

  private val audio = Vector(
    LevelSource.Speaker,
    LevelSource.Microphone,
    ChoiceSource.AudioOutput,
    ChoiceSource.AudioInput,
  )
  private val system = Vector(
    LevelSource.Light,
    LevelSource.KeyboardBacklight,
    ToggleSource.Touchpad,
    ToggleSource.DoNotDisturb,
  )
  private val keyboard = Vector(ChoiceSource.KeyboardLayout, ChoiceSource.InputMethod)

  private def toolbar: View[Edit] = {
    def tab(value: OsdTab, path: String, caption: String) = {
      val active = editor.osdTab == value
      val tone = if (active) p.accent else p.muted
      val text = label(caption, Font(if (compactTitle) 12 else 13, 650), tone, Align.Center)
      val face = if (width < 514) text else row(7)(icon(path, 16, tone), text).wrapWidth
      widgets
        .button(
          "osd-tab-" + value,
          ShowOsdTab(value),
          if (active) p.accent.opacity(.14f) else Color.Transparent,
          10,
        )(face)
        .grow()
    }
    val tabs = row(3)(
      tab(
        OsdTab.Display,
        Icons.sliders,
        if (width < 514) words("Style", "外观") else words("Appearance", "外观与位置"),
      ),
      tab(
        OsdTab.Sources,
        Icons.list,
        if (tiny) words("Sources", "来源") else words("Sources", "提示来源"),
      ),
      tab(OsdTab.Custom, Icons.terminal, words("Custom", "自定义")),
    ).pad(4).height(42).surface(p.surface, 13)
    val field = Fields.osd
    val track = widgets.switchTrack(services.osd)
    val face =
      if (width < 438) track else row(10)(label(title(field), body, p.text), track).pad(4, 0)
    val hint = new FieldInfo(field, prefs, words).tooltip(title(field))
    val toggle = widgets
      .button("edit-" + field.key, Change(field, !services.osd))(
        face
      )
      .height(38)
      .wrapWidth
      .readOnly(field.locked(prefs))
      .tip(hint.title, hint.gestures)
    val master = row(3)(mark(field), toggle).wrapWidth.keyed(field.key)
    row(if (narrow) 6 else 12)(tabs.grow(), master).height(42).pad(edge)
  }

  private def illustration(
      source: OsdSource,
      sample: Osd,
      h: Float,
      target: String,
  ): View[Nothing] = {
    val background = state.wallpaper(target) match {
      case Background.External => Background.Landscape
      case other => other
    }
    val overlay = new OsdOverlay(metrics)
    val size = Size(osd.width.toFloat, Chrome.osdHeight.toFloat)
    val still = state.copy(settings = state.settings.copy(theme = state.theme.copy(motion = false)))
    overlay.update(Indicator(target, source, sample, Long.MaxValue), size, still, 0L)
    val anchor = osd.position match {
      case OsdPosition.Top => -1f
      case OsdPosition.Center => 0f
      case OsdPosition.Bottom => 1f
    }
    paint(0, h) { (c, r, s) =>
      c.saved {
        c.roundClip(r, widgets.radius)
        preview.photo(c, r, background, state.bar(target).side)
        c.rect(r.inset(.5f), p.line, widgets.radius, 1)
        val scale = .84f.min((r.w - 8) / size.w.max(340))
        val offset = (r.h - size.h * scale) / 2 * s.value
        c.translate(r.cx - size.w * scale / 2, r.cy - size.h * scale / 2 + offset)
        c.scale(scale, scale)
        overlay.paint(c, 0L)
      }
    }.value(anchor * (1 - .72f * osd.margin / Limits.osdMargin.end))
      .height(h)
      .keyed("osd-illustration")
  }

  private def previewCard(h: Float): View[Edit] = {
    val all = audio ++ system ++ keyboard
    val enabled = all.filter(_.field.get(prefs))
    val samples = if (enabled.isEmpty) all else enabled
    val source = if (samples.contains(editor.osdSample)) editor.osdSample else samples.head
    val sample = source.sample(words)
    val picker =
      carousel("osd-sample", samples, source, sample.label)(SelectOsdSample.apply)
        .enabled(samples.size > 1)
    val play = if (narrow) words("Preview", "预览") else words("Preview on screen", "在屏幕上预览")
    val caption =
      if (!services.osd) words("OSD off", "屏显已关闭")
      else if (enabled.isEmpty) words("No sources", "未启用来源")
      else play
    val glyph = icon(Icons.play, 15, p.ink)
    val button = widgets
      .button("osd-preview", PreviewOsd(source), p.accent, 11)(
        if (tiny) stack(glyph).width(38)
        else row(7)(glyph, label(caption, Font(13, 650), p.ink)).pad(14, 0)
      )
      .wrapWidth
      .height(34)
      .enabled(source.enabled(prefs))
      .tip(words("Preview on screen", "在屏幕上预览") + " · " + state.osdOutput(output))
    val bar =
      if (narrow) row(8)(picker.grow(), button)
      else row(6)(picker.width(210), space, button)
    val tools = bar.height(if (tiny) 44 else 52).pad(Insets(7, 0, 10, 0))
    column()(illustration(source, sample, h, state.osdOutput(output)), tools)
      .surface(p.surface, widgets.radius)
  }

  private def display: View[Edit] = {
    val centered = osd.position == OsdPosition.Center
    def line(item: View[Edit]) = if (width < 490) item else item.height(49)
    val controls = column(spacing)(
      group(
        line(outputSelector("osd-output", Fields.osdOutput)),
        line(choices(Fields.osdPosition, OsdPosition.values.toVector)),
        line(
          number(
            Fields.osdMargin,
            Limits.osdMargin,
            caption =
              if (centered) words("Margin · centered", "边距（居中时无效）") else "",
            allow = !centered,
          )
        ),
      ),
      group(
        line(choices(Fields.osdGaugeStyle, GaugeStyle.values.toVector)),
        line(number(Fields.osdWidth, Limits.osdWidth)),
        line(number(Fields.osdDurationMs, Limits.osdDurationMs, step = 50)),
        line(toggle(Fields.osdPercentage, caption = if (tiny) words("Value", "数值") else "")),
      ),
    )
    val h = (height - 42 - 52 - 7 * 49 - 3 * spacing)
      .min(192)
      .min(width * .45f)
      .max(if (short) 90 else 106)
    val card = previewCard(h)
    if (height < 365) scroll(column(spacing)(card, controls))
    else column(spacing)(stack(card).pad(edge), scroll(controls)).grow()
  }

  private def serviceLink(field: Field[Boolean], message: String): View[Edit] = {
    val action = Navigate(Page.containing(field), Some(field.key))
    val go = words("Go to settings", "前往设置")
    val arrow = icon(Icons.right, 14, p.warm)
    val link = if (tiny) arrow else row(3)(label(go, small, p.warm), arrow).wrapWidth
    widgets
      .button("osd-requires-" + field.key, action)(
        row(if (narrow) 6 else 11)(
          icon(Icons.info, 17, p.warm),
          label(message, small, p.warm).grow(),
          link,
        ).pad(inset, 0)
      )
      .height(34)
      .tip(go + " · " + title(field))
  }

  private def sources: View[Edit] = {
    def environment(source: BuiltinSource): String = source match {
      case LevelSource.KeyboardBacklight if state.keyboardBacklightAvailable.contains(false) =>
        words("No keyboard backlight found", "未发现支持的键盘背光设备")
      case ToggleSource.Touchpad | ChoiceSource.KeyboardLayout if !state.desktop.connected =>
        words("Not connected to niri", "未连接 niri")
      case ChoiceSource.KeyboardLayout if state.desktop.layouts.names.size == 1 =>
        words("Only one layout configured", "仅配置了一种键盘布局")
      case _ => ""
    }
    def item(source: BuiltinSource) = {
      val field = source.field
      val sample = source.sample(words)
      val tint = sample.tint(p)
      val enabled = source.enabled(prefs)
      val detail = if (enabled) environment(source) else ""
      val warning = source match {
        case LevelSource.Light if enabled && !services.brightness =>
          Some(serviceLink(Fields.brightness, words("Brightness service is off", "亮度服务已关闭")))
        case ChoiceSource.InputMethod if enabled && !services.tray =>
          Some(serviceLink(Fields.tray, words("Tray service is off", "托盘服务已关闭")))
        case _ => None
      }
      val caption = if (tiny) sample.label else title(field)
      val play = symbol(
        "preview-" + source.key,
        Icons.play,
        PreviewOsd(source),
        words("Preview", "预览") + " · " + title(field),
        32,
        tint,
        tint.opacity(.11f),
      ).enabled(enabled)
      val controls = row()(
        toggle(field, detail, caption = caption).keyed("").grow(),
        play,
      ).height(if (detail.nonEmpty) 64 else if (height < 590) 50 else 55)
        .pad(Insets(0, 0, inset, 0))
      column()((controls +: warning.toVector)*).keyed(field.key)
    }
    def sectionOf(
        name: String,
        entries: Vector[BuiltinSource],
        notice: Option[View[Edit]] = None,
    ) = {
      val header = row()(
        section(name).grow(),
        label(words("Preview", "预览"), small, p.muted, Align.Center).width(54),
      ).height(24).pad(Insets(0, 0, (inset - 11).max(0), 0))
      column(7)(header, group((notice.toVector ++ entries.map(item))*))
    }
    val audioWarning = Option.when(!services.audio && audio.exists(_.enabled(prefs))) {
      serviceLink(Fields.audio, words("Audio service is off", "音频服务已关闭"))
    }
    scroll(
      column(gap)(
        sectionOf(words("Audio", "音频"), audio, audioWarning),
        sectionOf(words("Brightness & system", "亮度与系统"), system),
        sectionOf(words("Keyboard & input", "键盘与输入法"), keyboard),
      )
    )
  }

  def view: View[Edit] = {
    val content = editor.osdTab match {
      case OsdTab.Display => display
      case OsdTab.Sources => sources
      case OsdTab.Custom => new OsdComposerView(form).view(illustration)
    }
    column(spacing)(toolbar, content.keyed("osd-" + editor.osdTab)).grow()
  }
}
