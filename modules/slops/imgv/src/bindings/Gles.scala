package imgv.bindings

import scala.scalanative.unsafe.*

@extern
@link("GLESv2")
private[imgv] object Gles {
  def glGetError(): Int = extern
  def glGetIntegerv(name: Int, out: Ptr[Int]): Unit = extern
  def glCreateShader(kind: Int): Int = extern
  def glShaderSource(
      id: Int,
      n: Int,
      text: Ptr[CString],
      lengths: Ptr[Int],
  ): Unit = extern
  @blocking def glCompileShader(id: Int): Unit = extern
  def glGetShaderiv(id: Int, what: Int, out: Ptr[Int]): Unit = extern
  def glGetShaderInfoLog(
      id: Int,
      size: Int,
      length: Ptr[Int],
      msg: CString,
  ): Unit = extern
  def glDeleteShader(id: Int): Unit = extern
  def glCreateProgram(): Int = extern
  def glAttachShader(program: Int, id: Int): Unit = extern
  def glBindAttribLocation(program: Int, index: Int, name: CString): Unit =
    extern
  @blocking def glLinkProgram(program: Int): Unit = extern
  def glGetProgramiv(id: Int, what: Int, out: Ptr[Int]): Unit = extern
  def glGetProgramInfoLog(
      id: Int,
      size: Int,
      length: Ptr[Int],
      msg: CString,
  ): Unit = extern
  def glUseProgram(id: Int): Unit = extern
  def glGetUniformLocation(id: Int, name: CString): Int = extern
  def glUniform2f(id: Int, x: Float, y: Float): Unit = extern
  def glUniform1i(id: Int, x: Int): Unit = extern
  def glGenTextures(n: Int, ids: Ptr[Int]): Unit = extern
  def glDeleteTextures(n: Int, ids: Ptr[Int]): Unit = extern
  def glBindTexture(target: Int, id: Int): Unit = extern
  def glTexParameteri(target: Int, key: Int, value: Int): Unit = extern
  def glTexImage2D(
      target: Int,
      level: Int,
      internalFormat: Int,
      width: Int,
      height: Int,
      border: Int,
      format: Int,
      kind: Int,
      data: Ptr[Byte],
  ): Unit = extern
  def glDisable(cap: Int): Unit = extern
  def glEnable(cap: Int): Unit = extern
  def glBlendFunc(src: Int, dst: Int): Unit = extern
  def glEnableVertexAttribArray(index: Int): Unit = extern
  def glVertexAttribPointer(
      index: Int,
      size: Int,
      kind: Int,
      normalized: Boolean,
      stride: Int,
      data: Ptr[Float],
  ): Unit = extern
  def glDrawArrays(mode: Int, first: Int, count: Int): Unit = extern
  def glViewport(x: Int, y: Int, width: Int, height: Int): Unit = extern
  def glScissor(x: Int, y: Int, width: Int, height: Int): Unit = extern
  def glClearColor(r: Float, g: Float, b: Float, a: Float): Unit = extern
  def glClear(mask: Int): Unit = extern
}
