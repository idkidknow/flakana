package waike.shell.preferences

import waike.config.{Delivery, Fields, NotificationRule, Urgency}
import waike.graphics.*
import waike.shell.Icons
import waike.shell.preferences.Edit.*
import waike.ui.View
import waike.ui.View.*

private[preferences] object RuleEditor {
  def warnings(form: Form, index: Int, source: String): Vector[String] = {
    import form.*
    val services = prefs.settings.services
    val covered =
      if (index < 0) Vector.empty else RuleList.covering(services.notificationRules, index)
    val muted = Option.when(services.muted(source))(words("App muted", "应用已静音"))
    val shadow = Option.when(covered.nonEmpty) {
      val ids = covered.map(i => (i + 1).toString).mkString(", ")
      words(s"Covered by #$ids", s"已被第 $ids 条规则覆盖")
    }
    shadow.toVector ++ muted
  }
}

private[preferences] final class RuleEditor(form: Form, page: Pane.Rule) {
  import form.*
  private val field = Fields.notificationRules
  private val rules = field.get(prefs)
  private val index = editor.selectedRule
  private val rule = page.target.fold(identity, rules.apply)
  private val source = page.source.getOrElse(rule.app)
  private val locked = field.locked(prefs)

  private def segments[A](id: String, items: Vector[A], active: A)(caption: A => String)(
      change: A => NotificationRule
  ): View[Edit] = {
    val choices = items.map { value =>
      val selected = value == active
      val text = caption(value)
      widgets
        .button(
          id + "-" + value,
          SetRule(change(value)),
          if (selected) p.accent.opacity(.18f) else Color.Transparent,
          9,
        )(
          label(text, Font(13, 600), if (selected) p.accent else p.muted, Align.Center)
        )
        .grow()
        .tip(text)
    }
    val rows = choices.grouped(if (width < 424) 2 else 4).map(xs => row(2)(xs*).height(31)).toVector
    column(3)(rows*).pad(3).surface(p.base.opacity(.62f), 11)
  }

  private def toggle(id: String, caption: String, value: Boolean)(
      update: Boolean => NotificationRule
  ) =
    widgets
      .button(id, SetRule(update(!value)), fillRow = true)(
        row(8)(label(caption, body, p.text).grow(), widgets.switchTrack(value)).pad(inset, 0)
      )
      .height(44)

  private def duration: View[Edit] = {
    val seconds = rule.seconds
    val text = if (seconds == 0) words("Default", "跟随全局") else words(s"$seconds s", s"$seconds 秒")
    val bar = widgets
      .slider("rule-duration", seconds / 30f, step = 1f / 30, continuous = false)(v =>
        SetRule(rule.copy(seconds = (v * 30).round))
      )
      .height(34)
    val caption = label(words("Display time", "停留时长"), body, p.text)
    val value = label(text, small, p.accent, Align.End).width(62)
    if (tiny) column(2)(row(8)(caption.grow(), value), bar).pad(inset, 8)
    else row(10)(caption, bar.grow(), value).pad(inset, 0).height(48)
  }

  private def delivery: View[Edit] = {
    val mode = rule.delivery
    val options = segments(
      "delivery",
      Vector(Delivery.Standard, Delivery.Priority, Delivery.Quiet, Delivery.Block),
      mode,
    )(
      Catalog.delivery(_, words)
    )(v => rule.copy(delivery = v))
    val setting = column(6)(section(words("Delivery", "接收方式")), options).pad(inset, 10)
    val preview = toggle("rule-preview", words("Message preview", "弹窗预览"), rule.preview)(v =>
      rule.copy(preview = v)
    )
    val sound = toggle("rule-sound", words("Notification sound", "提示音"), rule.sound)(v =>
      rule.copy(sound = v)
    )
    val archive = toggle("rule-archive", words("Keep expired", "过期后保留"), rule.archive)(v =>
      rule.copy(archive = v)
    )
    val controls = mode match {
      case Delivery.Block => Vector.empty
      case Delivery.Quiet => Vector(archive)
      case _ =>
        Option.unless(rule.urgency.contains(Urgency.Critical))(duration).toVector ++
          Vector(preview) ++ Option.unless(rule.urgency.contains(Urgency.Low))(sound) :+ archive
    }
    buttonGroup((setting +: controls)*)
  }

  private def conditions: View[Edit] = {
    val levels = None +: Urgency.values.toVector.map(Some(_))
    val severity = segments("urgency", levels, rule.urgency)(
      _.fold(words("Any", "全部"))(Catalog.urgency(_, words))
    )(v => rule.copy(urgency = v))
    val category = widgets
      .textField(
        "rule-category",
        rule.category,
        words("Any category", "全部类别"),
        body,
        maxLength = 256,
      )(v => SetRule(rule.copy(category = v)))
      .pad(10, 0)
      .height(34)
      .surface(p.base.opacity(.62f), 10)
    val matchCategory = label(words("Category", "匹配类别"), body, p.text)
    val input =
      if (tiny) column(5)(matchCategory, category) else row(10)(matchCategory, category.grow())
    group(
      column(6)(label(words("Match urgency", "匹配紧急程度"), body, p.text), severity).pad(inset, 10),
      input.pad(inset, 8),
    )
  }

  private def header: View[Edit] = {
    val name = if (rule.app == "*") words("All apps", "所有应用") else rule.app
    val edit = index
      .filterNot(_ => locked)
      .map(i =>
        symbol(
          "edit-rule-app",
          Icons.edit,
          Input(InputTarget.RuleApp(i)),
          words("Match app", "匹配应用"),
          30,
          p.accent,
          p.surface,
        )
      )
    val order = index.toVector.flatMap { i =>
      if (locked || rules.size < 2) Vector.empty
      else
        Vector(
          symbol(
            "rule-up",
            Icons.up,
            MoveRule(i, -1),
            words("Move up · Alt+↑", "上移 · Alt+↑"),
            30,
            p.text,
            p.surface,
          ).enabled(i > 0),
          symbol(
            "rule-down",
            Icons.down,
            MoveRule(i, 1),
            words("Move down · Alt+↓", "下移 · Alt+↓"),
            30,
            p.text,
            p.surface,
          ).enabled(i + 1 < rules.size),
        )
    }
    val caption = label(name, strong, p.text).grow().tip(rule.app)
    val prefix = index.map(i => label(s"#${i + 1}", small, p.muted))
    val draft = Option.when(index.isEmpty && !narrow)(
      label(words("First edit adds this rule at the top", "首次修改时添加到最前"), small, p.muted)
    )
    val lock = Option.when(locked)(mark(field))
    row(7)((prefix.toVector ++ Vector(caption) ++ draft ++ edit ++ order ++ lock)*).height(34)
  }

  def view: View[Edit] = {
    val messages = RuleEditor.warnings(form, index.getOrElse(-1), source)
    val muted = prefs.settings.services.mutedApps
    val unmute = Option.when(prefs.settings.services.muted(source))(
      action("unmute-" + source, words("Unmute", "取消静音"), RuleList.unmute(source, muted))
        .height(32)
        .enabled(!Fields.mutedApps.locked(prefs))
    )
    val hint = Option.when(messages.nonEmpty)(
      column(6)(
        (Vector(
          paragraph(
            messages.mkString(" · "),
            small,
            p.warm,
            lines = 3,
            measureAt = Some(width - 24),
          )
        ) ++ unmute)*
      )
        .pad(12, 9)
        .surface(p.warm.opacity(.09f), 12)
        .keyed("rule-warning")
    )
    val foot = Option.unless(locked) {
      if (index.isEmpty)
        action("create-rule", words("Create with these settings", "按当前设置创建"), SetRule(rule))
      else
        widgets
          .button("remove-rule", RemoveRule, p.danger.opacity(.09f), 11)(
            label(words("Remove rule", "删除规则"), body, p.danger, Align.Center)
          )
          .height(39)
    }
    val content = column(gap)(
      (hint.toVector ++ Vector(delivery.readOnly(locked), conditions.readOnly(locked)) ++ foot)*
    )
    column(9)(header, scroll(content)).grow()
  }
}
