package waike.shell.preferences

import waike.config.Field
import waike.graphics.*
import waike.shell.Icons
import waike.ui.View
import waike.ui.View.*
import waike.shell.preferences.Edit.*

private[preferences] final class SettingsPopup(form: Form, menu: SettingsMenu) {
  import form.*
  private val compact = form.width < 290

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
      val action = if (selected) DismissMenu else MoveModule(module, zone)
      option(
        ListPages.rowKey(module) + "-" + zone.fold("off")(_.toString),
        caption,
        "",
        action,
        selected,
      ).enabled(zone.nonEmpty || selected || groups.all.size > 1)
    }
  }

  private def inheritance(field: Field[?]): Vector[View[Edit]] = {
    val info = new FieldInfo(field, prefs, words)
    val canRestore = field.changed(prefs) && !field.inherited(prefs.configured)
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

  private def screensMenu: Vector[View[Edit]] = screens.map { name =>
    val active = name == output
    val tint = if (active) p.accent else p.text
    widgets
      .button(
        "pick-display-" + name,
        Screen(name),
        if (active) p.accent.opacity(.11f) else Color.Transparent,
        10,
      )(
        row(8)(
          icon(Icons.monitor, 16, tint),
          label(displayName(name), body, tint, keepEnd = true).grow(),
          if (active) icon(Icons.check, 15, tint) else box(0, 0),
        ).pad(10, 0)
      )
      .height(37)
      .tip(displayName(name))
  }

  private def idleTimes(field: Field[Int]): Vector[View[Edit]] = {
    val current = field.get(prefs)
    val choices = ServicesPage.presets.map { seconds =>
      val active = current == seconds
      option(
        "idle-option-" + seconds,
        Catalog.idleDuration(seconds, words),
        "",
        if (active) DismissMenu else Change(field, seconds),
        active,
      )
    }
    val custom = !ServicesPage.presets.contains(current)
    choices :+ option(
      "idle-custom",
      words("Custom…", "自定义…"),
      if (custom) Catalog.idleDuration(current, words) else "",
      CustomIdle(field),
      custom,
    )
  }

  private def more: Vector[View[Edit]] = {
    def item(id: String, glyph: String, caption: String, edit: Edit) =
      widgets
        .button(id, edit, curve = 10)(
          row(9)(icon(glyph, 16, p.muted), label(caption, Font(13, 550), p.text).grow()).pad(10, 0)
        )
        .height(37)
        .tip(caption)

    val copy = Option.when(editor.page != Page.Wallpaper && state.connected.exists(_ != output)) {
      val caption = editor.pane match {
        case Pane.Customize(_) => words("Copy module settings to other displays", "复制模块设置到其他屏幕")
        case _ => words("Copy layout to other displays", "复制布局到其他屏幕")
      }
      item("copy-outputs", Icons.copy, caption, CopyToOthers)
        .enabled(editor.copied(state.connected) != prefs)
    }
    Vector(
      item("display-profiles", Icons.sliders, words("Display profiles", "屏幕配置"), Profiles),
      item(
        "add-display",
        Icons.plus,
        words("Set up an offline display", "配置离线屏幕"),
        Input(InputTarget.Connector),
      ),
    ) ++ copy
  }

  def view(area: Size, close: Rect): View[Edit] = {
    val (items, preferredWidth, preferredHeight) = menu match {
      case SettingsMenu.Inheritance(field, _) =>
        val entries = inheritance(field)
        (entries, 294f, if (entries.size > 4) 192f else 148f)
      case SettingsMenu.IdleTime(field, _) =>
        val entries = idleTimes(field)
        (entries, 198f, entries.size * 40f + 11)
      case SettingsMenu.Placement(module, _) => (placement(module), 182f, 202f)
      case SettingsMenu.Displays(_) => (screensMenu, 243f, screens.size * 40f + 11)
      case SettingsMenu.More(_) =>
        val entries = more
        (entries, if (prefs.settings.language.chinese) 219f else 305f, entries.size * 40f + 11)
    }
    val w = (area.w - 16).max(1).min(preferredWidth)
    val at = menu.anchor.point
    val x = at.x.min(area.w - w - 8).max(8)
    val anchored =
      !menu.isInstanceOf[SettingsMenu.Inheritance] || menu.anchor.keyboardFocus.nonEmpty
    val gap = if (anchored) 6 else 18
    val below = area.h - at.y - gap - 8
    val limit = menu match {
      case _: SettingsMenu.Displays if below >= 131 => below
      case _: SettingsMenu.IdleTime => below.max(at.y - 34 - gap - 8).max(171).min(area.h - 16)
      case _ => area.h - 16
    }
    val h = limit.max(1).min(preferredHeight)
    val above = at.y - h - gap - (if (anchored) 34 else 0)
    val y =
      (if (h <= below) at.y + gap else above).max(8).min(area.h - h - 8)
    val contents =
      if (h >= preferredHeight) column(3)(items*)
      else if (menu.isInstanceOf[SettingsMenu.IdleTime]) {
        // Keep custom durations within reach even if only three presets fit.
        val presets = column(3)(items.init*).scroll("popup-options").fadeEdges.grow()
        column(3)(
          presets,
          items.last.behind { (c, r, _) =>
            c.line(r.x + 6, r.y - 1, r.right - 6, r.y - 1, p.line, 1)
          },
        )
      } else column(3)(items*).scroll("popup-options").fadeEdges
    val menuView = contents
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
        Some(if (close.offset(r.x, r.y).contains(point)) Close else DismissMenu)
      )
      .onSecondary(DismissMenu)
      .onMiddle(DismissMenu)
  }
}
