package waike.shell.preferences

import java.util.Locale
import waike.config.{Delivery, Fields, NotificationRule, Urgency}
import waike.desktop.Applications
import waike.graphics.*
import waike.shell.{Icons, Model}
import waike.shell.preferences.Edit.*
import waike.ui.View
import waike.ui.View.*

private[shell] object RuleList {
  // A category-specific predecessor cannot cover the default case. Several predecessors
  // can jointly cover all urgency levels. Keep name matching distinct from desktop ID matching.
  def covering(rules: Vector[NotificationRule], index: Int): Vector[Int] = {
    val rule = rules(index)
    val levels = rule.urgency.fold(Urgency.values.toVector)(Vector(_))
    val hits = levels.map { level =>
      (0 until index).find { i =>
        val prev = rules(i)
        (prev.app == "*" || (prev.app.equalsIgnoreCase(rule.app) &&
          prev.app.stripSuffix(".desktop").equalsIgnoreCase(rule.app.stripSuffix(".desktop")))) &&
        (prev.category.isEmpty || prev.category == rule.category) && prev.urgency.forall(_ == level)
      }
    }
    if (hits.forall(_.isDefined)) hits.flatten.distinct.sorted else Vector.empty
  }

  def accept(state: Model, editor: Editor): Option[Edit] = {
    val search = new RuleSearch(state, editor)
    def create = search.candidates.headOption.map(AddRule.apply)
    if (editor.pickingRule) create
    else search.matches.headOption.map(EditRule.apply).orElse(create)
  }

  def unmute(app: String, muted: Vector[String]): Edit =
    Change(
      Fields.mutedApps,
      muted.filterNot(id => NotificationRule.appKey(id) == NotificationRule.appKey(app)),
    )
}

private final class RuleSearch(state: Model, editor: Editor) {
  private val query = editor.ruleQuery.trim
  private val needle = query.toLowerCase(Locale.ROOT)
  private val recent = state.inbox.entries
    .map(_.notice)
    .filter(_.configurable)
    .distinctBy(_.groupId)
  private lazy val names =
    state.apps.iterator.map(a => NotificationRule.appKey(a.id) -> a.name).toMap ++
      recent.map(n => n.groupId -> n.sourceLabel)
  def name(id: String): String =
    if (id == "*") state.labels("All apps", "所有应用")
    else names.getOrElse(NotificationRule.appKey(id), id)
  def found(app: String, category: String = ""): Boolean =
    needle.isEmpty || Vector(app, name(app), category).exists(
      _.toLowerCase(Locale.ROOT).contains(needle)
    )
  private val field = Fields.notificationRules
  lazy val matches = field.get(editor.values).zipWithIndex.collect {
    case (r, i) if found(r.app, r.category) => i
  }
  lazy val candidates: Vector[String] =
    if (field.locked(editor.values)) Vector.empty
    else if (query.isEmpty && !editor.pickingRule) Vector.empty
    else if (query.isEmpty) recent.take(4).map(_.source) :+ "*"
    else {
      val known = recent.filter(n => found(n.source)).map(_.source) ++
        Applications.filter(state.apps, query).map(_.id.stripSuffix(".desktop"))
      val choices =
        known.filter(NotificationRule.validSource).distinctBy(NotificationRule.appKey).take(4)
      if (!NotificationRule(query).valid || choices.exists(_.equalsIgnoreCase(query))) choices
      else choices :+ query
    }
}

