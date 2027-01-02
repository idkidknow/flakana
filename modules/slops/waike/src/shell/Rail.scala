package waike.shell

import waike.config.{Module, WorkspaceStyle, ClockDate, MenuTab}
import waike.desktop.{Control, Transport}
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*

private[waike] final class Rail(state: Model, output: String, size: Size) {
  import Message.*
  private val words = state.labels
  private val theme = state.theme
  private val bar = state.bar(output)
  private val bounds = Chrome.rail(size, bar)
  private val p = theme.colors
  private val widgets = new Widgets(p)
  private val popup = state.popup.filter(_.output == output).map(_.panel)
  private val compact = bounds.h < 700
  private val gap = if (compact) 4f else 8f
  private val side = (bounds.w - 12).min(if (compact) 32f else 38f)
  private val top = if (bar.margin == 0) 10f else 7f
  private val info = state.info
  private val spaces = state.workspaces(output)
  private val slot = if (compact) 24f else 30f

  private case class Piece(node: View[Message], height: Float)
  private def button(
      id: String,
      path: String,
      label: String,
      panel: Panel,
      tint: Color,
      bg: Color = Color.Transparent,
      glyph: Float = 19,
      gestures: String = "",
  ): View[Message] = {
    val selected = if (popup.contains(panel)) 1f else 0f
    val face = paint(side, side) { (c, r, s) =>
      c.icon(path, r.center(glyph, glyph), tint.mix(p.ink, s.value))
    }.value(selected)
    widgets
      .button(id, Toggle(panel), Color.Transparent, side / 2)(face)
      .size(side, side)
      .tip(label, gestures)
      .behind((c, r, s) =>
        c.rect(
          r,
          if (bg == Color.Transparent) p.accent.opacity(s.value) else bg.mix(p.accent, s.value),
          side / 2,
        )
      )
      .value(selected)
  }

  private def workspaces(count: Int): Piece = {
    val index = spaces.indexWhere(_.active).max(0)
    val first = (index - count / 2).min(spaces.length - count).max(0)
    val rows = spaces.slice(first, first + count).map { space =>
      val active = space.active
      val empty = !state.desktop.occupied(space.id) && space.window.isEmpty && space.name.isEmpty
      val window = state.desktop.windows.find(w => space.window.contains(w.id))
      val application =
        if (bar.workspaceStyle == WorkspaceStyle.Icons) window.flatMap(w => state.appFor(w.app))
        else None
      val tile = paint(side, slot) { (c, r, s) =>
        val selected = s.value
        val diameter = r.h.min(r.w) - 4
        val tint = if (space.urgent) p.warm else if (space.focused) p.accent else p.secondary
        val fill = tint.opacity((.11f * s.depression + .12f * s.hover).max(selected))
        if (bar.workspaceStyle == WorkspaceStyle.Dots) {
          val h = 6 + selected * (diameter - 6)
          val tone =
            (if (empty) p.muted.opacity(.32f) else p.muted).mix(tint, s.hover.max(selected))
          c.rect(r.center(6 + 2 * selected, h), tone, 5)
        } else {
          c.rect(r.center(diameter, diameter), fill, diameter / 2)
          val fg = (if (space.urgent) p.warm else p.text).mix(tint.foreground, selected)
          val appIcon = window.filter(_ => bar.workspaceStyle == WorkspaceStyle.Icons)
          val number = if (empty) s.hover.max(selected) else if (appIcon.nonEmpty) s.hover else 1f
          if (empty) c.circle(r.cx, r.cy, 2.6f, p.muted.opacity(.5f * (1 - number)))
          else
            appIcon.foreach { w =>
              val size = (diameter - 7) * (1 - .24f * number)
              val area = r.center(size, size)
              c.opacity(r, 1 - number) {
                if (!application.flatMap(_.icon).exists(path => c.image(path, area)))
                  Icons.symbol(
                    c,
                    application.fold(w.app)(_.name),
                    w.app,
                    area,
                    fg,
                    application.fold("")(_.command),
                  )
              }
            }
          if (number > 0) c.saved {
            val scale = .8f + .2f * number
            c.translate(r.cx * (1 - scale), r.cy * (1 - scale))
            c.scale(scale, scale)
            c.text(
              space.index.toString,
              r,
              Font(if (compact) 12 else 13, 650),
              fg.fade(number),
              Align.Center,
            )
          }
        }
        if (space.urgent) c.circle(r.right - 4, r.cy - 8, 2.6f, p.warm)
        if (s.focusVisible) c.rect(r.inset(1), p.accent, 14, 1)
      }.keyed(s"workspace-${space.id}")
        .pressable
        .onClick(Workspace(space.id))
        .value(if (active) 1 else 0)
      tile
    }
    val height = rows.length * slot + 8
    val node = column()(rows*)
      .pad(0, 4)
      .surface(p.surface, side / 2)
      .keyed("workspaces")
      .onSecondary(Overview)
      .onStep(d => StepWorkspace(d.toFloat))
    Piece(if (state.popup.nonEmpty) node.onClick(Close) else node, height)
  }

  private def clock: Piece = {
    val today = state.clock
    val date = if (compact) ClockDate.None else bar.clockDate
    val height = date match {
      case ClockDate.None => 68f
      case ClockDate.Day => 92f
      case ClockDate.MonthDay => 114f
    }
    val selected = popup.contains(Panel.Calendar)
    val face = paint(side, height) { (c, r, _) =>
      val digit = Font(if (compact) 17 else 19, 650, mono = true)
      val y = r.y + 34
      val hr = r.center(r.w, 24).copy(y = y - 24)
      val hours = if (bar.clock12H) ((today.hour + 11) % 12 + 1).toString else today.hours
      c.text(hours, hr, digit, p.text, Align.Center)
      if (bar.clock12H)
        c.text(
          if (today.hour < 12) "AM" else "PM",
          hr.offset(0, -14),
          Font(8, 650),
          p.muted,
          Align.Center,
        )
      c.text(today.minutes, hr.offset(0, 23), digit, p.accent, Align.Center)
      if (date != ClockDate.None) {
        val tall = date == ClockDate.MonthDay
        val pill = r.center(27, if (tall) 39 else 18).copy(y = r.y + 69)
        if (state.time.timer.running) c.icon(Icons.timer, pill.center(16, 16), p.warm)
        else if (tall) {
          val month = f"${today.date.getMonthValue}%02d"
          val day = f"${today.date.getDayOfMonth}%02d"
          c.rect(pill, p.surface, 11)
          c.text(month, pill.copy(h = 18), Font(12, 650, mono = true), p.muted, Align.Center)
          c.text(
            day,
            pill.copy(y = pill.bottom - 19, h = 18),
            Font(12, 650, mono = true),
            p.secondary,
            Align.Center,
          )
        } else {
          c.rect(pill, p.surface, 8)
          c.text(today.date.getDayOfMonth.toString, pill, Font(11, 650), p.muted, Align.Center)
        }
      }
    }
    Piece(
      widgets
        .button("clock", Toggle(Panel.Calendar))(face)
        .behind((c, r, s) => c.rect(r, p.surface.fade(s.value), widgets.radius))
        .value(if (selected) 1 else 0)
        .tip(words.date(today, short = true), words("Right-click for timer", "右键 打开计时器"))
        .onSecondary(OpenClock(ClockPage.Timer)),
      height,
    )
  }

  private def status: Piece = {
    val h = if (compact) 26f else 31f
    def cell(id: String, path: String, color: Color) =
      widgets.button(id, Toggle(Panel.Controls))(icon(path, 17, color)).height(h)
    val network = info.network.map { n =>
      val glyph =
        n.primary.fold(if (n.vpn) Icons.shield else Icons.wifiOff)(l => Icons.link(l.kind))
      val done = state.networkCopy.filter(f => f.output == output && f.id == "network")
      val path = done.fold(glyph)(f => if (f.ok) Icons.check else Icons.close)
      val color = done.fold(p.text)(f => if (f.ok) p.accent else p.danger)
      val status = List(
        n.primary.fold(if (n.vpn) "" else words.offline)(_.name),
        if (n.vpn) "VPN" else "",
        n.primaryIPv4.filter(_ => bar.networkAddress).getOrElse(""),
      ).filter(_.nonEmpty).mkString("  ·  ")
      val hint =
        if (n.primaryIPv4.isDefined) words("RMB Details   MMB Copy IPv4", "右键 网络详情    中键 复制 IPv4")
        else words("Right-click for network details", "右键 网络详情")
      val badge = Option
        .when(n.vpn && glyph != Icons.shield && done.isEmpty)(icon(Icons.shield, 11, p.accent))
      val node = widgets
        .button("network", Toggle(Panel.Controls))(
          row(1)((Vector(icon(path, 17, color)) ++ badge)*).wrapWidth
        )
        .height(h)
        .tip(status, hint)
        .onSecondary(Toggle(Panel.Network))
      if (n.primaryIPv4.isDefined) node.onMiddle(CopyPrimaryIPv4) else node
    }
    val volume = info.sound.map { a =>
      cell("volume", if (a.muted) Icons.mute else Icons.speaker, if (a.muted) p.warm else p.text)
        .tip(
          if (a.muted) words.muted else s"${words.volume}  ·  ${a.level}%",
          if (a.muted)
            words("RMB Devices   MMB Unmute   Scroll Vol", "右键 设备    中键 取消静音    滚轮 音量")
          else words("RMB Devices   MMB Mute   Scroll Vol", "右键 设备    中键 静音    滚轮 音量"),
        )
        .onSecondary(Toggle(Panel.Audio))
        .onMiddle(Adjust(Control.Mute))
        .onStep(d => Adjust(Control.Volume((a.level - d * 5).max(0).min(100))))
    }
    val battery =
      info.machine.battery.filterNot(b => bar.hideFullBattery && b.level == 100).map { b =>
        val color = if (b.charging) p.accent else if (b.level < 20) p.danger else p.text
        val glyph = paint(20, 20) { (c, r, _) =>
          c.icon(Icons.battery, r, color)
          c.rect(Rect(r.x + 4, r.y + 7, 10 * b.level / 100f, 6), color, 1)
        }.size(20, 20)
        widgets
          .button("battery", Toggle(Panel.Controls))(glyph)
          .height(h)
          .tip(s"${b.level}%  ·  ${words.battery(b)}")
      }
    val indicators = Vector(
      network.filter(_ => bar.showNetwork),
      volume.filter(_ => bar.showVolume),
      battery,
    ).flatten
    if (indicators.isEmpty || bounds.h < 530)
      Piece(
        button("status", Icons.sliders, words.settings, Panel.Controls, p.accent, p.surface),
        side,
      )
    else
      Piece(
        column()(indicators*)
          .pad(0, 4)
          .behind((c, r, s) => c.rect(r, p.surface.mix(p.accent, .18f * s.value), side / 2))
          .value(
            if (
              popup.exists(p =>
                p == Panel.Controls || p == Panel.Audio ||
                  p == Panel.Network || p == Panel.Appearance || p == Panel.Settings
              )
            ) 1
            else 0
          )
          .keyed("status"),
        indicators.size * h + 8,
      )
  }

  val trayLayout: TrayLayout = {
    val enabled = bar.enabled && (bar.start ++ bar.center ++ bar.end).contains(Module.Tray)
    val limit = if (!enabled) 0 else if (compact) bar.trayLimit.min(2) else bar.trayLimit
    TrayLayout.arrange(state.items, state.settings.trayApps, limit)
  }

  private def tray: Option[Piece] = {
    val items = trayLayout.onRail
    val opened = state.popup.filter(p => p.output == output && p.panel == Panel.Tray)
    Option.when(state.items.nonEmpty) {
      val icons = items.map { item =>
        val face = TrayIcon.view(item, state, bar.traySize.toFloat)
        val activate = if (item.menuOnly) TrayMenu(item) else TrayClick(item, false)
        val selected = opened.exists(_.tray.exists(_.item.id == item.id))
        widgets
          .button("item-" + item.id, activate)(face)
          .height(27)
          .behind((c, r, s) => c.rect(r, p.surface.fade(s.value), 12))
          .value(if (selected) 1 else 0)
          .tip(TrayIcon.title(item, state))
          .onSecondary(TrayMenu(item))
          .onMiddle(TrayClick(item, true))
      }
      val more = Option.when(trayLayout.more.nonEmpty) {
        val overflow = items.nonEmpty
        val selected = opened.exists(p => p.trayOverflow == overflow && p.tray.forall(_.fromList))
        val color = if (selected) p.accent else p.muted
        widgets
          .button("tray-more", if (overflow) TrayOverflow else Toggle(Panel.Tray))(
            if (overflow) label(s"+${trayLayout.more.size}", Font(12, 600), color, Align.Center)
            else icon(Icons.apps, 17, color)
          )
          .height(27)
          .behind((c, r, s) => c.rect(r, p.surface.fade(s.value), 12))
          .value(if (selected) 1 else 0)
          .onSecondary(TraySettings)
          .tip(
            if (overflow) words("More apps", "更多应用") else words("System tray", "系统托盘"),
            words("Right-click for tray settings", "右键打开托盘设置"),
          )
      }
      val all = icons ++ more
      Piece(column()(all*).keyed("tray"), all.size * 27f)
    }
  }

  private def build(module: Module, count: Int): Option[Piece] = module match {
    case Module.Launcher =>
      val target = bar.menuTab match {
        case MenuTab.Home => Panel.Home
        case MenuTab.Launcher => Panel.Launcher
        case MenuTab.Windows => Panel.Windows
        case MenuTab.Tools => Panel.Tools
      }
      val glyph = paint(side, side) { (c, r, s) =>
        c.rect(r, p.accent.mix(p.secondary, s.hover * .8f), side * .41f)
        val length = (24 + s.hover * 2) * (1 - .2f * s.value)
        if (s.value < 1) c.icon(Icons.mark, r.center(length, length), p.ink.fade(1 - s.value), 0)
        val cross = 16 + 5 * s.value
        if (s.value > 0) c.icon(Icons.close, r.center(cross, cross), p.ink.fade(s.value))
        if (state.desktop.overview) c.circle(r.right - 3, r.y + 3, 3, p.warm)
      }
      Some(
        Piece(
          glyph
            .keyed("launcher")
            .pressable
            .value(if (popup.exists(_.inHub)) 1 else 0)
            .onClick(Toggle(if (popup.exists(_.inHub)) Panel.Home else target))
            .onSecondary(Overview)
            .onMiddle(Toggle(Panel.Settings))
            .tip(
              if (popup.exists(_.inHub)) words.close else words("Main menu", "主菜单"),
              if (state.desktop.connected) words("RMB  Overview    MMB  Settings", "右键 总览    中键 设置")
              else words("Middle-click for settings", "中键 设置"),
            ),
          side,
        )
      )
    case Module.Workspaces => Option.when(spaces.nonEmpty)(workspaces(count))
    case Module.Windows =>
      Option.when(state.desktop.connected && bounds.h >= 570) {
        val tip = state.desktop.activeWindow(output).fold(words.windows)(_.title)
        Piece(
          (if (bar.windowIcon && state.desktop.activeWindow(output).nonEmpty) {
             val app = state.desktop.activeWindow(output).get.app
             val file = state.appIcon(app)
             widgets
               .button("windows", Toggle(Panel.Windows))(paint(side, side) { (c, r, _) =>
                 val bounds = r.center(21, 21)
                 if (!file.exists(f => c.image(f, bounds)))
                   Icons.symbol(c, app, app, bounds, p.text)
               })
               .behind((c, r, s) => c.rect(r, p.accent.opacity(.16f * s.value), widgets.radius))
               .value(if (popup.contains(Panel.Windows)) 1 else 0)
           } else button("windows", Icons.windows, tip, Panel.Windows, p.muted))
          .tip(tip, words("Right-click for overview", "右键 总览"))
          .onSecondary(Overview),
          side,
        )
      }
    case Module.Clock => Some(clock)
    case Module.Media =>
      info.track.filter(_ => bounds.h >= 580).map { track =>
        val gestures = List(
          Option.when(track.canToggle)(
            if (track.playing) words("RMB  Pause", "右键 暂停") else words("RMB  Play", "右键 播放")
          ),
          Option.when(track.canGoBack || track.canGoNext)(words("Scroll  Tracks", "滚轮 切歌")),
        ).flatten.mkString("    ")
        val media = paint(side, side) { (c, r, s) =>
          c.circle(r.cx, r.cy, side / 2, p.secondary.opacity(.14f + s.hover * .09f + s.value * .2f))
          val cover = bar.mediaCover && track.art.exists(file =>
            c.saved {
              c.roundClip(r, side / 2)
              c.image(file, r, cover = true)
            }
          )
          if (!cover)
            c.icon(
              if (track.playing) Icons.music else Icons.play,
              r.center(18, 18),
              p.secondary,
              if (track.playing) 1.8f else 0,
            )
        }.keyed("media")
          .pressable
          .value(if (popup.contains(Panel.Media)) 1 else 0)
          .onClick(Toggle(Panel.Media))
          .onSecondary(Playback(Transport.PlayPause))
          .onStep(d => Playback(if (d > 0) Transport.Next else Transport.Previous))
          .tip(track.title, gestures)
        Piece(media, side)
      }
    case Module.Stats =>
      Option.when(bounds.h >= 650) {
        val stats = info.machine
        val cpu = words.percent(stats.cpu)
        val memory = words.percent(stats.memory.percent)
        val rings =
          if (bar.statsNumbers)
            column(0)(
              label(cpu, Font(11, 600), p.accent, Align.Center).height(14),
              label(memory, Font(11, 600), p.secondary, Align.Center).height(14),
            ).wrapHeight
          else
            stack(
              widgets.ring(stats.cpu.getOrElse(0) / 100f, 27, p.accent, 3, animate = false),
              widgets
                .ring(stats.memory.percent.getOrElse(0) / 100f, 16, p.secondary, 3, animate = false),
            )
        Piece(
          widgets
            .button("stats", Toggle(Panel.Performance))(rings)
            .behind((c, r, s) => c.rect(r, p.accent.opacity(.16f * s.value), widgets.radius))
            .value(if (popup.contains(Panel.Performance)) 1 else 0)
            .tip(s"CPU $cpu   ·   RAM $memory"),
          side,
        )
      }
    case Module.Tray => tray
    case Module.Notifications if !state.notificationServer && state.inbox.entries.isEmpty => None
    case Module.Notifications =>
      val count = state.inbox.unread
      val control = button(
        "notifications",
        if (state.inbox.quiet) Icons.moon else Icons.bell,
        if (count > 0) words.unread(count)
        else if (state.inbox.quiet) words.quiet
        else words.notifications,
        Panel.Notifications,
        if (state.inbox.quiet) p.secondary else p.text,
        gestures =
          if (state.inbox.quiet) words("Right-click to turn off Do Not Disturb", "右键 关闭勿扰")
          else words("Right-click for Do Not Disturb", "右键 开启勿扰"),
      ).onSecondary(DoNotDisturb)
      val dot = paint(side, side) { (c, r, _) =>
        if (count > 0 && bar.unreadCount) {
          val badge = r.center(17, 14).offset(7, -7)
          c.rect(badge, p.warm, 7)
          c.text(
            if (count > 99) "99+" else count.toString,
            badge,
            Font(9, 700),
            p.warm.foreground,
            Align.Center,
          )
        } else if (count > 0) c.circle(r.cx + 7, r.cy - 7, 3.5f, p.warm)
      }
      Some(Piece(stack(control, dot), side))
    case Module.Status => Some(status)
    case Module.Session =>
      Some(Piece(button("session", Icons.power, words.session, Panel.Session, p.warm), side))
  }

  def view: View[Message] = {
    val keys = bar.start ++ bar.center ++ bar.end
    val fixed = keys.filterNot(_ == Module.Workspaces).flatMap(k => build(k, 0).map(k -> _)).toMap
    val used = fixed.valuesIterator.map(_.height).sum + gap * fixed.size + 2 * top + 8
    val capacity = ((bounds.h - used) / slot).toInt.max(1)
    val parts =
      if (keys.contains(Module.Workspaces) && spaces.nonEmpty)
        fixed.updated(Module.Workspaces, workspaces(capacity))
      else fixed
    def group(keys: Vector[Module]) = keys.flatMap(parts.get)
    val start = group(bar.start)
    val center = group(bar.center)
    val end = group(bar.end)
    def length(items: Vector[Piece]) = items.map(_.height).sum + gap * (items.size - 1).max(0)
    val available = bounds.h - 2 * top
    val minimum = length(start) + length(center) + length(end) + 2 * gap
    val factor = (available / minimum.max(1)).max(0).min(1)
    val first = bounds.y + top
    val last = bounds.bottom - top - length(end) * factor
    val middle = (bounds.cy - length(center) * factor / 2)
      .max(first + (length(start) + gap) * factor)
      .min(last - (length(center) + gap) * factor)
    def place(at: Float, items: Vector[Piece]): Vector[View[Message]] = {
      var offset = at
      items.map { part =>
        val view = part.node.size(side, part.height * factor).at(bounds.cx - side / 2, offset)
        offset += (part.height + gap) * factor
        view
      }
    }
    val all = place(first, start) ++ place(middle, center) ++ place(last, end)
    // The launcher and status modules can both be hidden.
    val area = box(bounds.w, bounds.h)
      .at(bounds.x, bounds.y)
      .keyed("rail-background")
      .onSecondary(Toggle(Panel.Settings))
    val background = if (state.popup.nonEmpty) area.onClick(Close) else area
    stack((background +: all)*)
  }
}
