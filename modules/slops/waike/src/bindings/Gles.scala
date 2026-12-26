package waike.bindings

import scala.scalanative.unsafe.*

private[waike] object GlAttr {
  inline val GL_FRAMEBUFFER = 0x8d40
  inline val GL_SAMPLES = 0x80a9
  inline val GL_STENCIL_BITS = 0x0d57
  inline val GL_RGBA8 = 0x8058
  inline val GL_VERSION = 0x1f02
}

@extern
@link("GLESv2")
private[waike] object Gles {
  def glGetError(): Int = extern
  def glGetString(name: Int): CString = extern
  def glGetIntegerv(name: Int, out: Ptr[Int]): Unit = extern
  def glBindFramebuffer(target: Int, framebuffer: Int): Unit = extern
  def glViewport(x: Int, y: Int, w: Int, h: Int): Unit = extern
}
