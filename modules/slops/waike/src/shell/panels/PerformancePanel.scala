package waike.shell.panels

import waike.desktop.{Machine, Processes}
import waike.graphics.*
import waike.shell.*
import waike.shell.Message.*
import waike.ui.*
import waike.ui.View.*

private final class PerformancePanel(ctx: PanelView) {
  import ctx.*
  private val p = palette
  private val narrow = width - pad * 2 < 280
  private val dense = available < 630
  private val gap = if (dense) 8f else 12f
  private val inset = if (narrow) 10f else 14f
  private val inner = width - pad * 2 - inset * 2 - scrollbarWidth
  private val numeric = Font(if (narrow) 11 else 12, 550, mono = true)
  private val tick = Font(11, 500)
  private val interval = state.settings.services.refresh
  private val span = interval * (if (state.history.size <= 12) 12 else Machine.historyLimit)
  private val start = machine.uptime - span

  private def ago: String =
    if (span % 60 != 0) words(s"${span}s ago", s"$span 秒前")
    else words(s"${span / 60}m ago", s"${span / 60} 分钟前")

  private def history(tint: Color, read: Machine => Option[Int]): View[Nothing] = {
    val segments = PerformancePanel.segments(state.history, start, interval, read)
    paint(0, if (dense) 34 else 48) { (c, r, _) =>
      val plot = r.inset(3)
      c.line(plot.x, plot.cy, plot.right, plot.cy, p.line, 1)
      c.line(plot.x, plot.bottom, plot.right, plot.bottom, p.line, 1)
      for (i <- 1 to 3) {
        val x = plot.x + plot.w * i / 4
        c.line(x, plot.y, x, plot.bottom, p.line, 1)
      }
      if (segments.isEmpty)
        c.text(words("Sampling…", "正在采样…"), r, small, p.muted, Align.Center)
      segments.foreach { segment =>
        val points = segment.map { (uptime, percent) =>
          Point(plot.x + plot.w * (uptime - start) / span, plot.bottom - plot.h * percent / 100)
        }
        val first = points.head
        val last = points.last
        def trace(path: Path): Unit = {
          path.move(first.x, first.y)
          points.tail.foreach(point => path.line(point.x, point.y))
        }
        c.gradient(
          plot.origin,
          Point(plot.x, plot.bottom),
          tint.opacity(.42f),
          tint.opacity(.03f),
        ) {
          c.path(Color.White) { path =>
            trace(path)
            path.line(last.x, plot.bottom)
            path.line(first.x, plot.bottom)
            path.close()
          }
        }
        c.path(tint, 1.8f)(trace)
        if (segment.last._1 == machine.uptime) c.circle(last.x, last.y, 3, tint)
      }
    }
  }

  private def graph(
      title: String,
      tint: Color,
      read: Machine => Option[Int],
      detail: View[Nothing],
      capacity: String = "",
  ): View[Nothing] = {
    val number = Font(19, 650, mono = true)
    val remaining = inner - metrics.width(title, strong) - metrics.width("100%", number) - 15
    val stacked = capacity.nonEmpty && metrics.width(capacity, small) > remaining
    val caption = label(title, strong, p.text)
    val amount = label(capacity, small, p.muted)
    val name =
      if (capacity.isEmpty || stacked) caption else row(9)(caption, amount.grow())
    val top = row(6)(
      name.grow(),
      label(words.percent(read(machine)), number, tint, Align.End),
    ).height(26)
    val header = if (stacked) column()(top, amount) else top
    val axis = row()(
      label(ago, tick, p.muted).grow(),
      label(words("Now", "现在"), tick, p.muted, Align.End),
    ).height(14)
    card(column(4)(header, history(tint, read), axis, detail).pad(inset, if (dense) 9 else 12))
  }

  private def cores: View[Nothing] = {
    val n = machine.cores.size
    val caption =
      if (narrow) words(s"$n CPUs", s"$n 个逻辑核心")
      else words(s"$n logical CPUs", s"$n 个逻辑核心")
    val bars = paint(0, 22) { (c, r, _) =>
      if (n > 0) {
        val rows = (n / (r.w / 6).max(1)).ceil.toInt.min(3)
        val columns = (n + rows - 1) / rows
        val step = r.w / columns
        val w = (step * .75f).min(20)
        val h = (r.h - (rows - 1) * 2) / rows
        machine.cores.zipWithIndex.foreach { (level, i) =>
          val x = r.x + (i % columns) * step + (step - w) / 2
          val track = Rect(x, r.y + (i / columns) * (h + 2), w, h)
          c.rect(track, p.line, 3)
          level.filter(_ > 0).foreach { value =>
            val fill = (h * value / 100).max(1.5f)
            val color = if (value >= 90) p.warm else p.accent
            c.rect(track.copy(y = track.bottom - fill, h = fill), color, 3)
          }
        }
      }
    }
    row(12)(
      label(if (n == 0) "—" else caption, small, p.muted),
      bars.grow(),
    ).height(28)
  }

