package waike.graphics

import cats.effect.{IO, Resource}
import scala.scalanative.unsafe.{Size as _, *}
import waike.bindings.Skia.*
import waike.bindings.HarfBuzz.{hb_buffer_create, hb_buffer_destroy}

private def imageBytes(image: Handle): Long =
  if (image == null) 0L else 4L * sk_image_get_width(image) * sk_image_get_height(image)

private[graphics] final class BitmapCache(budget: Long) {
  private val images = new Cache[AnyRef, Handle](24, budget, imageBytes)(sk_image_unref)

  private def raster(w: Int, h: Int, argb: Array[Int]): Handle = {
    require(w > 0 && h > 0 && argb.length == w.toLong * h)
    checked("SkImage", ImageFile.raster(w, h, argb.at(0).asInstanceOf[Handle], w * 4, 3))
  }

  def apply(image: Bitmap): Handle =
    images(image.key)(raster(image.width, image.height, image.argb))

  def apply(w: Int, h: Int, argb: Array[Int]): Handle =
    images((w, h, argb))(raster(w, h, argb))

  def retain(live: Iterator[Bitmap]): Unit = images.retain(live.map(_.key).toSet)
  def clear(): Unit = images.clear()
}

/** A desktop transition owns a pair. Small, reusable illustrations use the graphics-wide LRU. */
private[waike] final class Snapshots(limit: Int, budget: Long) {
  private[graphics] val images = new Cache[(String, Int, Int), Handle](limit, budget, imageBytes)(
    sk_image_unref
  )
  def clear(): Unit = images.clear()
}

/** Native allocations shared across frames, bounded even when window titles and media metadata
 *  change constantly. Confined to the rendering thread.
 */
final class Graphics private (
    private[graphics] val brush: Handle,
    private[graphics] val fonts: Fonts,
    private[graphics] val pictures: Option[WallpaperImages],
) extends Metrics {
  private val effects = new Cache[String, Handle](16)(sk_runtimeeffect_unref)
  private val paths = new Cache[String, Handle](128)(sk_path_delete)
  private val images = new Cache[(String, Int), Handle](
    96,
    40L * 1024 * 1024,
    imageBytes,
  )(image => if (image != null) sk_image_unref(image))
  private[graphics] val snapshots = new Snapshots(32, 48L * 1024 * 1024)
  // Keep room for four 480² notifications on each of two outputs without evicting tray icons.
  private[graphics] val pixels = new BitmapCache(Graphics.pictureBudget)
  private[graphics] val icons = new BitmapCache(Graphics.iconBudget)
  private val tints = new Cache[String, Option[Color]](128)(_ => ())
  private val filters = new Cache[Float, Handle](10)(sk_imagefilter_unref)
  private[graphics] def softFocus(sigma: Float): Handle = filters(sigma) {
    checked("SkImageFilter", sk_imagefilter_new_blur(sigma, sigma, 3, null, null))
  }

  private val blurs = new Cache[Float, Handle](8)(sk_maskfilter_unref)

  private[waike] def selectFonts(sans: String, mono: String): Unit = fonts.select(sans, mono)
  def width(text: String, font: Font): Float = fonts.line(text, font).width

  private[graphics] def shader(
      source: String,
      uniforms: Array[Float],
      children: Ptr[Handle] = null,
      count: Int = 0,
  ): Handle = {
    val effect = effects(source)(RuntimeEffect.compile(source))
    RuntimeEffect.shader(effect, uniforms, children, count)
  }

  private[graphics] def blur(sigma: Float) = blurs(sigma) {
    checked("SkMaskFilter", sk_maskfilter_new_blur(0, sigma))
  }

  private[graphics] def path(data: String): Handle = paths(data) {
    Zone {
      val p = checked("SkPath", sk_path_new())
      if (!sk_path_parse_svg_string(p, toCString(data))) {
        sk_path_delete(p)
        throw new IllegalArgumentException(s"invalid icon path: $data")
      }
      p
    }
  }

  private[graphics] def image(file: String, logicalSize: Float): Handle = {
    val svg = file.toLowerCase(java.util.Locale.ROOT).endsWith(".svg")
    val edge =
      if (!svg) 0 else if (logicalSize <= 64) 128 else if (logicalSize <= 320) 640 else 2560
    images((file, edge))(ImageFile.load(file, edge))
  }

  // Sample the same decoded bitmap as the icon, once per file, without reading back the GPU.
  private[graphics] def iconTint(file: String): Option[Color] = tints(file) {
    val edge = 24
    val surface = checked("SkSurface (icon)", Raster.surface(edge, edge))
    try {
      val c = new Canvas(sk_surface_get_canvas(surface), this)
      c.clear(Color.Transparent)
      if (!c.image(file, Rect(0, 0, edge.toFloat, edge.toFloat))) None
      else {
        val pixels = checked("SkPixmap", sk_pixmap_new())
        try {
          if (!sk_surface_peek_pixels(surface, pixels)) None
          else
            IconColor.tint(
              Iterator
                .range(0, edge * edge)
                .map(i => sk_pixmap_get_pixel_color(pixels, i % edge, i / edge))
            )
        } finally sk_pixmap_destructor(pixels)
      }
    } finally sk_surface_unref(surface)
  }

  private[graphics] def snapshot(
      key: String,
      width: Int,
      height: Int,
      cache: Snapshots = snapshots,
  )(
      draw: Canvas => Unit
  ): Handle =
    cache.images((key, width, height)) {
      require(
        width > 0 && height > 0 && width.toLong * height <= 3 * 1024 * 1024,
        "invalid cached image size",
      )
      val surface = checked("SkSurface (snapshot)", Raster.surface(width, height))
      try {
        val offscreen = new Canvas(sk_surface_get_canvas(surface), this)
        offscreen.clear(Color.Transparent)
        draw(offscreen)
        checked("SkImage (snapshot)", sk_surface_new_image_snapshot(surface))
      } finally sk_surface_unref(surface)
    }

  private[waike] def retainBitmaps(pictures: Iterator[Bitmap], tray: Iterator[Bitmap]): Unit = {
    pixels.retain(pictures)
    icons.retain(tray)
  }

  private def close(): Unit = {
    snapshots.clear()
    pixels.clear()
    icons.clear()
    tints.clear()
    filters.clear()
    blurs.clear()
    images.clear()
    paths.clear()
    effects.clear()
    fonts.clear()
  }
}

