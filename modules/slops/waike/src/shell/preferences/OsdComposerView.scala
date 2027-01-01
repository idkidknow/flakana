package waike.shell.preferences

import waike.config.Tone
import waike.graphics.*
import waike.shell.{Icons, Osd, OsdSource}
import waike.ui.{Insets, View}
import waike.ui.View.*
import waike.shell.preferences.Edit.*

private[preferences] final class OsdComposerView(form: Form) {
  import form.*
  private val composer = editor.composer
  private val draft = editor.osdDraft
  private val valid = draft.request.isRight
  private val spacing = if (short) 9f else 12f
  private val target = draft.destination(state)
  private val controls = prefs.settings.services

  private def change(next: OsdDraft): Edit = ComposeOsd(composer.updated(next))

  private def actions: View[Edit] = {
    val command = draft.command.getOrElse("")
    val text = paragraph(command, Font(12, 500, mono = true), p.text, if (narrow) 3 else 2)
      .grow()
      .keyed("custom-command")
    val copy =
      copyControl("custom-copy", CopyTarget.OsdCommand, words("Copy command", "复制命令") + " · Ctrl+C")
        .enabled(valid)
    val play =
      if (!controls.osd) words("OSD off", "屏显已关闭")
      else if (target.isEmpty) words("Offline", "屏幕离线")
      else words("Preview", "试播")
    val glyph = icon(Icons.play, 15, p.ink)
    val face =
      if (narrow) stack(glyph).width(36)
      else row(6)(glyph, label(play, Font(13, 650), p.ink)).pad(12, 0)
    val button = widgets
      .button("custom-play", PreviewCustomOsd, p.accent, 11)(face)
      .height(34)
      .wrapWidth
      .enabled(valid && controls.osd && target.isDefined)
      .tip(play + " · " + target.orElse(draft.output).getOrElse(""))
    row(6)(text, copy, button).pad(Insets(13, 0, 9, 0)).height(if (narrow) 62 else 54)
  }

  private def kinds: View[Edit] = {
    val buttons = OsdKind.values.toVector.map { kind =>
      val selected = kind == composer.kind
      val event = ComposeOsd(composer.copy(kind = kind, icons = false))
      widgets
        .button(
          "custom-" + kind.key,
          event,
          if (selected) p.accent.opacity(.16f) else Color.Transparent,
          9,
        )(
          label(
            kind.title(words),
            Font(if (tiny) 12 else 13, 600),
            if (selected) p.accent else p.muted,
            Align.Center,
          )
        )
        .grow()
    }
    row(2)(buttons*).pad(4).height(40).surface(p.surface, 12)
  }

  private def field(
      key: String,
      caption: String,
      text: String,
      hint: String = "",
      trailing: Option[View[Edit]] = None,
  )(
      update: String => OsdDraft
  ): View[Edit] = {
    val invalid = draft.request.left.toOption.contains(key)
    column(4)(
      label(caption, small, if (invalid) p.danger else p.muted).height(17),
      lineInput("custom-" + key, text, hint, trailing)(s => change(update(s))),
    ).keyed("field-" + key)
  }

  private def switch(id: String, title: String, enabled: Boolean)(
      update: Boolean => OsdDraft
  ): View[Edit] =
    widgets
      .button("custom-" + id, change(update(!enabled)), p.surface, 11)(
        row(8)(label(title, body, p.text).grow(), widgets.switchTrack(enabled)).pad(11, 0)
      )
      .height(40)

  private def pair(a: View[Edit], b: View[Edit]): View[Edit] =
    if (tiny) column(spacing)(a, b) else row(spacing)(a.grow(), b.grow())

  private def names: View[Edit] = {
    val picker = symbol(
      "custom-icons",
      if (composer.icons) Icons.up else Icons.down,
      ComposeOsd(composer.copy(icons = !composer.icons)),
      words("Built-in icons", "内建图标"),
      30,
      p.accent,
    )
    pair(
      field("label", words("Label", "名称"), draft.label)(s => draft.copy(label = s)),
      field("icon", words("Icon", "图标"), draft.icon, "info", Some(picker))(s =>
        draft.copy(icon = s)
      ),
    )
  }

  private def icons: View[Edit] = {
    val buttons = Osd.Icon.values.toVector.map { glyph =>
      val selected = draft.icon == glyph.name
      symbol(
        "custom-icon-" + glyph.name,
        glyph.path,
        change(draft.copy(icon = glyph.name)),
        glyph.name,
        32,
        if (selected) p.accent else p.text,
        if (selected) p.accent.opacity(.14f) else Color.Transparent,
      )
    }
    val perRow = ((width - 12) / 34).toInt.max(1)
    val rows = buttons.grouped(perRow).map(items => row(2)((items :+ space)*).height(32))
    column(2)(rows.toVector*).pad(6).surface(p.surface, widgets.radius)
  }

  private def content: Vector[View[Edit]] = draft.kind match {
    case OsdKind.Text => Vector.empty
    case OsdKind.Choice =>
      Vector(
        field("value", words("Selected option", "当前选项"), draft.value)(s => draft.copy(value = s))
      )
    case OsdKind.Toggle =>
      Vector(switch("state", words("On", "开启"), draft.on)(v => draft.copy(on = v)))
    case OsdKind.Gauge =>
      val value = field("value", words("Value", "数值"), draft.value)(s => draft.copy(value = s))
      val maximum =
        field("max", words("Maximum", "上限"), draft.maximum)(s => draft.copy(maximum = s))
      val unit = field("unit", words("Unit", "单位"), draft.unit, words("None", "无"))(s =>
        draft.copy(unit = s)
      )
      val muted = switch("muted", words("Muted", "静音"), draft.muted)(v => draft.copy(muted = v))
      val numbers = row(spacing)(value.grow(), maximum.grow(), unit.grow())
      if (narrow) Vector(numbers, muted)
      else Vector(row(spacing)(numbers.grow(), column()(box(0, 21), muted).width(124)))
  }

  private def colors: View[Edit] = {
    val swatches =
      Vector(Tone.Accent, Tone.Secondary, Tone.Warm, Tone.Danger, Tone.Text, Tone.Muted).map {
        tone =>
          val color = tone.get(p)
          val active = draft.color == tone.key || (draft.color.isEmpty && tone == Tone.Accent)
          val dot = paint(30, 32) { (c, r, _) => c.circle(r.cx, r.cy, 11, color) }
          val mark = if (active) icon(Icons.check, 15, color.foreground) else box(0, 0)
          widgets
            .button("custom-tone-" + tone.key, change(draft.copy(color = tone.key)), curve = 15)(
              stack(dot, mark)
            )
            .size(31, 32)
            .tip(tone.key)
      }
    val palette = row(1)((swatches :+ space)*).height(40)
    val input =
      field("color", words("Color", "颜色"), draft.color, "#RRGGBB")(s => draft.copy(color = s))
    if (tiny) column(3)(input, palette)
    else row(spacing)(input.grow(), column()(box(0, 21), palette).width(196))
  }

  private def options: Vector[View[Edit]] = {
    val details = words("More options", "更多选项")
    val disclosure = widgets
      .button("custom-more", ComposeOsd(composer.copy(advanced = !composer.advanced)))(
        row(7)(
          icon(if (composer.advanced) Icons.down else Icons.right, 15, p.muted),
          label(details, body, p.text),
          space,
        )
      )
      .height(34)
    if (!composer.advanced) Vector(disclosure)
    else {
      val id = field("id", words("Update ID", "更新 ID"), draft.id, words("Automatic", "自动"))(s =>
        draft.copy(id = s)
      )
      val duration = field(
        "duration-ms",
        words("Duration (ms)", "时长（毫秒）"),
        draft.duration,
        controls.indicators.durationMs.toString,
      )(s => draft.copy(duration = s))
      val outputs =
        (None +: state.connected.filter(state.bar(_).enabled).map(Some(_)) :+ draft.output).distinct
      val chosen = draft.output.fold(words("Use global setting", "遵循全局设置"))(displayName)
      val screen = carousel("custom-output", outputs, draft.output, chosen)(o =>
        change(draft.copy(output = o))
      )
      val caption = label(words("Display", "目标屏幕"), body, p.text)
      val line = if (tiny) column(5)(caption, screen) else row(8)(caption, space, screen.width(224))
      Vector(disclosure, pair(id, duration), line.pad(10, 7).surface(p.surface, 12))
    }
  }

  def view(illustration: (OsdSource, Osd, Float, String) => View[Nothing]): View[Edit] = {
    val h = (height * .20f).max(90).min(142)
    val sample = draft.request match {
      case Right(request) =>
        illustration(request.source, request.osd(editor.osdIcon), h, target.getOrElse(output))
      case Left(key) =>
        stack(
          paragraph(draft.problem(key, words), body, p.danger, 3).pad(14, 0)
        ).height(h).surface(p.danger.opacity(.06f), widgets.radius)
    }
    val card = column()(sample, actions).surface(p.surface, widgets.radius)
    val rows = Vector(kinds, names) ++ Option.when(composer.icons)(icons) ++ content ++ Vector(
      colors
    ) ++ options
    val fields = column(spacing)(rows*)
    if (height < 365) scroll(column(spacing)(card, fields))
    else column(spacing)(stack(card).pad(Insets(0, 0, 9, 0)), scroll(fields)).grow()
  }
}
