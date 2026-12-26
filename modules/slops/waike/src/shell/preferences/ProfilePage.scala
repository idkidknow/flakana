package waike.shell.preferences

import waike.config.Fields
import waike.shell.Icons
import waike.shell.preferences.Edit.*
import waike.ui.View
import waike.ui.View.*

private[preferences] final class ProfilePage(form: Form) {
  import form.*

  def caption(t: InputTarget): String = t match {
    case InputTarget.Text(f) => title(f)
    case InputTarget.Number(f, _) => title(f)
    case InputTarget.Connector => words("Display name", "屏幕名称")
    case InputTarget.Pin => words("Pin by desktop ID", "按桌面 ID 固定")
    case InputTarget.Mute => words("Mute an app", "静音应用")
    case InputTarget.Source => words("Wallpaper source", "壁纸来源")
    case InputTarget.Track => words("Add by path", "按路径添加")
    case InputTarget.RuleApp(_) => words("Match app", "匹配应用")
  }

  def input(t: InputTarget, text: String): View[Edit] = {
    val hint = t match {
      case InputTarget.Text(f) if f == Fields.iconTheme =>
        words("Icon theme name, e.g. hicolor", "图标主题名称，如 hicolor")
      case InputTarget.Text(f) if Fields.typography.contains(f) =>
        words("Installed font family", "本机已安装的字体族名")
      case InputTarget.Text(_) => words("Display name or focused", "输入屏幕名称或 focused")
      case InputTarget.Number(f, r) =>
        s"${r.start} – ${r.end}" + (if (f.key.endsWith("_ms")) " ms" else "")
      case InputTarget.Connector => words("Connector name, e.g. HDMI-A-1", "连接器名称，如 HDMI-A-1")
      case InputTarget.Pin => words("Desktop ID, e.g. firefox.desktop", "桌面 ID，如 firefox.desktop")
      case InputTarget.Mute => words("Application name or desktop ID", "应用名称或桌面 ID")
      case InputTarget.RuleApp(_) => words("Application name, desktop ID or *", "应用名称、桌面 ID 或 *")
      case InputTarget.Source =>
        words("Image path, scene, #RRGGBB or none", "图片路径、内置场景、#RRGGBB 或 none")
      case InputTarget.Track => words("Image path, scene or #RRGGBB", "图片路径、内置场景或 #RRGGBB")
    }
    val valid = t.valid(text, prefs, output)
    def problem = t match {
      case InputTarget.Number(_, _) => words("Enter a whole number in this range.", "请输入范围内的整数。")
      case InputTarget.Pin if prefs.settings.favorites.contains(text) =>
        words("Already pinned.", "这个应用已经固定。")
      case InputTarget.Mute if prefs.settings.services.muted(text) =>
        words("Already muted.", "这个应用已经静音。")
      case InputTarget.Track
          if waike.config.Background
            .parse(text)
            .exists(prefs.bar(output).wallpaperPlaylist.items.contains) =>
        words("Already in the playlist.", "播放列表中已有这一项。")
      case InputTarget.Source | InputTarget.Track =>
        words(
          "Use an absolute path, ~/… or a built-in scene such as dunes.",
          "请使用绝对路径、~/… 或 dunes 等场景名。",
        )
      case InputTarget.Connector =>
        words("Avoid outer spaces and the reserved name focused.", "名称首尾不能有空格，不能使用保留名 focused。")
      case InputTarget.RuleApp(_) | InputTarget.Mute =>
        words("Use 1–256 characters without outer spaces.", "请输入 1–256 个字符，首尾不能有空格。")
      case _ => words("Check the name and remove any line breaks.", "请检查名称并移除换行。")
    }
    val warning =
      if (valid || text.isEmpty) box(0, 0)
      else
        paragraph(problem, small, p.danger)
    val field = lineInput("draft-value", text, hint)(Type.apply)
    column(10)(
      scroll(column(10)(paragraph(hint, body, p.muted), field, warning)),
      draftFooter(valid),
    ).grow()
  }

  private def switch(id: String, name: String, detail: String, on: Boolean, event: Edit) =
    widgets
      .button(id, event)(
        row(9)(
          column(3)(label(name, body, p.text), label(detail, small, p.muted)).wrapHeight.grow(),
          widgets.switchTrack(on),
        ).pad(inset, 0)
      )
      .height(56)
      .tip(detail)

  def profiles: View[Edit] = {
    val choices = ("" +: screens).map { n =>
      val yes = output == n
      val tint = if (yes) p.accent else p.text
      widgets
        .button("choose-display-" + n, Screen(n))(
          row(10)(
            icon(if (n.isEmpty) Icons.globe else Icons.monitor, 18, tint),
            label(displayName(n), body, tint).grow(),
            icon(if (yes) Icons.check else Icons.right, 16, tint),
          ).pad(inset, 0)
        )
        .height(46)
    }
    val custom = Option.when(output.nonEmpty) {
      val rows = display.all.map { f =>
        val local = !f.inherited(prefs)
        switch(
          "override-" + f.key,
          title(f),
          Catalog.format(f, prefs, words),
          local,
          Inherit(f, local),
        )
          .enabled(!f.locked(prefs))
      }
      column(8)(
        section(words("Overrides · ", "单屏覆盖 · ") + output),
        paragraph(
          words(
            "Turn off to follow the defaults. Turn on to keep the current value.",
            "关闭时跟随默认值，开启时保留当前值。",
          ),
          small,
          p.muted,
        ),
        group(rows*),
      )
    }
    val add = link(
      "add-display",
      Icons.plus,
      words("Set up an offline display", "配置离线屏幕"),
      Input(InputTarget.Connector),
    )
    scroll(column(gap)((Vector(group(choices*), add) ++ custom)*))
  }

  def locks(scope: Option[String]): View[Edit] = {
    val policy = prefs.settings.gui
    val global = scope.isEmpty
    val names = (screens ++ scope).filter(_.nonEmpty).distinct
    val options = None +: names.map(Some(_))
    val selector =
      carousel("lock-scope", options, scope, scope.getOrElse(words("All displays", "所有屏幕")))(
        Locks.apply
      )
    val choose = row(8)(
      selector.grow(),
      symbol(
        "new-lock-display",
        Icons.plus,
        Input(InputTarget.Connector),
        words("Offline display", "离线屏幕"),
        34,
        p.accent,
        p.surface,
      ),
    ).height(35)
    val keys = scope.fold(policy.fixed)(n => policy.outputs.getOrElse(n, Set.empty[String]))
    val fields =
      if (global) Fields.global.filterNot(Fields.policy.contains) ++ Fields.defaults.all
      else display.all
    def toggleKey(key: String, caption: String, detail: String) = {
      val on = keys(key)
      val changed = if (on) keys - key else keys + key
      val event = scope match {
        case None => Change(Fields.fixed, changed)
        case Some(n) =>
          Change(
            Fields.fixedOutputs,
            if (changed.isEmpty) policy.outputs - n else policy.outputs.updated(n, changed),
          )
      }
      switch("lock-" + key, caption, detail, on, event)
    }
    val sections =
      fields.groupBy(_.key.takeWhile(_ != '.')).toVector.sortBy(_._1).map { (key, items) =>
        val all = toggleKey(key, words("Entire group", "整个分组"), key)
        val rows = items.map(f => toggleKey(f.key, title(f), f.key))
        column(6)(section(key), group((all +: rows)*))
      }
    val hint = paragraph(
      words(
        "Locking restores the file value. Global and display locks both apply.",
        "锁定会还原配置值。全局锁与屏幕锁同时生效。",
      ),
      small,
      p.muted,
    )
    column(10)(choose, scroll(column(gap)((hint +: sections)*))).grow()
  }
}
