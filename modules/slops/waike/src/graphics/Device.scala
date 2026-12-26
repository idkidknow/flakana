package waike.graphics

import cats.effect.{IO, Resource}
import scala.scalanative.unsafe.{Size as _, *}
import scala.scalanative.unsigned.*
import waike.bindings.{Egl, Gles}
import waike.bindings.Egl.*
import waike.bindings.EglAttr.*
import waike.bindings.GlAttr.*
import waike.bindings.Skia.*

private def checked(name: String, p: Handle): Handle = {
  if (p == null) throw new java.io.IOException(s"$name failed")
  p
}

private def owned(name: String)(create: => Handle)(destroy: Handle => Unit): Resource[IO, Handle] =
  Resource.make(IO(checked(name, create)))(p => IO(destroy(p)))

/** One EGL context and Ganesh cache per connection. All operations, including cleanup, run on
 *  IOApp.MainThread.
 */
private[waike] final class Device private (
    display: Display,
    config: Config,
    context: Context,
    gpu: Handle,
) {
  import Device.*
  private var current: Egl.Surface = null

  /** Run with the context current. Ganesh's age-based pass can make more scratch resources
   *  purgeable. Reclaim those too, while keeping recently used images and glyphs.
   */
  def cleanup(): Unit = {
    gr_direct_context_perform_deferred_cleanup(gpu, 2000L)
    gr_direct_context_purge_unlocked_resources(gpu, ScratchResourcesOnly)
  }

  private def select(surface: Egl.Surface): Unit =
    if (surface != current) {
      check(eglMakeCurrent(display, surface, surface, context), "eglMakeCurrent")
      current = surface
      // Every wl_egl_window has its own default FBO, all named zero.
      gr_direct_context_reset_context(gpu, -1)
      if (surface != null) eglSwapInterval(display, 0) // paced by wl_surface.frame
    }

  def window(address: Long): Resource[IO, Window] =
    acquire("eglCreatePlatformWindowSurface")(
      eglCreatePlatformWindowSurface(display, config, address.toPtr[Byte], null)
    ) { s =>
      if (current == s) select(null)
      eglDestroySurface(display, s)
    }.map(new Window(_))

  final class Window private[Device] (surface: Egl.Surface) {

    def target(width: Int, height: Int): Resource[IO, Target] = for {
      backend <- owned("GrBackendRenderTarget") {
        select(surface)
        Gles.glBindFramebuffer(GL_FRAMEBUFFER, 0)
        Gles.glViewport(0, 0, width, height)
        val samples = stackalloc[Int]()
        val stencil = stackalloc[Int]()
        Gles.glGetIntegerv(GL_SAMPLES, samples)
        Gles.glGetIntegerv(GL_STENCIL_BITS, stencil)
        val error = Gles.glGetError()
        if (error != 0) throw new java.io.IOException(f"GLES setup failed (0x$error%x)")
        gr_direct_context_reset_context(gpu, -1)
        val fbo = stackalloc[Framebuffer]()
        fbo._1 = 0
        fbo._2 = GL_RGBA8
        fbo._3 = false
        gr_backendrendertarget_new_gl(width, height, !samples, !stencil, fbo)
      }(gr_backendrendertarget_delete)
      sk <- owned("SkSurface (GLES)") {
        sk_surface_new_backend_render_target(gpu, backend, 1, Rgba8888, null, null)
      }(sk_surface_unref)
    } yield new Target(
      sk,
      Size(width.toFloat, height.toFloat),
      () => select(surface),
      () => {
        gr_direct_context_flush_and_submit(gpu, false)
        check(eglSwapBuffers(display, surface), "eglSwapBuffers")
      },
    )
  }
}

private val Rgba8888 = 4

