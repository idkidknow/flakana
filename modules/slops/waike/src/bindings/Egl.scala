package waike.bindings

import scala.scalanative.unsafe.*

/** EGL 1.5 tokens. Kept outside the extern object so these are constants, never mistakenly resolved
 *  as exported data symbols.
 */
private[waike] object EglAttr {
  inline val EGL_NONE = 0x3038
  inline val EGL_PLATFORM_WAYLAND_KHR = 0x31d8
  inline val EGL_OPENGL_ES_API = 0x30a0
  inline val EGL_SURFACE_TYPE = 0x3033
  inline val EGL_WINDOW_BIT = 4
  inline val EGL_RENDERABLE_TYPE = 0x3040
  inline val EGL_OPENGL_ES3_BIT = 0x40
  inline val EGL_RED_SIZE = 0x3024
  inline val EGL_GREEN_SIZE = 0x3023
  inline val EGL_BLUE_SIZE = 0x3022
  inline val EGL_ALPHA_SIZE = 0x3021
  inline val EGL_STENCIL_SIZE = 0x3026
  inline val EGL_CONTEXT_CLIENT_VERSION = 0x3098
}

@extern
@link("EGL")
private[waike] object Egl {
  type Display = Ptr[Byte]
  type Context = Ptr[Byte]
  type Surface = Ptr[Byte]
  type Config = Ptr[Byte]

  def eglGetProcAddress(name: CString): Ptr[Byte] = extern
  def eglGetError(): Int = extern
  @blocking def eglGetPlatformDisplay(
      platform: Int,
      nativeDisplay: Ptr[Byte],
      attrs: Ptr[Long],
  ): Display = extern
  @blocking def eglInitialize(
      dpy: Display,
      major: Ptr[Int],
      minor: Ptr[Int],
  ): Int = extern
  def eglBindAPI(api: Int): Int = extern
  def eglChooseConfig(
      dpy: Display,
      attributes: Ptr[Int],
      configs: Ptr[Config],
      size: Int,
      count: Ptr[Int],
  ): Int = extern
  @blocking def eglCreateContext(
      dpy: Display,
      config: Config,
      share: Context,
      attributes: Ptr[Int],
  ): Context = extern
  @blocking def eglCreatePlatformWindowSurface(
      dpy: Display,
      config: Config,
      window: Ptr[Byte],
      attributes: Ptr[Long],
  ): Surface = extern
  @blocking def eglMakeCurrent(
      dpy: Display,
      draw: Surface,
      read: Surface,
      ctx: Context,
  ): Int = extern
  def eglSwapInterval(dpy: Display, interval: Int): Int = extern
  @blocking def eglSwapBuffers(dpy: Display, surface: Surface): Int = extern
  @blocking def eglDestroySurface(dpy: Display, surface: Surface): Int = extern
  @blocking def eglDestroyContext(dpy: Display, context: Context): Int = extern
  @blocking def eglTerminate(dpy: Display): Int = extern
  @blocking def eglReleaseThread(): Int = extern
}