object Graphics {
  private[graphics] val pictureBudget = 8L * 1024 * 1024
  private[graphics] val iconBudget = 2L * 1024 * 1024

  def open(sans: String = "sans-serif", mono: String = "monospace"): Resource[IO, Graphics] =
    create(sans, mono, None)
  private[waike] def create(
      sans: String,
      mono: String,
      pictures: Option[WallpaperImages],
  ): Resource[IO, Graphics] = for {
    brush <- owned("SkPaint")(sk_paint_new())(sk_paint_delete)
    manager <- owned("SkFontMgr")(sk_fontmgr_create_default())(sk_fontmgr_unref)
    buffer <- owned("HarfBuzz buffer")(hb_buffer_create())(hb_buffer_destroy)
    graphics <- Resource.make(IO {
      sk_paint_set_antialias(brush, true)
      sk_paint_set_dither(brush, true)
      sk_paint_set_stroke_cap(brush, 1)
      sk_paint_set_stroke_join(brush, 1)
      new Graphics(brush, new Fonts(manager, buffer, sans, mono), pictures)
    })(g => IO(g.close()))
  } yield graphics
}

final class Path private[graphics] (builder: Handle) {
  def move(x: Float, y: Float): Unit = sk_pathbuilder_move_to(builder, x, y)
  def line(x: Float, y: Float): Unit = sk_pathbuilder_line_to(builder, x, y)
  def cubic(x1: Float, y1: Float, x2: Float, y2: Float, x: Float, y: Float): Unit =
    sk_pathbuilder_cubic_to(builder, x1, y1, x2, y2, x, y)
  def close(): Unit = sk_pathbuilder_close(builder)
}

/** Borrowed for one paint pass. Coordinates, text advances and strokes are always logical pixels.
 *  The target applies its buffer scale exactly once.
 */
