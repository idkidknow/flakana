package imgv

final case class Button(
    box: Box,
    text: String,
    run: () => Unit,
    active: Boolean = false,
)
final case class Panel(
    box: Box,
    buttons: List[Button],
    seek: Option[Box] = None,
)

/** Hit testing and painting use the same layout, including in small windows. */
final class Controls(viewer: Viewer) {
  private val view = viewer.view
  private val time = viewer.playback
  private[imgv] val inertia = new Inertia(view)
  private var menu = Option.empty[Point]
  private var pointer = Point(-1, -1)
  private var drag = Option.empty[Drag]
  private var lastClick = Option.empty[(Int, Point)]
  var superDown = false

  private enum Mode {
    case Pan, Resize, Menu, Scrub
    case Scroll(bar: Scrollbar)
  }
  private final case class Drag(
      code: Int,
      mode: Mode,
      start: Point,
      window: Box,
      var moved: Boolean = false,
  )

  def mouse = pointer
  def leave(): Unit = {
    pointer = Point(-1, -1)
    drag = None
    viewer.dirty = true
  }

  private def menuPanel(at: Point): Panel = {
    val window = view.window
    val rows = if (time.count > 1) 10 else 9
    val width = 286.0.min(window.w)
    val row = 34.0.min((window.h - 10) / rows)
    val height = rows * row + 10
    val left = clamp(at.x, window.x, window.right - width)
    val top = clamp(at.y, window.y, window.bottom - height)
    val buttons = List.newBuilder[Button]
    def cell(
        r: Int,
        col: Int,
        span: Int,
        label: String,
        active: Boolean = false,
    )(action: => Unit): Unit = {
      val unit = (width - 10) / 12
      val box = Box(left + 5 + unit * col, top + 5 + r * row, unit * span, row)
      buttons += Button(box, label, () => action, active)
    }
    def adjust(r: Int, name: String, value: Int, change: Int => Unit): Unit = {
      cell(r, 0, 2, "−")(change((value - 5).max(-100)))
      cell(r, 2, 8, s"$name  $value", value != 0)(change(0))
      cell(r, 10, 2, "+")(change((value + 5).min(100)))
    }
    def close(action: => Unit): Unit = {
      menu = None
      action
    }
    cell(0, 0, 6, viewer.dimensions)(view.fit())
    cell(
      0,
      6,
      6,
      s"${(view.scale * view.pixelRatio * 100).round}%   ·   Fit",
      true,
    )(view.fit())
    cell(1, 0, 3, "−")(view.zoom(0.8, window.center))
    cell(1, 3, 6, "Actual size")(
      view.zoom(1 / (view.pixelRatio * view.scale), window.center)
    )
    cell(1, 9, 3, "+")(view.zoom(1.25, window.center))
    cell(2, 0, 4, "-90°")(view.rotate(-1))
    cell(2, 4, 4, "Mirror", view.mirror)(view.mirror = !view.mirror)
    cell(2, 8, 4, "+90°")(view.rotate(1))
    cell(3, 0, 2, "Left")(view.pan(Point(-40, 0)))
    cell(3, 2, 2, "Up")(view.pan(Point(0, -40)))
    cell(3, 4, 4, "Center")(view.center())
    cell(3, 8, 2, "Down")(view.pan(Point(0, 40)))
    cell(3, 10, 2, "Right")(view.pan(Point(40, 0)))
    adjust(4, "Brightness", viewer.brightness, viewer.brightness = _)
    adjust(5, "Contrast", viewer.contrast, viewer.contrast = _)
    cell(6, 0, 6, if (viewer.smooth) "Smooth" else "Nearest")(viewer.smooth =
      !viewer.smooth
    )
    cell(6, 6, 6, s"BG   ${viewer.background}") {
      viewer.background = Background.fromOrdinal(
        (viewer.background.ordinal + 1) % Background.values.length
      )
    }
    if (time.count > 1) {
      cell(7, 0, 4, "−")(time.speed = (time.speed / 2).max(0.125))
      cell(7, 4, 4, s"${time.speed}×")(time.speed = 1)
      cell(7, 8, 4, "+")(time.speed = (time.speed * 2).min(8))
    }
    cell(rows - 2, 0, 6, "Reset")(viewer.reset())
    cell(
      rows - 2,
      6,
      6,
      if (view.layer) "Window" else if (viewer.canLayer) "Layer" else "No layer",
    )(close(viewer.toggleLayer()))
    cell(rows - 1, 0, 6, "Done")(close(()))
    cell(rows - 1, 6, 6, "Quit   Esc")(viewer.exit = true)
    Panel(Box(left, top, width, height), buttons.result())
  }

