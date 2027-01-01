package waike.shell.panels

import waike.config.{Background, Side}
import waike.desktop.Machine
import waike.graphics.*
import waike.shell.*
import waike.shell.Message.*
import waike.shell.preferences.LookPreview
import waike.ui.*
import waike.ui.View.*

private[shell] object HomeTrend {
  private val minimum = 6
  private val maximum = 20

  def columns(width: Float): Int = {
    val count = (width / 4).toInt.min(maximum)
    if (count < minimum) 0 else count
  }

  // Keep both charts on the same time span, starting after the last sampler restart.
  def recent(history: Vector[Machine]): Vector[Machine] = {
    val samples = history.reverseIterator
      .take(maximum)
      .takeWhile(m => m.cpu.isDefined && m.memory.percent.isDefined)
      .toVector
    if (samples.size < minimum) Vector.empty else samples
  }
}

/** The blank query page. The tab strip and editor stay mounted above these cards. */
private final class HomePanel(ctx: PanelView) {
  import ctx.*
  private val p = palette
  private val inner = width - 2 * pad
  private val narrow = inner < 232
  private val dense = homeSpace < 305
  private val gap = if (dense) 8f else 12f
  private val glanceHeight = if (narrow) 104 + gap else if (dense) 52f else 72f
  private val footerHeight = if (dense) 34f else 38f
  private val mediaHeight = if (narrow) 90f else if (dense) 56f else 76f

  // Size the upper cards for a player even when idle. The panel itself can shrink to fit.
  private val clockHeight = (homeSpace - 3 * gap - glanceHeight - footerHeight - mediaHeight)
    .min(164)
    .max(if (narrow) 104 else 66)
    .floor
  private val sideBySide = clockHeight < 112 && !narrow
  private val ink = Color.rgb(0x0c1424)
  private val trend = HomeTrend.recent(state.history)

  private def clock: View[Message] = {
    val image = state.wallpaper(output) match {
      case Background.External => Background.Landscape
      case other => other
    }
    val photo = new LookPreview(words, widgets, state.preferences)
    val right = bar.side == Side.Right
    val align = if (right) Align.End else Align.Start
    val foreground = image match {
      case Background.Solid(rgb) => Color.rgb(rgb).foreground
      case _ => Color.White
    }
    val face = paint(0, 0) { (c, r, s) =>
      val short = r.h < 90 || r.w < 185
      val inset = if (r.w < 130) 9f else if (short) 13f else 19f
      val area = r.inset(inset)
      val date = words.date(state.clock)
      val font = Font(if (short) 12 else 14, 550)
      val d = state.clock.date
      val caption =
        if (c.width(date, font) <= area.w) date
        else
          words(
            state.clock.shortDate,
            s"${d.getMonthValue}/${d.getDayOfMonth} 周${words.weekdays(d.getDayOfWeek.getValue - 1)}",
          )
      val main = Font(if (short) 27 else 43, 680, mono = true)
      val time =
        main.copy(size = (main.size * area.w / c.width("00:00", main).max(1)).floor.min(main.size))
      val dy = if (short) 15f else 24f
      c.text(state.clock.clock, area.copy(y = r.cy - dy - 10, h = 2 * dy), time, foreground, align)
      c.text(caption, area.copy(y = r.cy + dy - 9, h = 20), font, foreground, align)
      feedback(c, r, s, foreground)
    }.keyed("hub-clock").pressable.onClick(Show(Panel.Calendar)).tip(words.calendar)
    val usage = paint(0, 0) { (c, r, s) =>
      c.rect(r, ink.opacity(.72f))
      if (sideBySide || inner < 176) {
        val top = r.center(r.w, 24).offset(0, -12)
        metric(c, top, "CPU", p.accent, _.cpu)
        metric(c, top.offset(0, 24), "RAM", p.secondary, _.memory.percent)
      } else {
        val left = r.copy(w = r.w / 2)
        metric(c, left, "CPU", p.accent, _.cpu)
        metric(c, left.offset(left.w, 0), "RAM", p.secondary, _.memory.percent)
        c.line(r.cx, r.y + 10, r.cx, r.bottom - 10, Color.White.opacity(.2f), 1)
      }
      feedback(c, r, s)
    }.keyed("hub-performance")
      .pressable
      .onClick(Show(Panel.Performance))
      .tip(words.stats + "  ·  " + words.uptime(machine.uptime))
    val band = if (inner < 176) 48f else if (clockHeight < 130) 34f else 42f
    val content =
      if (!sideBySide) column()(face.grow(), usage.height(band))
      else if (right) row()(usage.grow(), face.grow(1.2f))
      else row()(face.grow(1.2f), usage.grow())
    content.height(clockHeight).layer { (c, r, draw) =>
      c.saved {
        c.roundClip(r, widgets.radius)
        photo.photo(c, r, image, bar.side)
        image match {
          case Background.Solid(_) => ()
          case Background.Image(_) => c.rect(r, ink.opacity(.56f))
          case _ => c.rect(r, ink.opacity(.38f))
        }
        draw()
      }
    }
  }

  private def feedback(c: Canvas, r: Rect, s: Visual, color: Color = Color.White): Unit = {
    c.rect(r, color.opacity(.09f * s.hover + .06f * s.depression))
    if (s.focusVisible) c.rect(r.inset(2), color, widgets.radius, 1.5f)
  }

