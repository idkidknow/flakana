package waike.shell

import waike.config.{Bar, Side}
import waike.graphics.*

/** Snap the resting rectangle, then derive the contour from the animated rectangle. Never use a
 *  partially revealed width to decide whether an end should merge.
 */
private[waike] final case class Attachment(
    bar: Bar,
    height: Float,
    radius: Float,
    small: Boolean = false,
) {
  import Attachment.*
  val inset = if (bar.enabled) bar.margin.toFloat else 0f
  val available = (height - 2 * inset).max(1)
  val railWidth = if (bar.enabled) bar.width.toFloat else 0f
  val flush = bar.enabled && bar.margin == 0
  val cap = radius.min(available / 2).min(if (flush) radius else railWidth / 2)
  val outer = radius.min(if (small) HintRadius else PanelRadius)
  val join = if (small) (radius * HintRatio).min(HintJoin) else (radius * JoinRatio).min(MaxJoin)
  val snapDistance = cap + join * MinRatio

  /** Keep the natural height when snapping one end. When neither end has room for a usable joint,
   *  give the content the whole rail.
   */
  def place(idealTop: Float, preferred: Float, previous: Option[Rect] = None): Span = {
    val h = preferred.min(available).max(1)
    val slack = available - h
    val above = (idealTop - inset).max(0).min(slack)
    val below = slack - above
    // A live edit or changing result count can move a resting edge back and forth by a pixel.
    // Once merged, wait for a little more room before opening the notch again.
    def near(gap: Float, merged: Boolean) =
      gap < snapDistance + (if (merged) join * ReleaseRatio else 0f)
    val atTop = near(above, previous.exists(_.y == inset))
    val atBottom = near(below, previous.exists(_.bottom == height - inset))
    if (slack <= snapDistance || (atTop && atBottom))
      Span(inset, available)
    else if (atTop) Span(inset, h)
    else if (atBottom) Span(height - inset - h, h)
    else Span(inset + above, h)
  }

  /** A negative tip rounds the desktop instead of the panel. Both bends contract together when an
   *  animation traverses the gap between resting positions.
   */
  private def end(gap: Float, width: Float, h: Float, room: Float): End = {
    val distance = gap.max(0)
    val separated = if (snapDistance == 0) 1f else (distance / snapDistance).min(1)
    val corner = cap * separated
    val shoulder = (distance - corner).max(0).min(join).min(width / 2).min(h / 2)
    val ordinary = outer.min(width / 2).min(h / 2)
    val merged =
      if (flush) -cap.min(room.max(0)).min(h / 2)
      else outer.min(cap + width).min(h / 2)
    val tip = merged + (ordinary - merged) * separated
    // Only a fully merged corner can extend back over the rail during a narrow reveal.
    End(distance, corner, shoulder, if (distance == 0) tip else tip.min(width - shoulder))
  }

  def shape(areaWidth: Float, panel: Rect, progress: Float): Shape = {
    val width = panel.w * progress.max(0).min(1)
    val room = areaWidth - railWidth - inset - width
    Shape(
      this,
      panel,
      width,
      end(panel.y - inset, width, panel.h, room),
      end(height - inset - panel.bottom, width, panel.h, room),
    )
  }
}

private[waike] object Attachment {
  private val PanelRadius = 28f
  private val JoinRatio = .85f
  private val MaxJoin = 22f
  private val MinRatio = .5f
  private val ReleaseRatio = .25f
  private val HintRadius = 15f
  private val HintRatio = .65f
  private val HintJoin = 14f
  private[shell] val maxShoulder = MaxJoin.max(HintJoin).ceil.toInt

  final case class Span(y: Float, height: Float)
  final case class End(gap: Float, cap: Float, join: Float, tip: Float)
  final case class Shape(profile: Attachment, panel: Rect, width: Float, top: End, bottom: End) {
    val right = profile.bar.side == Side.Right
    val edge = if (right) panel.right else panel.x
    val slide = (panel.w - width) * (if (right) 1 else -1)
    def visible: Rect = panel.copy(x = if (right) edge - width else edge, w = width)
  }
}
