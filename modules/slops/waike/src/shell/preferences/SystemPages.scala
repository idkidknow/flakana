package waike.shell.preferences

import waike.config.{Limits, Field, Fields, Language}
import waike.graphics.*
import waike.shell.Icons
import waike.ui.View
import waike.ui.View.*
import waike.shell.preferences.Edit.*

private[preferences] object SystemPages {
  def reviewId(key: String, scope: String): String = "review-" + key + "/" + scope
  def reviewId(field: Field[?]): String = reviewId(field.key, field.output.getOrElse(""))
  def scopeId(scope: String): String = "review-scope-" + scope
  def reviewTargets(editor: Editor): Vector[String] = editor.reviewGroups.flatMap {
    (scope, fields) =>
      val rows = fields.map(reviewId)
      if (editor.reviewGroups.size > 1) scopeId(scope) +: rows else rows
  }
}

private[preferences] final class SystemPages(form: Form) {
  import form.*

  private def lockWarning: Option[View[Edit]] = Option.when(editor.affectedDisplays.nonEmpty) {
    val names = editor.affectedDisplays.mkString(", ")
    val hint = words(
      s"Restoring locks would discard changes on $names. Review those changes first.",
      s"还原锁定规则会丢弃 $names 上的更改。请先在本地更改中处理这些屏幕。",
    )
    row(9)(
      icon(Icons.info, 17, p.warm),
      paragraph(hint, small, p.warm, if (tiny) 4 else 2).grow(),
    ).pad(12, 8).surface(p.warm.opacity(.08f), 12).keyed("review-conflict").tip(hint)
  }

  private val policy = prefs.settings.gui
  private lazy val snapshot = state.saves.snapshot.getOrElse(prefs)
  private lazy val temporaryFields =
    if (policy.remember) Vector.empty else prefs.differences(snapshot)

  private def location(
      title: String,
      detail: String,
      path: String,
      glyph: String,
      target: Option[CopyTarget],
  ): View[Edit] = {
    val copy = target.map(t => copyControl("copy-" + t, t, words("Copy path", "复制路径")))
    val room = width - 2 * inset - 28 - (if (copy.nonEmpty) titleButton + 10 else 0)
    val name = label(title, body, p.text)
    val description = label(detail, small, p.muted)
    val head =
      if (metrics.width(title, body) + metrics.width(detail, small) + 10 <= room)
        row(10)(name, description.grow())
      else column(2)(name, paragraph(detail, small, p.muted, measureAt = Some(room)))
    val text = column(3)(head, label(path, small, p.muted, keepEnd = true)).wrapHeight.grow()
    row(10)((Vector(icon(glyph, 18, p.muted), text) ++ copy)*)
      .pad(inset, 11)
      .tip(path)
  }

  private def configuration: View[Edit] = {
    val load = action("reload-config", words("Reload", "重新加载配置"), Reload)
      .height(32)
      .tip(words("Reload the base file. Settings close on success.", "重新读取基础配置，成功后关闭设置面板。"))
    val name = if (tiny) words("Configuration", "配置与保存") else Catalog.saving(words)
    val heading = row(8)(section(name).grow(), load)
    val error = state.reloadError.map { detail =>
      val reason = state.configPath.fold(detail)(path => detail.stripPrefix(path + ": "))
      row(9)(
        icon(Icons.info, 17, p.warm),
        column(3)(
          label(words("Reload failed", "重载失败，已沿用当前配置"), body, p.text),
          paragraph(reason, small, p.warm, if (tiny) 3 else 2, measureAt = Some(width - 50)),
        ).wrapHeight.grow(),
      ).pad(12, 8).surface(p.warm.opacity(.08f), 12).keyed("reload-error").tip(detail)
    }
    val help =
      if (tiny && policy.remember) words("Off keeps edits temporary", "关闭后仅本次有效")
      else if (tiny) words("On saves temporary edits", "开启会保存临时更改")
      else if (policy.remember) words("Turn off to keep later edits temporary", "关闭后，后续更改仅本次有效")
      else words("Turn on to save temporary edits too", "重新开启时也会保存临时更改")
    val changes = Option.when(temporaryFields.nonEmpty) {
      val n = temporaryFields.size
      widgets
        .button("temporary-changes", ShowTemporary, fillRow = true)(
          row(10)(
            icon(Icons.clock, 18, p.accent),
            label(words("Temporary changes", "临时更改"), body, p.text).grow(),
            label(words(n.toString, s"$n 项"), body, p.accent),
            icon(Icons.right, 16, p.muted),
          ).pad(inset, 0)
        )
        .height(48)
    }
    val config = location(
      words("Base configuration", "基础配置"),
      words("Read-only defaults", "只读，提供默认值"),
      state.configPath.getOrElse("$XDG_CONFIG_HOME/waike/config.toml"),
      Icons.files,
      state.configPath.map(_ => CopyTarget.ConfigPath),
    )
    val local = Option.when(policy.remember) {
      location(
        words("Local changes", "本地更改文件"),
        words("Overrides the defaults", "保存对基础配置的更改"),
        state.statePath.getOrElse("$XDG_STATE_HOME/waike/preferences-….json"),
        Icons.edit,
        state.statePath.map(_ => CopyTarget.StatePath),
      )
    }
    val copy = copyControl(
      "copy-full",
      CopyTarget.Full,
      words("Copy full TOML including command arguments", "复制完整 TOML，包含全部命令参数"),
      if (narrow) "" else words("Copy TOML", "复制 TOML"),
    )
    val exportRow = row(10)(
      icon(Icons.list, 18, p.muted),
      column(3)(
        label(words("Full configuration", "完整配置"), body, p.text),
        paragraph(
          if (tiny) words("Includes temporary edits", "包含临时更改")
          else words("All active settings, including temporary edits", "当前全部设置，含临时更改"),
          small,
          p.muted,
          measureAt = Some(width - 2 * inset - 38 - (if (narrow) titleButton else 134)),
        ),
      ).wrapHeight.grow(),
      copy,
    ).pad(inset, 11)
    val rows =
      Vector(toggle(Fields.remember, help)) ++ changes ++ Vector(config) ++ local :+ exportRow
    column(8)((Vector(heading) ++ error :+ buttonGroup(rows*))*)
  }

  private def locks: View[Edit] = {
    def link(field: Field[?], target: Option[String], count: Int, description: String) = {
      val value = if (compactTitle) count.toString else description
      val open = widgets
        .button("edit-" + field.key, Locks(target), curve = 9)(
          row(8)(label(value, body, p.muted), icon(Icons.right, 16, p.accent)).pad(6, 0)
        )
        .height(32)
        .tip(title(field), description)
      setting(field, open)
    }
    val rules = policy.fixed.size
    val displays = policy.outputs.count(_._2.nonEmpty)
    val entries = group(
      link(
        Fields.fixed,
        None,
        rules,
        words(if (rules == 1) "1 rule" else s"$rules rules", s"$rules 条规则"),
      ),
      link(
        Fields.fixedOutputs,
        Some(output).filter(_.nonEmpty).orElse(screens.headOption),
        displays,
        words(if (displays == 1) "1 display" else s"$displays displays", s"$displays 块屏幕"),
      ),
    )
    column(8)((Vector(section(Catalog.locks(words))) ++ lockWarning :+ entries)*)
  }

  def general: View[Edit] = {
    val common = group(
      choices(Fields.language, Language.values.toVector),
      number(Fields.refresh, Limits.refresh),
    )
    scroll(column(gap)(common, configuration, locks))
  }

  def temporary: View[Edit] = {
    val groups = temporaryFields.groupBy(_.output.getOrElse("")).toVector.sortBy(_._1)
    if (groups.isEmpty) empty(Icons.check, words("No temporary changes", "暂无临时更改"))
    else {
      val hint = paragraph(
        words(
          "These changes expire when Waike exits. Turn on automatic saving to keep them.",
          "退出 Waike 后这些更改将失效。重新开启自动保存即可保留。",
        ),
        small,
        p.muted,
        3,
        measureAt = Some(width),
      )
      val sections = groups.map { (scope, fields) =>
        val rows = fields.map(field => new ReviewRow(form, field, Some(snapshot)).view)
        column(5)(scopeHeader(scope, fields.size), buttonGroup(rows*))
      }
      scroll(column(gap)((hint +: sections)*))
    }
  }

  private def scopeHeader(scope: String, count: Int): View[Edit] = {
    val open = editor.reviewing && editor.reviewGroups.size > 1
    val name = reviewName(scope)
    val header = row(9)(
      icon(if (scope.isEmpty) Icons.globe else Icons.monitor, 17, p.accent),
      label(name, strong, p.text).grow(),
      label(count.toString, small, p.muted, Align.Center)
        .pad(7, 0)
        .height(21)
        .surface(p.surface, 8),
      if (open) icon(Icons.right, 15, p.muted) else box(0, 0),
    ).pad(9, 0)
    val title =
      if (open) widgets.button(SystemPages.scopeId(scope), ReviewScope(scope))(header)
      else header
    title.height(36).tip(name)
  }

  def review: View[Edit] = {
    if (editor.reviewed.isEmpty) empty(Icons.check, words("No changes", "暂无更改"))
    else {
      val sections = editor.reviewGroups.map { (scope, fields) =>
        val header = Option.when(editor.reviewScope.isEmpty)(scopeHeader(scope, fields.size))
        val warning = if (scope.isEmpty) lockWarning else None
        val rows = buttonGroup(fields.map(field => new ReviewRow(form, field).view)*)
        column(5)((header.toVector ++ warning :+ rows)*).keyed("changes-" + scope)
      }
      scroll(column(gap)(sections*))
    }
  }
}
