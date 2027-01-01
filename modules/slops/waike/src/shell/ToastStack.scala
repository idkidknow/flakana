package waike.shell

import waike.config.{Limits, ToastPosition}
import waike.graphics.*
import waike.ui.*

/** Keep card positions relative to the anchored edge. When the stack shrinks the surface stays
 *  large enough for the last frame of the departing cards, with only live buttons in its input
 *  region.
 */
private[shell] final class ToastStack(scene: Scene[Message], metrics: Metrics, motion: => Boolean) {
  private final class Card(
      val toast: Toast,
      val view: View[Message],
      val appearance: Appearance[Int],
      val position: Spring,
  ) {
    var layout = Rect(0, 0, 0, 0)
    var opacity = 0f
    def shown: Rect = {
      val edge = if (bottom) height.toFloat else 0f
      val lift = (if (bottom) 7 else -7) * (1 - opacity)
      layout.copy(y = edge + position.value + lift)
    }
    def mounted: View[Message] = view
      .lift(shown.y - layout.y)
      .layer((c, r, draw) => c.opacity(r.inset(-Chrome.toast.bleed), opacity)(draw()))
  }

  private var bottom = false
  private var live = Vector.empty[Card]
  private var leaving = Vector.empty[Card]
  private var targetHeight = 100
  private var height = 100
  private var time = 0L
  private var countdown = false
  private var nextTick = Long.MaxValue
  def bannerHeight = height
  def visible = live.nonEmpty || leaving.nonEmpty
  def regions = live.map(_.shown.inset(10))
  def at(p: Point) = live.reverseIterator.find(_.shown.inset(10).contains(p)).map(_.toast.id)
  def deadline(now: Long) = live.foldLeft(nextTick)((d, c) => d.min(c.appearance.deadline(now)))

  def update(
      state: Model,
      banners: Vector[Toast],
      size: Size,
      outputHeight: Float,
      now: Long,
      reset: Boolean,
  ): Unit = {
    val options = state.settings.services
    val fromBottom = options.toastPosition == ToastPosition.BottomLeft ||
      options.toastPosition == ToastPosition.BottomRight
    val animate = motion && !reset && bottom == fromBottom
    bottom = fromBottom
    countdown = options.toastCountdown && banners.exists(t =>
      t.notice.nonEmpty && !t.sticky && t.pausedAt.isEmpty
    )
    if (!countdown) nextTick = Long.MaxValue
    else if (nextTick == Long.MaxValue) nextTick = now
    val ordered = if (bottom) banners.reverse else banners
    val room = (outputHeight - 32).max(100) + 8 * (ordered.size - 1)
    val expanded = ordered.count(_.expanded)
    val collapsedHeight = (room / ordered.size.max(1)).min(if (expanded > 0) 184f else room)
    val expandedHeight = (room - collapsedHeight * (ordered.size - expanded)) / expanded.max(1)
    val old = live.map(c => c.toast.id -> c).toMap
    val removed = live.filterNot(c => banners.exists(_.id == c.toast.id))
    if (!animate) leaving = Vector.empty
    else {
      val retired = removed.filter { card =>
        card.appearance.retire(now)
        card.appearance.opacity(now) > 0
      }
      leaving = (leaving ++ retired)
        .filterNot(c => banners.exists(_.id == c.toast.id))
        .takeRight(Limits.toastLimit.max + 1)
    }
    live = ordered.map { t =>
      val prior = old.get(t.id)
      val appearance = prior.fold(new Appearance[Int](motion))(_.appearance)
      appearance.update(Some(t.id -> t.deadline), now)
      val queued = if (t == banners.last) state.toasts.waiting.count(_.output == t.output) else 0
      val view = Banner
        .toast(t, state, metrics, size.w, time, queued)
        .maxHeight((if (t.expanded) expandedHeight else collapsedHeight).floor)
      new Card(t, view, appearance, prior.fold(new Spring())(_.position))
    }
    if (!visible) {
      scene.reset()
      return
    }
    mount(size.w, animate && old.nonEmpty)
    live.foreach { card => card.layout = scene.bounds(card.toast.key).get }
    targetHeight = live.lastOption.fold(1)(_.layout.bottom.ceil.toInt.max(1))
    live.foreach { c =>
      val y = c.layout.y - (if (bottom) targetHeight else 0)
      c.position.to(y, now, Spring.Resize, animate && old.contains(c.toast.id))
      c.opacity = c.appearance.opacity(now)
    }
  }

  private def mount(width: Float, keepSpace: Boolean): Unit = {
    val contents = View.column(-8)(live.map(_.mounted)*).keyed("live")
    val ghosts = leaving.map { c =>
      c.layout = c.layout.copy(y = 0)
      c.mounted.size(width, c.layout.h).at(0, 0).readOnly(true)
    }
    scene.update(View.stack((ghosts :+ contents)*).keyed("stack")) { preferred =>
      height = preferred.h.ceil.toInt.max(if (keepSpace || leaving.nonEmpty) height else 1)
      Size(width, height.toFloat)
    }
  }

  /** Called before publishing input regions, including on frames where the model is unchanged. */
  def advance(now: Long): Boolean = {
    time = now
    val due = countdown && now >= nextTick
    if (due) nextTick = now + 40000000L
    var dirty = due || scene.needsFrame
    def sample(card: Card): Unit = {
      if (card.position.moving || card.appearance.needsFrame(now)) dirty = true
      if (!motion) card.position.snap(card.position.target)
      card.position.advance(now)
      card.opacity = card.appearance.opacity(now)
    }
    live.foreach(sample)
    leaving.foreach(sample)
    val kept = leaving.filter(_.opacity > 0)
    if (kept.length != leaving.length) {
      leaving = kept
      dirty = true
      // Unmount retired closures even if a sticky neighbor never changes.
      if (!visible) scene.reset()
      else mount((live ++ leaving).head.layout.w, keepSpace = true)
    }
    if (leaving.isEmpty && !live.exists(_.position.moving)) height = targetHeight
    dirty
  }
}
