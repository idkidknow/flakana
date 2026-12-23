package imgv

import cats.effect.{IO, Resource}
import scala.scalanative.unsafe.*
import imgv.bindings.Egl.*

final class Context private (d: Handle, cfg: Handle, ctx: Handle) {
  import Context.*
  private var current: Handle = null
  private lazy val renderer =
    new Renderer(() => check(eglSwapBuffers(d, current) != 0, "eglSwapBuffers"))

  private def select(surface: Handle): IO[Unit] = IO {
    val context = if (surface == null) null else ctx
    check(eglMakeCurrent(d, surface, surface, context) != 0, "eglMakeCurrent")
    current = surface
  }

  /** Only the innermost active binding may use the shared renderer. */
  def bind(window: Long): Resource[IO, Renderer] = for {
    surface <- own("eglCreatePlatformWindowSurface") {
      eglCreatePlatformWindowSurface(d, cfg, window.toPtr[Byte], null)
    }(eglDestroySurface(d, _))
    _ <- Resource.make(IO(current).flatTap(_ => select(surface)))(select)
    result <- Resource.eval(IO(renderer))
  } yield result
}

object Context {
  private val End = 0x3038
  private val Wayland = 0x31d8
  private val OpenGLES = 0x30a0

  private def check(ok: Boolean, op: String): Unit =
    if (!ok)
      throw new java.io.IOException(f"$op failed (EGL 0x${eglGetError()}%04x)")

  private def own(op: String)(acquire: => Handle)(release: Handle => Int) =
    Resource.make(IO {
      val handle = acquire
      check(handle != null, op)
      handle
    })(h => IO(release(h)).void)

  private def choose(d: Handle): Handle = {
    check(eglInitialize(d, null, null) != 0, "eglInitialize")
    check(eglBindAPI(OpenGLES) != 0, "eglBindAPI")
    // EGL_WINDOW_BIT, EGL_OPENGL_ES2_BIT and an RGBA8 buffer.
    val attrs = Array(
      0x3033,
      4,
      0x3040,
      4,
      0x3024,
      8,
      0x3023,
      8,
      0x3022,
      8,
      0x3021,
      8,
      End,
    )
    val config = stackalloc[Handle]()
    val n = stackalloc[Int]()
    check(
      eglChooseConfig(d, attrs.at(0), config, 1, n) != 0 && !n > 0,
      "eglChooseConfig",
    )
    !config
  }

  def open(display: Long): Resource[IO, Context] = for {
    _ <- Resource.onFinalize(IO(eglReleaseThread()).void)
    d <- own("eglGetPlatformDisplay")(
      eglGetPlatformDisplay(Wayland, display.toPtr[Byte], null)
    )(eglTerminate)
    cfg <- Resource.eval(IO(choose(d)))
    ctx <- own("eglCreateContext") {
      val attrs = Array(0x3098, 2, End)
      eglCreateContext(d, cfg, null, attrs.at(0))
    }(eglDestroyContext(d, _))
  } yield new Context(d, cfg, ctx)
}
