package waike.ui

/** An exact damped oscillator in seconds. Retargeting preserves position and velocity. An idle
 *  spring consumes no frames, even after a long pause between pointer events.
 */
private[waike] final class Spring(initial: Float = 0f) {
  import Spring.*
  private var position = initial.toDouble
  private var velocity = 0.0
  private var goal = initial
  private var time = 0L
  private var curve = Feedback

  def value: Float = position.toFloat
  def target: Float = goal
  def moving: Boolean = position != goal || velocity != 0

  def snap(to: Float): Unit = {
    position = to
    goal = to
    velocity = 0
  }

  def to(next: Float, now: Long, style: Curve, enabled: Boolean = true): Unit = {
    if (!enabled) snap(next)
    else if (goal != next || curve != style) {
      advance(now)
      time = now
      curve = style
      goal = next
    }
  }

  def advance(now: Long): Float = {
    if (moving && now > time) {
      val dt = (now - time) * 1e-9
      time = now
      val x = position - goal
      val decay = curve.decay
      val wave = curve.wave
      val attenuation = math.exp(-decay * dt)
      val c = if (wave == 0) 1.0 else math.cos(wave * dt)
      val s = if (wave == 0) dt else math.sin(wave * dt) / wave
      val y = (x * c + (velocity + decay * x) * s) * attenuation
      velocity = (velocity * c - (decay * velocity + curve.omega2 * x) * s) * attenuation
      position = goal + y
      if (math.abs(y) < curve.precision && math.abs(velocity) < curve.precision * decay)
        snap(goal)
    }
    value
  }
}

private[waike] object Spring {

  /** Angular frequency (rad/s) and damping ratio. Critical damping for color, text and edges. Only
   *  spatial accents have a small overshoot.
   */
  final class Curve(omega: Double, damping: Double = 1, val precision: Double = .001) {
    require(omega > 0 && damping > 0 && damping <= 1)
    val omega2 = omega * omega
    val decay = damping * omega
    val wave = omega * math.sqrt(1 - damping * damping)
  }
  val Feedback = new Curve(52)
  val Control = new Curve(38)
  val Panel = new Curve(42)
  val Exit = new Curve(56)
  val Resize = new Curve(52, precision = .08)
  val Layout = new Curve(33, precision = .0003)
  val Accent = new Curve(36, .77)
  val Thumb = new Curve(39, .69)
  val Release = new Curve(49, .68)
}

private[waike] final class SpringRect(initial: waike.graphics.Rect) {
  import waike.graphics.Rect
  private val x = new Spring(initial.x)
  private val y = new Spring(initial.y)
  private val w = new Spring(initial.w)
  private val h = new Spring(initial.h)
  def moving: Boolean = x.moving || y.moving || w.moving || h.moving
  def target: Rect = Rect(x.target, y.target, w.target, h.target)
  def snap(r: Rect): Unit = {
    x.snap(r.x)
    y.snap(r.y)
    w.snap(r.w)
    h.snap(r.h)
  }
  def to(r: Rect, now: Long, style: Spring.Curve): Unit = {
    x.to(r.x, now, style)
    y.to(r.y, now, style)
    w.to(r.w, now, style)
    h.to(r.h, now, style)
  }
  def advance(now: Long): Rect =
    Rect(x.advance(now), y.advance(now), w.advance(now), h.advance(now))
}
