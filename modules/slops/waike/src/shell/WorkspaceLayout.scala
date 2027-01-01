package waike.shell

import waike.config.{Bar, Side, Theme}
import waike.desktop.{Window, Workspace}
import waike.graphics.*

/** Both painting and hit testing use the same output-local coordinates. */
private[shell] object WorkspaceLayout {
  val maxRowHeight = 184f

  enum Hit {
    case Toggle
    case Expand(id: Long)
    case Space(id: Long)
    case Tile(id: Long)
    case Page(id: Long, start: Int)
  }

  /** Horizontal extent on the map and the rise of each end in logical pixels. */
  final case class Viewport(
      left: Float,
      right: Float,
      leftRise: Float,
      rightRise: Float,
      opacity: Float = 1,
  )

  final case class Row(
      space: Workspace,
      rect: Rect,
      tiles: Vector[(Window, Rect)],
      arrows: Vector[(Hit.Page, Rect)],
      label: Rect,
      dim: Float,
      emphasis: Float,
      viewport: Option[Viewport],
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
      transfers: Set[Long] = Set.empty,
  ) {

    /** The rail surface is narrower than the output, especially relevant on the right edge. */
    def stripPoint(local: Point, railBounds: Rect): Option[Point] = {
      val p = Point(local.x + rail.x - railBounds.x, local.y)
      Option.when(spread > 0 && strip.contains(p))(p)
    }
    def workspaceOf(window: Long): Option[Long] =
      rows.find(_.tiles.exists(_._1.id == window)).map(_.space.id)
    // A window moving between rows is drawn above both. Hit it in the same stacking order.
    val crossing: Vector[(Row, Window, Rect)] =
      if (transfers.isEmpty) Vector.empty
      else
        rows.flatMap(row =>
          row.tiles.collect {
            case (w, rect) if transfers(w.id) => (row, w, rect)
          }
        )
    def hit(point: Point): Option[Hit] = {
      if (toggle.contains(point)) Some(Hit.Toggle)
      else if (spread > .65f && strip.contains(point))
        rows.reverseIterator
          .find(_.label.contains(point))
          .filter(_ => point.y >= body.y && point.y < body.bottom)
          .map(row => Hit.Space(row.space.id))
      else if (!body.contains(point)) None
      else {
        val front = crossing.reverseIterator.collectFirst {
          case (_, w, r) if r.contains(point) => Hit.Tile(w.id)
        }
        front.orElse(rows.reverseIterator.find(_.rect.contains(point)).flatMap { row =>
          if (row.dim > .35f) Some(Hit.Expand(row.space.id))
          else if (row.tiles.isEmpty) Some(Hit.Space(row.space.id))
          else
            row.arrows
              .collectFirst { case (key, r) if r.contains(point) => key }
              .orElse(row.tiles.reverseIterator.collectFirst {
                case (w, r) if r.contains(point) => Hit.Tile(w.id)
              })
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

  /** Project each tile separately: minimum target sizes, stacks and paging rule out a single
   *  desktop-to-map scale. Off-screen columns still occupy their places but have no view position.
   */
  def viewport(tiles: Vector[(Window, Rect)], outputWidth: Float): Option[Viewport] = {
    val tiled = tiles.filter((w, _) => !w.floating && w.layout.position.isDefined)
    val spans = tiled.flatMap { (w, r) =>
      for {
        (x, _) <- w.layout.viewPosition
        (width, _) <- w.layout.tileSize
        if x < outputWidth && x + width > 0
      } yield {
        val left = r.x + r.w * (-x / width).max(0).toFloat
        val right = r.x + r.w * ((outputWidth - x) / width).min(1).toFloat
        (r, left, right)
      }
    }
    if (spans.isEmpty) None
    else {
      val (first, left, _) = spans.minBy(_._2)
      val (last, _, right) = spans.maxBy(_._3)
      // Ignore subpixel rounding near a window edge. A gap between columns has flat ends.
      val clipped = left - tiled.head._2.x > 1 || tiled.last._2.right - right > 1
      Option.when(clipped && right > left) {
        Viewport(
          left,
          right,
          if (left - first.x > 1) 2f else 0f,
          if (last.right - right > 1) 2f else 0f,
        )
      }
    }
  }

  // Preserve the original ratios until the smallest tile would be too small to click.
  private def divide(length: Float, sizes: Vector[Double], gap: Float, minimum: Float) = {
    val n = sizes.size
    val space = (length - gap * (n - 1)).max(0)
    val floor = minimum.min(space / n)
    val average = sizes.filter(_ > 0) match {
      case v if v.nonEmpty => v.sum / v.size
      case _ => 1.0
    }
    val weights = sizes.map(s => if (s > 0) s / average else 1.0)
    val mean = space / n
    val smallest = weights.min
    val scale = if (smallest * mean < floor) (mean - floor) / (1 - smallest) else mean.toDouble
    var offset = 0f
    weights.map { weight =>
      val size = (mean + (weight - 1) * scale).toFloat
      val pair = (offset, size)
      offset += size + gap
      pair
    }
  }

  private val columnGap = 8f
  private val minColumnWidth = 44f

  // Only the spaces between columns need a gap. Page once even icon tiles no longer fit.
  private def capacity(width: Float): Int =
    ((width + columnGap) / (minColumnWidth + columnGap)).toInt.max(1)

  private def stackGap(height: Float, count: Int): Float = 6f.min(height / (count * 4))

  // A column of stacked windows shares a width. At that width their heights add up to
  // width * sum(1 / aspect). Use IPC geometry only, even before any pixels arrive.
  private def rowInset(columns: Vector[Vector[Window]], width: Float, height: Float): Float = {
    if (columns.isEmpty || columns.size > capacity(width)) return 0f
    val border = 2 * WorkspacePreview.padding
    val natural = columns.map { column =>
      val ratios = column.flatMap(_.layout.aspect)
      val gap = stackGap(height, column.size)
      val usable = height - gap * (column.size - 1) - border * column.size
      if (ratios.size == column.size) border + (usable / ratios.map(1 / _).sum).toFloat else 0f
    }
    if (natural.min < minColumnWidth) 0f
    else {
      val spare = width - natural.sum - columnGap * (columns.size - 1)
      // Center near fits. Taper back to full width for wider gaps instead of jumping
      // between two layouts during a resize.
      val limit = 14f
      (spare / 2).min(2 * limit - spare / 2).max(0)
    }
  }

  private def mosaic(
      space: Workspace,
      columns: Vector[Vector[Window]],
      r: Rect,
      available: Float,
      page: Option[Int],
  ): (Vector[(Window, Rect)], Vector[(Hit.Page, Rect)]) = {
    if (columns.isEmpty) return (Vector.empty, Vector.empty)
    val paging = columns.size > capacity(available)
    val gutter = if (paging) 24f.min(r.w / 4) else 0f
    val width = r.w - 2 * gutter
    val pageSize = capacity(available - 2 * gutter)
    val last = (columns.size - pageSize).max(0)
    val first = page.getOrElse(0).max(0).min(last)
    val visible = columns.slice(first, first + pageSize)
    val sizes = visible.map(_.head.layout.tileSize.fold(0.0)(_._1))
    val widths = divide(width, sizes, columnGap, minColumnWidth)
    val tiles = visible.zip(widths).flatMap { (column, span) =>
      val gap = stackGap(r.h, column.size)
      val heights = divide(r.h, column.map(_.layout.tileSize.fold(0.0)(_._2)), gap, 20)
      column.zip(heights).map { (window, band) =>
        window -> Rect(r.x + gutter + span._1, r.y + band._1, span._2, band._2)
      }
    }
    val arrows = Vector(
      Option.when(first > 0)(
        Hit.Page(space.id, (first - pageSize).max(0)) -> Rect(r.x, r.y, gutter, r.h)
      ),
      Option.when(first < last)(
        Hit.Page(space.id, (first + pageSize).min(last)) -> Rect(r.right - gutter, r.y, gutter, r.h)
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
      radius: Float = Theme().radius.toFloat,
  ): Frame = {
    val rail = Chrome.rail(area, bar)
    val bySpace = windows.groupBy(_.workspace)
    val grid = spaces.map(s => columns(bySpace.getOrElse(Some(s.id), Vector.empty)))
    // Size both modes from the entire output, including rows outside the scroll area.
    val widest = grid.iterator.map(_.size).max
    val preferred = (560f + (widest - 5).max(0) * 68f).min(760)
    val width = (area.w - bar.margin - bar.width - 12).max(1).min(preferred)
    val x = if (bar.side == Side.Left) rail.right else rail.x - width
    val attachment = Attachment(bar, area.h, radius)
    val height = (attachment.available - 60).max(1)
    val main = (width * .34f).max(120).min(maxRowHeight).min(height * .62f)
    val nearby = ((height - main - 16) / 2).min(44).max(0)
    // The expanded map has one resting geometry per output. Only explicit user scrolling
    // and paging can displace it. Neither focus nor the rail entry point selects a page.
    val gap = 12f
    val ideal = grid.map { cols =>
      if (cols.isEmpty) 44f
      else if (cols.exists(_.size > 1)) 116f
      else if (cols.size == 2) 120f
      else if (cols.size == 3) 106f
      else 96f
    }
    val minimum = grid.map { cols =>
      if (cols.isEmpty) 44f else if (cols.exists(_.size > 1)) 94f else 72f
    }
    val room = height - (spaces.size - 1) * gap - minimum.sum
    val factor = (room / (ideal.sum - minimum.sum).max(1)).max(0).min(1)
    val full = minimum.zip(ideal).map((lo, hi) => lo + (hi - lo) * factor)
    def mix(a: Float, b: Float) = a * (1 - spread) + b * spread
    // Interpolate the focus in workspace coordinates. Adjacent rows exchange height,
    // so the viewport travels through the same mosaic even when reversing mid-flight.
    val aim = (index + aimOffset).max(0).min((spaces.size - 1).toFloat)
    def weight(i: Int) = (1 - (i - aim).abs).max(0)
    val heights = full.zipWithIndex.map { (h, i) =>
      mix(nearby + (main - nearby) * weight(i), h)
    }
    val positions = heights.scanLeft(0f)((y, h) => y + h + mix(8, gap))
    val above = aim.min(1) * (nearby + 8)
    val fullHeight = full.sum + (spaces.size - 1) * gap
    val expanded = fullHeight.min(height)
    val overflow = (fullHeight - height).max(0)
    val scroll = offset.getOrElse(0f).max(0).min(overflow)
    val origin = mix(aim * (nearby + 8) - above, scroll)
    val focusY = anchor.cy + (aim - index) * anchor.h
    // Snap each resting row before interpolating. Crossing the snap threshold while the pointer
    // travels over the numbers must not make the whole map jump.
    def preview(i: Int): Attachment.Span = {
      val before = if (i > 0) nearby + 8 else 0f
      val after = if (i < spaces.size - 1) nearby + 8 else 0f
      val y = anchor.cy + (i - index) * anchor.h - 48 - before - main / 2
      attachment.place(y, 60 + before + main + after)
    }
    val a = preview(aim.toInt)
    val b = preview(aim.ceil.toInt)
    def between(x: Float, y: Float) = x + (y - x) * (aim - aim.toInt)
    // Anchor the expanded rows to the whole workspace group, independent of the entry tile.
    val all = attachment.place(group.cy - 48 - expanded / 2, expanded + 60)
    val top = mix(between(a.y, b.y), all.y)
    val visible = (mix(between(a.height, b.height), all.height) - 60).max(1)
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
      val emphasis = weight(i) * (1 - spread)
      val dim = (1 - weight(i)) * (1 - spread)
      val band = Rect(body.x, body.y + positions(i) - origin, body.w, heights(i))
      Option.when(band.intersects(body)) {
        val space = spaces(i)
        // Interpolate the two resting insets. Fitting the intermediate height would
        // briefly shrink and then widen a row as it passes through a matching aspect.
        val inset = body.w * .0225f * dim +
          (if (emphasis > 0) rowInset(grid(i), body.w, main) * emphasis else 0f) +
          (if (spread > 0) rowInset(grid(i), body.w, full(i)) * spread else 0f)
        val rect = band.copy(x = band.x + inset, w = band.w - 2 * inset)
        val (tiles, arrows) = mosaic(space, grid(i), rect, body.w, pages.get(space.id))
        val cy = mix(anchor.cy + (i - index) * anchor.h, rect.cy)
        val label = Rect(rail.x, cy - rect.h / 2, rail.w, rect.h)
        Row(space, rect, tiles, arrows, label, dim, emphasis, viewport(tiles, area.w))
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
      focusY,
    )
  }
}
