package waike.shell.preferences

import waike.config.{Background, Field, Fields, GaugeStyle, Limits, OsdPosition, Preferences}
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

private[preferences] object OsdPage {
  private val audio = Vector(
    LevelSource.Speaker,
    LevelSource.Microphone,
    ChoiceSource.AudioOutput,
    ChoiceSource.AudioInput,
  )

  private def linkId(service: Field[Boolean]): String = "osd-requires-" + service.key

  // Enabling a service removes its link. Return to the source it was explaining.
  def returnFocus(id: String, prefs: Preferences): String = {
    val source =
      if (id == linkId(Fields.audio)) audio.find(_.enabled(prefs))
      else if (id == linkId(Fields.brightness)) Some(LevelSource.Light)
      else if (id == linkId(Fields.tray)) Some(ChoiceSource.InputMethod)
      else None
    source.fold(id)(s => "edit-" + s.field.key)
  }
}

private[preferences] final class OsdPage(form: Form, metrics: Metrics) {
  import form.*
  import OsdPage.*
  private val services = prefs.settings.services
  private val osd = services.indicators
  private val spacing = if (short) 9f else 12f
  private val edge = Insets(0, 0, 9, 0)

  private val brightness = Vector(LevelSource.Light, LevelSource.KeyboardBacklight)
  private val inputAndSystem = Vector(
    ToggleSource.Touchpad,
    ChoiceSource.KeyboardLayout,
    ChoiceSource.InputMethod,
    ToggleSource.DoNotDisturb,
  )

  private def toolbar: View[Edit] =
    tabBar(
      "osd-tab-",
      editor.osdTab,
      Vector(
        (
          OsdTab.Display,
          Icons.sliders,
          if (width < 514) words("Style", "外观") else Catalog.osdDisplay(words),
        ),
        (
          OsdTab.Sources,
          Icons.list,
          if (tiny) words("Sources", "来源") else Catalog.osdSources(words),
        ),
        (OsdTab.Custom, Icons.terminal, words("Custom", "自定义")),
      ),
      Fields.osd,
    )(ShowOsdTab.apply)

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

  private def samplePicker: View[Edit] = {
    val items = OsdSample.values.toVector.map { sample =>
      val active = editor.osdSample == sample
      widgets
        .button(
          "osd-sample-" + sample.kind.key,
          SelectOsdSample(sample),
          if (active) p.accent.opacity(.18f) else Color.Transparent,
          9,
        )(
          label(
            sample.kind.title(words),
            Font(13, 600),
            if (active) p.accent else p.muted,
            Align.Center,
          )
        )
        .grow()
    }
    row(2)(items*).pad(3).height(36).surface(p.base.opacity(.64f), 11)
  }

  // A display selected on the sidebar page may differ from the one hosting Settings.
  private lazy val previewTarget = state.osdOutput(state.popup.fold(output)(_.output))

  private def destination(target: String): View[Nothing] = {
    val name = osd.output
    val reason =
      if (name == "focused" || name == target) None
      else if (!state.connected.contains(name)) Some(words("Offline", "离线"))
      else Some(words("Sidebar off", "侧栏关闭"))
    val tint = if (reason.isDefined) p.warm else p.muted
    val caption = reason.fold(target)(why => s"$why → $target")
    val detail =
      reason.fold(words("Preview on", "试播屏幕") + " · " + target)(why => s"$name · $why → $target")
    row(6)(
      icon(if (reason.isDefined) Icons.info else Icons.monitor, 15, tint),
      label(caption, Font(13, 550), tint, keepEnd = true).grow(),
    ).keyed("osd-preview-target").tip(detail)
  }

  private val stackedTools = width < 382
  private val toolHeight = if (stackedTools) 86f else 50f

  private def previewCard(h: Float): View[Edit] = {
    val source = editor.osdSample.source(prefs)
    val sample = source.sample(words)
    val target = previewTarget
    val caption =
      if (!services.osd) words("OSD off", "屏显已关闭")
      else if (!source.enabled(prefs)) words("No sources", "未启用来源")
      else words("Preview", "试播")
    val play = icon(Icons.play, 15, p.ink)
    val face =
      if (compactTitle || (!stackedTools && width < 464)) stack(play).width(36)
      else row(6)(play, label(caption, Font(13, 650), p.ink)).pad(12, 0)
    val button = widgets
      .button("osd-preview", PreviewOsd(source), p.accent, 11)(face)
      .wrapWidth
      .height(34)
      .enabled(source.enabled(prefs))
      .tip(caption + " · " + target, sample.label)
    val screen = destination(target).grow()
    val tools =
      if (stackedTools) column(4)(samplePicker, row(6)(screen, button).height(34))
      else row(12)(samplePicker.width(if (narrow) 184 else 204), screen, button)
    column()(illustration(source, sample, h, target), tools.pad(8, 6).height(toolHeight))
      .surface(p.surface, widgets.radius)
  }

  private def miniature(style: GaugeStyle, active: Boolean): View[Nothing] =
    paint(0, 26) { (c, r, _) =>
      val color = if (active) p.accent else p.muted
      val ink = if (active) p.text else p.muted
      c.saved {
        val scale = ((r.w - 4) / 78).min(1f)
        c.translate(r.cx - 39 * scale, r.cy - 13 * scale)
        c.scale(scale, scale)
        def meter(x: Float, y: Float, w: Float): Unit = {
          c.rect(Rect(x, y, w, 3), color.opacity(.25f), 1.5f)
          c.rect(Rect(x, y, w * .65f, 3), color, 1.5f)
        }
        def number(x: Float, y: Float, size: Float): Unit =
          c.text("65", Rect(x, y, 18, 14), Font(size, 700), ink, Align.Center)
        def speaker(x: Float) = c.icon(Icons.speaker, Rect(x, 7, 12, 12), color)
        style match {
          case GaugeStyle.Value =>
            speaker(3)
            c.rect(Rect(20, 8, 20, 3), ink, 1.5f)
            meter(20, 15, 32)
            number(56, 6, 12)
          case GaugeStyle.Card =>
            c.rect(Rect(1, 1, 76, 24), p.surface, 7)
            c.rect(Rect(5, 5, 16, 16), color.opacity(.16f), 5)
            speaker(7)
            c.rect(Rect(25, 7, 21, 3), ink, 1.5f)
            number(55, 2, 9)
            meter(25, 16, 46)
          case GaugeStyle.Capsule =>
            c.rect(Rect(0, 3, 78, 20), p.surface, 10)
            speaker(5)
            meter(21, 11.5f, 32)
            number(55, 6, 10)
        }
      }
    }.height(26)

  private val styleHeight = 74f

  private def gaugeStyles: View[Edit] = {
    val field = Fields.osdGaugeStyle
    val items = GaugeStyle.values.toVector.map { style =>
      val active = style == osd.gaugeStyle
      val id = if (active) "edit-" + field.key else field.key + "-" + style
      val caption = Catalog.valueName(style, words)
      val action = if (active) SelectOsdSample(OsdSample.Gauge) else Change(field, style)
      widgets
        .button(
          id,
          action,
          if (active) p.accent.opacity(.18f) else Color.Transparent,
          10,
        )(
          column(2)(
            miniature(style, active),
            label(caption, Font(13, 600), if (active) p.accent else p.muted, Align.Center),
          ).wrapHeight
        )
        .grow()
    }
    val styles = row(3)(items*).pad(3).height(60).surface(p.base.opacity(.64f), 12)
    if (width < 490) setting(field, styles, stacked = true)
    else setting(field, styles.width(numberWidth)).height(styleHeight)
  }

  private def display: View[Edit] = {
    val centered = osd.position == OsdPosition.Center
    val rowHeight = 47f
    def line(item: View[Edit]) = if (width < 490) item else item.height(rowHeight)
    val placement = group(
      line(outputSelector("osd-output", Fields.osdOutput)),
      line(choices(Fields.osdPosition, OsdPosition.values.toVector)),
      line(
        number(
          Fields.osdMargin,
          Limits.osdMargin,
          caption = if (centered) words("Margin · centered", "边距（居中时无效）") else "",
          allow = !centered,
        )
      ),
      line(number(Fields.osdDurationMs, Limits.osdDurationMs, step = 50)),
    )
    val appearance = group(
      line(number(Fields.osdWidth, Limits.osdWidth)),
      gaugeStyles,
      line(toggle(Fields.osdPercentage, caption = if (tiny) words("Value", "数值") else "")),
    )
    val controls = column(spacing)(placement, appearance)
    val h = (height - 42 - toolHeight - 6 * rowHeight - styleHeight - 3 * spacing)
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
    val text = label(message, small, p.warm)
    val link =
      if (field == Fields.audio) {
        val end = if (tiny) arrow else row(3)(label(go, small, p.warm), arrow).wrapWidth
        val content = row(if (narrow) 6 else 11)(icon(Icons.info, 17, p.warm), text.grow(), end)
        widgets.button(linkId(field), action, fillRow = true)(content.pad(inset, 0)).height(34)
      } else {
        widgets
          .button(linkId(field), action, curve = 6)(
            row(3)(text.grow(), arrow).pad(4, 0)
          )
          .height(24)
          .wrapWidth
      }
    link.tip(go + " · " + title(field))
  }

  private def playButton(source: BuiltinSource, sample: Osd): View[Edit] = {
    val value = sample.content match {
      case g: Osd.Gauge => g.caption
      case Osd.Toggle(on) => if (on) words("On", "开启") else words("Off", "关闭")
      case Osd.Choice(name) => name
      case Osd.Text => ""
    }
    val hint =
      Vector(words("Preview", "试播"), sample.label, value).filter(_.nonEmpty).mkString(" · ")
    val play = symbol("preview-" + source.key, Icons.play, PreviewOsd(source), hint)
    if (source.enabled(prefs)) play.tip(hint, words("Preview on", "试播屏幕") + " · " + previewTarget)
    // The disabled icon still owns its space inside the clickable row.
    else stack(play.enabled(false)).size(32, 32).tip(words("Preview disabled", "试播已停用"))
  }

  private def advice(source: BuiltinSource): Option[View[Edit]] = {
    def note(text: String) = {
      // On the smallest layouts, the second line has the full row to itself.
      val controls = if (compactTitle) 0 else 28 + 32 + 42 + 3 * 4
      val available = width - 2 * inset - controls
      Some(
        if (tiny) paragraph(text, small, p.muted, measureAt = Some(available))
        else label(text, small, p.muted)
      )
    }
    if (!source.enabled(prefs)) None
    else
      source match {
        case LevelSource.Light if !services.brightness =>
          Some(serviceLink(Fields.brightness, words("Brightness service is off", "亮度服务已关闭")))
        case ChoiceSource.InputMethod if !services.tray =>
          Some(serviceLink(Fields.tray, words("Tray service is off", "托盘服务已关闭")))
        case LevelSource.KeyboardBacklight if state.keyboardBacklightAvailable.contains(false) =>
          note(words("No keyboard backlight found", "未发现支持的键盘背光设备"))
        case ToggleSource.Touchpad | ChoiceSource.KeyboardLayout if !state.desktop.connected =>
          note(words("Not connected to niri", "未连接 niri"))
        case ChoiceSource.KeyboardLayout if state.desktop.layouts.names.size == 1 =>
          note(words("Only one layout configured", "仅配置了一种键盘布局"))
        case _ => None
      }
  }

  private def sourceRow(source: BuiltinSource): View[Edit] = {
    val field = source.field
    val sample = source.sample(words)
    val value = field.get(prefs)
    val detail = advice(source)
    val name = if (tiny) sample.label else title(field)
    val text = if (compactTitle) paragraph(name, body, p.text) else label(name, body, p.text)
    val caption = text.keyed("label-" + field.key)
    def controls(leading: View[Edit]) = {
      val start =
        if (narrow) leading
        else row(11)(icon(Catalog.title(field).icon, 17, p.muted), leading.grow())
      row(if (tiny) 4 else 8)(
        start.grow(),
        mark(field, reserve = !tiny),
        playButton(source, sample),
        widgets.switchTrack(value),
      )
    }
    val content = detail match {
      case None => controls(caption).height(if (height < 590) 50 else 55)
      case Some(line) if compactTitle =>
        column(0, Align.Start)(controls(caption).height(40), line)
      case Some(line) =>
        controls(column(1, Align.Start)(caption, line).wrapHeight).height(64)
    }
    val button = widgets.button("edit-" + field.key, Change(field, !value), fillRow = true)(
      content.pad(inset, if (compactTitle && detail.nonEmpty) 6 else 0)
    )
    val tip = new FieldInfo(field, prefs, words).tooltip(title(field))
    stack(describeField(field, tip, button)).keyed(field.key)
  }

  private def sources: View[Edit] = {
    def sectionOf(name: String, entries: Vector[BuiltinSource], notice: Option[View[Edit]] = None) =
      column(7)(section(name), buttonGroup((notice.toVector ++ entries.map(sourceRow))*))
    val audioWarning = Option.when(!services.audio && audio.exists(_.enabled(prefs))) {
      serviceLink(Fields.audio, words("Audio service is off", "音频服务已关闭"))
    }
    scroll(
      column(gap)(
        sectionOf(words("Audio", "音频"), audio, audioWarning),
        sectionOf(words("Brightness", "亮度"), brightness),
        sectionOf(words("Input & system", "输入与系统"), inputAndSystem),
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
