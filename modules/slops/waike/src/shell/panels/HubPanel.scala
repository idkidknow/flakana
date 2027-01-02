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

  private def tabs: View[Message] = {
    val items = Vector(
      (Panel.Home, Icons.overview, words("Home", "概览")),
      (Panel.Launcher, Icons.apps, words("Apps", "应用")),
      (Panel.Windows, Icons.windows, words.windows),
      (Panel.Tools, Icons.bolt, words("Actions", "操作")),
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
      case Panel.Tools => column(PanelView.hubGap)(search.search, search.matches)
      case _ => search.launcher
    }
    val content = stack(page.keyed(popup.panel.toString)).page(0, Panel.tabs.indexOf(popup.panel))
    column(PanelView.hubGap)(tabs, content.grow())
  }
}
