package waike.shell.panels

import waike.config.Side
import waike.shell.*
import waike.shell.Message.*
import waike.shell.preferences.SettingsPanel
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*

private[waike] object PanelView {
  val resultStride = 58f
  val tabHeight = 40f
  val queryHeight = 50f
  val hubGap = 14f
}

private[waike] final class PanelView(
    val state: Model,
    val popup: Popup,
    screen: Size,
    val metrics: Metrics,
    val trayLayout: TrayLayout,
    previous: Option[Rect] = None,
    arrivals: Int = 0,
    expandInbox: Boolean = false,
    keepNetworkHeight: Boolean = false,
) {
  private val theme = state.theme
  private[panels] val words = state.labels
  private[panels] val palette = theme.colors
  private[panels] val widgets = new Widgets(palette, (theme.radius * .65f).min(16))
  private[panels] val info = state.info
  private[panels] val machine = info.machine
  private[panels] val output = popup.output
  private[panels] val bar = state.bar(output)
  private[panels] val small = Font(12, 500)
  private[panels] val body = Font(14, 550)
  private[panels] val strong = Font(15, 650)

  private[panels] def quickLaunch: List[(String, String, String, Message)] = {
    val commands = state.settings.commands
    val terminal = if (commands.terminal.isEmpty) SetupTerminal else Run(commands.terminal)
    ("terminal", words("Terminal", "终端"), Icons.terminal, terminal) ::
      Option
        .when(commands.files.nonEmpty)(
          ("files", words("Files", "文件管理器"), Icons.files, Run(commands.files))
        )
        .toList
  }

  private[panels] val compact = screen.w < 450
  private[panels] val pad = if (compact) 14f else 22f
  private val maxWidth =
    if (popup.panel == Panel.Settings) 824f
    else if (popup.panel.inHub) 438f
    else if (popup.panel == Panel.Tray) 304f
    else 392f
  private[panels] val width =
    (screen.w - (if (bar.enabled) bar.zone else 0) - 14).max(1).min(maxWidth)
  private val attachment = Attachment(bar, screen.h, theme.radius.toFloat)
  private[panels] val available = attachment.available
  private[panels] val clockHeader = available >= 460
  private val hubHeight = available.min(605)
  private[panels] val shortSession = popup.panel == Panel.Session && available < 340
  private val verticalPad = if ((popup.panel.inHub && available < 480) || shortSession) 12f else 20f
  private val hubHeader =
    2 * verticalPad + PanelView.tabHeight + PanelView.queryHeight + 2 * PanelView.hubGap
  private[panels] val homeSpace = hubHeight - hubHeader
  private val settingsHeight = attachment.place((screen.h - 724) / 2, 724, previous).height
  private[panels] val results = popup.results(state)
  def selectedKey: Option[String] = results.lift(popup.selected).map(_.key)

  private[panels] val stackSearch = width - pad * 2 < 310
  private val searchChrome =
    hubHeader - 3 + (if (stackSearch && popup.panel != Panel.Home) 44f else 0f) +
      (if (popup.selected < 0) 24f else 0f)
  private val listRows = ((available - searchChrome) / PanelView.resultStride).toInt.max(1).min(7)
  private val searchHeight = searchChrome + PanelView.resultStride * listRows

  def frame(preferred: Size, anchor: Float): Rect = {
    val rail = Chrome.rail(screen, bar)
    val target = popup.panel match {
      case Panel.Home if popup.homeCards => preferred.h.min(hubHeight)
      case Panel.Tools => preferred.h.min(hubHeight)
      case Panel.Home | Panel.Launcher | Panel.Windows =>
        searchHeight.min(if (results.isEmpty) 349f else preferred.h)
      case Panel.Settings => settingsHeight
      case Panel.Calendar => if (clockHeader) 460f else 400f
      case Panel.Network =>
        val fit = preferred.h.max(264).min(640)
        if (keepNetworkHeight) previous.fold(fit)(_.h) else fit
      case Panel.Audio => preferred.h.max(255).min(578)
      case Panel.Media if info.track.isEmpty => 280f
      case Panel.Notifications =>
        // Reserve one ordinary card at minimum. Only an explicit expansion can move an open sheet.
        val fit = preferred.h.max(304).min(620)
        previous.fold(fit)(r => if (expandInbox) r.h.max(fit) else r.h)
      case Panel.Tray =>
        if (popup.tray.exists(_.page.rows.isEmpty)) previous.fold(192f)(_.h)
        else preferred.h.min(552)
      case _ => preferred.h
    }
    val h = target.min(available)
    val x =
      if (bar.side == Side.Left) (if (bar.enabled) rail.right else 0f)
      else (if (bar.enabled) rail.x else screen.w) - width
    val placement = if (popup.panel.inHub) hubHeight else h
    val center = if (popup.panel == Panel.Settings) screen.h / 2 else anchor
    // Keep the hub header anchored while search results and tabs change height.
    val fixed = attachment.place(center - placement / 2, placement, previous)
    val span = previous match {
      case Some(prior) if popup.tray.exists(_.parents.nonEmpty) =>
        // Keep the header stationary. Reach toward the originating icon when it's nearby,
        // but don't leave more than two rows of blank space under a short submenu.
        val room = screen.h - attachment.inset - prior.y
        val height = h.max(anchor + 22 - prior.y).min(h + 72).min(room)
        val fit = attachment.place(prior.y, height, previous)
        if (fit.y == prior.y) fit else Attachment.Span(prior.y, room)
      case _ if h == placement => fixed
      case _ => attachment.place(fixed.y, h, previous)
    }
    Rect(x, span.y, width, span.height)
  }

  private[panels] def close = widgets.iconButton(
    "close",
    Icons.close,
    Close,
    words.close,
    palette.muted,
    palette.surface,
    32,
    16,
  )

  private[panels] def heading(
      title: String,
      leading: String,
      subtitle: String = "",
      action: Option[View[Message]] = None,
      gap: Float = 12,
  ): View[Message] = {
    val name = label(title, Font(20, 650), palette.text)
    val text =
      if (subtitle.isEmpty) name.grow()
      else column(2)(name, label(subtitle, small, palette.muted)).wrapHeight.grow()
    val controls = Vector(icon(leading, 21, palette.accent), text) ++ action :+ close
    row(gap)(controls*).height(48)
  }

  private[panels] def card[A](v: View[A]): View[A] = v.surface(palette.surface, widgets.radius)

  private[panels] def empty(iconName: String, title: String, detail: String = ""): View[Nothing] = {
    val message = Vector(
      icon(iconName, 30, palette.muted),
      label(title, strong, palette.text, Align.Center),
    ) ++ Option.when(detail.nonEmpty)(label(detail, small, palette.muted, Align.Center))
    column(10)((space +: message :+ space)*).pad(12, 0).grow()
  }

  private[panels] def keyButton(
      id: String,
      labelText: String,
      path: String,
      msg: Message,
      active: Boolean = false,
      color: Color = palette.accent,
  ): View[Message] =
    widgets
      .button(id, msg, if (active) color.opacity(.15f) else palette.surface, 12)(
        row(9)(
          icon(path, 17, if (active) color else palette.muted),
          label(labelText, body, if (active) color else palette.text).grow(),
        ).pad(13, 0)
      )
      .height(42)

  private[panels] def controlsFooter(actions: View[Message]*): View[Message] = {
    val back = Show(Panel.Controls)
    if (actions.isEmpty) keyButton("back", words.settings, Icons.left, back)
    else {
      val arrow = widgets.iconButton(
        "back",
        Icons.left,
        back,
        words.settings,
        palette.muted,
        palette.surface,
        42,
        17,
      )
      row(8)((arrow +: actions.map(_.grow()))*).height(42)
    }
  }

  def view: View[Message] = {
    val contents = popup.panel match {
      case Panel.Home | Panel.Launcher | Panel.Windows | Panel.Tools => new HubPanel(this).view
      case Panel.Calendar => new CalendarPanel(this).calendar
      case Panel.Controls => new ControlsPanel(this).controls
      case Panel.Audio => new ControlsPanel(this).audioDevices
      case Panel.Network => new NetworkPanel(this).networks
      case Panel.Appearance => new AppearancePanel(this).view
      case Panel.Settings => new SettingsPanel(state, width, settingsHeight, metrics).view
      case Panel.Media => new MediaPanel(this).media
      case Panel.Performance => new PerformancePanel(this).view
      case Panel.Notifications => new NotificationPanel(this).notifications(arrivals)
      case Panel.Session => new MenuPanel(this).session
      case Panel.Tray => new MenuPanel(this).tray
    }
    val scroll = popup.panel match {
      case Panel.Home | Panel.Tools | Panel.Launcher | Panel.Windows | Panel.Notifications |
          Panel.Tray | Panel.Audio | Panel.Network | Panel.Appearance | Panel.Settings =>
        false
      case Panel.Controls | Panel.Session => true
      case Panel.Calendar => available < 306
      case Panel.Media => available < 496
      case Panel.Performance => false
    }
    val content = if (scroll) {
      val natural = popup.panel match {
        case Panel.Calendar => contents.height(270)
        case _ => contents
      }
      stack(natural.scroll("viewport"))
    } else contents
    val padded = popup.panel match {
      case Panel.Settings => content
      case Panel.Tray => content.pad(Insets(14, 15, 14, 17))
      case Panel.Notifications =>
        // Mount the permanent scrollbar gutter inside the panel's right margin.
        content.pad(Insets(pad, verticalPad, pad - scrollbarWidth, verticalPad))
      case _ => content.pad(pad, verticalPad)
    }
    val key = popup.tray match {
      case Some(menu) => s"tray-${menu.item.id}-${menu.page.parent}"
      case None if popup.trayOverflow => "tray-overflow"
      case None => if (popup.panel.inHub) "hub" else popup.panel.toString
    }
    padded.keyed(key)
  }
}
