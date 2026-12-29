package waike.shell.panels

import waike.config.Background
import waike.graphics.*
import waike.shell.*
import waike.shell.Message.*
import waike.shell.preferences.LookPreview
import waike.ui.*
import waike.ui.View.*

private final class HubPanel(ctx: PanelView) {
  import ctx.*
  private val p = palette
  private val search = new SearchPanel(ctx)
  private val inner = width - pad * 2
  private val tiny = inner < 320

  private def tabs: View[Message] = {
    val items = Vector(
      (Panel.Home, Icons.overview, words("Home", "概览")),
      (Panel.Launcher, Icons.apps, words("Apps", "应用")),
      (Panel.Windows, Icons.windows, words.windows),
      (Panel.Tools, Icons.sliders, words("Tools", "工具")),
    )
    val font = Font(13, 620)
    val room = (inner - 54) / items.size
    val showNames = items.forall(t => metrics.width(t._3, font) + 10 <= room)
    val showIcons = !showNames || items.forall(t => metrics.width(t._3, font) + 33 <= room)
    val buttons = items.map { (panel, path, title) =>
      val active = popup.panel == panel
      val tone = if (active) p.accent else p.muted
      val content = Vector(
        Option.when(showIcons)(icon(path, 17, tone)),
        Option.when(showNames)(label(title, font, if (active) tone else p.text, Align.Center)),
      ).flatten
      widgets
        .button(
          "tab-" + panel,
          Show(panel),
          Color.Transparent,
          10,
        )(
          row(5)((space +: content :+ space)*)
        )
        .tip(title + "  ·  Ctrl+Tab")
        .grow()
    }
    val strip = row(2)(buttons*)
      .pad(3)
      .behind { (c, r, s) =>
        c.rect(r, p.surface, 13)
        val inner = r.inset(3)
        val stride = (inner.w + 2) / items.size
        c.rect(
          inner.copy(x = inner.x + s.value * stride, w = stride - 2),
          p.accent.opacity(.17f),
          10,
        )
      }
      .value(Panel.tabs.indexOf(popup.panel).toFloat)
    row(8)(strip.grow(), close).height(40)
  }

  private def clock: View[Message] = {
    val image = state.wallpaper(output) match {
      case Background.External => Background.Landscape
      case other => other
    }
    val photo = new LookPreview(words, widgets, state.preferences)
    val face = paint(0, 120) { (c, r, s) =>
      c.saved {
        c.roundClip(r, widgets.radius)
        photo.photo(c, r, image, bar.side)
        c.gradient(
          r.origin,
          Point(r.right, r.y),
          Color.rgb(0x111827).opacity(.8f),
          Color.rgb(0x111827).opacity(.40f),
          Color.Black.opacity(.02f),
        ) { c.rect(r, Color.White) }
        val area = r.inset(19)
        c.text(
          state.clock.clock,
          area.copy(y = r.cy - 42, h = 53),
          Font(if (tiny) 34 else 40, 680, mono = true),
          Color.White,
        )
        c.text(
          words.date(state.clock),
          area.copy(y = r.cy + 14, h = 24),
          Font(14, 560),
          Color.White,
        )
        c.rect(r, Color.White.opacity(s.hover * .08f))
        if (s.focusVisible) c.rect(r.inset(1), p.accent, widgets.radius, 2)
      }
    }.height(120)
    face.pressable.keyed("hub-clock").onClick(Show(Panel.Calendar)).tip(words.calendar)
  }

  private def glance: View[Message] = {
    val timer = state.timer
    val play = if (timer.running) Icons.pause else Icons.play
    val dial = stack(
      widgets.ring(timer.remaining.toFloat / state.duration, 35, p.warm, 3),
      icon(play, 14, p.warm, 0),
    ).size(35, 35)
    val focus = widgets
      .button("hub-focus", Message.Timer, p.surface)(
        row(10)(
          dial,
          column(2)(
            label(words("Focus", "专注"), small, p.muted),
            label(timer.show, Font(17, 650, mono = true), p.text),
          ).wrapHeight.grow(),
        ).pad(13, 0)
      )
      .onSecondary(Show(Panel.Calendar))
      .tip(words("Right-click for timer controls", "右键 打开计时详情"))
    val quiet = state.inbox.quiet
    val notices = widgets
      .button("hub-inbox", Show(Panel.Notifications), p.surface)(
        row(10)(
          stack(icon(if (quiet) Icons.moon else Icons.bell, 19, p.secondary))
            .size(35, 35)
            .surface(p.secondary.opacity(.13f), 18),
          column(2)(
            label(words.notifications, small, p.muted),
            label(if (quiet) words.quiet else words.unread(state.inbox.unread), strong, p.text),
          ).wrapHeight.grow(),
        ).pad(13, 0)
      )
      .onSecondary(DoNotDisturb)
      .tip(words("Right-click for Do not disturb", "右键切换勿扰"))
    if (tiny) column(8)(focus.height(60), notices.height(60))
    else row(10)(focus.grow(), notices.grow()).height(70)
  }

