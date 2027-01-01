package waike.shell.preferences

import waike.config.{Field, Fields, Preferences}
import waike.shell.Labels
import waike.ui.Tooltip

/** Inheritance, storage and restoration are independent. A pinned value can equal the default. */
private[preferences] final class FieldInfo(field: Field[?], prefs: Preferences, words: Labels) {
  val output = field.output.filter(_.nonEmpty)
  val lock = prefs.settings.gui.lockRule(field.key, field.output)
  val inherited = field.inherited(prefs)
  val editable = output.nonEmpty && lock.isEmpty
  val follow = words("Follow defaults", "跟随默认值")
  val independent = words("Independent", "独立设置")
  private lazy val defaultField = Fields.defaults.all.find(_.key == field.key).get
  lazy val defaultValue = Catalog.format(defaultField, prefs, words)
  lazy val value = Catalog.format(field, prefs, words)
  private lazy val restored = field.reset(prefs)
  lazy val resetValue = Catalog.format(field, restored, words)
  lazy val resetLabel =
    if (field.inherited(restored)) words("Restore inheritance", "恢复跟随默认值")
    else words("Restore", "还原配置")

  private def source(f: Field[?]): String =
    if (f.changed(prefs)) words("Local override", "本地修改")
    else if (f.output.exists(_.nonEmpty)) words("Display TOML", "单屏 TOML")
    else if (prefs.declared(f.key)) "TOML"
    else words("Built-in", "内建值")

  lazy val lockReason = lock.fold("") { rule =>
    val scope = rule.output.fold("gui.fixed")(name => s"gui.outputs.$name")
    words("Locked by", "锁定规则") + s" $scope · ${rule.key}"
  }

  def tooltip(name: String): Tooltip = {
    val status =
      if (lock.nonEmpty) words("Locked", "已锁定")
      else if (output.isEmpty) source(field)
      else if (inherited) follow
      else independent
    val lines = Vector.newBuilder[String]
    lines += field.key
    if (field == Fields.osdInputMethod)
      lines += words("Requires the Fcitx5 tray icon", "需要 Fcitx5 托盘图标")
    if (output.nonEmpty) {
      if (!inherited) lines += words("Current", "当前值") + s"  $value · ${source(field)}"
      if (field.changed(prefs) && !field.inherited(prefs.configured))
        lines += words("Display", "单屏值") + s"  $resetValue · TOML"
      lines += words("Default", "默认值") + s"  $defaultValue · ${source(defaultField)}"
    } else if (lock.nonEmpty) lines += source(field)
    if (lock.nonEmpty) lines += lockReason
    else if (editable) lines += words("Right-click · Inheritance", "右键  管理继承关系")
    Tooltip(s"$name · $status", lines.result().mkString("\n"))
  }
}
