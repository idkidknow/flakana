package imgv

import cats.effect.IO
import Palette.*

private final class Preferences(v: Viewer)
    extends DialogPanel(v, "Settings", 560, 678) {
  private var draft = viewer.settings
  private var layer = viewer.view.layer
  private var defaultLayer = layer
  private var hex = Option.empty[String]
  private def style = draft.style(layer)
  private def edit(s: Style): Unit =
    draft = if (layer) draft.copy(layer = s) else draft.copy(window = s)

  override protected def accept: IO[Unit] =
    if (hex.exists(_.length != 6))
      IO(message("Enter six hex digits for the border color.", true))
    else
      attempt(IO.blocking(Settings.write(Settings.path, draft.encode)) *> IO {
        viewer.settings = draft
        close()
      })

  override protected def shortcut(code: Int, ch: Int): IO[Unit] = hex match {
    case Some(s) if code == 0xff08 => IO { hex = Some(s.dropRight(1)) }
    case Some(s) if Character.digit(ch, 16) >= 0 =>
      IO {
        val next = (if (s.length == 6) "" else s) + ch.toChar.toUpper
        hex = Some(next)
        if (next.length == 6) {
          edit(style.copy(color = Integer.parseInt(next, 16)))
          message("")
        }
      }
    case _ => super.shortcut(code, ch)
  }

  private def modes(c: Canvas, b: Box, name: String, selectedLayer: Boolean)(
      set: Boolean => Unit
  ): Unit = {
    c.rect(b, card, 10)
    val tab = Box(b.x + 3, b.y + 3, (b.w - 8) / 2, b.h - 6)
    button(
      c,
      tab,
      "Window",
      active = !selectedLayer,
      flat = true,
      id = name + "-window",
    )(IO(set(false)))
    button(
      c,
      tab.copy(x = tab.right + 2),
      "Layer shell",
      active = selectedLayer,
      flat = true,
      id = name + "-layer",
    )(IO(set(true)))
  }

  private def slider(
      c: Canvas,
      top: Double,
      name: String,
      value: Int,
      max: Int,
      unit: String,
  )(set: Int => Unit): Unit = {
    val b = Box(170, top, width - 276, 38)
    val fraction = value.toDouble / max
    hit(
      name,
      b,
      Some(p => set((clamp((p.x - b.x) / b.w, 0, 1) * max).round.toInt)),
      Some(step => set((value + step).max(0).min(max))),
    )(IO.unit)
    c.label(Box(34, top, 128, 38), name)
    c.rect(Box(b.x, b.center.y - 2, b.w, 4), hover, 2)
    c.rect(Box(b.x, b.center.y - 2, b.w * fraction, 4), accent, 2)
    val thumb = Box(b.x + b.w * fraction - 7, b.center.y - 7, 14, 14)
    if (hot(b)) c.rect(thumb.expand(5), accent, 12, 0.16)
    c.rect(thumb, accent, 7)
    c.label(
      Box(b.right + 10, top, 62, 38),
      s"$value$unit",
      muted,
      14,
      end = true,
    )
  }

  private def preview(c: Canvas, y: Double): Unit = {
    val s = style
    val b = Box(24, y, width - 48, 98)
    c.rect(b, 0x303743, 10)
    val frame = Box(width / 2 - 76, y + 19, 152, 60)
    if (s.shadow > 0) {
      val spread = s.shadow * 0.5
      for (i <- 20 to 1 by -1) {
        val r = i * spread / 20
        c.rect(frame.expand(r), 0, r, s.opacity / 100.0 * (21 - i) / 170)
      }
    }
    if (s.border > 0) c.rect(frame, s.color)
    val inner = frame.expand(-s.border * 0.65)
    c.rect(inner, base)
    c.label(inner, "imgv", muted, 16, true, true)
  }

  protected def body(c: Canvas): Unit = {
    scrollable(c, Box(1, 64, width - 2, footer - 64)) { top =>
      modes(c, Box(24, top + 16, width - 48, 42), "style", layer) { target =>
        layer = target
        hex = None
        message("")
      }
      preview(c, top + 72)
      slider(c, top + 182, "Border width", style.border, 12, " px")(n =>
        edit(style.copy(border = n))
      )
      val row = top + 223
      c.label(Box(34, row, 128, 36), "Border color")
      val colors =
        List(0x121417, 0x59606c, 0xf3f5fa, 0x86e4d2, 0xa7b9fb, 0xffb293)
      colors.zipWithIndex.foreach { (color, i) =>
        val size = ((width - 298) / colors.size).min(34)
        val b = Box(164 + size * i, row + (36 - size) / 2, size, size)
        val dot = Box(b.center.x - 10, b.center.y - 10, 20, 20)
        hit("color" + i, b)(IO {
          hex = None
          edit(style.copy(color = color))
          message("")
        })
        if (style.color == color || hot(b))
          c.rect(dot.expand(3), if (hot(b)) text else accent, 13)
        c.rect(dot.expand(2), base, 12)
        c.rect(dot, color, 10)
      }
      val field = Box(width - 130, row + 2, 96, 32)
      val code = hex.getOrElse(f"${style.color}%06X")
      button(
        c,
        field,
        "#" + code + (if (hex.isDefined && code.length < 6) "│" else ""),
        active = hex.nonEmpty,
        id = "hex",
      )(IO { hex = Some(code) })
      slider(c, top + 266, "Shadow size", style.shadow, 48, " px")(n =>
        edit(style.copy(shadow = n))
      )
      slider(c, top + 308, "Opacity", style.opacity, 100, "%")(n =>
        edit(style.copy(opacity = n))
      )

      val toggle = Box(24, top + 360, width - 48, 52)
      hit("filename", toggle)(IO {
        draft = draft.copy(filename = !draft.filename)
      })
      c.rect(toggle, if (hot(toggle)) control else card, 10)
      c.label(
        Box(38, toggle.y, toggle.w - 80, 52),
        "Show filename on open and hover",
      )
      val track = Box(toggle.right - 58, toggle.y + 14, 44, 24)
      c.rect(track, if (draft.filename) accent else hover, 12)
      c.rect(
        Box(track.x + (if (draft.filename) 23 else 3), track.y + 3, 18, 18),
        if (draft.filename) ink else text,
        9,
      )

      c.label(
        Box(24, top + 427, width - 48, 26),
        "Default image viewer",
        text,
        15,
        true,
      )
      status(
        c,
        Box(24, top + 453, width - 48, 23),
        "Applies immediately to supported image formats.",
      )
      modes(c, Box(24, top + 485, width - 228, 40), "default", defaultLayer)(
        value => defaultLayer = value
      )
      button(c, Box(width - 190, top + 485, 166, 40), "Set as default") {
        attempt(IO.blocking(Settings.setDefault(defaultLayer)) *> IO {
          message("Default updated in mimeapps.list")
        })
      }
      541
    }
    if (failed && notice.nonEmpty) {
      status(c, Box(24, footer + 16, width - 316, 40), "")
      button(
        c,
        Box(width - 285, footer + 16, 32, 40),
        "✕",
        flat = true,
        id = "dismiss",
      )(IO(message("")))
    } else
      button(c, Box(20, footer + 16, 80, 40), "Reset", flat = true)(IO {
        draft = Settings()
        hex = None
        message("")
      })
    button(c, Box(width - 230, footer + 16, 96, 40), "Cancel")(IO(close()))
    button(c, Box(width - 122, footer + 16, 98, 40), "Save", primary = true)(
      accept
    )
  }
}
