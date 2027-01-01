package waike.shell

import waike.config.Limits
import waike.graphics.*

private[waike] object Contour {
  private[shell] val shadowSigma = 6f
  private[shell] val shadowDrop = 3f
  // Three standard deviations of blur plus the offset and one antialiased pixel.
  private val bleed = (3 * shadowSigma + shadowDrop).ceil.toInt + 1
  private val cap = Limits.radius.last
  private val split = Attachment.maxShoulder + bleed

  // Reserve the maximum across themes so adjusting the radius never resizes a surface.
  val railPadding = cap.max(bleed)
  // Keep added space pixel-aligned at common quarter-step scales.
  val tipPadding = (cap + bleed + 3) / 4 * 4
  // If the partition reaches a cap, it continues past the cap and its shadow.
  val endPadding = split + cap + bleed
}

/** Trace in rail-local coordinates, with x = 0 at the inner edge and positive x towards the
 *  desktop. Only the canvas transform knows which side the rail is on.
 */
private[shell] final class Contour(profile: Attachment, panel: Option[Attachment.Shape]) {
  import Contour.*
  private val left = -profile.railWidth
  private val top = profile.inset
  private val bottom = top + profile.available
  private val outer = if (profile.flush) 0f else profile.cap
  private val sign = if (profile.flush) -1f else 1f

  /** A quarter circle with tangent handles. The placement policy only supplies the endpoints. */
  private class Trace(p: Path, startX: Float, startY: Float) {
    private var x = startX
    private var y = startY
    p.move(x, y)
    def line(u: Float, v: Float): Unit = {
      p.line(u, v)
      x = u
      y = v
    }
    def bend(u: Float, v: Float, horizontal: Boolean): Unit = {
      val k = .55228475f
      val dx = (u - x) * k
      val dy = (v - y) * k
      if (horizontal) p.cubic(x + dx, y, u, v - dy, u, v)
      else p.cubic(x, y + dy, u - dx, v, u, v)
      x = u
      y = v
    }
    def enter(r: Float): Unit = {
      line(-sign * r, top)
      bend(0, top + r, horizontal = true)
    }
    def leave(r: Float): Unit = {
      line(0, bottom - r)
      bend(-sign * r, bottom, horizontal = false)
    }
  }

  def outline(path: Path): Unit = {
    val t = new Trace(path, left, top + outer)
    t.bend(left + outer, top, horizontal = false)
    panel match {
      case None =>
        t.enter(profile.cap)
        t.leave(profile.cap)
      case Some(s) =>
        val a = s.top
        val b = s.bottom
        val y = top + a.gap
        val z = bottom - b.gap
        if (a.gap > 0) {
          t.enter(a.cap)
          t.line(0, y - a.join)
          t.bend(a.join, y, horizontal = false)
        }
        t.line(s.width - a.tip, y)
        t.bend(s.width, y + a.tip.abs, horizontal = true)
        t.line(s.width, z - b.tip.abs)
        t.bend(s.width - b.tip, z, horizontal = false)
        if (b.gap > 0) {
          t.line(b.join, z)
          t.bend(0, z + b.join, horizontal = true)
          t.leave(b.cap)
        }
    }
    t.line(left + outer, bottom)
    t.bend(left, bottom - outer, horizontal = true)
    path.close()
  }

  /** Split the same silhouette along the *closed* rail. Fill the missing corner on the panel
   *  surface, never on the rail: hiding the map in a screencast must restore the rail's shape. Stop
   *  in the straight section beyond the shadow so small buffers needn't span the output.
   */
  def partition(s: Attachment.Shape)(path: Path): Unit = {
    val x = s.width + tipPadding
    val a = s.panel.y - split
    val b = s.panel.bottom + split
    val above = a <= top + profile.cap
    val below = b >= bottom - profile.cap
    val y = if (above) top - bleed else a
    val z = if (below) bottom + bleed else b
    val t = new Trace(path, x, y)
    if (above) {
      t.line(-sign * profile.cap, y)
      t.enter(profile.cap)
    } else t.line(0, y)
    if (below) {
      t.leave(profile.cap)
      t.line(-sign * profile.cap, z)
    } else t.line(0, z)
    t.line(x, z)
    path.close()
  }
}
