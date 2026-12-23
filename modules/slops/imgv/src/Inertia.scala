package imgv

/** Pointer timestamps are Wayland milliseconds. Once released, use the local
 *  monotonic clock and integrate the velocity between compositor frames.
 */
private[imgv] final class Inertia(view: View) {
  private val zero = Point(0, 0)
  private var velocity = zero // logical pixels per second
  private var lastSample = 0
  private var lastFrame = 0L
  private var moving = false

  def active: Boolean = moving

  def stop(): Unit = {
    velocity = zero
    moving = false
  }

  def begin(ms: Int): Unit = {
    stop()
    lastSample = ms
  }

  def sample(delta: Point, ms: Int): Unit = {
    // Subtract before widening so the 32-bit Wayland clock can wrap.
    val dt = (ms - lastSample).max(0)
    lastSample = ms
    // Time-based smoothing also accepts several events in one millisecond.
    val keep = math.exp(-dt / 24.0)
    val gain = if (dt == 0) 1000.0 / 24 else (1 - keep) * 1000 / dt
    velocity = velocity * keep + delta * gain
  }

  def release(ms: Int, now: Long): Unit = {
    val idle = ms - lastSample
    if (idle < 0 || idle >= 70) stop()
    else {
      sample(zero, ms)
      val speed = velocity.distance(zero)
      if (speed < 50) stop()
      else {
        if (speed > 4000) velocity = velocity * (4000 / speed)
        lastFrame = now
        moving = true
      }
    }
  }

  def tick(now: Long): Boolean = {
    if (!moving || now <= lastFrame) return false
    val seconds = (now - lastFrame) / 1e9
    lastFrame = now
    val decay = math.exp(-seconds / 0.18)
    val delta = velocity * (0.18 * (1 - decay))
    val actual = view.pan(delta)
    // Hitting one edge must not stop motion parallel to that edge.
    def next(v: Double, requested: Double, applied: Double) =
      if (math.abs(requested - applied) > 1e-6) 0.0 else v * decay
    velocity = Point(
      next(velocity.x, delta.x, actual.x),
      next(velocity.y, delta.y, actual.y),
    )
    if (velocity.distance(zero) < 10) stop()
    actual != zero
  }
}
