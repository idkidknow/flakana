package waike.shell.preferences

import waike.config.{Field, Fields}
import waike.graphics.*
import waike.shell.{Icons, Model, SaveStatus}
import waike.ui.{Insets, MenuAnchor, Tooltip, Widgets, View}
import waike.ui.View.*
import waike.shell.preferences.Edit.*

private[preferences] final class Form(
    val state: Model,
    val editor: Editor,
    val metrics: Metrics,
    val width: Float,
    val height: Float,
) {
  val p = state.theme.colors
  val words = state.labels
  val widgets = new Widgets(p, (state.theme.radius * .6f).min(15))
  val prefs = editor.values
  val output = editor.output
  val screens = editor.names(state.connected)
  val display = Fields.output(output)
  val narrow = width < 428
  val tiny = width < 340
  val compactTitle = width < 273
  val titleButton = if (compactTitle) 29f else 34f
  val short = height < 525
  val small = Font(12, 500)
  val body = Font(14, 550)
  val strong = Font(15, 650)
  val gap = if (narrow || short) 12f else 16f
  val inset = if (narrow) 10f else 16f
  val preview = new LookPreview(words, widgets, prefs)

  def symbol(
      id: String,
      path: String,
      action: Edit,
      title: String,
      side: Float = 32,
      tint: Color = p.muted,
      background: Color = Color.Transparent,
  ) =
    widgets.iconButton(id, path, action, title, tint, background, side, if (side < 30) 14 else 17)

  def action(id: String, text: String, event: Edit): View[Edit] =
    widgets
      .button(id, event, p.surface, 12)(
        label(text, body, p.text, Align.Center).pad(10, 0)
      )
      .height(38)

  def copyControl(id: String, target: CopyTarget, tip: String, caption: String = ""): View[Edit] = {
    val status = editor.feedback.filter(_.target == target).map(_.ok)
    val (path, color, text) = status match {
      case Some(true) => (Icons.check, p.accent, words("Copied", "已复制"))
      case Some(false) => (Icons.info, p.danger, words("Copy failed", "复制失败"))
      case None => (Icons.copy, p.muted, caption)
    }
    val hint = if (status.nonEmpty) text else tip
    if (caption.isEmpty) symbol(id, path, Copy(target), hint, titleButton, color, p.surface)
    else
      widgets
        .button(id, Copy(target), p.surface, 12)(
          row(7)(
            icon(path, 16, color),
            label(text, body, if (status.isDefined) color else p.text, Align.Center).grow(),
          ).pad(10, 0)
        )
        .size(134, 34)
        .tip(hint)
  }

  def lineInput(id: String, text: String, hint: String, trailing: Option[View[Edit]] = None)(
      update: String => Edit
  ): View[Edit] = {
    val field = widgets
      .textField(id, text, hint, body, maxLength = Fields.lineLimit)(update)
      .pad(Insets(12, 0, if (trailing.isDefined) 40 else 12, 0))
      .height(40)
      .behind { (c, r, s) =>
        c.rect(r, p.surface, 11)
        val edge = if (s.focused) p.accent else p.text.opacity(.12f + .12f * s.hover)
        c.rect(r.inset(.75f), edge, 10, if (s.focused) 1.5f else 1f)
      }
    val controls = trailing.map(button => row()(space, button).pad(5, 0))
    stack((field +: controls.toVector)*).height(40)
  }

  def draftFooter(valid: Boolean): View[Edit] =
    row(8)(
      space,
      action("cancel-draft", words.cancel, Back),
      widgets
        .button("save-draft", Submit, p.accent, 11)(
          label(words("Save", "保存"), body, p.ink, Align.Center).pad(20, 0)
        )
        .enabled(valid),
    ).height(38).pad(Insets(0, 0, 9, 0))

  def link(id: String, path: String, caption: String, event: Edit): View[Edit] =
    widgets
      .button(id, event, p.surface, widgets.radius)(
        row(10)(
          icon(path, 17, p.accent),
          label(caption, body, p.text).grow(),
          icon(Icons.right, 16, p.muted),
        ).pad(inset, 0)
      )
      .height(48)

  def editText(field: Field[String]): View[Edit] = {
    val value = field.get(prefs)
    val button = widgets
      .button("edit-" + field.key, Input(InputTarget.Text(field)), p.base.opacity(.68f), 10)(
        row(6)(label(value, body, p.accent).grow(), icon(Icons.edit, 15, p.muted)).pad(10, 0)
      )
      .height(34)
      .tip(value)
    setting(field, if (narrow) button else button.width((width * .48f).min(300)), stacked = narrow)
  }

  def tabStrip[A](
      id: String,
      current: A,
      tabs: Vector[(A, String, String)],
  )(select: A => Edit): View[Edit] = {
    val dense = compactTitle && tabs.size > 2
    val font = Font(if (dense) 11 else if (compactTitle) 12 else 13, 650)
    val options = tabs.map { (value, path, caption) =>
      val active = current == value
      val tone = if (active) p.accent else p.muted
      val text = label(caption, font, tone, Align.Center)
      val face = if (width < 514) text else row(7)(icon(path, 16, tone), text).wrapWidth
      widgets
        .button(
          id + value,
          select(value),
          if (active) p.accent.opacity(.14f) else Color.Transparent,
          10,
        )(face)
        .grow()
    }
    row(if (dense) 1 else 3)(options*).pad(if (dense) 2 else 4, 4).height(42).surface(p.surface, 13)
  }

  def tabBar[A](
      id: String,
      current: A,
      tabs: Vector[(A, String, String)],
      field: Field[Boolean],
      warning: String = "",
  )(select: A => Edit): View[Edit] = {
    val strip = tabStrip(id, current, tabs)(select)
    val on = field.get(prefs)
    val track = widgets.switchTrack(on)
    val info = new FieldInfo(field, prefs, words).tooltip(title(field))
    val name =
      if (warning.isEmpty) label(title(field), body, p.text)
      else column(1)(label(title(field), body, p.text), label(warning, small, p.muted)).wrapHeight
    val face = if (width < 438) track else row(10)(name, track).pad(4, 0)
    val toggle = widgets
      .button("edit-" + field.key, Change(field, !on))(face)
      .height(38)
      .wrapWidth
      .tip(if (warning.isEmpty) info.title else title(field) + " · " + warning, info.gestures)
    val master = row(3)(mark(field, reserve = false), toggle).wrapWidth.keyed(field.key)
    row(if (narrow) 6 else 12)(strip.grow(), master).height(42).pad(Insets(0, 0, 9, 0))
  }

  def section(text: String): View[Nothing] = label(text, strong, p.text).height(24)

  def empty(path: String, title: String): View[Nothing] =
    column(10)(
      space,
      icon(path, 32, p.muted),
      label(title, strong, p.text, Align.Center),
      space,
    ).pad(8, 0).grow()

  def scopedPage(content: View[Edit]): View[Edit] =
    column(10)(displays, scroll(content)).grow()

  def group(controls: View[Edit]*): View[Edit] = widgets.group(inset)(controls*)

  def buttonGroup(rows: View[Edit]*): View[Edit] =
    widgets.group(inset, clipRows = true)(rows*)

  def scroll(content: View[Edit]): View[Edit] =
    content
      .scroll("scroll-" + editor.page.id + "-" + editor.pane.productPrefix)
      .fadeEdges
      .pad(Insets(0, 0, 9, 0))
      .grow()

  private def saveHint(status: SaveStatus): String = status match {
    case SaveStatus.Temporary => words("Session only", "仅本次会话有效")
    case SaveStatus.Saving => words("Saving…", "正在保存…")
    case SaveStatus.Failed => words("Changes applied but not saved", "更改已生效，但未能保存")
    case _ => ""
  }

  def mark(field: Field[?], reserve: Boolean = true, statusTip: Boolean = true): View[Edit] = {
    val status = state.saves.status(field, prefs)
    val hint = saveHint(status)
    val changed = field.changed(prefs)
    val suffix =
      if (editor.page == Page.Review) field.output.fold("")(name => "/" + name) else ""
    val control =
      if (changed) {
        val info = new FieldInfo(field, prefs, words)
        val title = info.resetLabel + " · " + info.resetValue
        symbol(
          "reset-" + field.key + suffix,
          Icons.reset,
          Restore(field),
          title,
          28,
          p.accent,
          p.accent.opacity(.09f),
        ).tip(title, hint)
      } else if (hint.nonEmpty) box(28, 28).tip(if (statusTip) hint else "")
      else box(0, 0).size(if (reserve) 28 else 0, 0)
    if (hint.isEmpty) control
    else
      control.behind { (c, r, _) =>
        val x = if (changed) r.right - 3 else r.cx
        val y = if (changed) r.y + 3 else r.cy
        if (status == SaveStatus.Temporary)
          c.icon(Icons.clock, Rect(x - 6, y - 6, 12, 12), p.muted, 2.3f)
        else c.circle(x, y, 3, if (status == SaveStatus.Failed) p.danger else p.accent)
      }
  }

  def title(field: Field[?]): String = Catalog.title(field)(words)

  def context(field: Field[?], item: View[Edit]): View[Edit] =
    if (field.output.exists(_.nonEmpty))
      item.hoverGroup.onContext(anchor => OpenMenu(SettingsMenu.Inheritance(field, anchor)))
    else item

  // Custom controls (e.g. the wallpaper player) have no leading field icon.
  def pinMark(field: Field[?]): Option[View[Edit]] = {
    val info = new FieldInfo(field, prefs, words)
    Option.when(info.output.nonEmpty && !info.inherited) {
      val tip = info.tooltip(title(field))
      widgets
        .menuButton(
          "pin-" + field.key,
          at => OpenMenu(SettingsMenu.Inheritance(field, at)),
          curve = 9,
        )(
          icon(Icons.unchain, 17, p.accent)
        )
        .size(28, 28)
        .tip(tip.title, tip.gestures)
    }
  }

  private def describeField(field: Field[?], tip: Tooltip, control: View[Edit]): View[Edit] = {
    val hint = saveHint(state.saves.status(field, prefs))
    control.tip(
      tip.title,
      Vector(tip.gestures, impactTip(field), hint).filter(_.nonEmpty).mkString("\n"),
    )
  }

  // Center the larger hit area on the usual 17 px glyph without moving the text or controls.
  private val linkSize = 28f
  private val linkOutset = (linkSize - 17) / 2
  private def labelPadding(field: Field[?]): Insets =
    Insets(if (field.output.exists(_.nonEmpty)) inset - linkOutset else inset, 0, inset, 0)

  private def inheritanceButton(field: Field[?], info: FieldInfo): View[Edit] = {
    val glyph = Catalog.title(field).icon
    val pinned = !info.inherited
    val chain = if (pinned) Icons.unchain else Icons.chain
    val open = editor.popupMenu.exists {
      case SettingsMenu.Inheritance(f, _) => f.matches(field)
      case _ => false
    }
    val status = if (pinned) info.independent else info.follow
    paint(linkSize, linkSize) { (c, r, s) =>
      val active = s.hover.max(s.value)
      val reveal = if (pinned) 1f else s.groupHover.max(active)
      val tint = if (pinned) p.accent else p.muted.mix(p.accent, active)
      c.rect(r, p.accent.opacity(.11f * active + .08f * s.depression.max(0)), 9)
      if (reveal < 1)
        c.icon(glyph, r.center(17 - 5 * reveal, 17 - 5 * reveal), p.muted.fade(1 - reveal))
      if (reveal > 0) {
        val size = 12 + 5 * reveal + active
        c.icon(chain, r.center(size, size), tint.fade(reveal))
      }
    }.size(linkSize, linkSize)
      .keyed("inherit-" + field.key)
      .value(if (open) 1 else 0)
      .tip(words("Manage inheritance", "管理继承关系") + " · " + status, field.key)
      .pressable
      .pointerAction((_, point) =>
        Some(OpenMenu(SettingsMenu.Inheritance(field, MenuAnchor(point))))
      )
  }

  private def heading(
      field: Field[?],
      info: FieldInfo,
      name: String,
      detail: String,
  ): View[Edit] = {
    val text =
      if (detail.isEmpty && tiny) paragraph(name, body, p.text)
      else if (detail.isEmpty) label(name, body, p.text)
      else {
        val help = if (tiny) paragraph(detail, small, p.muted) else label(detail, small, p.muted)
        column(2)(label(name, body, p.text), help).wrapHeight
      }
    val content =
      if (info.output.nonEmpty) row(11 - linkOutset)(inheritanceButton(field, info), text.grow())
      else if (narrow) text
      else row(11)(icon(Catalog.title(field).icon, 17, p.muted), text.grow())
    content.grow().keyed("label-" + field.key)
  }

  def fieldLabel(
      field: Field[?],
      detail: String = "",
      caption: String = "",
  ): View[Edit] = {
    val name = if (caption.nonEmpty) caption else title(field)
    val info = new FieldInfo(field, prefs, words)
    describeField(field, info.tooltip(name), heading(field, info, name, detail))
  }

  def setting(
      field: Field[?],
      control: View[Edit],
      detail: String = "",
      stacked: Boolean = false,
      caption: String = "",
  ): View[Edit] = {
    val leading = fieldLabel(field, detail, caption)
    val reset = mark(field)
    val item =
      if (stacked)
        column(3)(
          row(6)(leading, reset).pad(labelPadding(field)).height(if (detail.isEmpty) 28 else 39),
          stack(control).pad(inset, 0),
        ).pad(Insets(0, 6, 0, 10))
      else
        row(8)(leading, reset, control)
          .pad(labelPadding(field))
          .height(if (detail.nonEmpty) 64 else 55)
    context(field, item.keyed(field.key))
  }

  /** Only the row owns the toggle, including its label, tooltip and passive switch track. */
  def toggleRow(field: Field[Boolean])(
      content: (FieldInfo, View[Edit], View[Nothing]) => View[Edit]
  ): View[Edit] = {
    val info = new FieldInfo(field, prefs, words)
    val value = field.get(prefs)
    val reset = mark(field, statusTip = false)
    val button = widgets.button("edit-" + field.key, Change(field, !value), fillRow = true)(
      content(info, reset, widgets.switchTrack(value))
    )
    context(field, stack(describeField(field, info.tooltip(title(field)), button)).keyed(field.key))
  }

  def toggle(
      field: Field[Boolean],
      detail: String = "",
      allow: Boolean = true,
      caption: String = "",
  ): View[Edit] = {
    if (!allow)
      setting(
        field,
        stack(widgets.switchTrack(field.get(prefs)).enabled(false)).size(42, 30).tip(detail),
        detail,
        caption = caption,
      )
    else
      toggleRow(field) { (info, reset, track) =>
        val name = if (caption.nonEmpty) caption else title(field)
        val stacked = tiny && detail.nonEmpty
        val leading = heading(field, info, name, if (stacked) "" else detail)
        val main = row(8)(leading, reset, track).pad(labelPadding(field))
        if (!stacked) main.height(if (detail.nonEmpty) 64 else 55)
        else {
          val help = paragraph(detail, small, p.muted, measureAt = Some(width - 9 - 2 * inset))
          column()(main.height(38), stack(help).pad(inset, 0)).pad(Insets(0, 3, 0, 6))
        }
      }
  }

  val numberWidth = (width * .53f).min(316)

  def number(
      field: Field[Int],
      bounds: Range.Inclusive,
      detail: String = "",
      step: Int = 1,
      caption: String = "",
      allow: Boolean = true,
  ): View[Edit] = {
    val min = bounds.start
    val max = bounds.end
    val value = field.get(prefs)
    def change(v: Int) = Adjust(field, v.max(min).min(max))
    val track = widgets.sliderWithGesture(
      "edit-" + field.key,
      (value - min).toFloat / (max - min),
      step = step.toFloat / (max - min),
      // Resizing the host mid-drag moves the slider under the pointer.
      continuous = !state.popup.exists(p =>
        (field.output.contains(p.output) || field.output.contains("")) &&
          (field.key == "bar.width" || field.key == "bar.margin")
      ),
    ) { (v, gesture) =>
      val raw = v * (max - min)
      val offset = if (gesture.isDefined) (raw / step).round * step else raw.round
      Adjust(field, (min + offset).min(max), gesture)
    }
    val formatted = Catalog.format(field, prefs, words)
    val controls = row(4)(
      symbol(
        "less-" + field.key,
        Icons.minus,
        change(value - step),
        words("Decrease", "减少"),
        28,
        p.text,
        p.base.opacity(.58f),
      ).enabled(value > min),
      track.height(34).grow(),
      symbol(
        "more-" + field.key,
        Icons.plus,
        change(value + step),
        words("Increase", "增加"),
        28,
        p.text,
        p.base.opacity(.58f),
      ).enabled(value < max),
      widgets
        .button(
          "value-" + field.key,
          Input(InputTarget.Number(field, bounds)),
          p.base.opacity(.55f),
          8,
        )(
          label(formatted, Font(13, 600), p.accent, Align.Center)
        )
        .size(67, 30)
        .tip(words("Enter exact value", "输入精确值")),
    ).height(34)
    val stacked = width < 490
    setting(
      field,
      if (stacked) controls.enabled(allow)
      else controls.enabled(allow).width(numberWidth),
      detail = detail,
      stacked = stacked,
      caption = caption,
    )
  }

  def choices[A <: Catalog.Choice](
      field: Field[A],
      values: Vector[A],
      caption: String = "",
  ): View[Edit] = {
    val stacked = width < 488 || values.size > 3
    val options = values.map { item =>
      val selected = field.get(prefs) == item
      val title = Catalog.valueName(item, words)
      val id = if (selected) "edit-" + field.key else field.key + "-" + item.toString
      widgets
        .button(
          id,
          Change(field, item),
          if (selected) p.accent.opacity(.18f) else Color.Transparent,
          9,
        )(
          label(title, Font(13, 550), if (selected) p.accent else p.muted, Align.Center)
        )
        .grow()
    }
    val perRow = if (width < 438 && options.size > 3) (options.size + 1) / 2 else options.size
    val rows = options.grouped(perRow).map(group => row(2)(group*).height(30)).toVector
    val buttons =
      column(3)(rows*).pad(3).height(33f * rows.size + 3).surface(p.base.opacity(.64f), 11)
    setting(
      field,
      if (stacked) buttons else buttons.width(if (values.size == 2) 178 else 258),
      stacked = stacked,
      caption = caption,
    )
  }

  def carousel[A](id: String, options: Vector[A], current: A, title: String)(
      change: A => Edit
  ): View[Edit] = {
    def step(i: Int) = change(options(Math.floorMod(options.indexOf(current) + i, options.size)))
    row(2)(
      symbol("prev-" + id, Icons.left, step(-1), words("Previous", "上一个"), 30),
      label(title, body, p.accent, Align.Center, keepEnd = true).grow().tip(title),
      symbol("next-" + id, Icons.right, step(1), words("Next", "下一个"), 30),
    ).pad(2).height(34).surface(p.base.opacity(.63f), 12)
  }

  def outputSelector(id: String, field: Field[String]): View[Edit] = {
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

  def displayName(n: String): String =
    if (n.isEmpty) words("Defaults", "默认值")
    else if (state.connected.contains(n)) n
    else words(s"$n · Offline", s"$n · 离线")

  def reviewName(scope: String): String =
    if (scope.isEmpty) words("Global & defaults", "全局与默认值") else displayName(scope)

  private def affected(keys: Vector[String]): Vector[String] =
    state.connected.distinct.filter(name => keys.exists(prefs.follows(name, _)))

  private def impact(n: Int): String =
    words(if (n == 1) "Affects 1 display" else s"Affects $n displays", s"影响 $n 块屏幕")

  def impactTip(field: Field[?]): String =
    if (!field.output.contains("")) ""
    else {
      val names = affected(Vector(field.key))
      (impact(names.size) +: names).mkString(" · ")
    }

  def defaultHint: Option[View[Edit]] = Option.when(
    output.isEmpty && editor.page.scoped && (editor.pane == Pane.Details ||
      editor.pane.isInstanceOf[Pane.Customize] || editor.pane == Pane.Effects || editor.browsing)
  ) {
    val keys = editor.defaultChanges
    val changed = keys.nonEmpty
    val names = if (changed) affected(keys) else state.connected.distinct
    val count = names.size
    val summary =
      if (changed) impact(count)
      else
        words(
          if (count == 1) "1 display connected" else s"$count displays connected",
          s"已连接 $count 块屏幕",
        )
    val settings = Fields.defaults.all.filter(f => keys.contains(f.key)).map(title)
    val caption = (summary +: settings).mkString(" · ")
    label(caption, small, if (changed) p.accent else p.muted)
      .keyed("default-impact")
      .tip(caption, names.mkString(" · "))
  }

  def displays: View[Edit] = {
    val font = Font(13, 550)
    val gap = if (tiny) 4f else 6f
    val showIcons = !tiny
    val extra = if (showIcons) 54f else 26f
    def tabWidth(n: String) = metrics.width(displayName(n), font).ceil + extra
    val defaultsWidth = tabWidth("")
    val room = width - defaultsWidth - 34 - 2 * gap
    val screenWidth = screens.iterator.map(tabWidth).maxOption.getOrElse(0f)
    val tabsFit = screenWidth * screens.size + (screens.size - 1) * gap <= room
    val changed = editor.overrides.flatMap(_.output).toSet
    def tab(name: String, dropdown: Boolean = false): View[Edit] = {
      val active = if (dropdown) output.nonEmpty else output == name
      val tint = if (active) p.accent else p.muted
      val caption =
        if (dropdown && name.isEmpty) words("Display", "选择屏幕") else displayName(name)
      val content = Vector(
        Option.when(showIcons)(
          icon(if (!dropdown && name.isEmpty) Icons.globe else Icons.monitor, 15, tint)
        ),
        Some(label(caption, font, tint, Align.Center, keepEnd = true).grow()),
        Option.when(changed(name) && (!dropdown || name.nonEmpty))(
          paint(6, 6)((c, r, _) => c.circle(r.cx, r.cy, 3, p.warm))
        ),
        Option.when(dropdown)(icon(Icons.down, 14, tint)),
      ).flatten
      val id = if (dropdown) "select-display" else "output-" + name
      widgets
        .menuButton[Edit](
          id,
          anchor => if (dropdown) OpenMenu(SettingsMenu.Displays(anchor)) else Screen(name),
          if (active) p.accent.opacity(.15f) else p.surface,
          11,
        )(
          row(if (tiny) 3 else 6)(content*).pad(if (tiny) 6 else 10, 0)
        )
        .height(34)
        .tip(caption)
    }
    val choices =
      if (tabsFit) screens.map(n => tab(n).width(screenWidth))
      else Vector(tab(output, dropdown = true).width(room.min(232)))
    val more = widgets
      .menuButton("display-more", anchor => OpenMenu(SettingsMenu.More(anchor)), p.surface, 11)(
        paint(18, 18) { (c, r, _) =>
          for (i <- -1 to 1) c.circle(r.cx + i * 6, r.cy, 1.6f, p.text)
        }
      )
      .size(34, 34)
      .tip(words("Display options", "更多屏幕选项"))
    val used = if (tabsFit) (screenWidth + gap) * screens.size else room.min(232) + gap
    val leading = Option.when(room - used > 68)(label(words("Display", "屏幕"), body, p.text).grow())
    val buttons = if (leading.isDefined) choices else choices.map(_.grow())
    val fields = leading.toVector ++ Vector(tab("").width(defaultsWidth)) ++ buttons :+ more
    row(gap)(fields*).height(34).pad(Insets(0, 0, 9, 0))
  }

  def searchBox(id: String, text: String, placeholder: String)(change: String => Edit): View[Edit] =
    row(6)(
      icon(Icons.search, 18, p.accent),
      widgets.textField(id, text, placeholder, Font(15))(change).grow(),
      if (text.nonEmpty)
        symbol("clear-" + id, Icons.close, change(""), words("Clear", "清空"), 27, p.muted, p.base)
      else box(0, 0),
    ).pad(13, 0).surface(p.surface, widgets.radius, p.accent.opacity(.32f)).height(46)
}