  private def metric(
      c: Canvas,
      r: Rect,
      name: String,
      tint: Color,
      read: Machine => Option[Int],
  ): Unit = {
    val tone = tint.mix(Color.White, if (tint.luminance < .4) .55f else .1f)
    val inset = if (r.w < 150) 9f else 16f
    val area = r.copy(x = r.x + inset, w = r.w - 2 * inset)
    val value = Font(13, 650, mono = true)
    val label = Font(11, 600)
    val nameWidth = c.width("CPU", label).max(c.width("RAM", label))
    val valueWidth = c.width("100%", value)
    val x = (area.x + nameWidth + 8).min(area.right - valueWidth).max(area.x)
    c.text(name, area.copy(w = (x - area.x - 2).max(0)), label, tone)
    c.text(words.percent(read(machine)), area.copy(x = x, w = area.right - x), value, Color.White)
    val start = x + valueWidth + 6
    val width = area.right - start
    val count = HomeTrend.columns(width)
    if (count > 0 && trend.nonEmpty) {
      val step = width / count
      val bottom = r.cy + 9
      c.rect(Rect(start, bottom - 1, width, 1), tone.opacity(.2f), .5f)
      trend.iterator.take(count).flatMap(read).zipWithIndex.foreach { (level, i) =>
        val h = (level * 18 / 100f).max(2)
        c.rect(
          Rect(area.right - (i + 1) * step, bottom - h, step - 1.5f, h),
          tone.fade(1 - .48f * i / count),
          1.5f,
        )
      }
    }
  }

  private def glance: View[Message] = {
    val time = state.time
    val timer = time.timer
    val page = time.glance
    val quiet = state.inbox.quiet
    val unread = state.inbox.unread
    val compact = inner < 332
    val diameter = if (dense || compact) 30f else 38f
    def tile(
        id: String,
        action: Message,
        glyph: View[Nothing],
        title: String,
        value: String,
        font: Font,
        tone: Color,
        active: Boolean,
    ): View[Message] = {
      widgets
        .button(id, action)(
          row(if (compact) 6 else 11)(
            glyph,
            column(1)(label(title, small, p.muted), label(value, font, p.text)).wrapHeight.grow(),
          )
            .pad(if (compact) 8 else 13, 0)
        )
        .behind((c, r, s) => c.rect(r, p.surface.mix(tone, .12f * s.value), widgets.radius))
        .value(if (active) 1 else 0)
    }
    val (name, value, glyph) = page match {
      case ClockPage.Alarm =>
        time.book.upcoming match {
          case Some(a) =>
            val day = words.relativeDay(a.next.get / 1440, state.clock)
            (words(s"Alarm · $day", s"闹钟 · $day"), a.show, Icons.alarm)
          case None => (words.alarm, words("Not set", "未设置"), Icons.alarm)
        }
      case ClockPage.Stopwatch =>
        (
          if (time.watch.start.isDefined) words.stopwatch else words("Watch paused", "秒表已暂停"),
          ClockTools.duration(time.watch.elapsed(time.sampled) / ClockTools.second),
          Icons.timer,
        )
      case _ =>
        val title =
          if (timer.running) words.timer else words("Timer paused", "计时已暂停")
        (title, timer.show(time.sampled), Icons.hourglass)
    }
    val dial = stack(icon(glyph, 19, p.warm))
      .size(diameter, diameter)
      .surface(p.warm.opacity(.14f), diameter / 2)
    val glance = tile(
      "hub-time",
      OpenClock(page),
      dial,
      name,
      value,
      if (page == ClockPage.Alarm && time.book.upcoming.isEmpty) {
        if (compact) body else strong
      } else Font(if (compact) 14 else 17, 650, mono = true),
      p.warm,
      timer.running || time.watch.start.isDefined,
    )
      .onSecondary(OpenClock(ClockPage.Alarm))
      .tip(
        words.clockPage(page),
        if (page == ClockPage.Alarm) "" else words("Right-click for alarms", "右键 打开闹钟"),
      )
    val bell = stack(icon(if (quiet) Icons.moon else Icons.bell, 18, p.secondary))
      .size(diameter, diameter)
      .surface(p.secondary.opacity(.14f), diameter / 2)
    val notices = tile(
      "hub-inbox",
      Show(Panel.Notifications),
      bell,
      if (quiet) words.quiet else words.notifications,
      if (unread > 0) words.unread(unread) else words("All read", "全部已读"),
      if (compact) body else strong,
      p.secondary,
      quiet,
    )
      .onSecondary(DoNotDisturb)
      .tip(words("Right-click for Do not disturb", "右键切换勿扰"))
    if (narrow) column(gap)(glance.height(52), notices.height(52))
    else row(gap)(glance.grow(), notices.grow()).height(glanceHeight)
  }

  private def footer: View[Message] = {
    val actions = Vector(
      ("controls", Icons.sliders, Panel.Controls, words("Controls", "快捷设置"), p.accent),
      ("settings", Icons.gear, Panel.Settings, words("Settings", "设置"), p.muted),
      ("session", Icons.power, Panel.Session, words.session, p.warm),
    )
    val showText = actions.forall(a => metrics.width(a._4, small) + 38 <= (inner - 16) / 3)
    val buttons = actions.map { (id, path, panel, title, tint) =>
      val glyph = icon(path, 17, tint)
      val content =
        if (showText) row(7)(space, glyph, label(title, small, p.text), space) else stack(glyph)
      widgets.button("hub-" + id, Show(panel), curve = 11)(content).grow().tip(title)
    }
    row(4)(buttons*).height(footerHeight)
  }

  def view: View[Message] = {
    val music = info.track.map(t => new MediaPanel(ctx).homeTrack(t, mediaHeight, narrow))
    val pinned = homeSpace >= clockHeight + glanceHeight + footerHeight + 2 * gap
    val cards = Vector(clock, glance) ++ music ++ Option.when(!pinned)(footer)
    val content = column(gap)(cards*).scroll("hub-cards").fadeEdges.grow()
    column(gap)((Vector(content) ++ Option.when(pinned)(footer))*)
  }
}
