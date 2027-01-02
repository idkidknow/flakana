package waike.shell.preferences

import waike.graphics.*
import waike.shell.Icons
import waike.ui.View
import waike.ui.View.*

private[preferences] final class SearchPage(form: Form) {
  import form.*

  private val grouped = editor.filter.trim.isEmpty
  private val matches = Catalog.search(editor)
  private val selected = editor.highlightedItem(matches)(_.id)
  private val valueFont = Font(if (tiny) 13 else 14, 620)
  private val available = width - inset * 2 - (16 + 10) - (if (tiny) 0 else 17 + 10)

  // Keep the connector with its inheritance state, and a TOML key on one line when possible.
  private def details(parts: Vector[String]): String =
    parts
      .foldLeft(Vector.empty[String]) { (lines, part) =>
        val combined = lines.lastOption.fold(part)(_ + " · " + part)
        if (lines.nonEmpty && metrics.width(combined, small) <= available)
          lines.init :+ combined
        else lines :+ part
      }
      .mkString("\n")

  private def result(entry: Catalog.Match): View[Edit] = {
    val field = entry.field
    val info = new FieldInfo(field, prefs, words)
    val meta = Catalog.title(field)
    val name = meta(words)
    val value = Catalog.summary(field, prefs, words)
    val scope = field.output match {
      case Some("") => displayName("")
      case Some(id) =>
        displayName(id) + " · " + (if (info.inherited) info.follow else info.independent)
      case None if entry.section.scoped => words("Global", "全局")
      case None => ""
    }
    val page = Catalog.page(entry.section)(words)
    val subpage = entry.subpage.map(_(words))
    val path = (Vector(page) ++ subpage).mkString(" / ")
    val route = if (grouped) subpage.getOrElse("") else path
    val parts = Vector(route, scope).filter(_.nonEmpty) ++ Option.when(entry.showKey)(field.key)
    val detail = details(parts)
    val active = selected.contains(entry)
    val tail = if (info.lock.nonEmpty) Icons.lock else if (active) Icons.enter else Icons.right
    val leading = Option.unless(tiny)(icon(meta.icon, 17, p.accent))
    val limit = (available - 8 - metrics.width(name, body).ceil).max((available - 8) * .46f)
    val w = metrics.width(value, valueFont).ceil.min(limit)
    val left = available - 8 - w
    val caption = paragraph(name, body, p.text, measureAt = Some(left))
    val current = label(value, valueFont, p.text, Align.End, keepEnd = true).width(w)
    val content =
      if (detail.isEmpty) row(8)(caption.grow(), current).pad(0, 3)
      else if (!detail.contains('\n') && metrics.width(detail, small) <= left)
        row(8)(column(2)(caption, label(detail, small, p.muted)).wrapHeight.grow(), current)
      else
        column(2)(
          row(8)(caption.grow(), current),
          paragraph(detail, small, p.muted, lines = 3, measureAt = Some(available)),
        ).wrapHeight
    val location = Vector(path, scope).filter(_.nonEmpty).mkString(" · ")
    val hint = Vector(s"$name · $value", location, info.lockReason).filter(_.nonEmpty)
    val end = icon(tail, 16, if (active) p.accent else p.muted)
    widgets
      .button(
        entry.id,
        entry.open,
        if (active) p.accent.opacity(.13f) else Color.Transparent,
        fillRow = true,
      )(row(10)((leading.toVector :+ content.grow() :+ end)*).pad(inset, 9))
      .tip(field.key, hint.mkString("\n"))
  }

  def view: View[Edit] = {
    val results =
      if (matches.isEmpty) empty(Icons.search, words("No matching settings", "未找到设置"))
      else {
        val cards =
          if (grouped) {
            val groups = matches.groupMap(_.section)(result)
            Page.values.toVector.flatMap { page =>
              groups.get(page).map { rows =>
                column(7)(section(Catalog.page(page)(words)), buttonGroup(rows*))
                  .keyed("search-group-" + page.id)
              }
            }
          } else Vector(buttonGroup(matches.map(result)*))
        // A new query starts at the top, including the first heading when the filter is cleared.
        scroll(column(gap)(cards*)).keyed("results-" + editor.filter)
      }
    column(12)(
      searchBox("settings-filter", editor.filter, words("Name or TOML key", "名称或 TOML 键名"))(
        Edit.Filter.apply
      ),
      results,
    ).grow()
  }
}