final class Canvas private[graphics] (native: Handle, graphics: Graphics) extends Metrics {
  private val brush = graphics.brush
  def width(text: String, font: Font): Float = graphics.width(text, font)
  def saved[A](body: => A): A = {
    sk_canvas_save(native)
    try body
    finally sk_canvas_restore(native)
  }
  def clear(color: Color): Unit = sk_canvas_clear(native, color.argb)
  def translate(x: Float, y: Float): Unit = sk_canvas_translate(native, x, y)
  def scale(x: Float, y: Float): Unit = sk_canvas_scale(native, x, y)

  private inline def bounds(r: Rect)(inline f: Ptr[Float] => Unit): Unit = {
    val p = stackalloc[Float](4)
    p(0) = r.x
    p(1) = r.y
    p(2) = r.right
    p(3) = r.bottom
    f(p)
  }
  def clip(r: Rect): Unit = bounds(r)(sk_canvas_clip_rect_with_operation(native, _, 1, false))
  def clipOut(r: Rect): Unit = bounds(r)(sk_canvas_clip_rect_with_operation(native, _, 0, false))

  def roundClip(r: Rect, radius: Float, outside: Boolean = false): Unit = {
    val shape = checked("SkRRect", sk_rrect_new())
    try {
      bounds(r)(sk_rrect_set_rect_xy(shape, _, radius, radius))
      sk_canvas_clip_rrect_with_operation(native, shape, if (outside) 0 else 1, true)
    } finally sk_rrect_delete(shape)
  }

  private def paint(color: Color, stroke: Float = 0): Handle = {
    sk_paint_set_color(brush, color.argb)
    sk_paint_set_style(brush, if (stroke > 0) 1 else 0)
    if (stroke > 0) sk_paint_set_stroke_width(brush, stroke)
    brush
  }

  /** Composite a group once so overlaps inside the group stay opaque. */
  def opacity(area: Rect, alpha: Float, blur: Float = 0)(content: => Unit): Unit =
    if (alpha >= 1 && blur <= 0) content
    else if (alpha > 0) {
      val sigma = (blur * 10).round / 10f
      if (sigma > 0) sk_paint_set_imagefilter(brush, graphics.softFocus(sigma))
      try
        bounds(area)(r => {
          sk_canvas_save_layer(native, r, paint(Color.White.opacity(alpha))); ()
        })
      finally if (sigma > 0) sk_paint_set_imagefilter(brush, null)
      try content
      finally sk_canvas_restore(native)
    }

  /** Fade the composited rows once. DstOut must only erase pixels in the temporary layer, leaving
   *  the panel and whatever shows through its translucent background intact.
   */
  def fadeEdges(area: Rect, top: Float, bottom: Float)(content: => Unit): Unit = {
    // A signed depth makes t increase inwards from either edge.
    val mask = """
      uniform float2 edge;
      half4 main(float2 p) {
        float t = (p.y - edge.x) / edge.y;
        return half4(1.0 - smoothstep(0.0, 1.0, t));
      }
    """
    def edge(y: Float, depth: Float): Unit =
      effect(mask, y, depth) {
        // The hard viewport clip rounds to device pixels. Extend the clamped gradient past
        // it so an antialiased mask boundary cannot leave a half-covered row behind.
        rect(Rect(area.x, y + depth.min(0), area.w, depth.abs).inset(-1), Color.White)
      }

    if ((top <= 0 && bottom <= 0) || area.w <= 0 || area.h <= 0) content
    else {
      bounds(area)(r => { sk_canvas_save_layer(native, r, null); () })
      try {
        content
        val previous = sk_paint_get_blendmode(brush)
        sk_paint_set_blendmode(brush, 8) // kDstOut
        try {
          if (top > 0) edge(area.y, top)
          if (bottom > 0) edge(area.bottom, -bottom)
        } finally sk_paint_set_blendmode(brush, previous)
      } finally sk_canvas_restore(native)
    }
  }

  def rect(r: Rect, color: Color, radius: Float = 0, stroke: Float = 0): Unit =
    if (r.w > 0 && r.h > 0 && color.alpha > 0)
      bounds(r)(sk_canvas_draw_round_rect(native, _, radius, radius, paint(color, stroke)))

