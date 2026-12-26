package waike.graphics

import cats.effect.{IO, Resource}
import cats.effect.std.Queue
import cats.syntax.all.*
import java.nio.file.{Files, Paths}
import scala.collection.mutable
import scala.scalanative.unsafe.{Size as _, *}
import scala.scalanative.unsigned.*
import scala.util.control.NonFatal
import waike.bindings.Skia.*
import waike.bindings.Pluto.*

private[waike] enum PhotoStatus { case Loading, Ready, Missing }

/** Only the display loop borrows image handles. One worker prepares immutable raster images and
 *  hands their ownership back through the completion queue.
 */
private[waike] final class WallpaperImages private (
    requests: Queue[IO, WallpaperImages.Request],
    completed: Queue[IO, WallpaperImages.Result],
) {
  import WallpaperImages.*

  private val desktops = mutable.Map.empty[String, Picture]
  private val previews = new Cache[String, Picture](128, 28L * 1024 * 1024, _.bytes)(_.close())
  private val demand = new DesktopDemand
  private var pendingPreview = Option.empty[Request]
  private var busy = false

  private def requestPreview(file: String, level: Level): Unit =
    if (!busy && pendingPreview.forall(_.level.ordinal < level.ordinal))
      pendingPreview = Some(Request(file, level))

  def retain(file: String, pixels: Size): Boolean = {
    demand.retain(file, pixels)
    pixels.w > 0 && pixels.h > 0 && desktops.contains(file)
  }

  private[graphics] def original(file: String): Handle = desktops(file).full

  private[graphics] def preview(
      file: String,
      large: Boolean,
      allowTile: Boolean = true,
  ): Option[Handle] = {
    val picture = desktops.get(file).orElse(previews.get(file))
    picture match {
      case Some(p) if !large => Some(p.tile)
      case Some(p) if p.large != null || p.tile == null => Some(p.large)
      case _ =>
        requestPreview(file, if (large) Level.Preview else Level.Tile)
        picture.filter(_ => allowTile).map(_.tile)
    }
  }

  private def install(result: Result): Unit = {
    val Result(Request(path, level, _), picture) = result
    if (level == Level.Desktop) desktops.put(path, picture).foreach(_.close())
    else previews.put(path, picture)
    busy = false
  }

  def begin: IO[Option[String]] = IO.uncancelable { _ =>
    completed.tryTake.map { loaded =>
      demand.begin()
      loaded.foreach(install)
      loaded.map(_.request.path)
    }
  }

  /** Reconsider demand after every paint. Scrolling past a folder can't queue an entire directory
   *  ahead of a newly selected wallpaper.
   */
  def submit(now: Long): IO[Long] = IO.defer {
    desktops.keysIterator.filterNot(demand.contains).toList.foreach { path =>
      desktops.remove(path).foreach { picture =>
        release(picture.full)
        previews.put(path, picture.copy(full = null))
      }
    }
    val desktop = demand.next(now)((path, size) => !desktops.get(path).exists(_.covers(size)))
    // A busy decoder wakes the loop on completion. Only an idle one needs a timer.
    if (busy) IO.pure(Long.MaxValue)
    else {
      val job = desktop
        .map((path, size) => Request(path, Level.Desktop, size))
        .orElse(pendingPreview.filterNot(req => demand.contains(req.path)))
      pendingPreview = None
      job match {
        case Some(req) =>
          busy = true
          requests.offer(req).as(Long.MaxValue)
        case None => IO.pure(demand.deadline)
      }
    }
  }

  private def run(wake: IO[Unit]): IO[Unit] =
    requests.take.flatMap { req =>
      IO.uncancelable { _ =>
        IO.blocking(decode(req)).flatMap(p => completed.offer(Result(req, p))) *> wake
      }
    }.foreverM

  private def close: IO[Unit] = completed.tryTake.map { last =>
    last.foreach(_.picture.close())
    desktops.valuesIterator.foreach(_.close())
    previews.clear()
  }
}

