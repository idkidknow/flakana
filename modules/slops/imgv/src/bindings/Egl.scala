package imgv.bindings

import scala.scalanative.unsafe.*

@extern
@link("EGL")
private[imgv] object Egl {
  type Handle = Ptr[Byte]
  def eglGetError(): Int = extern
  @blocking def eglGetPlatformDisplay(
      platform: Int,
      display: Handle,
      attrs: Ptr[Long],
  ): Handle = extern
  @blocking def eglInitialize(
      d: Handle,
      major: Ptr[Int],
      minor: Ptr[Int],
  ): Int = extern
  def eglBindAPI(api: Int): Int = extern
  def eglChooseConfig(
      d: Handle,
      attrs: Ptr[Int],
      configs: Ptr[Handle],
      size: Int,
      n: Ptr[Int],
  ): Int = extern
  @blocking def eglCreateContext(
      d: Handle,
      config: Handle,
      shared: Handle,
      attrs: Ptr[Int],
  ): Handle = extern
  @blocking def eglCreatePlatformWindowSurface(
      d: Handle,
      config: Handle,
      window: Handle,
      attrs: Ptr[Long],
  ): Handle = extern
  @blocking def eglMakeCurrent(
      d: Handle,
      draw: Handle,
      read: Handle,
      context: Handle,
  ): Int = extern
  @blocking def eglSwapBuffers(d: Handle, surface: Handle): Int = extern
  @blocking def eglDestroySurface(d: Handle, surface: Handle): Int = extern
  @blocking def eglDestroyContext(d: Handle, context: Handle): Int = extern
  @blocking def eglTerminate(d: Handle): Int = extern
  def eglReleaseThread(): Int = extern
}
