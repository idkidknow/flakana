package waike.ui

import waike.graphics.*
import waike.ui.View.*

final case class Palette(
    base: Color = Color.rgb(0x181e29),
    surface: Color = Color.rgb(0x252d3b),
    text: Color = Color.rgb(0xeff3fa),
    muted: Color = Color.rgb(0xa9b4c7),
    accent: Color = Color.rgb(0x9ce1dc),
    secondary: Color = Color.rgb(0xc6bbfa),
    warm: Color = Color.rgb(0xffc3a4),
    danger: Color = Color.rgb(0xff9ba8),
) {
  def line: Color = text.opacity(.1f)
  val ink: Color = accent.foreground
}

/** The caller owns control values. Scene retains transient input state across updates. */
final class Widgets(val colors: Palette, val radius: Float = 14) {
  import colors.*

  def group[A](inset: Float, clipRows: Boolean = false)(controls: View[A]*): View[A] = {
    val rows = controls.zipWithIndex.map { (v, index) =>
      if (index == 0) v
      else v.behind { (c, r, _) => c.line(r.x + inset, r.y, r.right - inset, r.y, line, 1) }
    }
    val card = column()(rows*).surface(surface, radius)
    if (!clipRows) card
    else
      card.layer { (c, r, draw) =>
        c.saved {
          c.roundClip(r, radius)
          draw()
        }
      }
  }

  def button[A](
      id: String,
      action: A,
      background: Color = Color.Transparent,
      curve: Float = radius,
      fillRow: Boolean = false,
  )(child: View[A]): View[A] =
    menuButton(id, _ => action, background, curve, fillRow)(child)

  def menuButton[A](
      id: String,
      open: MenuAnchor => A,
      background: Color = Color.Transparent,
      curve: Float = radius,
      fillRow: Boolean = false,
  )(child: View[A]): View[A] =
    stack(child).keyed(id).onActivate(open).pressable.behind { (c, r, s) =>
      val highlight = s.hover * .09f + s.depression.max(0) * .08f
      // A grouped row takes its outer corners from the card but keeps its own focus ring.
      val fillRadius = if (fillRow) 0f else curve
      c.rect(r, background, fillRadius)
      c.rect(r, text.opacity(highlight), fillRadius)
      if (s.focusVisible) c.rect(r.inset(1), accent, curve, 1.5f)
    }

  def iconButton[A](
      id: String,
      path: String,
      action: A,
      hint: String,
      color: Color = text,
      background: Color = Color.Transparent,
      side: Float = 36,
      glyph: Float = 19,
  ): View[A] =
    button(id, action, background, side / 2)(icon(path, glyph, color)).size(side, side).tip(hint)

  def switch[A](id: String, enabled: Boolean)(change: Boolean => A): View[A] =
    switchTrack(enabled).keyed(id).pressable.onClick(change(!enabled))

  /** For labeled toggles where a parent button owns the whole hit area. */
  def switchTrack(enabled: Boolean): View[Nothing] =
    paint(42, 30) { (c, r, s) =>
      val track = r.center(38, 22)
      val on = s.value
      c.rect(track, muted.opacity(.24f).mix(accent, on), 11)
      val x = track.x + 11 + on * 16
      c.circle(x, r.cy, 12, text.fade(.14f * s.hover))
      c.circle(x, r.cy, 7 - s.depression, text.mix(ink, on))
      if (s.focusVisible) c.rect(track.inset(-2), accent, 14, 1)
    }.size(42, 30).elasticValue(if (enabled) 1 else 0)

  def timeWheels[A](inset: Float, dense: Boolean)(columns: View[A]*): View[A] = {
    val separator = paint(12, 32) { (c, r, _) =>
      c.circle(r.cx, r.cy - 5, 1.8f, muted)
      c.circle(r.cx, r.cy + 5, 1.8f, muted)
    }.width(12)
    val items = columns.toVector.flatMap(col => Vector(separator, col)).tail
    row(6)(items*)
      .pad(inset, 4)
      .height(if (dense) 102 else 110)
      .behind { (c, r, _) =>
        c.rect(r.center(r.w - 16, NumberWheel.band), accent.opacity(.16f), 10)
      }
      .surface(surface, radius)
  }