private[waike] object WallpaperImages {

  /** When outputs share a wallpaper, wait up to 50 ms for the remaining sizes before
   *  decoding a single raster for all of them.
   */
  private[graphics] final class DesktopDemand {
    private val targets = mutable.LinkedHashMap.empty[String, Size]
    private val configuring = mutable.Set.empty[String]
    private val until = mutable.Map.empty[String, Long]
    private var wakeAt = Long.MaxValue
    def deadline: Long = wakeAt
    def contains(path: String): Boolean = targets.contains(path) || configuring.contains(path)

    def begin(): Unit = {
      targets.clear()
      configuring.clear()
      wakeAt = Long.MaxValue
    }

    def retain(path: String, pixels: Size): Unit =
      if (pixels.w <= 0 || pixels.h <= 0) configuring += path
      else
        targets(path) = targets
          .get(path)
          .fold(pixels)(previous => Size(previous.w.max(pixels.w), previous.h.max(pixels.h)))

    def next(now: Long)(needed: (String, Size) => Boolean): Option[(String, Size)] = {
      if (until.nonEmpty)
        until.filterInPlace((path, _) => configuring(path) && targets.contains(path))
      targets.iterator.find { (path, size) =>
        if (!needed(path, size)) false
        else if (!configuring(path)) true
        else {
          val end = until.getOrElseUpdate(path, now + 50000000L)
          if (now >= end) true
          else {
            wakeAt = wakeAt.min(end)
            false
          }
        }
      }
    }
  }

  private enum Level { case Tile, Preview, Desktop }
  private case class Request(path: String, level: Level, pixels: Size = Size(0, 0))
  private case class Result(request: Request, picture: Picture)
  private def release(img: Handle): Unit = if (img != null) sk_image_unref(img)

  private case class Picture(
      full: Handle,
      large: Handle,
      tile: Handle,
      nativeSize: Boolean = true,
  ) {
    def covers(target: Size): Boolean =
      nativeSize || (sk_image_get_width(full) >= target.w && sk_image_get_height(full) >= target.h)
    def bytes: Long = imageBytes(large) + imageBytes(tile)
    def close(): Unit = {
      release(full)
      release(large)
      release(tile)
    }
  }

  def open(
      wake: IO[Unit],
      worker: scala.concurrent.ExecutionContext,
  ): Resource[IO, WallpaperImages] = for {
    requests <- Resource.eval(Queue.bounded[IO, Request](1))
    completed <- Resource.eval(Queue.bounded[IO, Result](1))
    images <- Resource.make(IO(new WallpaperImages(requests, completed)))(_.close)
    _ <- images.run(wake).evalOn(worker).background
  } yield images

  private def decode(req: Request): Picture = {
    var nativeSize = true
    var full: Handle = null
    var large: Handle = null
    var tile: Handle = null
    try {
      val svg = req.path.toLowerCase(java.util.Locale.ROOT).endsWith(".svg")
      val edge = req.level match {
        case Level.Desktop => 3840
        case Level.Preview => 1152
        case Level.Tile => 320
      }
      val image =
        if (Files.isRegularFile(Paths.get(req.path))) ImageFile.load(req.path, if (svg) edge else 0)
        else null
      if (image != null) {
        try {
          if (imageBytes(image) <= 256L * 1024 * 1024)
            full = sk_image_make_raster_image(image)
        } finally sk_image_unref(image)
      }
      if (full != null) {
        if (req.level == Level.Desktop) {
          val w = sk_image_get_width(full)
          val h = sk_image_get_height(full)
          val limit = coverEdge(w, h, req.pixels)
          if (limit < w.max(h)) {
            val scaled = shrink(full, limit)
            release(full)
            full = scaled
            nativeSize = false
          }
        }
        if (req.level != Level.Tile) large = shrink(full, 1152)
        tile = shrink(if (large != null) large else full, 320)
      }
      if (req.level != Level.Desktop) {
        release(full)
        full = null
      }
      Picture(full, large, tile, nativeSize)
    } catch {
      case NonFatal(_) =>
        Picture(full, large, tile).close()
        Picture(null, null, null)
    }
  }

  /** Preserve the source aspect ratio and enough pixels for center-crop on every output. */
  private[graphics] def coverEdge(w: Int, h: Int, target: Size): Int = {
    val scale = (target.w.toDouble / w).max(target.h.toDouble / h).min(1.0)
    (w.max(h) * scale).ceil.toInt.max(1)
  }

  // Reduce in stages so that a tiny tile samples more than four pixels of a 4K source.
  private def shrink(image: Handle, edge: Int): Handle = {
    val w = sk_image_get_width(image)
    val h = sk_image_get_height(image)
    val longest = w.max(h)
    if (longest <= edge) {
      sk_image_ref(image)
      image
    } else {
      val next = (longest / 2).max(edge)
      val factor = next.toDouble / longest
      val width = (w * factor).ceil.toInt.max(1).min(next)
      val height = (h * factor).ceil.toInt.max(1).min(next)
      val surface = checked("thumbnail surface", Raster.surface(width, height))
      val scaled = try {
        val canvas = sk_surface_get_canvas(surface)
        val dst = stackalloc[Float](4)
        dst(0) = 0
        dst(1) = 0
        dst(2) = width.toFloat
        dst(3) = height.toFloat
        val options = stackalloc[Sampling]()
        ImageFile.linearSampling(options)
        sk_canvas_clear(canvas, 0)
        sk_canvas_draw_image_rect(canvas, image, null, dst, options, null)
        checked("thumbnail image", sk_surface_new_image_snapshot(surface))
      } finally sk_surface_unref(surface)
      if (next == edge) scaled
      else
        try shrink(scaled, edge)
        finally sk_image_unref(scaled)
    }
  }
}

private[graphics] object ImageFile {
  def load(file: String, svgEdge: Int): Handle =
    Zone {
      val path = toCString(file)
      if (svgEdge > 0) vector(path, svgEdge)
      else {
        val data = sk_data_new_from_file(path)
        if (data == null) null
        else
          try sk_image_new_from_encoded(data)
          finally sk_data_unref(data)
      }
    }
  private def vector(path: CString, edge: Int): Handle = {
    val doc = plutosvg_document_load_from_file(path, -1, -1)
    if (doc == null) null
    else
      try {
        val w = plutosvg_document_get_width(doc)
        val h = plutosvg_document_get_height(doc)
        if (w <= 0 || h <= 0 || !w.isFinite || !h.isFinite) null
        else {
          val width = (edge * (w / w.max(h))).round.max(1)
          val height = (edge * (h / w.max(h))).round.max(1)
          val image =
            plutosvg_document_render_to_surface(doc, null, width, height, null, null, null)
          if (image == null) null
          else
            try
              raster(
                width,
                height,
                plutovg_surface_get_data(image),
                plutovg_surface_get_stride(image),
                2,
              )
            finally plutovg_surface_destroy(image)
        }
      } finally plutosvg_document_destroy(doc)
  }

  def raster(w: Int, h: Int, bytes: Handle, stride: Int, alpha: Int): Handle = {
    val info = stackalloc[ImageInfo]()
    info._1 = null
    info._2 = w
    info._3 = h
    info._4 = 6 // BGRA8888 on little-endian Linux
    info._5 = alpha
    sk_image_new_raster_copy(info, bytes, stride.toUSize)
  }

  def linearSampling(options: Ptr[Sampling]): Unit = {
    options._1 = 0
    options._2 = false
    options._3 = 0
    options._4 = 0
    options._5 = 1
    options._6 = 0
  }

}
