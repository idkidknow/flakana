package waike.shell.preferences

import waike.graphics.Align
import waike.config.{Field, Fields, Shortcut}
import waike.shell.Icons
import waike.shell.preferences.Edit.*
import waike.ui.View
import waike.ui.View.*

private[preferences] final class ActionPage(form: Form) {
  import form.*

  private val field = Fields.shortcuts
  private val items = field.get(prefs)
  private def draft(index: Option[Int]) =
    Command(CommandDraft(Destination.Launcher(index), index.fold(Shortcut("", List("")))(items)))

  private def entry(f: Field[List[String]]): View[Edit] = {
    val args = f.get(prefs)
    val summary = args.headOption.getOrElse(words("Hidden", "已隐藏"))
    val edit = Command(CommandDraft(Destination.Action(f), Shortcut("", args)))
    val button = widgets
      .button("edit-" + f.key, edit)(
        row(10)(
          icon(Catalog.title(f).icon, 18, p.muted),
          column(3)(label(title(f), body, p.text), label(summary, small, p.muted)).wrapHeight
            .grow(),
          icon(Icons.right, 16, p.muted),
        ).pad(inset, 0)
      )
      .readOnly(f.locked(prefs))
    row(4)(button.grow(), mark(f)).pad(waike.ui.Insets(0, 0, 10, 0)).height(60).keyed(f.key)
  }

  private def shortcut(item: Shortcut, i: Int): View[Edit] = {
    def move(j: Int) = Change(field, items.patch(i, Nil, 1).patch(j, Vector(item), 0))
    val shift = row(2)(
      symbol(s"up-shortcut-$i", Icons.up, move(i - 1), words("Move up", "上移"), 29).enabled(i > 0),
      symbol(s"down-shortcut-$i", Icons.down, move(i + 1), words("Move down", "下移"), 29)
        .enabled(i + 1 < items.size),
      symbol(
        s"delete-shortcut-$i",
        Icons.clear,
        Change(field, items.patch(i, Nil, 1)),
        words("Remove", "移除"),
        29,
        p.danger,
      ),
    ).wrapWidth
    val edit = widgets.button("shortcut-" + i, draft(Some(i)))(
      row(9)(
        if (tiny) box(0, 0) else icon(Icons.star, 17, p.warm),
        column(3)(
          label(item.name, body, p.text),
          label(
            if (item.description.isEmpty) item.command.head else item.description,
            small,
            p.muted,
          ),
        ).wrapHeight.grow(),
        icon(Icons.edit, 15, p.muted),
      )
    )
    row(7)(edit.grow(), shift).pad(inset, 0).height(58).readOnly(field.locked(prefs))
  }

  def view: View[Edit] = {
    val add = symbol(
      "edit-" + field.key,
      Icons.plus,
      draft(None),
      words("Add shortcut", "添加快捷方式"),
      32,
      p.accent,
      p.accent.opacity(.14f),
    )
      .enabled(!field.locked(prefs))
    val heading = row(8)(
      section(title(field)),
      label(items.size.toString, body, p.muted).grow(),
      mark(field),
      add,
    ).height(34)
    val content =
      if (items.nonEmpty) group(items.zipWithIndex.map(shortcut)*)
      else
        link("new-shortcut", Icons.plus, words("Add a launcher shortcut", "添加启动器快捷方式"), draft(None))
          .enabled(!field.locked(prefs))
    scroll(
      column(gap)(
        column(8)(heading, content).keyed(field.key),
        column(8)(
          section(words("Default apps", "默认应用")),
          group(Fields.commands.take(2).map(entry)*),
        ),
        column(8)(section(words("Session", "会话操作")), group(Fields.commands.drop(2).map(entry)*)),
      )
    )
  }

  def command(draft: CommandDraft): View[Edit] = {
    val item = draft.item
    def update(next: Shortcut) = Command(draft.copy(item = next))
    def input(id: String, text: String, hint: String)(change: String => Shortcut) =
      lineInput(id, text, hint)(v => update(change(v)))
    val details =
      if (!draft.launcher) Vector.empty
      else
        Vector(
          column(7)(
            section(words("Shortcut name", "快捷方式名称")),
            input("shortcut-name", item.name, words("Required", "必填"))(s => item.copy(name = s)),
            section(words("Description", "说明")),
            input("shortcut-description", item.description, words("Description", "说明"))(s =>
              item.copy(description = s)
            ),
            section(words("Icon name", "图标名称")),
            input(
              "shortcut-icon",
              item.icon,
              words("Icon name · files, code, music…", "图标名 · files、code、music…"),
            )(s => item.copy(icon = s)),
          )
        )
    def rows(key: String, caption: String, values: Vector[String])(
        replace: Vector[String] => Shortcut
    ) = {
      val add = symbol(
        "add-" + key,
        Icons.plus,
        update(replace(values :+ "")),
        words("Add row", "添加一行"),
        32,
        p.accent,
        p.accent.opacity(.12f),
      )
      val heading = row(8)(section(caption).grow(), add).height(32)
      val rows = values.zipWithIndex.map { (text, i) =>
        val placeholder =
          if (key == "keyword") words("Keyword", "关键词")
          else if (i == 0) words("Program", "程序")
          else words("Argument", "参数") + " " + i
        val remove = symbol(
          s"remove-$key-$i",
          Icons.minus,
          update(replace(values.patch(i, Nil, 1))),
          words("Remove row", "移除该行"),
          30,
          p.muted,
          p.surface,
        )
        row(7)(
          label((i + 1).toString, small, p.muted, Align.Center).width(18),
          input(s"$key-$i", text, placeholder)(v => replace(values.updated(i, v))).grow(),
          remove,
        ).height(40)
      }
      column(7)((heading +: rows)*)
    }
    val args = rows("argument", words("Program & arguments", "程序和参数"), item.command.toVector)(v =>
      item.copy(command = v.toList)
    )
    val keywords = Option.when(draft.launcher)(
      rows("keyword", words("Search keywords", "搜索关键词"), item.keywords)(v =>
        item.copy(keywords = v)
      )
    )
    val hint =
      if (draft.launcher)
        words("One argument per row. Spaces are preserved.", "每行一个参数，空格会保留。")
      else
        words("One argument per row. Remove all rows to hide this action.", "每行一个参数。移除全部行可隐藏此入口。")
    val content = details ++ Vector(column(7)(args, paragraph(hint, small, p.muted))) ++ keywords
    val warning = Option.unless(draft.valid) {
      val message =
        if (draft.launcher && item.name.isBlank) words("Enter a name.", "请填写快捷方式名称。")
        else if (item.command.headOption.forall(_.isBlank))
          words("Enter a program in the first row.", "请在第一行填写程序名。")
        else if (item.keywords.exists(_.isBlank))
          words("Fill or remove empty keywords.", "请填写或移除空的关键词。")
        else words("Check the text in each row.", "请检查每行内容。")
      paragraph(message, small, p.danger)
    }
    column(10)((Vector(scroll(column(gap)(content*))) ++ warning :+ draftFooter(draft.valid))*)
      .grow()
  }
}