  def durationPicker[A](
      seconds: Int,
      hours: Int,
      size: Float,
      dense: Boolean,
      units: (String, String, String),
      font: Font,
  )(change: Int => A): View[A] = {
    def digits(id: String, step: Int, limit: Int): View[A] = {
      val current = seconds / step % limit
      numberWheel(id, current, limit, size)(n => change(seconds + (n - current) * step)).grow()
    }
    val picker = timeWheels(8, dense)(
      digits("hour", 3600, hours),
      digits("minute", 60, 60),
      digits("second", 1, 60),
    )
    def caption(text: String) = label(text, font, muted, Align.Center).grow()
    val labels = row(6)(
      caption(units._1),
      box(12, 0),
      caption(units._2),
      box(12, 0),
      caption(units._3),
    ).pad(8, 0)
    column(5)(labels, picker)
  }

  def numberWheel[A](id: String, value: Int, limit: Int, size: Float)(change: Int => A): View[A] = {
    val dial = paint(64, 102) { (c, r, s) =>
      val band = r.center(r.w.min(78), NumberWheel.band)
      val selected = s.focusVisible
      if (selected) c.rect(band, accent, 10)
      else c.rect(band, text.opacity(s.hover * .07f), 10)
      val center = s.value.round
      c.fadeEdges(r, 12, 12) {
        for (i <- center - 2 to center + 2) {
          val distance = s.value - i
          val y = distance * NumberWheel.pitch
          val strength = (1 - distance.abs).max(0)
          val font = Font(
            (17 + (size - 17) * strength).round.toFloat,
            if (strength > .5f) 650 else 500,
            mono = true,
          )
          val number = Math.floorMod(i, limit)
          val color = muted.mix(if (selected) ink else text, strength)
          c.text(f"$number%02d", r.offset(0, y), font, color, Align.Center)
        }
      }
    }.keyed(id).value(value.toFloat, animate = false).clip
    dial.copy(events = Events(number = Some(WheelInput(limit, change))))
  }

  def slider[A](
      id: String,
      amount: Float,
      tint: Color = accent,
      step: Float = .05f,
      continuous: Boolean = true,
  )(change: Float => A): View[A] =
    sliderWithGesture(id, amount, step, tint, continuous)((value, _) => change(value))

  /** Use when the caller groups edits into undo steps. Keyboard and wheel changes have no pointer
   *  gesture and can use a repeat timeout.
   */
  def sliderWithGesture[A](
      id: String,
      amount: Float,
      step: Float,
      tint: Color = accent,
      continuous: Boolean = true,
  )(change: (Float, Option[SliderGesture]) => A): View[A] = {
    val control = paint(110, 30) { (c, r, s) =>
      val track = r.center((r.w - 20).max(0), 6)
      val x = track.x + track.w * s.value
      c.rect(track, muted.opacity(.22f), 3)
      c.rect(track.copy(w = x - track.x), tint, 3)
      val strength = if (s.pressed || s.focusVisible) 1f else s.hover
      c.circle(x, r.cy, 11, tint.fade(.2f * strength))
      c.circle(x, r.cy, 6.5f + strength, tint)
    }.keyed(id).value(amount.max(0).min(1))
    control.copy(events = Events(range = Some(RangeInput(10, step, continuous, change))))
  }

