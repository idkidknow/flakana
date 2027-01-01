package waike.shell

import waike.config.{GaugeStyle, OsdSettings, Theme}
import waike.graphics.*
import waike.ui.{Insets, View, Widgets}
import waike.ui.View.*

private[shell] final case class OsdView(body: View[Nothing], radius: Float, inset: Float)

private[shell] object OsdView {
  def symbol(osd: Osd, size: Float, color: Color): View[Nothing] = osd.icon match {
    case builtin: Osd.Icon => icon(builtin.path, size, color)
    case Osd.ThemeIcon(file) =>
      paint(size, size) { (c, r, _) =>
        val box = r.center(size, size)
        if (!c.image(file, box)) c.icon(Icons.info, box, color)
      }.size(size, size)
  }

  def apply(
      osd: Osd,
      theme: Theme,
      settings: OsdSettings,
      words: Labels,
      width: Float,
      metrics: Metrics,
  ): OsdView = {
    val p = theme.colors
    val tint = osd.tint(p)
    def title = paragraph(osd.label, Font(14, 600), p.text).grow().keyed("osd-title")

    def pill(body: View[Nothing]*) = {
      val glyph = stack(symbol(osd, 18, tint)).size(34, 34).surface(p.surface, 17)
      val content = row(12)((glyph +: body)*).pad(Insets(12, 0, 19, 0))
      OsdView(content.height(58), radius = 29, inset = 12)
    }

    def gauge(g: Osd.Gauge) = {
      val compact = width < 270
      val gap = if (compact) 8f else 12f
      val edge = if (compact) 10f else 16f
      val tone = if (g.muted) p.muted else tint
      val glyph = if (g.muted) p.warm else tone
      def frame(content: View[Nothing], height: Float, radius: Float, inset: Float = 12) =
        OsdView(content.size((width - 2 * inset).max(0), height), radius, inset)
      def meter(h: Float) =
        new Widgets(p).meter(g.fraction, tone, h).height(h).keyed("osd-meter")
      def heading(size: Float) = paint(0, size + 6) { (c, r, _) =>
        val font = Font(if (compact) 12 else size, 600)
        val name = osd.label
        val text = if (g.muted) {
          val full = words(s"$name muted", s"${name}已静音")
          if (c.width(full, font) <= r.w) full else words.muted
        } else name
        c.text(text, r, font, if (g.muted) p.warm else p.text)
      }.keyed("osd-title")
      def withValue(body: View[Nothing], font: Font, spacing: Float) = {
        val value = Option.when(settings.percentage)(
          amount(g, font, tone, metrics, width * .36f)
        )
        row(spacing)((Vector(body.grow()) ++ value)*)
      }

      settings.gaugeStyle match {
        case GaugeStyle.Value =>
          val details = column(6)(heading(13), meter(6)).wrapHeight
          val body = withValue(details, Font(if (compact) 18 else 21, 650), gap)
          val content = row(gap)(symbol(osd, 23, glyph), body.grow()).pad(edge, 0)
          frame(content, 56, theme.radius.min(18).toFloat)
        case GaugeStyle.Card =>
          val radius = theme.radius.min(22).toFloat
          val side = if (compact) 32f else 38f
          val tile = stack(symbol(osd, 22, glyph))
            .size(side, side)
            .surface(glyph.opacity(.14f), radius * .56f)
          val header = withValue(heading(14), Font(if (compact) 14 else 16, 700), 6)
          val body = column(7)(header.height(21), meter(8)).wrapHeight
          val content = row(gap)(tile, body.grow()).pad(Insets(edge.min(12), 0, edge, 0))
          frame(content, 62, radius, inset = 10)
        case GaugeStyle.Capsule =>
          val tile = stack(symbol(osd, 18, glyph)).size(30, 30).surface(p.surface, 15)
          val body = withValue(meter(6), Font(14, 650), gap)
          val content = row(gap)(tile, body.grow()).pad(Insets(10, 0, edge, 0))
          frame(content, 46, 23)
      }
    }

    osd.content match {
      case Osd.Text => pill(title)
      case Osd.Toggle(on) =>
        val yes = words("On", "开启")
        val no = words("Off", "关闭")
        val font = Font(14, 650)
        val reserved = metrics.width(yes, font).max(metrics.width(no, font)).ceil
        val status = label(if (on) yes else no, font, tint, Align.End).width(reserved)
        pill(title, status.keyed("osd-status"))
      case Osd.Choice(value) =>
        val choice = column(1)(
          label(osd.label, Font(12, 550), p.muted).height(16).keyed("osd-title"),
          label(value, Font(16, 650), tint).height(22).keyed("osd-choice"),
        ).wrapHeight.grow()
        pill(choice)
      case g: Osd.Gauge => gauge(g)
    }
  }

  /** Reserve enough digits for the whole scale. Long units yield space to the number and track. */
  private def amount(
      gauge: Osd.Gauge,
      font: Font,
      color: Color,
      metrics: Metrics,
      limit: Float,
  ): View[Nothing] = {
    val value = gauge.value.toString
    val digits = gauge.maximum.toString.length.max(value.length)
    val numberWidth = metrics.width("8" * digits, font).max(metrics.width(value, font)).ceil
    val unitFont = if (font.size > 16) Font(13, 550) else font
    val unitWidth = metrics.width(gauge.unit, unitFont).ceil
    val width = (numberWidth + unitWidth).min(limit)
    paint(width, font.size * 1.4f) { (c, r, _) =>
      val suffix = unitWidth.min((r.w - numberWidth).max(0))
      if (r.w < numberWidth && r.w > 0) c.saved {
        val scale = r.w / numberWidth
        c.translate(r.x, r.cy - r.h * scale / 2)
        c.scale(scale, scale)
        c.text(value, Rect(0, 0, numberWidth, r.h), font, color, Align.End)
      }
      else c.text(value, r.copy(w = r.w - suffix), font, color, Align.End)
      if (suffix > 0) {
        val unit =
          r.copy(x = r.right - suffix, w = suffix).offset(0, (font.size - unitFont.size) * .35f)
        c.text(gauge.unit, unit, unitFont, color)
      }
    }.keyed("osd-value")
  }
}