  private def footer: View[Message] = {
    val buttons = Vector(
      ("controls", Icons.sliders, Panel.Controls, words.settings, p.text),
      ("settings", Icons.gear, Panel.Settings, words("Waike settings", "Waike 设置"), p.text),
      ("session", Icons.power, Panel.Session, words.session, p.warm),
    ).map { (id, path, panel, title, tint) =>
      widgets.iconButton("hub-" + id, path, Show(panel), title, tint, p.surface, 34, 17)
    }
    val caption = widgets
      .button("hub-performance", Show(Panel.Performance))(
        row(8)(
          icon(Icons.pulse, 17, p.accent),
          label(
            if (tiny) s"${machine.cpu}%" else s"CPU  ${machine.cpu}%    RAM  ${machine.memory}%",
            small,
            p.muted,
          ).grow(),
        ).pad(3, 0)
      )
      .tip(words.stats)
      .grow()
    row(9)((caption +: buttons)*).height(34)
  }

  private def home: View[Message] = {
    val music = info.track.map(t => new MediaPanel(ctx).track(t).height(100))
    val cards = Vector(Some(clock), Some(glance), music).flatten
    val content = column(12)(cards*).scroll("hub-cards").fadeEdges(p.base).grow()
    column(14)(content, footer)
  }

  private def tools: View[Message] = {
    def action(id: String, name: String, path: String, msg: Message, active: Boolean = false) =
      keyButton("tool-" + id, name, path, msg, active).height(48)
    val desktop = Vector(
      action("overview", words.overview, Icons.overview, Overview),
      action("quiet", words.quiet, Icons.moon, DoNotDisturb, state.inbox.quiet),
      action("calendar", words.calendar, Icons.calendar, Show(Panel.Calendar)),
      action("notifications", words.notifications, Icons.bell, Show(Panel.Notifications)),
      action("controls", words.settings, Icons.sliders, Show(Panel.Controls)),
      action("performance", words.stats, Icons.pulse, Show(Panel.Performance)),
      action("appearance", words("Appearance", "外观"), Icons.picture, Show(Panel.Appearance)),
      action("settings", words("Waike settings", "Waike 设置"), Icons.gear, Show(Panel.Settings)),
    )
    val commands = state.settings.commands
    val quick = Vector(
      ("terminal", words("Terminal", "终端"), Icons.terminal, commands.terminal),
      ("files", words("Files", "文件管理器"), Icons.files, commands.files),
    ).collect {
      case (id, title, path, argv) if argv.nonEmpty => action(id, title, path, Run(argv))
    }
    val custom = state.settings.shortcuts.zipWithIndex.map { (app, i) =>
      action("shortcut-" + i, app.name, Icons.code, Run(app.command))
    }
    def group(title: String, items: Vector[View[Message]]) = {
      val count = if (tiny) 1 else 2
      val rows = items
        .grouped(count)
        .map { line =>
          row(9)(line.map(_.grow())*).height(48)
        }
        .toVector
      column(9)((label(title, body, p.muted) +: rows)*)
    }
    val entries = Vector(
      Some(group(words("Desktop", "桌面"), desktop)),
      Option.when(quick.nonEmpty)(group(words("Quick launch", "快速打开"), quick)),
      Option.when(custom.nonEmpty)(group(words("Shortcuts", "快捷方式"), custom)),
    ).flatten
    column(18)(entries*).scroll("hub-tools").fadeEdges(p.base).grow()
  }

  def view: View[Message] = {
    val page = popup.panel match {
      case Panel.Home =>
        // Keep the editor and caret fixed when the cards give way to search results.
        val body = if (popup.homeCards) home.keyed("cards") else search.matches
        val section = if (popup.homeCards) 0 else if (results.nonEmpty) 1 else 2
        column(14)(search.search, stack(body).page(0, section, vertical = true).grow())
      case Panel.Tools => tools
      case _ => search.launcher
    }
    val content = stack(page.keyed(popup.panel.toString)).page(0, Panel.tabs.indexOf(popup.panel))
    column(14)(tabs, content.grow())
  }
}
