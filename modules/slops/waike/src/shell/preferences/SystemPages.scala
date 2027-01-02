package waike.shell.preferences

import waike.config.{Limits, Field, Fields, Language}
import waike.graphics.*
import waike.shell.Icons
import waike.ui.View
import waike.ui.View.*
import waike.shell.preferences.Edit.*

private[preferences] object SystemPages {
  def reviewId(field: Field[?]): String = "review-" + field.key + "/" + field.output.getOrElse("")
  def scopeId(scope: String): String = "review-scope-" + scope
  def reviewTargets(editor: Editor): Vector[String] = editor.reviewGroups.flatMap {
    (scope, fields) =>
      val rows = fields.map(reviewId)
      if (editor.reviewGroups.size > 1) scopeId(scope) +: rows else rows
  }
}

private[preferences] final class SystemPages(form: Form) {
  import form.*

  def services: View[Edit] = {
    scroll(
      column(gap)(
        group(
          link(
            "notifications-settings",
            Icons.bell,
            words("Notifications", "通知"),
            Navigate(Page.Notifications),
          ),
          link(
            "osd-settings",
            Icons.monitor,
            words("On-screen display", "屏显提示"),
            Navigate(Page.Osd),
          ),
          link("diagnostics", Icons.pulse, words("System diagnostics", "系统诊断"), Diagnose),
        ),
        column(8)(
          section(Catalog.integrations(words)),
          group(
            toggle(Fields.tray),
            toggle(Fields.audio),
            toggle(Fields.brightness),
            toggle(Fields.network),
            toggle(Fields.media),
          ),
        ),
        column(8)(
          section(Catalog.idle(words)),
          group(
            toggle(Fields.lockBeforeSleep),
            number(Fields.idleLock, Limits.idleSeconds, step = 30),
            number(Fields.idleOff, Limits.idleSeconds, step = 30),
            number(Fields.idleSuspend, Limits.idleSeconds, step = 30),
          ),
        ),
      )
    )
  }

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

  def general: View[Edit] = {
    val config = state.configPath.getOrElse("$XDG_CONFIG_HOME/waike/config.toml")
    val local = state.statePath.getOrElse("$XDG_STATE_HOME/waike/preferences-….json")
    val path = if (prefs.settings.gui.remember) local else words("Session only", "仅本次会话有效")
    val reload = state.reloadError.map { detail =>
      val title = words("Reload failed", "重载失败，已沿用当前配置")
      row(9)(
        icon(Icons.info, 17, p.warm),
        column(3)(
          label(title, body, p.text),
          paragraph(detail, small, p.warm, if (tiny) 3 else 2),
        ).wrapHeight.grow(),
      ).pad(12, 8).surface(p.warm.opacity(.08f), 12).keyed("reload-error").tip(detail)
    }
    def location(title: String, path: String, iconPath: String, copy: Option[CopyTarget]) = row(12)(
      icon(iconPath, 18, p.muted),
      column(3)(label(title, body, p.text), label(path, small, p.muted, keepEnd = true)).wrapHeight
        .grow(),
      copy.fold[View[Edit]](box(0, 0)) { target =>
        copyControl("copy-" + target, target, words("Copy path", "复制路径"))
      },
    ).height(66).pad(inset, 0).tip(path)
    scroll(
      column(gap)(
        group(
          choices(Fields.language, Language.values.toVector),
          number(Fields.refresh, Limits.refresh),
        ),
        column(8)(
          (Vector(section(words("Files", "配置文件"))) ++ reload :+ group(
            location(
              words("Defaults (read-only)", "固定配置（只读）"),
              config,
              Icons.lock,
              state.configPath.map(_ => CopyTarget.ConfigPath),
            ),
            location(
              words("Local changes", "本地设置"),
              path,
              Icons.edit,
              state.statePath
                .filter(_ => prefs.settings.gui.remember)
                .map(_ => CopyTarget.StatePath),
            ),
            row(10)(
              label(words("Full configuration", "完整配置"), body, p.text).grow(),
              copyControl(
                "copy-full",
                CopyTarget.Full,
                words("Includes command arguments", "包含全部命令参数"),
                if (tiny) "" else words("Copy TOML", "复制 TOML"),
              ),
            ).pad(inset, 0).height(56),
          ))*
        ),
        column(8)(
          (lockWarning.toVector :+ group(
            toggle(Fields.remember, words("Off keeps later edits temporary", "关闭后，后续修改仅本次有效")),
            setting(
              Fields.fixed,
              symbol("edit-gui.fixed", Icons.right, Locks(None), title(Fields.fixed), 32, p.accent),
            ),
            setting(
              Fields.fixedOutputs,
              symbol(
                "edit-gui.outputs",
                Icons.right,
                Locks(Some(output).filter(_.nonEmpty).orElse(screens.headOption)),
                title(Fields.fixedOutputs),
                32,
                p.accent,
              ),
            ),
          ))*
        ),
      )
    )
  }

  private def scopeHeader(scope: String, count: Int): View[Edit] = {
    val open = editor.reviewGroups.size > 1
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
