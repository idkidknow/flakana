package waike.shell.preferences

import waike.config.*
import waike.graphics.*
import waike.shell.{Icons, TrayIcon}
import waike.shell.preferences.Edit.*
import waike.ui.{Insets, View}
import waike.ui.View.*

private[preferences] final class ReviewRow(form: Form, field: Field[?]) {
  import form.*

  private val id = SystemPages.reviewId(field)
  // Restoring just this row may pick up a locally edited default.
  private val restored = field.reset(prefs)
  private val before = field.get(restored)
  private val after = field.get(prefs)
  private val expanded = editor.changeExpanded(field)

  private lazy val zones = ListPages.positions(form).map((zone, text, _) => zone -> text).toMap
  private def position(g: Groups, m: Module): String = {
    val zone = g.section(m)
    zones(zone) + zone.fold("")(z => " " + (g(z).indexOf(m) + 1))
  }
  // A single move can shift several neighbours. Only name the module if the move is unambiguous.
  private val singleMove = (before, after) match {
    case (a: Groups, b: Groups) if a != b =>
      (a.all ++ b.all).distinct.filter { m =>
        b.section(m).fold(a.remove(m))(z => a.place(m, z, b(z).indexOf(m))) == b
      } match {
        case Vector(m) => Some(m)
        case _ => None
      }
    case _ => None
  }
  private val name =
    singleMove.fold(title(field))(m => title(field) + " · " + Catalog.name(m)(words))

  private def summary(source: Preferences): String = {
    def count(n: Int, unit: String, zh: String): String =
      words(if (n == 1) s"1 $unit" else s"$n ${unit}s", s"$n $zh")
    field.get(source) match {
      case g: Groups => singleMove.fold(count(g.all.size, "module", "个模块"))(position(g, _))
      case list: Playlist => count(list.items.size, "image", "张壁纸")
      case pool: Transitions => Catalog.transitions(pool, words)
      case xs: Vector[?] if field == Fields.palettes => count(xs.size, "palette", "套配色")
      case xs: Vector[?] if field == Fields.favorites || field == Fields.mutedApps =>
        count(xs.size, "app", "个应用")
      case _ => Catalog.format(field, source, words)
    }
  }

  private def modules(a: Groups, b: Groups): Vector[String] = {
    def names(items: Vector[Module]) =
      if (items.isEmpty) words("Empty", "空")
      else items.map(Catalog.name(_)(words)).mkString(" · ")
    Group.values.toVector.collect {
      case zone if a(zone) != b(zone) =>
        s"${zones(Some(zone))}   ${names(a(zone))} → ${names(b(zone))}"
    }
  }

  private def rule(r: NotificationRule): String = Vector(
    Some(r.app),
    Option.when(r.category.nonEmpty)(r.category),
    r.urgency.map(Catalog.urgency(_, words)),
    Some(Catalog.delivery(r.delivery, words)),
    Option.when(r.seconds > 0)(words(s"${r.seconds} s", s"${r.seconds} 秒")),
    Option.unless(r.preview)(words("No preview", "不预览")),
    Option.unless(r.sound)(words("Silent", "无提示音")),
    Option.unless(r.archive)(words("Discard on expiry", "过期不保留")),
  ).flatten.mkString(" · ")

  private def command(args: List[String]): String =
    if (args.isEmpty) words("Hidden", "隐藏") else ujson.write(ujson.Arr.from(args))

  private def detailLines: Vector[String] = {
    import Catalog.listChanges
    def image(b: Background) = b match {
      case _: Background.Image => b.source
      case _ => Catalog.background(b, words)
    }
    def shortcut(s: Shortcut) =
      Vector(s.name, command(s.command), s.description, s.icon, s.keywords.mkString(", "))
        .filter(_.nonEmpty)
        .mkString(" · ")
    def palette(s: Scheme) =
      (s.id +: Tone.values.toVector.map(t => s"${t.key} ${t.get(s.colors).hex}")).mkString(" · ")
    def locks(p: Preferences) =
      p.settings.gui.outputs.toVector.sortBy(_._1).flatMap { (display, keys) =>
        keys.toVector.sorted.map(k => s"$display · $k")
      }
    val old = restored.settings
    val current = prefs.settings
    (before, after) match {
      case (a: Groups, b: Groups) => modules(a, b)
      case (a: Playlist, b: Playlist) => listChanges(a.items, b.items)(image)
      case (a: Transitions, b: Transitions) =>
        val all = Transition.values.toVector
        listChanges(all.filter(a.selected), all.filter(b.selected))(Catalog.valueName(_, words))
      case (a: TrayApps, b: TrayApps) =>
        val apps = state.items.flatMap(i => i.appId.map(_ -> TrayIcon.title(i, state))).toMap
        def changes(title: String, from: Vector[String], to: Vector[String]) =
          listChanges(from, to)(id => title + " · " + apps.getOrElse(id, id))
        changes(words("Priority", "优先显示"), a.priority, b.priority) ++
          changes(words("Always hidden", "始终收起"), a.hidden, b.hidden)
      case _ if field == Fields.favorites =>
        val apps = state.apps.iterator.map(app => app.id -> app.name).toMap
        listChanges(old.favorites, current.favorites)(id =>
          apps.getOrElse(id, id.stripSuffix(".desktop"))
        )
      case _ if field == Fields.mutedApps =>
        listChanges(old.services.mutedApps, current.services.mutedApps)(identity)
      case _ if field == Fields.notificationRules =>
        listChanges(old.services.notificationRules, current.services.notificationRules)(rule)
      case _ if field == Fields.shortcuts => listChanges(old.shortcuts, current.shortcuts)(shortcut)
      case _ if field == Fields.palettes =>
        listChanges(old.theme.palettes, current.theme.palettes)(palette)
      case _ if field == Fields.fixed =>
        listChanges(old.gui.fixed.toVector.sorted, current.gui.fixed.toVector.sorted)(identity)
      case _ if field == Fields.fixedOutputs => listChanges(locks(restored), locks(prefs))(identity)
      case (a: Background, b: Background) => Vector("− " + image(a), "+ " + image(b))
      case (a: List[?], b: List[?]) =>
        Vector("− " + command(a.map(_.toString)), "+ " + command(b.map(_.toString)))
      case _ => Vector("− " + summary(restored), "+ " + summary(prefs))
    }
  }

  private def details: View[Edit] = {
    val lines = detailLines.map { text =>
      val tint = if (text.startsWith("+ ")) p.accent else p.muted
      paragraph(text, small, tint, lines = 8, measureAt = Some(width - inset * 2 - 20)).tip(text)
    }
    val heading = label(words("After reset → Current", "还原后 → 当前"), small, p.muted).height(22)
    val start = column(5)((heading +: lines.take(1))*).keyed("details-" + id)
    column(5)((start +: lines.drop(1))*).pad(10, 8).surface(p.base.opacity(.48f), 10)
  }

  def view: View[Edit] = {
    val value = summary(prefs)
    val previous = summary(restored)
    val current =
      if (field.inherited(prefs)) words(s"Following · $value", s"跟随 · $value") else value
    val hint =
      if (field.inherited(restored))
        words(s"Reset to defaults · $previous", s"还原后跟随默认值 · $previous")
      else words(s"Reset to $previous", s"还原为 $previous")
    val iconWidth = if (tiny) 0 else 28
    val available = width - 2 * inset - 28 - 8 - iconWidth
    val valueFont = Font(if (tiny) 13 else 14, 620)
    val limit = available * .47f
    val complex = after match {
      case _: Groups | _: Playlist | _: Transitions | _: TrayApps | _: Vector[?] | _: List[?] |
          _: Set[?] | _: Map[?, ?] =>
        true
      case _: Background.Image => true
      case _ => before.isInstanceOf[Background.Image] || metrics.width(current, valueFont) > limit
    }
    val expandable = complex && before != after
    val w = (metrics.width(current, valueFont).ceil + (if (expandable) 36 else 0)).min(limit)
    val valueView =
      if (expandable) {
        val caption =
          if (expanded) words("Collapse changes", "收起明细") else words("Show changes", "展开明细")
        widgets
          .button("expand-" + id, ToggleChange(field), p.base.opacity(.46f), 9)(
            row(5)(
              label(current, valueFont, p.text, Align.End).grow(),
              icon(if (expanded) Icons.up else Icons.down, 14, p.muted),
            ).pad(8, 0)
          )
          .width(w)
          .height(29)
          .tip(caption, current)
      } else label(current, valueFont, p.text, Align.End).width(w)
    val glyph =
      if (field.inherited(prefs)) Icons.chain
      else if (field.output.exists(_.nonEmpty)) Icons.unchain
      else Catalog.title(field).icon
    val leading = Option.unless(tiny)(icon(glyph, 17, p.accent))
    val textWidth = available - w - 8
    val captions = column(3)(
      paragraph(name, body, p.text, measureAt = Some(textWidth)),
      paragraph(hint, small, p.muted, lines = 3, measureAt = Some(textWidth)),
    ).wrapHeight.grow()
    // A disabled restore button must still shield this part of the row from navigation.
    val restore = stack(mark(field)).size(28, 28).pointerAction((_, _) => None)
    val content = row(8)(captions, valueView, restore).grow()
    val jump = Navigate(Page.containing(field), Some(field.key), field.output)
    val header = widgets
      .button(id, jump, fillRow = true)(
        row(11)((leading.toVector :+ content)*).pad(inset, 11)
      )
      .tip(s"$name · $current", hint)
    val extra = Option.when(expandable && expanded)(
      column()(details).pad(Insets(inset, 0, inset, 10))
    )
    column()((header +: extra.toVector)*).keyed("item-" + id)
  }
}