  def colorSlider[A](id: String, value: Int, low: Color, high: Color)(change: Int => A): View[A] = {
    val control = paint(110, 32) { (c, r, s) =>
      val track = r.center((r.w - 20).max(0), 9)
      c.gradient(track.origin, Point(track.right, track.y), low, high) {
        c.rect(track, Color.White, 5)
      }
      c.rect(track, text.opacity(.17f), 5, 1)
      val x = track.x + track.w * s.value
      val radius = if (s.pressed || s.focusVisible) 10f else 8f + s.hover
      c.circle(x, r.cy, radius + 1, Color.Black.opacity(.52f))
      c.circle(x, r.cy, radius, Color.White)
      c.circle(x, r.cy, radius - 2, low.mix(high, s.value))
      if (s.focusVisible) c.rect(r.inset(1), accent, 9, 1.5f)
    }.keyed(id).value(value / 255f, animate = false)
    val range = RangeInput(10, 1f / 255, true, (v, _) => change((v * 255).round))
    control.copy(events = Events(range = Some(range)))
  }

  def textField[A](
      id: String,
      content: String,
      placeholder: String,
      font: Font = Font(16),
      secret: Boolean = false,
      maxLength: Int = Editing.limit,
  )(
      change: String => A
  ): View[A] = {
    val editor = Editor(content, font, change, secret, maxLength)
    val visible = editor.display
    val field = paint(160, 42) { (c, r, s) =>
      val inner = s.padding.inside(r)
      c.saved {
        c.clip(inner)
        val composing = s.preedit.nonEmpty
        val before = visible.take(if (composing) s.caret.min(s.anchor) else s.caret)
        val display =
          if (composing) before + s.preedit.text + visible.drop(s.caret.max(s.anchor)) else visible
        if (display.isEmpty) c.text(placeholder, inner, font, muted)
        val caret = c.width(before + s.preedit.prefix, font)
        val total = c.width(display, font)
        val offset = (caret - inner.w + 2).max(0)
        val selection = if (composing) s.preedit.cursor != s.preedit.anchor else s.caret != s.anchor
        if (s.focused && selection) {
          val to =
            if (composing) before + s.preedit.text.take(s.preedit.anchor)
            else visible.take(s.anchor)
          val anchor = c.width(to, font)
          c.rect(
            Rect(
              inner.x + anchor.min(caret) - offset,
              r.cy - font.size * .7f,
              (anchor - caret).abs,
              font.size * 1.4f,
            ),
            accent.opacity(.28f),
            3,
          )
        }
        if (display.nonEmpty)
          c.text(display, Rect(inner.x - offset, inner.y, total + 1, inner.h), font, text)
        if (s.preedit.nonEmpty) {
          val start = c.width(before, font)
          val end = c.width(before + s.preedit.text, font)
          c.rect(
            Rect(inner.x + start - offset, r.cy + font.size * .68f, end - start, 1.5f),
            accent,
          )
        }
        if (s.focused && s.preedit.visible && (!composing || !selection))
          c.rect(
            Rect(inner.x + caret - offset, r.cy - font.size * .62f, 1.6f, font.size * 1.24f),
            accent,
            1,
          )
      }
    }.keyed(id).pad(4, 0)
    field.copy(events = Events(editor = Some(editor)))
  }

  def meter(amount: Float, tint: Color = accent, thickness: Float = 5): View[Nothing] =
    paint(64, thickness) { (c, r, s) =>
      val track = r.center(r.w, thickness)
      c.rect(track, tint.opacity(.15f), thickness / 2)
      c.rect(track.copy(w = track.w * s.value), tint, thickness / 2)
    }.value(amount.max(0).min(1))

  def ring(
      amount: Float,
      side: Float,
      tint: Color,
      stroke: Float = 3,
      animate: Boolean = true,
  ): View[Nothing] =
    paint(side, side) { (c, r, s) =>
      val track = r.center(side, side).inset(stroke / 2)
      c.circle(track.cx, track.cy, track.w / 2, tint.fade(.17f), stroke)
      c.arc(track, -90, 360 * s.value, tint, stroke)
    }.size(side, side).value(amount.max(0).min(1), animate)
}
