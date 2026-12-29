package waike.shell

import waike.config.{Bar, Side}
import waike.desktop.{Window, Workspace}
import waike.graphics.*

/** Both painting and hit testing use the same output-local coordinates. */
private[shell] object WorkspaceLayout {
  enum Hit {
    case Toggle
    case Expand(id: Long)
    case Space(id: Long)
    case Tile(id: Long)
    case Page(id: Long, start: Int)
  }
  final case class Row(
      space: Workspace,
      rect: Rect,
      tiles: Vector[(Window, Rect)],
      arrows: Vector[(Hit.Page, Rect)],
      label: Rect,
      dim: Float,
      emphasis: Float,
  )

  final case class Frame(
      panel: Rect,
      toggle: Rect,
      body: Rect,
      rail: Rect,
      strip: Rect,
      rows: Vector[Row],
      main: Workspace,
      count: Int,
      total: Int,
      spread: Float,
      scroll: Float,
      overflow: Float,
      marker: Float,
  ) {
    def input: Vector[Rect] = if (spread == 0) Vector(panel) else Vector(panel, strip)
    def bounds: Rect = {
      val y = strip.y.min(panel.y)
      Rect(rail.x.min(panel.x), y, panel.w + rail.w, panel.bottom.max(strip.bottom) - y)
    }
    def hit(point: Point): Option[Hit] = {
      if (toggle.contains(point)) Some(Hit.Toggle)
      else if (spread > .65f && strip.contains(point))
        rows
          .find(_.label.contains(point))
          .filter(_ => point.y >= body.y && point.y < body.bottom)
          .map(row => Hit.Space(row.space.id))
      else if (!body.contains(point)) None
      else
        rows.find(_.rect.contains(point)).flatMap { row =>
          if (row.dim > .35f) Some(Hit.Expand(row.space.id))
          else if (row.tiles.isEmpty) Some(Hit.Space(row.space.id))
          else
            row.arrows
              .collectFirst { case (key, r) if r.contains(point) => key }
              .orElse(row.tiles.reverseIterator.collectFirst {
                case (w, r) if r.contains(point) => Hit.Tile(w.id)
              })
        }
    }
  }

  /** A missing position is not column zero. Keep each unplaced or floating window accessible. */
  def columns(windows: Vector[Window]): Vector[Vector[Window]] = {
    val (placed, loose) = windows.partition(w => !w.floating && w.layout.position.nonEmpty)
    placed.groupBy(_.layout.position.get._1).toVector.sortBy(_._1).map { (_, column) =>
      column.sortBy(w => (w.layout.position.get._2, w.id))
    } ++ loose.sortBy(w => (w.floating, w.id)).map(Vector(_))
  }

  // Reserve a usable minimum before distributing the remaining space by niri tile size.
  private def divide(length: Float, sizes: Vector[Double], gap: Float, minimum: Float) = {
    val n = sizes.size
    val space = (length - gap * (n - 1)).max(0)
    val floor = minimum.min(space / n)
    val average = sizes.filter(_ > 0) match {
      case v if v.nonEmpty => v.sum / v.size
      case _ => 1.0
    }
    val weights = sizes.map(s => if (s > 0) s / average else 1.0)
    val extra = (space - floor * n) / weights.sum
    var offset = 0f
    weights.map { weight =>
      val size = floor + (extra * weight).toFloat
      val pair = (offset, size)
      offset += size + gap
      pair
    }
  }

  private def mosaic(
      space: Workspace,
      columns: Vector[Vector[Window]],
      r: Rect,
      page: Option[Int],
  ): (Vector[(Window, Rect)], Vector[(Hit.Page, Rect)]) = {
    if (columns.isEmpty) return (Vector.empty, Vector.empty)
    val paging = columns.size > (r.w / 62).toInt.max(1)
    val gutter = if (paging) 24f.min(r.w / 4) else 0f
    val width = r.w - 2 * gutter
    val capacity = (width / 62).toInt.max(1)
    val last = (columns.size - capacity).max(0)
    val active = columns.indexWhere(_.exists(w => space.window.contains(w.id)))
    val first = page.getOrElse(active - capacity / 2).max(0).min(last)
    val visible = columns.slice(first, first + capacity)
    val widths = divide(width, visible.map(_.head.layout.tileSize.fold(0.0)(_._1)), 8, 44)
    val tiles = visible.zip(widths).flatMap { (column, span) =>
      val gap = 6f.min(r.h / (column.size * 4))
      val heights = divide(r.h, column.map(_.layout.tileSize.fold(0.0)(_._2)), gap, 20)
      column.zip(heights).map { (window, band) =>
        window -> Rect(r.x + gutter + span._1, r.y + band._1, span._2, band._2)
      }
    }
    val arrows = Vector(
      Option.when(first > 0)(
        Hit.Page(space.id, (first - capacity).max(0)) -> Rect(r.x, r.y, gutter, r.h)
      ),
      Option.when(first < last)(
        Hit.Page(space.id, (first + capacity).min(last)) -> Rect(r.right - gutter, r.y, gutter, r.h)
      ),
    ).flatten
    (tiles, arrows)
  }

  def layout(
      area: Size,
      bar: Bar,
      spaces: Vector[Workspace],
      windows: Vector[Window],
      index: Int,
      anchor: Rect,
      group: Rect,
      spread: Float,
      offset: Option[Float],
      pages: Map[Long, Int],
      toggleWidth: Float,
      modules: Vector[Rect] = Vector.empty,
      aimOffset: Float = 0,
  ): Frame = {
    val rail = Chrome.rail(area, bar)
    val width = (area.w - bar.margin - bar.width - 12).max(1).min(560)
    val x = if (bar.side == Side.Left) rail.right else rail.x - width
    val bySpace = windows.groupBy(_.workspace)
    val grid = spaces.map(s => columns(bySpace.getOrElse(Some(s.id), Vector.empty)))
    val height = (area.h - 84).max(1)
    val main = 144f.min(height * .62f)
    val nearby = ((height - main - 16) / 2).min(44).max(0)
    val ideal = grid.zipWithIndex.map { (cols, i) =>
      if (i == index) main
      else if (cols.isEmpty) 52f
      else if (cols.exists(_.size > 1)) 96f
      else 78f
    }
    val room = height - main - (spaces.size - 1) * 8
    val factor = (room / (ideal.sum - main).max(1)).max(0).min(1)
    def mix(a: Float, b: Float) = a + (b - a) * spread
    val full = ideal.zipWithIndex.map { (h, i) =>
      if (i == index) main else (h * factor).max(46)
    }
    // Interpolate the focus in workspace coordinates. Adjacent rows exchange height,
    // so the viewport travels through the same mosaic even when reversing mid-flight.
    val aim = (index + aimOffset).max(0).min((spaces.size - 1).toFloat)
    def weight(i: Int) = (1 - (i - aim).abs).max(0)
    val heights = full.zipWithIndex.map { (h, i) =>
      mix(nearby + (main - nearby) * weight(i), h)
    }
    val positions = heights.scanLeft(0f)((y, h) => y + h + 8)
    val above = aim.min(1) * (nearby + 8)
    val below = (spaces.size - 1 - aim).min(1) * (nearby + 8)
    val fullHeight = full.sum + (spaces.size - 1) * 8
    val visible = mix(main + above + below, fullHeight.min(height))
    val overflow = (fullHeight - height).max(0)
    val fullAbove = full.take(index).sum + index * 8
    val initial = fullAbove + main / 2 - (anchor.cy - 60)
    val scroll = offset.getOrElse(initial).max(0).min(overflow)
    val before = mix(above, fullAbove - scroll)
    val origin = mix(aim * (nearby + 8) - above, scroll)
    val focusY = anchor.cy + (aim - index) * anchor.h
    val top = (mix(focusY, anchor.cy) - 48 - before - main / 2)
      .min(area.h - visible - 72)
      .max(12)
    val panel = Rect(x, top, width, visible + 60)
    val body = Rect(x + 14, top + 48, (width - 28).max(1), visible)
    val toggle = Rect(panel.right - 12 - toggleWidth, top + 8, toggleWidth, 32)
    // A spreading workspace strip can cross a clock or button. Cover the whole control,
    // including its input region, until the strip retracts.
    val initialStrip = (group.y.min(body.y), group.bottom.max(body.bottom))
    val (start, end) = modules.foldLeft(initialStrip) { case ((a, b), r) =>
      if (r.bottom > a && r.y < b) (a.min(r.y), b.max(r.bottom)) else (a, b)
    }
    val strip = Rect(rail.x, start, rail.w, end - start)
    val rows = spaces.indices.flatMap { i =>
      val emphasis = mix(weight(i), if (i == index) 1f else 0f)
      val dim = (1 - weight(i)) * (1 - spread)
      val inset = body.w * .0225f * dim
      val rect =
        Rect(body.x + inset, body.y + positions(i) - origin, body.w - 2 * inset, heights(i))
      Option.when(rect.intersects(body)) {
        val space = spaces(i)
        val (tiles, arrows) = mosaic(space, grid(i), rect, pages.get(space.id))
        val cy = mix(anchor.cy + (i - index) * anchor.h, rect.cy)
        val label = Rect(rail.x, cy - rect.h / 2, rail.w, rect.h)
        Row(space, rect, tiles, arrows, label, dim, emphasis)
      }
    }.toVector
    Frame(
      panel,
      toggle,
      body,
      rail,
      strip,
      rows,
      spaces(index),
      grid(index).map(_.size).sum,
      spaces.size,
      spread,
      scroll,
      overflow,
      mix(focusY, body.y + fullAbove - scroll + main / 2),
    )
  }
}
