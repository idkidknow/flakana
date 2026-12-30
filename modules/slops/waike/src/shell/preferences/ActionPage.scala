package waike.shell.preferences

import waike.graphics.{Align, Font}
import waike.config.{Field, Fields, Shortcut}
import waike.shell.Icons
import waike.shell.preferences.Edit.*
import waike.ui.{Insets, View}
import waike.ui.View.*

private[preferences] final class ActionPage(form: Form) {
  import form.*

  private val field = Fields.shortcuts
  private val items = field.get(prefs)
  private def draft(index: Option[Int]) =
    Command(CommandDraft(Destination.Launcher(index), index.fold(Shortcut("", List("")))(items)))

  private def actionGroup(rows: View[Edit]*): View[Edit] =
    group(rows*).layer { (c, r, draw) =>
      c.saved {
        c.roundClip(r, widgets.radius)
        draw()
      }
    }

  private def entry(f: Field[List[String]]): View[Edit] = {
    val empty = f.get(prefs).isEmpty
    val locked = f.locked(prefs)
    val setup = empty && f == Fields.terminal
    val summary = Catalog.format(f, prefs, words)
    val value = label(
      summary,
      if (empty) small else Font(13, 500, mono = true),
      if (setup && !locked) p.accent else p.muted,
      if (compactTitle) Align.Start else Align.End,
      keepEnd = true,
    )
    val name = label(title(f), body, p.text)
    val text =
      if (compactTitle) column(2)(name, value).wrapHeight
      else row(8)(name, value.grow())
    val trailing =
      if (locked || f.changed(prefs)) mark(f)
      else row()(icon(Icons.right, 16, p.muted).width(28), mark(f, reserve = false)).wrapWidth
    val content = row(10)(icon(Catalog.title(f).icon, 18, p.muted), text.grow(), trailing)
      .pad(Insets(inset, 0, inset - 6, 0))
    val id = "edit-" + f.key
    val button =
      if (locked) content.keyed(id)
      else widgets.button(id, Command(CommandDraft.action(f, prefs)), fillRow = true)(content)
    stack(button).height(if (compactTitle) 56 else 46).keyed(f.key)
  }

  private def shortcut(item: Shortcut, i: Int): View[Edit] = {
    def move(j: Int) = Change(field, items.patch(i, Nil, 1).patch(j, Vector(item), 0))
    val reorder =
      if (items.size == 1) Vector.empty
      else
        Vector(
          symbol(s"up-shortcut-$i", Icons.up, move(i - 1), words("Move up", "上移"), 30)
            .enabled(i > 0),
          symbol(s"down-shortcut-$i", Icons.down, move(i + 1), words("Move down", "下移"), 30)
            .enabled(i + 1 < items.size),
        )
    val remove = symbol(
      s"delete-shortcut-$i",
      Icons.clear,
      Change(field, items.patch(i, Nil, 1)),
      words("Remove", "移除"),
      30,
      p.danger,
    )
    val details = column(2)(
      label(item.name, body, p.text),
      label(if (item.description.isEmpty) item.command.head else item.description, small, p.muted),
    ).wrapHeight
    val glyph = Icons.fallback(item.icon, item.command.head, item.name).getOrElse(Icons.star)
    // Disabled arrows and the gaps between controls must not activate the enclosing row.
    val actions = row(2)((reorder :+ remove)*).wrapWidth.pointerAction((_, _) => None)
    widgets
      .button("shortcut-" + i, draft(Some(i)), fillRow = true)(
        row(10)(
          if (compactTitle) box(0, 0) else icon(glyph, 18, p.accent),
          details.grow(),
          icon(Icons.edit, 15, p.muted),
          actions,
        ).pad(Insets(if (compactTitle) 0 else inset, 0, inset - 6, 0))
      )
      .height(56)
      .readOnly(field.locked(prefs))
  }

  def view: View[Edit] = {
    val heading = row(8)(
      section(title(field)),
      if (narrow) space
      else label(words("Type > in the launcher to filter", "在启动器中输入 > 筛选"), small, p.muted).grow(),
      mark(field, reserve = false),
    )
    val add = widgets
      .button("edit-" + field.key, draft(None), fillRow = true)(
        row(10)(
          icon(Icons.plus, 18, p.accent),
          label(words("Add shortcut", "添加快捷方式"), body, p.accent).grow(),
        ).pad(inset, 0)
      )
      .height(44)
      .enabled(!field.locked(prefs))
    val shortcuts = actionGroup((items.zipWithIndex.map(shortcut) :+ add)*)
    val locked = Fields.terminal.locked(prefs) && Fields.terminal.get(prefs).isEmpty
    val prompt = Option.when(locked)(
      paragraph(
        words(
          "Terminal is locked. Set commands.terminal in your configuration.",
          "终端未设置且已锁定，请在配置文件中填写 commands.terminal。",
        ),
        small,
        p.warm,
      )
    )
    val defaults =
      Vector(
        section(words("Default apps", "默认应用")),
        actionGroup(Fields.commands.take(2).map(entry)*),
      )
    scroll(
      column(gap)(
        column(8)((defaults ++ prompt)*),
        column(8)(heading, shortcuts).keyed(field.key),
        column(8)(
          section(words("Session", "会话操作")),
          actionGroup(Fields.commands.drop(2).map(entry)*),
        ),
      )
    )
  }

  def command(draft: CommandDraft): View[Edit] = {
    val item = draft.item
    val terminal = draft.target == Destination.Action(Fields.terminal)
    def update(next: Shortcut) = Command(draft.copy(item = next))
    def input(id: String, text: String, hint: String)(change: String => Shortcut) =
      lineInput(id, text, hint)(v => update(change(v)))
    val details = Option.when(draft.launcher) {
      val name = column(5)(
        section(words("Shortcut name", "快捷方式名称")),
        input("shortcut-name", item.name, words("Required", "必填"))(s => item.copy(name = s)),
      )
      val glyph = column(5)(
        section(words("Icon name", "图标名称")),
        input("shortcut-icon", item.icon, "files, code, music…")(s => item.copy(icon = s)),
      )
      column(8)(
        if (narrow) column(8)(name, glyph) else row(12)(name.grow(3), glyph.grow(2)),
        section(words("Description", "说明")),
        input("shortcut-description", item.description, words("Optional", "选填"))(s =>
          item.copy(description = s)
        ),
      )
    }
    def rows(key: String, caption: String, values: Vector[String], addLabel: String)(
        replace: Vector[String] => Shortcut
    ) = {
      val command = key == "argument"
      val event = update(replace(values :+ ""))
      val add =
        if (tiny)
          symbol("add-" + key, Icons.plus, event, addLabel, 32, p.accent, p.accent.opacity(.12f))
        else
          widgets
            .button("add-" + key, event, p.accent.opacity(.12f), 10)(
              row(5)(icon(Icons.plus, 16, p.accent), label(addLabel, body, p.accent)).pad(10, 0)
            )
            .height(32)
      val heading =
        row(8)(section(caption).grow(), add.enabled(!command || !values.head.isBlank)).height(32)
      val rows = values.zipWithIndex.map { (text, i) =>
        val program = command && i == 0
        val placeholder =
          if (!command) words("Keyword", "关键词")
          else if (program && terminal) words("e.g. foot or kitty", "例如 foot 或 kitty")
          else if (program) words("Program name or path", "程序名或路径")
          else words("Argument", "参数") + " " + i
        val remove = Option.unless(program && text.isEmpty) {
          symbol(
            s"remove-$key-$i",
            Icons.close,
            update(replace(if (program) values.updated(0, "") else values.patch(i, Nil, 1))),
            if (program) words("Clear program", "清空程序") else words("Remove row", "移除该行"),
            30,
          )
        }
        lineInput(s"$key-$i", text, placeholder, remove)(v => update(replace(values.updated(i, v))))
      }
      column(8)((heading +: rows)*)
    }
    val command = if (item.command.isEmpty) Vector("") else item.command.toVector
    val args = rows("argument", words("Command", "启动命令"), command, words("Add argument", "添加参数")) {
      values =>
        item.copy(command = if (!draft.launcher && values == Vector("")) Nil else values.toList)
    }
    val keywords = Option.when(draft.launcher)(
      rows(
        "keyword",
        words("Search keywords", "搜索关键词"),
        item.keywords,
        words("Add keyword", "添加关键词"),
      )(v => item.copy(keywords = v))
    )
    val setup = terminal && Fields.terminal.get(prefs).isEmpty
    val hint =
      if (setup && item.command.isEmpty)
        words(
          "No terminal is set. Enter a program name or path to get started.",
          "尚未设置终端，请填写程序名或路径。",
        )
      else if (terminal)
        words(
          "One argument per row. Clear the command to prompt on next launch.",
          "每行一个参数。清空后，下次打开终端时会提示设置。",
        )
      else if (draft.launcher)
        words("One argument per row. Spaces are preserved.", "每行一个参数，空格会保留。")
      else
        words("One argument per row. Clear the command to hide this action.", "每行一个参数。清空命令可隐藏此入口。")
    val content =
      details.toVector ++ Vector(column(5)(args, paragraph(hint, small, p.muted))) ++ keywords
    val newShortcut =
      draft.target == Destination.Launcher(None) && item.name.isEmpty && item.command == List("")
    val warning = Option.unless(draft.valid || newShortcut) {
      val message =
        if (draft.launcher && item.name.isBlank) words("Enter a name.", "请填写快捷方式名称。")
        else if (item.command.headOption.forall(_.isBlank))
          words("Enter a program in the first row.", "请在第一行填写程序名。")
        else if (item.keywords.exists(_.isBlank))
          words("Fill or remove empty keywords.", "请填写或移除空的关键词。")
        else words("Check the text in each row.", "请检查每行内容。")
      paragraph(message, small, p.danger)
    }
    val save = draft.valid && !(setup && item.command.isEmpty)
    column(10)((Vector(scroll(column(gap)(content*))) ++ warning :+ draftFooter(save))*).grow()
  }
}
