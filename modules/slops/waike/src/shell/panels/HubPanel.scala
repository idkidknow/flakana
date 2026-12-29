package waike.shell.panels

import waike.graphics.*
import waike.shell.*
import waike.shell.Message.*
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
        Option.when(showIcons)(icon(path, if (inner < 140) 14 else 17, tone)),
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
    row(8)(strip.grow(), close).height(PanelView.tabHeight)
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
        val body = if (popup.homeCards) new HomePanel(ctx).view.keyed("cards") else search.matches
        val section = if (popup.homeCards) 0 else if (results.nonEmpty) 1 else 2
        column(PanelView.hubGap)(
          search.search,
          stack(body).page(0, section, vertical = true).grow(),
        )
      case Panel.Tools => tools
      case _ => search.launcher
    }
    val content = stack(page.keyed(popup.panel.toString)).page(0, Panel.tabs.indexOf(popup.panel))
    column(PanelView.hubGap)(tabs, content.grow())
  }
}