  private def timeline: Option[Panel] = {
    val w = view.window
    val visible = time.count > 1 && (!time.playing ||
      (w.contains(pointer) && pointer.y > w.bottom - 78))
    Option.when(visible) {
      val width = (w.w - 36).min(440).max(1)
      val left = w.center.x - width / 2
      val top = w.bottom - 76
      val box = Box(left, top, width, 56)
      def key(column: Int, label: String)(run: => Unit) =
        Button(
          Box(left + column * width / 4, top, width / 4, 32),
          label,
          () => run,
        )
      val keys = List(
        key(0, "Prev")(time.seek(time.frame - 1)),
        key(1, if (time.playing) "Pause" else "Play")(
          time.toggle(System.nanoTime())
        ),
        key(2, "Next")(time.seek(time.frame + 1)),
        key(3, s"${time.frame + 1}/${time.count}")(time.seek(0)),
      )
      Panel(box, keys, Some(Box(left + 12, top + 32, width - 24, 22)))
    }
  }

  def panel: Option[Panel] = menu.map(menuPanel).orElse(timeline)

  private def scrub(): Unit = timeline.flatMap(_.seek).foreach { track =>
    val fraction = clamp((pointer.x - track.x) / track.w, 0, 1)
    time.seek((fraction * (time.count - 1)).round.toInt)
  }

  private def leftPress(): Option[Mode] = {
    val current = panel
    if (superDown && view.layer) {
      menu = None
      Some(Mode.Pan)
    } else if (current.exists(_.box.contains(pointer))) {
      if (current.exists(_.seek.exists(_.contains(pointer)))) {
        scrub()
        Some(Mode.Scrub)
      } else {
        current
          .flatMap(_.buttons.find(_.box.contains(pointer)))
          .foreach(_.run())
        None
      }
    } else if (menu.isDefined) {
      menu = None
      None
    } else
      view.bars.find(_.track.contains(pointer)) match {
        case Some(bar) =>
          if (!bar.thumb.contains(pointer))
            view.pan(bar.advance(pointer - bar.thumb.center))
          Some(Mode.Scroll(bar))
        case None => Some(Mode.Pan)
      }
  }

  def button(
      code: Int,
      down: Boolean,
      now: Int,
      nanos: Long = System.nanoTime(),
  ): Unit = {
    viewer.dirty = true
    if (down) {
      inertia.begin(now)
      val mode = code match {
        case 0x110 => leftPress()
        case 0x111 =>
          menu = None
          Some(if (view.layer) Mode.Resize else Mode.Menu)
        case _ => None
      }
      if (!mode.contains(Mode.Pan) || (view.layer && superDown))
        lastClick = None
      drag = mode.map(Drag(code, _, pointer, view.window))
    } else
      drag.filter(_.code == code).foreach { d =>
        drag = None
        if (d.moved && d.mode == Mode.Pan) inertia.release(now, nanos)
        else if (!d.moved) d.mode match {
          case Mode.Menu | Mode.Resize => menu = Some(pointer)
          case Mode.Pan if !(view.layer && superDown) =>
            lastClick match {
              case Some((t, p))
                  if now - t >= 0 && now - t <= 360 && pointer.distance(
                    p
                  ) <= 6 =>
                lastClick = None
                viewer.toggleLayer()
              case _ => lastClick = Some((now, pointer))
            }
          case _ => ()
        }
      }
  }

  def motion(p: Point, ms: Int = 0): Unit = {
    val prev = pointer
    pointer = p
    if (menu.isDefined || time.count > 1) viewer.dirty = true
    drag.foreach { d =>
      if (d.moved || p.distance(d.start) >= 4 || d.mode == Mode.Scrub) {
        val delta = p - (if (d.moved) prev else d.start)
        d.moved = true
        lastClick = None
        viewer.dirty = true
        d.mode match {
          case Mode.Pan =>
            val applied = view.drag(delta, superDown)
            if (view.layer && superDown) inertia.begin(ms)
            else inertia.sample(applied, ms)
          case Mode.Resize => view.resize(d.window, d.start, p - d.start)
          case Mode.Scroll(bar) => view.pan(bar.advance(delta))
          case Mode.Scrub => scrub()
          case Mode.Menu => ()
        }
      }
    }
  }

  def wheel(value: Double): Unit = {
    if (menu.isEmpty) {
      inertia.stop()
      view.zoom(math.pow(1.2, -value / 10), pointer)
      viewer.dirty = true
    }
  }
}