  private def pair(used: Long, total: Long): String =
    if (total <= 0) "—" else f"${used / 1048576d}%.1f / ${total / 1048576d}%.1f GiB"

  private def size(kib: Long): String =
    if (kib >= 1048576) f"${kib / 1048576d}%.1f GiB"
    else s"${(kib / 1024d).round} MiB"

  private def memory: View[Nothing] = {
    val m = machine.memory
    val free = if (m.total > 0) size(m.available) else "—"
    val swap =
      if (m.total <= 0) "—"
      else if (m.swapTotal == 0) words("Off", "未启用")
      else pair(m.swapUsed, m.swapTotal)
    val left = words(s"$free available", s"可用 $free")
    val right = words(s"Swap  $swap", s"交换  $swap")
    // Reserve room for double digits, so crossing 10 GiB doesn't resize the panel.
    val maxLeft = words("99.9 GiB available", "可用 99.9 GiB")
    val maxRight = words("Swap  99.9 / 99.9 GiB", "交换  99.9 / 99.9 GiB")
    val reserve = metrics.width(maxLeft, small) + metrics.width(maxRight, small) + 12
    val details =
      if (reserve <= inner)
        row(8)(label(left, small, p.muted).grow(), label(right, small, p.muted)).height(24)
      else {
        def stat(title: String, value: String) =
          row(4)(label(title, small, p.muted).grow(), label(value, small, p.muted))
        column(1)(stat(words("Available", "可用"), free), stat(words("Swap", "交换"), swap))
      }
    val title = words(if (narrow) "RAM" else "Memory", "内存")
    graph(title, p.secondary, _.memory.percent, details, pair(m.used, m.total))
  }

  private def processes: View[Message] = {
    val cpuWidth = if (narrow) 54f else 70f
    val ramWidth = if (narrow) 68f else 88f
    val buttonPad = if (narrow) 6f else 8f
    val line = if (dense) 25f else 28f
    def sort(memory: Boolean, text: String, width: Float) = {
      val active = popup.sortByMemory == memory
      val tint = if (memory) p.secondary else p.accent
      val color = if (active) tint else p.muted
      val id = if (memory) "sort-memory" else "sort-cpu"
      val caption = label(text, small, color, Align.End)
      val content = if (active) row(3)(icon(Icons.down, 13, color), caption) else caption
      val button = widgets.button(id, SortProcesses(memory), curve = 7)(content).pad(buttonPad, 0)
      row()(space, button).width(width)
    }
    // Let the button padding extend into the card inset, keeping labels aligned with the figures.
    val header = row(4)(
      label(words(if (narrow) "Tasks" else "Processes", "进程"), strong, p.text).grow(),
      sort(false, "CPU", cpuWidth),
      sort(true, words(if (narrow) "RAM" else "Memory", "内存"), ramWidth),
    ).pad(Insets(inset, 0, inset - buttonPad, 0)).height(30)
    def entry(load: Processes.Load) = {
      val number = load.cpu.fold("—")(v => f"$v%.1f%%")
      row(4)(
        label(load.name, Font(13, 500), p.text).grow(),
        label(number, numeric, p.accent, Align.End).width(cpuWidth),
        label(size(load.rssKiB), numeric, p.secondary, Align.End).width(ramWidth),
      ).height(line)
    }
    val rows = popup.processes.toVector.flatMap(r => if (popup.sortByMemory) r.memory else r.cpu)
    val items =
      if (rows.nonEmpty) column()((rows.map(entry) :+ space)*)
      else {
        val message =
          if (popup.processes.isEmpty) words("Sampling…", "正在采样…")
          else words("No process data", "暂无进程数据")
        label(message, small, p.muted, Align.Center)
      }
    card(column(3)(header, items.pad(inset, 0).height(3 * line)).pad(0, 10))
  }

  def view: View[Message] = {
    val contents = column(gap)(
      graph(words("Processor", "处理器"), p.accent, _.cpu, cores),
      memory,
      processes,
      keyButton("settings", words.settings, Icons.sliders, Toggle(Panel.Controls)),
    )
    column(gap)(
      heading(words.stats, Icons.pulse, words.uptime(machine.uptime)),
      contents.scroll("performance").fadeEdges.grow(),
    )
  }
}

private[shell] object PerformancePanel {

  /** Split on missing measurements and long gaps, including time spent suspended. */
  def segments(
      history: Vector[Machine],
      start: Long,
      interval: Int,
      read: Machine => Option[Int],
  ): Vector[Vector[(Long, Int)]] = {
    val result = Vector.newBuilder[Vector[(Long, Int)]]
    var run = Vector.empty[(Long, Int)]
    def finish(): Unit = {
      if (run.size >= 2) result += run
      run = Vector.empty
    }
    history.foreach { m =>
      if (m.uptime >= start) {
        if (run.lastOption.exists(last => m.uptime - last._1 > interval * 2)) finish()
        read(m) match {
          case Some(value) => run :+= m.uptime -> value
          case None => finish()
        }
      }
    }
    finish()
    result.result()
  }
}
