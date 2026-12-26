package waike.shell.preferences

import waike.config.{Delivery, Fields, NotificationRule, Urgency}
import waike.desktop.Applications
import waike.graphics.*
import waike.shell.Icons
import waike.shell.preferences.Edit.*
import waike.ui.View
import waike.ui.View.*

private[preferences] final class RuleList(form: Form) {
  import form.*

  private val field = Fields.notificationRules
  private val rules = field.get(prefs)
  private val query = editor.ruleQuery.trim
  private val locked = field.locked(prefs)

  private def mode(value: Delivery): String = value match {
    case Delivery.Standard => words("Default", "常规")
    case Delivery.Priority => words("Priority", "优先提醒")
    case Delivery.Quiet => words("Inbox only", "仅通知中心")
    case Delivery.Block => words("Block", "屏蔽")
  }

  private def suggestion(app: String, name: String): View[Edit] = {
    val add = AddRule(app)
    val caption = if (app.equalsIgnoreCase(name)) app else s"$name  ·  $app"
    widgets
      .button("add-rule-" + app, add)(
        row(9)(icon(Icons.plus, 16, p.accent), label(caption, body, p.text).grow()).pad(inset, 0)
      )
      .height(39)
      .tip(app)
  }

  private def suggestions: Vector[View[Edit]] = {
    val recent = state.inbox.entries.map(_.notice).map(n => n.source -> n.app)
    lazy val apps =
      Applications.filter(state.apps, query).map(a => a.id.stripSuffix(".desktop") -> a.name)
    val names =
      if (query.isEmpty) recent
      else {
        val matches =
          recent.filter((id, app) => (id + " " + app).toLowerCase.contains(query.toLowerCase))
        matches ++ apps.take(4) :+ (query -> query)
      }
    names
      .distinctBy(_._1.toLowerCase)
      .filter((id, _) => id.nonEmpty)
      .take(if (query.isEmpty) 4 else 8)
      .map(suggestion)
  }

  private def rule(r: NotificationRule, index: Option[Int]): View[Edit] = {
    val draft = index.isEmpty
    val i = index.getOrElse(0)
    val key = "rule-" + index.fold(0)(_ + editor.draftRule.size)
    val opened = draft || editor.selectedRule.contains(i)
    def change(value: NotificationRule): Edit =
      if (draft) CreateRule(value) else Change(field, rules.updated(i, value))
    val level = r.urgency match {
      case None => words("Any", "全部")
      case Some(Urgency.Normal) => words("Normal", "普通")
      case Some(Urgency.Low) => words("Low", "低")
      case Some(Urgency.Critical) => words("Critical", "紧急")
    }
    val caption = (Vector(r.app) ++ Option.when(r.category.nonEmpty)(r.category) ++
      r.urgency.map(_ => level)).mkString(" · ")
    val muted = prefs.settings.services.muted(r.app)
    val status =
      if (muted) words("Muted", "已静音")
      else if (draft) words("New rule", "新规则")
      else mode(r.delivery)
    val header = widgets
      .button("open-" + key, EditRule(Option.unless(opened)(i)))(
        row(8)(
          icon(if (opened) Icons.down else Icons.right, 16, p.muted),
          label(caption, strong, p.text).grow(),
          if (opened && !draft && !locked)
            symbol(
              "edit-rule-app",
              Icons.edit,
              Input(InputTarget.RuleApp(i)),
              words("Match app", "匹配应用"),
              28,
              p.accent,
            )
          else box(0, 0),
          label(
            status,
            small,
            if (muted) p.warm else if (r.delivery == Delivery.Block) p.danger else p.accent,
          ),
        ).pad(inset, 0)
      )
      .height(46)
      .tip(caption)
    def switch(id: String, title: String, value: Boolean)(update: Boolean => NotificationRule) =
      row(8)(label(title, body, p.text).grow(), widgets.switch(id, value)(v => change(update(v))))
        .height(38)
    def option(title: String, control: View[Edit]) =
      if (tiny) column(4)(label(title, small, p.muted), control)
      else row(8)(label(title, body, p.text).grow(), control.width(157)).height(40)
    val detail = Option.when(opened) {
      val delivery = option(
        words("Delivery", "接收方式"),
        carousel("delivery", Delivery.values.toVector, r.delivery, mode(r.delivery))(v =>
          change(r.copy(delivery = v))
        ),
      )
      val seconds =
        if (r.seconds == 0) words("Default", "跟随全局")
        else words(s"${r.seconds} s", s"${r.seconds} 秒")
      val duration = option(
        words("Display time", "停留时长"),
        carousel("duration", (0 to 30).toVector, r.seconds, seconds)(v =>
          change(r.copy(seconds = v))
        ),
      )
      val levels = None +: Urgency.values.toVector.map(Some(_))
      val urgency = option(
        words("Match urgency", "匹配紧急程度"),
        carousel("urgency", levels, r.urgency, level)(v => change(r.copy(urgency = v))),
      )
      val category = option(
        words("Category", "匹配类别"),
        widgets
          .textField("rule-category", r.category, words("Any", "全部"), body)(v =>
            change(r.copy(category = v))
          )
          .pad(10, 0)
          .height(34)
          .surface(p.base.opacity(.63f), 12),
      )
      val preview = switch("rule-preview", words("Message preview", "弹窗预览"), r.preview)(v =>
        r.copy(preview = v)
      )
      val sound =
        switch("rule-sound", words("Notification sound", "提示音"), r.sound)(v => r.copy(sound = v))
      val archive =
        switch("rule-archive", words("Keep expired", "过期后保留"), r.archive)(v => r.copy(archive = v))
      val remove = widgets
        .button("remove-rule", Change(field, rules.patch(i, Nil, 1)), p.danger.opacity(.08f), 10)(
          label(words("Remove rule", "删除规则"), body, p.danger, Align.Center)
        )
        .height(34)
      val options = Vector(duration, preview, sound, archive)
      val order = Vector(
        symbol("rule-up", Icons.up, MoveRule(i, -1), words("Move up", "上移")).enabled(i > 0),
        symbol("rule-down", Icons.down, MoveRule(i, 1), words("Move down", "下移")).enabled(
          i + 1 < rules.size
        ),
      )
      val foot = if (rules.size == 1) remove else row(6)((order :+ remove.grow())*).height(36)
      column(6)((Vector(delivery, urgency, category) ++ options ++ Option.unless(draft)(foot))*)
        .pad(inset, 10)
        .readOnly(locked)
    }
    group((Vector(header) ++ detail)*).keyed(key)
  }

  def view: View[Edit] = {
    val titleRow = row(8)(section(title(field)).grow(), mark(field)).height(30)
    val search = Option.unless(locked)(
      searchBox("rule-search", editor.ruleQuery, words("Find app or enter ID", "搜索应用或输入标识符"))(
        RuleQuery.apply
      )
    )
    val candidates = if (locked || editor.draftRule.isDefined) Vector.empty else suggestions
    val pick = Option.when(candidates.nonEmpty)(group(candidates*))
    val rows = editor.draftRule.toVector.map(rule(_, None)) ++ rules.zipWithIndex.map((r, i) =>
      rule(r, Some(i))
    )
    column(9)((Vector(titleRow) ++ search ++ pick ++ rows)*).keyed(field.key)
  }
}