  def circle(x: Float, y: Float, radius: Float, color: Color, stroke: Float = 0): Unit =
    if (radius > 0) sk_canvas_draw_circle(native, x, y, radius, paint(color, stroke))

  def line(x1: Float, y1: Float, x2: Float, y2: Float, color: Color, stroke: Float): Unit =
    sk_canvas_draw_line(native, x1, y1, x2, y2, paint(color, stroke))

  def arc(r: Rect, from: Float, sweep: Float, color: Color, stroke: Float): Unit =
    if (sweep != 0)
      bounds(r)(sk_canvas_draw_arc(native, _, from, sweep, false, paint(color, stroke)))

  def shadow(sigma: Float)(body: => Unit): Unit = {
    sk_paint_set_maskfilter(brush, graphics.blur(sigma))
    try body
    finally sk_paint_set_maskfilter(brush, null)
  }

  def gradient(start: Point, end: Point, colors: Color*)(body: => Unit): Unit = {
    require(colors.size >= 2)
    val points = Array(start.x, start.y, end.x, end.y)
    val palette = colors.map(_.argb).toArray
    val shader = checked(
      "SkGradientShader",
      sk_shader_new_linear_gradient(points.at(0), palette.at(0), null, palette.length, 0, null),
    )
    shaded(shader)(body)
  }

  /** Pass uniforms in declaration order. Shader sources must come from trusted application code. */
  def effect(source: String, uniforms: Float*)(body: => Unit): Unit =
    shaded(graphics.shader(source, uniforms.toArray))(body)

  private var activeShader: Handle = null
  private def shaded(shader: Handle)(body: => Unit): Unit = {
    val previous = activeShader
    activeShader = shader
    sk_paint_set_shader(brush, shader)
    try body
    finally {
      activeShader = previous
      sk_paint_set_shader(brush, previous)
      sk_shader_unref(shader)
    }
  }

  private def withPath(build: Path => Unit)(use: Handle => Unit): Unit = {
    val builder = checked("SkPathBuilder", sk_pathbuilder_new())
    try {
      build(new Path(builder))
      val p = checked("SkPath", sk_pathbuilder_detach_path(builder))
      try use(p)
      finally sk_path_delete(p)
    } finally sk_pathbuilder_delete(builder)
  }

  def path(color: Color, stroke: Float = 0)(build: Path => Unit): Unit =
    withPath(build)(p => sk_canvas_draw_path(native, p, paint(color, stroke)))

  def clipPath(outside: Boolean, aa: Boolean)(build: Path => Unit): Unit =
    withPath(build)(p => sk_canvas_clip_path_with_operation(native, p, if (outside) 0 else 1, aa))

  /** Path data is in a 24 by 24 view box. A zero stroke fills it. */
  def icon(data: String, r: Rect, color: Color, stroke: Float = 1.8f): Unit = saved {
    val factor = r.w.min(r.h) / 24
    translate(r.cx - 12 * factor, r.cy - 12 * factor)
    scale(factor, factor)
    sk_canvas_draw_path(native, graphics.path(data), paint(color, stroke))
  }

  def text(
      value: String,
      r: Rect,
      font: Font,
      color: Color,
      align: Align = Align.Start,
      keepEnd: Boolean = false,
  ): Unit = {
    val shaped = graphics.fonts.line(fit(value, font, r.w, keepEnd), font)
    if (shaped.blob != null) {
      val x = align match {
        case Align.Start => r.x
        case Align.Center => r.cx - shaped.width / 2
        case Align.End => r.right - shaped.width
      }
      sk_canvas_draw_text_blob(native, shaped.blob, x, r.cy + shaped.baseline, paint(color))
    }
  }

  def iconTint(file: String): Option[Color] = graphics.iconTint(file)

  def image(file: String, r: Rect, cover: Boolean = false): Boolean =
    drawImage(graphics.image(file, r.w.max(r.h)), r, cover)

  private[waike] def thumbnail(image: WindowImage, r: Rect): Unit = {
    drawImage(image.handle, r, cover = false)
    ()
  }

