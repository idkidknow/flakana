package waike.shell.preferences

import waike.config.{Limits, Field, Fields, Group, Groups, Language, OsdPosition, Preferences}
import waike.graphics.*
import waike.shell.{Gauge, Icons}
import waike.ui.View
import waike.ui.View.*
import waike.shell.preferences.Edit.*

private[preferences] object SystemPages {
  def reviewId(field: Field[?]): String = "review-" + field.key + "/" + field.output.getOrElse("")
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
    def sample(gauge: Gauge, path: String, name: String, tint: Color) = {
      val glyph = icon(path, 17, tint)
      val content = if (narrow) glyph else row(7)(glyph, label(name, body, p.text)).wrapWidth
      widgets
        .button("preview-" + gauge, PreviewOsd(gauge), tint.opacity(.12f), 11)(content)
        .grow()
        .tip(words("Preview", "预览") + " · " + name)
        .enabled(gauge.enabled(prefs.settings.services))
    }
    val speaker = words("Speaker", "扬声器")
    val mic = words("Microphone", "麦克风")
    val previewRow = row(8)(
      section(words("Preview", "预览")).wrapWidth,
      sample(Gauge.Speaker, Icons.speaker, speaker, p.accent),
      sample(Gauge.Microphone, Icons.mic, mic, p.secondary),
      sample(Gauge.Light, Icons.sun, words("Brightness", "亮度"), p.warm),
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
          number(Fields.osdDurationMs, Limits.osdDurationMs, step = 50),
          number(Fields.osdWidth, Limits.osdWidth),
          toggle(Fields.osdPercentage, caption = if (tiny) words("Percentage", "百分比") else ""),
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

  def general: View[Edit] = {
    val config = state.configPath.getOrElse("$XDG_CONFIG_HOME/waike/config.toml")
    val local = state.statePath.getOrElse("$XDG_STATE_HOME/waike/preferences-….json")
    val path = if (prefs.settings.gui.remember) local else words("Session only", "仅本次会话有效")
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
          section(words("Files", "配置文件")),
          group(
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
          ),
        ),
        group(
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
    val screen = field.output.fold("")(n => "   ·   " + displayName(n))
    val id = SystemPages.reviewId(field)
    val page = Page.containing(field)
    val jump = Navigate(page, Some(field.key), field.output)
    val action = mark(field)
    val details = difference(field, prefs.configured)
    val text = column(4)(
      label(name + screen, body, p.text),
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

  def review: View[Edit] = {
    val (temporary, saved) =
      editor.overrides.partition(f => editor.temporary(f) || state.saveError.nonEmpty)
    def records(fields: Vector[Field[?]], caption: String) =
      column(7)(
        label(caption + "   ·   " + fields.size, body, p.muted),
        group(fields.map(record)*),
      )
    if (editor.overrides.isEmpty) empty(Icons.check, words("No changes", "暂无更改"))
    else if (temporary.isEmpty) scroll(group(saved.map(record)*))
    else if (saved.isEmpty) scroll(records(temporary, words("Session only", "仅本次会话")))
    else
      scroll(
        column(gap)(
          records(saved, words("Local settings", "本地设置")),
          records(temporary, words("Session only", "仅本次会话")),
        )
      )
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
