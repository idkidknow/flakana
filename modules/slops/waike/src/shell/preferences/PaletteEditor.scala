package waike.shell.preferences

import waike.config.{Fields, Preferences, Scheme, Tone}
import waike.graphics.*
import waike.shell.Icons
import waike.ui.{Insets, Palette, View}
import waike.ui.View.*
import waike.shell.preferences.Edit.*

/** Keep incomplete hex input and the last valid preview separate. A save is one undo step. */
final case class PaletteDraft(
    name: String,
    colors: Palette,
    tone: Tone,
    hex: String,
    deleting: Boolean = false,
) {
  def select(role: Tone): PaletteDraft =
    copy(tone = role, hex = role.get(colors).hex, deleting = false)

  private def parse(text: String) = Color.parse("#" + text.trim.stripPrefix("#"))
  def validColor: Boolean = parse(hex).isDefined
  def input(text: String): PaletteDraft =
    copy(hex = text, colors = parse(text).fold(colors)(tone.set(colors, _)), deleting = false)

  def validName(p: Preferences): Boolean = Scheme.validName(name) &&
    !p.settings.theme.palettes.exists(s => s.id == name && s.id != p.settings.theme.preset)

  def commit(p: Preferences, delete: Boolean): Option[Preferences] = {
    val theme = p.settings.theme
    if (Fields.scheme.locked(p) || Fields.palettes.locked(p)) None
    else if (delete) theme.custom.filter(_ => deleting).map { active =>
      Fields.palettes.set(p, theme.palettes.filterNot(_ == active))
    }
    else if (!deleting && validName(p) && validColor) {
      val next = (theme.palettes.filterNot(_.id == name) :+ Scheme(name, colors)).sortBy(_.id)
      Some(Fields.scheme.set(Fields.palettes.set(p, next), name))
    } else None
  }
}

object PaletteDraft {
  def start(p: Preferences): PaletteDraft = {
    val theme = p.settings.theme
    val colors = theme.colors
    val name = theme.custom.fold {
      val prefix = if (p.settings.language.chinese) "自定义 " else "Custom "
      val taken = theme.schemes.map(_.id).toSet
      Iterator.from(1).map(prefix + _).find(n => !taken(n)).get
    }(_.id)
    PaletteDraft(name, colors, Tone.Accent, colors.accent.hex)
  }
}