  private[waike] def photoReady(file: String): Boolean =
    graphics.pictures.forall(_.preview(file, large = true, allowTile = false).isDefined)

  private[waike] def photo(file: String, r: Rect): PhotoStatus = {
    val result = graphics.pictures match {
      case None => Some(image(file, r, cover = true))
      case Some(store) =>
        store
          .preview(file, large = r.w.max(r.h) > 290)
          .map(img => drawImage(img, r, cover = true))
    }
    result match {
      case None => PhotoStatus.Loading
      case Some(false) => PhotoStatus.Missing
      case Some(true) => PhotoStatus.Ready
    }
  }

  private[waike] def wallpaper(file: String, r: Rect): Boolean = graphics.pictures match {
    case None => image(file, r, cover = true)
    case Some(store) => drawImage(store.original(file), r, cover = true)
  }

  /** Include every visual input in the cache key. Dimensions are raster pixels before center
   *  cropping.
   */
  def cached(key: String, width: Int, height: Int, r: Rect)(draw: Canvas => Unit): Unit = {
    drawImage(graphics.snapshot(key, width, height)(draw), r, cover = true)
    ()
  }

  def bitmap(w: Int, h: Int, argb: Array[Int], r: Rect, cover: Boolean = false): Unit = {
    drawImage(graphics.pixels(w, h, argb), r, cover)
    ()
  }

  private[waike] def bitmap(image: Bitmap, r: Rect, cover: Boolean): Unit = {
    drawImage(graphics.pixels(image), r, cover)
    ()
  }

  private[waike] def icon(image: Bitmap, r: Rect): Unit = {
    drawImage(graphics.icons(image), r, cover = false)
    ()
  }

  private var blendSnapshots = graphics.snapshots
  private[waike] def withBlendSnapshots(cache: Snapshots)(draw: => Unit): Unit = {
    val previous = blendSnapshots
    blendSnapshots = cache
    try draw
    finally blendSnapshots = previous
  }

  /** Each child shader retains its snapshot while acquiring the other can evict the cache entry. */
  def blend(
      source: String,
      size: Size,
      progress: Float,
      seed: Float,
      fromKey: String,
      toKey: String,
  )(
      from: Canvas => Unit,
      to: Canvas => Unit,
  ): Unit = {
    val scale = math.min(1.0, math.sqrt(2457600.0 / (size.w * size.h)))
    val w = (size.w * scale).round.toInt.max(1)
    val h = (size.h * scale).round.toInt.max(1)
    val sampling = stackalloc[Sampling]()
    ImageFile.linearSampling(sampling)
    def child(key: String, draw: Canvas => Unit): Handle = {
      val image = graphics.snapshot(key, w, h, blendSnapshots) { layer =>
        layer.scale(w / size.w, h / size.h)
        draw(layer)
      }
      checked("SkShader (image)", sk_image_make_shader(image, 0, 0, sampling, null))
    }
    val inputs = stackalloc[Handle](2)
    inputs(0) = child(fromKey, from)
    try {
      inputs(1) = child(toKey, to)
      try {
        val params = Array(size.w, size.h, w.toFloat, h.toFloat, progress, seed)
        shaded(graphics.shader(source, params, inputs, 2))(rect(size.bounds, Color.White))
      } finally sk_shader_unref(inputs(1))
    } finally sk_shader_unref(inputs(0))
  }

  private def drawImage(img: Handle, r: Rect, cover: Boolean): Boolean = {
    if (img == null) false
    else {
      val w = sk_image_get_width(img)
      val h = sk_image_get_height(img)
      val scale = if (cover) (r.w / w).max(r.h / h) else (r.w / w).min(r.h / h)
      val options = stackalloc[Sampling]()
      ImageFile.linearSampling(options)
      saved {
        clip(r)
        bounds(Rect(0, 0, w.toFloat, h.toFloat)) { src =>
          bounds(r.center(w * scale, h * scale)) { dst =>
            sk_canvas_draw_image_rect(native, img, src, dst, options, null)
          }
        }
      }
      true
    }
  }
}
