package waike.ui

/** Position stays continuous when a column crosses zero. Only the selected value wraps. */
private[ui] final class NumberWheel(initial: Int, val limit: Int) {
  private var center = initial
  private var origin = initial.toFloat
  private var pressY = 0f
  private var moved = false
  private var interrupted = false
  private var last = 0L
  private var speed = 0f
  private var from = 0f
  private var target = 0
  private var started = 0L
  private var duration = 0f
  private var coasting = false
  private var first = Option.empty[Int]
  private var original = initial
  var position = initial.toFloat

  def selected: Int = Math.floorMod(center, limit)
  def moving: Boolean = duration > 0

  def press(y: Float, now: Long): Unit = {
    interrupted = moving && coasting
    duration = 0
    first = None
    origin = position
    pressY = y
    moved = false
    speed = 0
    last = now
  }

  def drag(y: Float, now: Long): Unit = {
    val travel = y - pressY
    if (travel.abs >= 4) moved = true
    if (moved) {
      val next = origin + travel / NumberWheel.pitch
      // Smooth recent motion in rows per second, including queued pointer events.
      val dt = ((now - last) * 1e-9f).max(.001f)
      val delta = next - position
      if (delta * speed < 0) speed = 0
      speed += (delta / dt - speed) * (dt / .045f).min(1)
      position = next
      center = position.round
      last = now
    }
  }

  private def animate(to: Int, now: Long, seconds: Float, coast: Boolean): Unit = {
    from = position
    target = to
    started = now
    coasting = coast
    duration = if (from == to) 0 else seconds
    if (duration == 0) position = to.toFloat
    if (!coast || !moving) center = to
  }

  /** A center tap selects both digits. Catching a moving wheel only stops it. */
  def release(offset: Float, now: Long, motion: Boolean): Boolean = {
    if (moved) {
      val idle = (now - last) * 1e-9f
      val v = speed.max(-54f).min(54f) * ((.10f - idle) / .075f).max(0).min(1)
      val fling = motion && v.abs >= 3.5f
      val to = if (fling) (position + v * .15f).round else position.round
      // Cubic ease-out with the measured release velocity, landing on an exact tick.
      val span = if (fling) (3 * (to - position).abs / v.abs).min(.55f) else .14f
      animate(to, now, if (motion) span else 0, coast = true)
      false
    } else if (interrupted) {
      animate(position.round, now, if (motion) .14f else 0, coast = false)
      false
    } else if (offset.abs > NumberWheel.band / 2) {
      step(if (offset < 0) 1 else -1, now, motion)
      false
    } else {
      original = selected
      set(selected)
      true
    }
  }

  def advance(now: Long, motion: Boolean): Unit = if (moving) {
    val left = if (!motion) 0f else (1 - (now - started).max(0L) * 1e-9f / duration).max(0f)
    position = target + (from - target) * left * left * left
    if (coasting) center = position.round
    if (left == 0) duration = 0
  }

  def step(by: Int, now: Long, motion: Boolean): Unit = {
    first = None
    animate(center + by, now, if (motion) .15f else 0, coast = false)
  }

  def set(value: Int): Unit = {
    first = None
    duration = 0
    center = value
    position = value.toFloat
  }

  /** Return true after a valid pair so the caller can advance to the next column. */
  def digit(n: Int): Boolean = first match {
    case None =>
      original = selected
      set(n)
      first = Some(n)
      false
    case Some(tens) =>
      val value = tens * 10 + n
      set(if (value < limit) value else original)
      value < limit
  }
  def cancel(): Unit = set(original)
}

private[waike] object NumberWheel {
  val pitch = 35f
  val band = 42f
}