private[waike] object Device {
  private val ScratchResourcesOnly = 1 // GrPurgeResourceOptions::kScratchResourcesOnly

  private def check(result: Int, op: String): Unit =
    if (result == 0) throw new java.io.IOException(f"$op failed (EGL 0x${eglGetError()}%04x)")

  private def acquire(op: String)(create: => Handle)(destroy: Handle => Int) =
    Resource.make(IO {
      val p = create
      if (p == null) check(0, op)
      p
    })(p => IO(destroy(p)).void)

  private def choose(d: Display): Config = {
    check(eglInitialize(d, null, null), "eglInitialize")
    check(eglBindAPI(EGL_OPENGL_ES_API), "eglBindAPI(OpenGL ES)")
    val attrs = Array(
      EGL_SURFACE_TYPE,
      EGL_WINDOW_BIT,
      EGL_RENDERABLE_TYPE,
      EGL_OPENGL_ES3_BIT,
      EGL_RED_SIZE,
      8,
      EGL_GREEN_SIZE,
      8,
      EGL_BLUE_SIZE,
      8,
      EGL_ALPHA_SIZE,
      8,
      EGL_STENCIL_SIZE,
      8,
      EGL_NONE,
    )
    val cfg = stackalloc[Config]()
    val n = stackalloc[Int]()
    check(eglChooseConfig(d, attrs.at(0), cfg, 1, n), "eglChooseConfig")
    require(!n > 0, "no Wayland EGL config with GLES 3, RGBA8 and stencil8")
    !cfg
  }

  def open(address: Long): Resource[IO, Device] = for {
    _ <- Resource.onFinalize(IO(eglReleaseThread()).void)
    d <- acquire("eglGetPlatformDisplay(Wayland)")(
      eglGetPlatformDisplay(EGL_PLATFORM_WAYLAND_KHR, address.toPtr[Byte], null)
    )(eglTerminate)
    cfg <- Resource.eval(IO(choose(d)))
    ctx <- acquire("eglCreateContext") {
      val attrs = Array(EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE)
      eglCreateContext(d, cfg, null, attrs.at(0))
    }(eglDestroyContext(d, _))
    _ <- Resource.make(IO {
      check(eglMakeCurrent(d, null, null, ctx), "eglMakeCurrent (surfaceless)")
      require(Gles.glGetString(GL_VERSION) != null, "no current GL context")
    })(_ => IO(eglMakeCurrent(d, null, null, null)).void)
    gl <- owned("GrGLInterface") {
      val resolve =
        CFuncPtr2.fromScalaFunction((_: Handle, name: CString) => eglGetProcAddress(name))
      gr_glinterface_assemble_gles_interface(null, resolve)
    }(gr_glinterface_unref)
    gpu <- owned("GrDirectContext") {
      require(gr_glinterface_validate(gl), "invalid GLES interface")
      gr_direct_context_make_gl(gl)
    }(gr_recording_context_unref)
    _ <- Resource.eval(
      IO(gr_direct_context_set_resource_cache_limit(gpu, (48 * 1024 * 1024).toUSize))
    )
  } yield new Device(d, cfg, ctx, gpu)
}

private[waike] final class Target private[graphics] (
    surface: Handle,
    pixels: Size,
    bind: () => Unit,
    present: () => Unit,
) {
  def draw(graphics: Graphics, logical: Size)(paint: Canvas => Unit): IO[Unit] = IO {
    bind()
    val c = new Canvas(sk_surface_get_canvas(surface), graphics)
    c.saved {
      c.clear(Color.Transparent)
      // Each dimension rounds independently. Invert the actual viewport to avoid translucent seams.
      c.scale(pixels.w / logical.w, pixels.h / logical.h)
      paint(c)
    }
    present()
  }
}

object Raster {
  private[graphics] def surface(width: Int, height: Int): Handle = {
    val info = stackalloc[ImageInfo]()
    info._1 = null
    info._2 = width
    info._3 = height
    info._4 = Rgba8888
    info._5 = 2 // premultiplied
    sk_surface_new_raster(info, 0.toUSize, null)
  }

  /** Draw in logical coordinates. The canvas is valid only during the callback. */
  def png(
      path: String,
      size: Size,
      scale: Float = 1f,
      sans: String = "sans-serif",
      mono: String = "monospace",
  )(
      paint: Canvas => Unit
  ): IO[Unit] = IO.defer {
    val w = (size.w * scale).round
    val h = (size.h * scale).round
    require(scale > 0 && w > 0 && h > 0 && w.toLong * h <= 36000000L, "invalid image size")
    val resources = for {
      graphics <- Graphics.open(sans, mono)
      output <- owned("SkSurface (raster)")(surface(w, h))(sk_surface_unref)
    } yield (graphics, output)
    resources.use { (graphics, output) =>
      val target = new Target(output, Size(w.toFloat, h.toFloat), () => (), () => ())
      target.draw(graphics, size)(paint) *> IO.blocking {
        Zone {
          val map = checked("SkPixmap", sk_pixmap_new())
          try {
            require(sk_surface_peek_pixels(output, map), "cannot read pixels")
            val out = checked("SkFILEWStream", sk_filewstream_new(toCString(path)))
            try {
              val opts = stackalloc[PngOptions]()
              opts._1 = 0xf8
              opts._2 = 6
              opts._3 = null
              opts._4 = null
              opts._5 = null
              require(
                sk_filewstream_is_valid(out) && sk_pngencoder_encode(out, map, opts),
                s"cannot write $path",
              )
            } finally sk_filewstream_destroy(out)
          } finally sk_pixmap_destructor(map)
        }
      }
    }
  }
}
