package waike.shell.preferences

import waike.graphics.*
import waike.shell.Icons
import waike.ui.View
import waike.ui.View.*
import waike.shell.preferences.Edit.*

private[preferences] final class FieldPopup(form: Form, menu: FieldMenu) {
  import form.*
  private val field = menu.field
  private val info = new FieldInfo(field, prefs, words)
  private val compact = form.width < 290
  private lazy val canRestore = field.changed(prefs) && !field.inherited(prefs.configured)

  private def option(
      id: String,
      caption: String,
      detail: String,
      action: Edit,
      selected: Boolean = false,
      glyph: String = Icons.check,
  ): View[Edit] = {
    val tint = if (selected) p.accent else p.text
    val mark = if (selected || glyph == Icons.reset) icon(glyph, 15, tint) else box(15, 15)
    widgets
      .button(id, action, if (selected) p.accent.opacity(.11f) else Color.Transparent, 10)(
        row(8)(
          mark,
          label(caption, Font(if (compact) 12 else 13, 560), tint),
          label(detail, small, if (selected) p.accent else p.muted, Align.End).grow(),
        ).pad(if (compact) 7 else 10, 0)
      )
      .height(37)
      .tip(if (detail.length > (if (compact) 8 else 14)) detail else "")
  }

  private def placement(module: waike.config.Module): Vector[View[Edit]] = {
    val groups = display.groups.get(prefs)
    val current = groups.section(module)
    val title = row()(label(Catalog.name(module)(words), body, p.text).grow()).pad(10, 0).height(28)
    title +: ListPages.positions(form).map { (zone, caption, _) =>
      val selected = current == zone
      val action = if (selected) DismissField else MoveModule(module, zone)
      option(
        ListPages.rowKey(module) + "-" + zone.fold("off")(_.toString),
        caption,
        "",
        action,
        selected,
      ).enabled(zone.nonEmpty || selected || groups.all.size > 1)
    }
  }

  private def inheritance: Vector[View[Edit]] = {
    val name = row(8)(
      label(title(field), body, p.text).grow(),
      label(output, small, p.muted).wrapWidth,
    ).height(22)
    val header = column(1)(
      name,
      label(field.key, small, p.muted),
    ).pad(10, 4).height(48)
    val follow =
      option("field-follow", info.follow, info.defaultValue, Inherit(field, true), info.inherited)
    val pin =
      option("field-pin", info.independent, info.value, Inherit(field, false), !info.inherited)
    val divider = box(0, 1).height(1).surface(p.line, 0)
    val reset =
      if (canRestore)
        Vector(
          divider,
          option(
            "field-restore",
            info.resetLabel,
            info.resetValue,
            Restore(field),
            glyph = Icons.reset,
          ),
        )
      else Vector.empty
    Vector(header, divider, follow, pin) ++ reset
  }

  def view(area: Size, close: Rect): View[Edit] = {
    val moving = menu.module.isDefined
    val items = menu.module.fold(inheritance)(placement)
    val w = (area.w - 16).max(1).min(if (moving) 182 else 294)
    val h = (area.h - 16).max(1).min(if (moving) 202 else if (canRestore) 192 else 148)
    val at = menu.anchor.point
    val x = at.x.min(area.w - w - 8).max(8)
    val gap = if (moving || menu.anchor.keyboardFocus.nonEmpty) 6 else 18
    val above = at.y - h - gap - (if (moving) 30 else 0)
    val y =
      (if (at.y + h + gap + 8 <= area.h) at.y + gap else above).max(8).min(area.h - h - 8)
    val menuView = column(3)(items*)
      .pad(7)
      .behind { (c, r, _) =>
        c.shadow(9)(c.rect(r.offset(0, 4), Color.Black.opacity(.30f), 16))
        c.rect(r, p.surface, 16)
        c.rect(r.inset(.5f), p.text.opacity(.15f), 16, 1)
      }
      .size(w, h)
      .at(x, y)
      .keyed("field-menu")
      .appearFrom(if (y > at.y) -6 else 6)
      .pointerAction((_, _) => None)
    stack(menuView)
      .keyed("field-overlay")
      .pointerAction((r, point) =>
        Some(if (close.offset(r.x, r.y).contains(point)) Close else DismissField)
      )
      .onSecondary(DismissField)
      .onMiddle(DismissField)
  }
}
