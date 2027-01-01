package waike.shell

import waike.config.{Language, OsdPosition, OsdSettings, Theme}
import waike.graphics.*
import waike.ui.{Scene, Spring, SpringRect}

/** One centered panel per output. Lay out each message at its final width so text never reflows
 *  while the panel changes size.
 */
private[waike] final class OsdOverlay(metrics: Metrics) {
  private case class Entry(
      data: Indicator,
      area: Size,
      options: OsdSettings,
      theme: Theme,
      language: Language,
  )
  private var current = Option.empty[Entry]
  private def motion = current.exists(_.theme.motion)
  private val appearance = new Appearance[String](motion)
  private val frame = new SpringRect(Rect(0, 0, 0, 0))
  private val radius = new Spring()
  private val blend = new Spring(1)
  private var content = new Scene[Nothing](metrics, motion)
  private var outgoing = Option.empty[(Scene[Nothing], Size)]

  private[shell] def scene = content
  private[shell] def paintedFrame(now: Long): Rect = frame.advance(now)
  def deadline(now: Long): Long = appearance.deadline(now)
  def needsFrame(now: Long): Boolean = current.nonEmpty &&
    (content.needsFrame || appearance.needsFrame(now) ||
      frame.moving || radius.moving || blend.moving)

  def clear(now: Long): Unit = if (current.nonEmpty) {
    current = None
    appearance.update(None, now)
    content.reset()
    outgoing = None
  }

  def update(data: Indicator, area: Size, model: Model, now: Long): Unit = {
    if (area.w <= 0 || area.h <= 0) return
    val options = model.settings.services.indicators
    val next = Entry(data, area, options, model.theme, model.settings.language)
    if (current.contains(next)) return
    if (current.exists(_.data.until <= now)) clear(now)
    val previous = current
    current = Some(next)
    appearance.update(Some(data.output -> data.until), now)

    val animate = motion && previous.exists(_.area == area)
    if (!animate) {
      outgoing = None
      blend.snap(1)
    } else if (previous.exists(_.data.source != data.source)) {
      // On a rapid reversal keep the more visible message as the outgoing one.
      if (blend.advance(now) >= .5f) {
        outgoing = Some((content, frame.target.size))
        blend.snap(0)
      }
      blend.to(1, now, Spring.Feedback)
      content = new Scene[Nothing](metrics, motion)
    }

    val view = OsdView(data.osd, model.theme, options, model.labels, area.w, metrics)
    content.update(view.body.keyed(data.source.key)) { preferred =>
      val width = preferred.w.min((area.w - 2 * view.inset).max(0))
      val target = area.bounds.center(width, preferred.h)
      if (animate) frame.to(target, now, Spring.Resize) else frame.snap(target)
      target.size
    }
    radius.to(view.radius, now, Spring.Resize, animate)
  }

  def paint(c: Canvas, now: Long): Unit = current.foreach { entry =>
    val travel = entry.options.position match {
      case OsdPosition.Top => -10f
      case OsdPosition.Center => 0f
      case OsdPosition.Bottom => 10f
    }
    val panel = paintedFrame(now)
    val corner = radius.advance(now)
    val alpha = blend.advance(now)
    if (!blend.moving) outgoing = None
    content.advance(now)
    val p = entry.theme.colors
    def draw(scene: Scene[Nothing], size: Size, opacity: Float): Unit = c.saved {
      val scale = (panel.w / size.w.max(1)).min(panel.h / size.h).min(1)
      c.translate(panel.cx - size.w * scale / 2, panel.cy - size.h * scale / 2)
      if (scale < 1) c.scale(scale, scale)
      c.opacity(size.bounds, opacity)(scene.paint(c))
    }
    appearance.paint(c, entry.area, now, travel) {
      c.shadow(5)(c.rect(panel.offset(0, 2), Color.Black.opacity(.25f), corner))
      c.rect(panel, p.base.opacity(entry.theme.opacity), corner)
      c.rect(panel.inset(.5f), p.line, (corner - .5f).max(0), 1)
      outgoing.foreach((scene, size) => draw(scene, size, 1 - alpha))
      draw(content, frame.target.size, alpha)
    }
  }
}
