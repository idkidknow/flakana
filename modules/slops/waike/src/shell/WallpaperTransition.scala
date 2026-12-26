package waike.shell

import waike.config.{Background, Side, Transition, Transitions}
import waike.graphics.*
import waike.ui.Palette

private[waike] final class WallpaperTransition {
  private case class Run(
      image: Background,
      palette: Palette,
      start: Option[Long],
      duration: Long,
      style: Transition,
      seed: Float,
  )
  private var active = Option.empty[Run]
  private var current = Option.empty[(Background, Palette)]
  private var lastStyle = Option.empty[Transition]
  private val snapshots = new Snapshots(2, 24L * 1024 * 1024)

  def stop(): Unit = {
    active = None
    snapshots.clear()
  }

  def update(
      requested: Option[(Background, Palette)],
      pool: Transitions,
      duration: Int,
      retain: String => Boolean,
  ): Boolean = {
    def ready(image: Background) = image match {
      case Background.Image(file) => retain(file.toString)
      case _ => true
    }
    val waiting = requested.exists(pair => !ready(pair._1))
    val next = if (waiting) current else requested
    val changed = current != next
    val redraw = changed || active.nonEmpty
    if (active.isDefined && (changed || pool.selected.isEmpty)) stop()
    if (changed && next.isDefined && pool.selected.nonEmpty) {
      active = for {
        (image, palette) <- current
        if !next.exists(_._1 == image)
        style <- pool.pick(lastStyle)
      } yield Run(image, palette, None, duration * 1000000L, style, scala.util.Random.nextFloat())
      active.foreach(run => lastStyle = Some(run.style))
    }
    current = next
    if (waiting) current.foreach(pair => ready(pair._1))
    active.foreach(run => ready(run.image))
    redraw
  }

  def paint(c: Canvas, size: Size, side: Side, now: Long): Unit = current.foreach { (image, p) =>
    active match {
      case Some(run) if run.start.forall(now - _ < run.duration) =>
        c.withBlendSnapshots(snapshots) {
          WallpaperTransition.blend(
            c,
            size,
            run.image,
            run.palette,
            image,
            p,
            side,
            run.style,
            (now - run.start.getOrElse(now)).toFloat / run.duration,
            run.seed,
          )
        }
        // A frame callback can delay the first paint well past the model update.
        if (run.start.isEmpty) active = Some(run.copy(start = Some(System.nanoTime())))
      case _ =>
        if (active.isDefined) stop()
        Wallpaper.paint(c, size, image, p, side)
    }
  }
}

private[waike] object WallpaperTransition {
  def blend(
      c: Canvas,
      size: Size,
      old: Background,
      colors: Palette,
      image: Background,
      p: Palette,
      side: Side,
      style: Transition,
      t: Float,
      seed: Float,
      preview: Boolean = false,
  ): Unit = {
    def before(canvas: Canvas) = Wallpaper.paint(canvas, size, old, colors, side, preview)
    def after(canvas: Canvas) = Wallpaper.paint(canvas, size, image, p, side, preview)
    if (t >= 1) after(c)
    else {
      def key(bg: Background, palette: Palette) = s"transition/$preview/$bg/$palette/$side/$size"
      c.blend(WallpaperShaders(style), size, t, seed, key(old, colors), key(image, p))(
        before,
        after,
      )
    }
  }
}
