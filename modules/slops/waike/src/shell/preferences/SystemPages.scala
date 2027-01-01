package waike.shell.preferences

import waike.config.{
  Limits,
  Field,
  Fields,
  GaugeStyle,
  Group,
  Groups,
  Language,
  OsdPosition,
  Preferences,
}
import waike.graphics.*
import waike.shell.{Icons, LevelSource, OsdView}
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

  private def muted: View[Edit] = {
    val field = Fields.mutedApps
    val apps = field.get(prefs)
    val titleRow = row(8)(
      section(title(field)).grow(),
      mark(field),
      symbol(
        "edit-" + field.key,
        Icons.plus,
        Input(InputTarget.Mute),
        words("Mute an app", "静音应用"),
        30,
        p.accent,
        p.surface,
      ).enabled(!field.locked(prefs)),
    ).height(30)
    val recent =
      state.inbox.entries.iterator.map(_.notice).map(n => n.groupId -> n.sourceLabel).toMap
    val rows = apps.map { app =>
      val enable = Change(field, apps.filterNot(_ == app))
      val labelText = recent.getOrElse(waike.config.NotificationRule.appKey(app), app)
      val button = widgets
        .button("unmute-" + app, enable, p.accent.opacity(.11f), 11)(
          label(words("Unmute", "取消静音"), small, p.accent, Align.Center)
        )
        .size(80, 30)
        .enabled(!field.locked(prefs))
      row(9)(icon(Icons.mute, 16, p.muted), label(labelText, body, p.text).grow().tip(app), button)
        .pad(inset, 0)
        .height(46)
    }
    val contents =
      if (rows.isEmpty) Vector(label(words("None", "无"), small, p.muted)) else Vector(group(rows*))
    column(7)((titleRow +: contents)*).keyed(field.key)
  }

  private def outputSelector(id: String, field: Field[String]): View[Edit] = {
    val chosen = field.get(prefs)
    val options = (("focused" +: screens) :+ chosen).distinct
    val selector =
      carousel(id, options, chosen, Catalog.format(field, prefs, words))(Change(field, _))
    val control = row(5)(
      selector.grow(),
      symbol(
        "name-" + id,
        Icons.edit,
        Input(InputTarget.Text(field)),
        words("Enter display name", "输入屏幕名称"),
        30,
      ),
    ).height(34)
    setting(field, if (narrow) control else control.width(238), stacked = narrow)
  }

  def notifications: View[Edit] = {
    val controls = Vector(
      group(
        toggle(Fields.notifications, words("Turning off clears history", "关闭会清空通知历史")),
        toggle(Fields.toastEnabled),
        toggle(Fields.notificationSound),
        toggle(Fields.toastBody),
        toggle(Fields.toastCountdown),
        number(Fields.toastSeconds, Limits.toastSeconds),
        number(Fields.toastLimit, Limits.toastLimit),
      ),
      group(
        outputSelector("notify", Fields.notificationOutput),
        choices(Fields.toastPosition, waike.config.ToastPosition.values.toVector),
      ),
      group(number(Fields.historyLimit, Limits.historyLimit)),
    )
    scroll(column(gap)((controls :+ muted :+ new RuleList(form).view)*))
  }

  def osd: View[Edit] = {
    def sample(source: LevelSource) = {
      val osd = source.reading(words, 65)
      val tint = osd.tint(p)
      val glyph = OsdView.symbol(osd, 17, tint)
      val name = osd.label
      val content = if (narrow) glyph else row(7)(glyph, label(name, body, p.text)).wrapWidth
      widgets
        .button("preview-" + source.key, PreviewOsd(source, osd), tint.opacity(.12f), 11)(content)
        .grow()
        .tip(words("Preview", "预览") + " · " + name)
        .enabled(source.enabled(prefs.settings.services))
    }
    val speaker = words("Speaker", "扬声器")
    val mic = words("Microphone", "麦克风")
    val previewRow = row(8)(
      section(words("Preview", "预览")).wrapWidth,
      sample(LevelSource.Speaker),
      sample(LevelSource.Microphone),
      sample(LevelSource.Light),
    ).height(38)
    scroll(
      column(10)(
        previewRow,
        group(
          toggle(Fields.osd),
          toggle(Fields.osdSpeaker, caption = if (tiny) speaker else ""),
          toggle(Fields.osdMicrophone, caption = if (tiny) mic else ""),
          toggle(Fields.osdBrightness),
        ),
        group(
          outputSelector("osd-output", Fields.osdOutput),
          choices(Fields.osdPosition, OsdPosition.values.toVector),
          number(Fields.osdMargin, Limits.osdMargin),
        ),
        group(
          choices(Fields.osdGaugeStyle, GaugeStyle.values.toVector),
          number(Fields.osdDurationMs, Limits.osdDurationMs, step = 50),
          number(Fields.osdWidth, Limits.osdWidth),
          toggle(Fields.osdPercentage, caption = if (tiny) words("Value", "数值") else ""),
        ),
      )
    )
  }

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
          section(words("Integrations", "系统集成")),
          group(
            toggle(Fields.tray),
            toggle(Fields.audio),
            toggle(Fields.brightness),
            toggle(Fields.network),
            toggle(Fields.media),
          ),
        ),
        column(8)(
          section(words("Idle and sleep", "空闲与睡眠")),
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
    val info =
      if (state.timer.running || state.timer.remaining != state.duration)
        words("Changes reset the timer", "修改后将重置计时器")
      else ""
    scroll(
      column(gap)(
        group(
          choices(Fields.language, Language.values.toVector),
          number(Fields.focus, Limits.focus, info),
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

  private def difference(field: Field[?], from: Preferences): String = {
    lazy val before = Catalog.format(field, from, words)
    lazy val after = Catalog.format(field, prefs, words)
    (field.get(from), field.get(prefs)) match {
      case _ if field.inherited(prefs) => words("Follow defaults", "跟随默认值")
      case (a, b) if field.inherited(from) && a == b => words("Independent · ", "单屏独立 · ") + after
      case (a: Groups, b: Groups) =>
        val modules = (a.all ++ b.all).distinct
        def where(g: Groups, m: waike.config.Module): String =
          g.section(m).fold(words("Hidden", "隐藏")) { region =>
            val caption = region match {
              case Group.Start => words("Top", "顶部")
              case Group.Center => words("Center", "中部")
              case Group.End => words("Bottom", "底部")
            }
            caption + " " + (g(region).indexOf(m) + 1)
          }
        val moved = modules.filter(m => a.section(m) != b.section(m))
        val changes = if (moved.nonEmpty) moved else modules.filter(m => where(a, m) != where(b, m))
        changes
          .map(m => s"${Catalog.name(m)(words)}   ${where(a, m)} → ${where(b, m)}")
          .mkString("   ·   ")
      case _ if field == Fields.favorites =>
        val names = state.apps.iterator.map(app => app.id -> app.name).toMap
        Catalog.pinChanges(from.settings.favorites, prefs.settings.favorites)(id =>
          names.getOrElse(id, id.stripSuffix(".desktop"))
        )
      case _ if before == after => words("Updated · ", "已更新 · ") + after
      case _ => s"$before  →  $after"
    }
  }

  private def record(field: Field[?]): View[Edit] = {
    val meta = Catalog.title(field)
    val name = meta(words)
    val id = SystemPages.reviewId(field)
    val page = Page.containing(field)
    val jump = Navigate(page, Some(field.key), field.output)
    val action = mark(field)
    val details = difference(field, prefs.configured)
    val text = column(4)(
      label(name, body, p.text),
      label(details, small, p.muted),
    ).wrapHeight.grow()
    row(10)(
      widgets
        .button(id, jump)(
          row(12)(icon(meta.icon, 17, p.accent), text).pad(6, 0)
        )
        .grow()
        .tip(details),
      action,
    ).pad(10, 0).height(63).keyed("item-" + id)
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
        val rows = group(fields.map(record)*)
        column(5)((header.toVector ++ warning :+ rows)*).keyed("changes-" + scope)
      }
      scroll(column(gap)(sections*))
    }
  }

  def search: View[Edit] = {
    val matches = Catalog.search(editor)
    val selected = editor.highlightedIndex(matches)(_.id)
    val results =
      if (matches.isEmpty)
        empty(Icons.search, words("No matching settings", "未找到设置"))
      else
        scroll(column(4)(matches.zipWithIndex.map { (entry, index) =>
          val field = entry.field
          val meta = Catalog.title(field)
          val labelText = Catalog.page(entry.section)(words) + "   ·   " + field.key
          val tail =
            if (field.locked(prefs)) Icons.lock
            else if (index == selected) Icons.enter
            else Icons.right
          widgets
            .button(
              entry.id,
              entry.open,
              if (index == selected) p.accent.opacity(.11f) else Color.Transparent,
            )(
              row(13)(
                icon(meta.icon, 18, p.accent),
                column(2)(label(meta(words), body, p.text), label(labelText, small, p.muted))
                  .grow()
                  .wrapHeight,
                icon(tail, 16, p.muted),
              ).pad(12, 0)
            )
            .height(54)
        }*).keyed("results-" + editor.filter))
    column(12)(
      searchBox("settings-filter", editor.filter, words("Name or TOML key", "名称或 TOML 键名"))(
        Filter.apply
      ),
      results,
    ).grow()
  }
}