private[preferences] final class PaletteEditor(form: Form, draft: PaletteDraft) {
  import form.*
  private val colors = draft.colors
  private val active = prefs.settings.theme.custom
  private val original = prefs.settings.theme.colors
  private val selected = draft.tone.get(colors)
  private val validName = draft.validName(prefs)
  private val mono = Font(14, 550, mono = true)

  private def name(t: Tone): String = t match {
    case Tone.Base => words("Base", "背景")
    case Tone.Surface => words("Surface", "卡片")
    case Tone.Text => words("Text", "正文")
    case Tone.Muted => words("Muted", "次要文字")
    case Tone.Accent => words("Accent", "强调色")
    case Tone.Secondary => words("Secondary", "辅助色")
    case Tone.Warm => words("Warm", "暖色")
    case Tone.Danger => words("Alert", "警示色")
  }

  private def sample: View[Nothing] = {
    val clock = column(1)(
      label("09:41", Font(24, 650), colors.text),
      row(10)(
        icon(Icons.sun, 17, colors.warm),
        paint(18, 18) { (c, r, _) =>
          c.icon(Icons.bell, r, colors.secondary)
          c.circle(r.right - 2, r.y + 2, 4, colors.danger)
        },
      ),
    ).width(78).wrapHeight
    val timer = row(10)(
      icon(Icons.timer, 21, colors.secondary),
      column(2)(
        label(words.timer, small, colors.muted),
        label("05:00", Font(18, 650), colors.text),
      ).wrapHeight.grow(),
      stack(icon(Icons.play, 16, colors.ink, 0)).size(34, 34).surface(colors.accent, 17),
    ).pad(12, 0).height(70).surface(colors.surface, 13)
    row(8)(if (tiny) box(0, 0) else clock, timer.grow())
      .pad(if (tiny) 8 else 18, 12)
      .height(94)
      .surface(colors.base, 18, p.text.opacity(.14f))
  }

  private val showHex = !short && width >= 395
  private def role(t: Tone): View[Edit] = {
    val value = t.get(colors)
    val current = draft.tone == t
    val color = value.foreground
    val mark = if (current) icon(Icons.check, 15, color) else box(0, 0)
    val title = label(name(t), small, color, Align.Center)
    val caption =
      if (showHex)
        column(2)(
          title,
          label(value.hex, Font(12, 500, mono = true), color, Align.Center),
        ).wrapHeight
      else title
    widgets
      .button("tone-" + t.key, UpdatePalette(draft.select(t)), value, 11)(
        row(2)(caption.grow(), mark)
          .pad(6, 0)
          .surface(Color.Transparent, 11, p.text.opacity(.16f))
      )
      .tip(t.key + "  " + value.hex)
      .grow()
  }

  private def roles: View[Edit] = {
    val columns = if (width < 395) 2 else 4
    column(7)(
      Tone.values.toVector
        .grouped(columns)
        .map { ts =>
          row(7)(ts.map(role)*).height(if (showHex) 56 else 42)
        }
        .toVector*
    )
  }

  private def channel(key: String, shift: Int): View[Edit] = {
    val value = (selected.argb >>> shift) & 255
    def withValue(n: Int) = Color.rgb((selected.argb & ~(255 << shift)) | (n << shift))
    row(8)(
      label(key, mono, p.muted).width(14),
      widgets
        .colorSlider("palette-" + key, value, withValue(0), withValue(255))(n =>
          UpdatePalette(draft.input(withValue(n).hex))
        )
        .grow(),
      label(value.toString, mono, p.text, Align.End).width(33),
    ).height(32)
  }

  private def picker: View[Edit] = {
    val input = widgets
      .textField("palette-hex", draft.hex, "#RRGGBB", mono)(text =>
        UpdatePalette(draft.input(text))
      )
      .pad(6, 0)
      .width(110)
      .surface(p.base, 9, if (draft.validColor) p.line else p.danger)
    val reset = symbol(
      "reset-tone",
      Icons.reset,
      UpdatePalette(draft.input(draft.tone.get(original).hex)),
      words("Restore this color", "还原此颜色"),
      30,
      p.accent,
    ).enabled(selected != draft.tone.get(original) || !draft.validColor)
    column(4)(
      row(7)(label(name(draft.tone), body, p.text).grow(), input, reset).height(35),
      channel("R", 16),
      channel("G", 8),
      channel("B", 0),
    ).pad(inset, 10).surface(p.surface, widgets.radius)
  }

  private def hint: View[Nothing] = {
    val (weakest, ratio) = Tone.values.iterator
      .filterNot(t => t == Tone.Base || t == Tone.Surface)
      .map { t =>
        val foreground = t.get(colors)
        t -> foreground.contrast(colors.base).min(foreground.contrast(colors.surface))
      }
      .minBy(_._2)
    val score = f"$ratio%.2f:1"
    val (text, tint) =
      if (draft.deleting)
        (words("Delete ", "删除 ") + active.fold("")(_.id) + words("?", "？"), p.danger)
      else if (!validName)
        (words("Choose a unique name (1–64 characters)", "请使用未占用的名称（1–64 个字符）"), p.danger)
      else if (!draft.validColor) (words("Enter a color as #RRGGBB", "请输入 #RRGGBB 格式的颜色"), p.danger)
      else if (ratio < 4.5)
        (words("Low contrast", "对比度偏低") + " · " + name(weakest) + "  " + score, p.warm)
      else (words("Minimum contrast", "最低对比度") + " · " + name(weakest) + "  " + score, p.muted)
    label(text, small, tint).height(20).tip(text)
  }

  private def actions: View[Edit] = {
    if (draft.deleting)
      row(8)(
        action("keep-palette", words.cancel, UpdatePalette(draft.copy(deleting = false))).grow(),
        widgets
          .button("delete-palette", DeletePalette, p.danger)(
            label(words("Delete palette", "确认删除"), body, p.danger.foreground, Align.Center)
          )
          .grow(),
      ).height(38)
    else {
      val delete = active.map { s =>
        symbol(
          "remove-palette",
          Icons.clear,
          UpdatePalette(draft.copy(deleting = true)),
          words("Delete ", "删除 ") + s.id,
          38,
          p.danger,
          p.surface,
        )
      }
      val title =
        if (active.exists(_.id != draft.name)) words("Save as", "另存为")
        else words("Save & apply", "保存并应用")
      val save = widgets
        .button("save-palette", SavePalette, p.accent)(
          label(title, body, p.ink, Align.Center).pad(10, 0)
        )
        .height(38)
        .enabled(validName && draft.validColor)
      row(8)(
        (delete.toVector ++ Vector(space, action("cancel-palette", words.cancel, Back), save))*
      ).height(38)
    }
  }

  def view: View[Edit] = {
    val field = widgets
      .textField("palette-name", draft.name, words("Palette name", "配色名称"), body)(text =>
        UpdatePalette(draft.copy(name = text, deleting = false))
      )
      .pad(8, 0)
      .surface(p.surface, 10, if (validName) Color.Transparent else p.danger)
      .grow()
    val title = row(12)(label(words("Name", "名称"), body, p.text), field).height(40)
    val content = column(if (short) 10 else 16)(title, sample, roles, picker)
    val footer = column(8)(hint, actions).pad(Insets(0, 0, 9, 0))
    column(10)(scroll(content), footer).grow()
  }
}