private[preferences] final class RuleList(form: Form) {
  import form.*
  private val field = Fields.notificationRules
  private val rules = field.get(prefs)
  private val locked = field.locked(prefs)
  private val search = new RuleSearch(state, editor)
  private val filtering = editor.ruleQuery.trim.nonEmpty

  private def suggestion(app: String): View[Edit] = {
    val name = search.name(app)
    val caption = if (app.equalsIgnoreCase(name) || app == "*") name else s"$name  ·  $app"
    widgets
      .button("add-rule-" + app, AddRule(app), fillRow = true)(
        row(9)(icon(Icons.plus, 16, p.accent), label(caption, body, p.text).grow()).pad(inset, 0)
      )
      .height(42)
      .tip(app)
  }

  private def muted: Option[View[Edit]] = {
    val f = Fields.mutedApps
    val apps = f.get(prefs)
    val rows = apps.filter(id => search.found(id)).map { id =>
      val button = widgets
        .button("unmute-" + id, RuleList.unmute(id, apps), p.accent.opacity(.11f), 10)(
          label(words("Unmute", "取消静音"), small, p.accent, Align.Center)
        )
        .size(78, 30)
        .enabled(!f.locked(prefs))
      row(9)(
        icon(Icons.mute, 16, p.muted),
        label(search.name(id), body, p.text).grow().tip(id),
        button,
      )
        .pad(inset, 0)
        .height(46)
    }
    val heading = row(6)(
      section(title(f)).grow(),
      mark(f, false),
      symbol(
        "edit-" + f.key,
        Icons.plus,
        Input(InputTarget.Mute),
        words("Mute an app", "静音应用"),
        30,
        p.accent,
        p.surface,
      )
        .enabled(!f.locked(prefs)),
    ).height(30)
    val contents = if (rows.isEmpty) label(words("None", "无"), small, p.muted) else group(rows*)
    Option.when(!filtering || rows.nonEmpty)(column(7)(heading, contents).keyed(f.key))
  }

  private def item(i: Int): View[Edit] = {
    val r = rules(i)
    val key = "rule-" + i
    val canMove = !locked && !filtering && rules.size > 1
    val name = search.name(r.app)
    val conditions = Option.when(r.category.nonEmpty)(r.category).toVector ++ r.urgency.map(
      Catalog.urgency(_, words)
    )
    val detail =
      if (conditions.isEmpty) words("All notifications", "所有通知") else conditions.mkString(" · ")
    val warnings = RuleEditor.warnings(form, i, r.app)
    val text = column(2)(
      (Vector(label(name, body, p.text), label(detail, small, p.muted)) ++
        warnings.map(s =>
          paragraph(s, small, p.warm, measureAt = Some(width - 2 * inset - (if (tiny) 44 else 166)))
        ))*
    ).wrapHeight
    val tint = if (r.delivery == Delivery.Block) p.danger else p.accent
    val status = label(Catalog.delivery(r.delivery, words), small, tint, Align.End)
    val arrow = icon(Icons.right, 16, p.muted)
    val grip = paint(12, 20) { (c, b, _) =>
      for (x <- Vector(-2.4f, 2.4f); y <- -1 to 1) c.circle(b.cx + x, b.cy + y * 5, 1.1f, p.muted)
    }.width(12)
    val number = label((i + 1).toString, small, p.muted, Align.Center).width(22)
    val leading = if (canMove) row(5)(grip, number).width(39) else number
    val content = if (tiny) column(3)(text, status).wrapHeight.grow() else text.grow()
    val trailing = if (tiny) Vector(arrow) else Vector(status, arrow)
    val hint = if (canMove) words("Drag to reorder · Alt+↑/↓", "拖动排序 · Alt+↑/↓") else ""
    val button = widgets
      .button("open-" + key, EditRule(i), fillRow = true)(
        row(8)((Vector(leading, content) ++ trailing)*).pad(inset, 9)
      )
      .tip(r.app + " · " + detail, (warnings :+ hint).filter(_.nonEmpty).mkString("\n"))
    if (!canMove) button
    else
      button
        .dragHandle(name, p.accent) { (target, side) =>
          target.toIntOption.filter(rules.indices.contains).filter(_ != i).flatMap { j =>
            val dest = side.at(if (j > i) j - 1 else j)
            Option.when(i != dest)(MoveRule(i, dest - i))
          }
        }
        .dropTarget(i.toString)
  }

  def view: View[Edit] = {
    val input = searchBox(
      "rule-search",
      editor.ruleQuery,
      if (locked) words("Find a rule", "查找规则")
      else words("Find an app or enter an ID", "搜索应用或输入标识符"),
    )(RuleQuery.apply)
    val add = Option.unless(locked) {
      val path = if (editor.pickingRule) Icons.close else Icons.plus
      val caption = if (editor.pickingRule) words.cancel else words("Add rule", "添加规则")
      if (narrow) symbol("pick-rule-app", path, PickRuleApp, caption, 40, p.accent, p.surface)
      else
        widgets
          .button("pick-rule-app", PickRuleApp, p.surface, 12)(
            row(6)(icon(path, 16, p.accent), label(caption, body, p.accent)).pad(12, 0)
          )
          .height(44)
          .wrapWidth
    }
    val bar = row(8)((input.grow() +: add.toVector)*).height(46)
    val candidates = Option.when(search.candidates.nonEmpty) {
      column(7)(
        section(words("Add a rule", "添加规则")),
        buttonGroup(search.candidates.map(suggestion)*),
      )
    }
    val rows = search.matches.map(item)
    val heading =
      row(8)(section(words("Delivery rules", "接收规则")).grow(), mark(field, false)).height(28)
    val order = words("First matching rule wins, from top to bottom.", "从上到下，第一条匹配的规则生效。")
    val emptyLabel =
      if (filtering) words("No matching rules", "没有匹配的规则") else words("No rules yet", "暂无规则")
    val contents = if (rows.nonEmpty) buttonGroup(rows*) else label(emptyLabel, small, p.muted)
    val list = column(6)(heading, label(order, small, p.muted), contents).keyed(field.key)
    val sections =
      if (editor.pickingRule) candidates.toVector ++ muted :+ list
      else (muted.toVector :+ list) ++ candidates
    column(10)(stack(bar).pad(waike.ui.Insets(0, 0, 9, 0)), scroll(column(gap)(sections*))).grow()
  }
}
