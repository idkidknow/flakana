package imgv

import imgv.bindings.Gles.*
import scala.scalanative.unsafe.*

final class Renderer(present: () => Unit) {
  import Renderer.*

  private val program = link()
  private val tone = glGetUniformLocation(program, c"tone")
  private val overlay = glGetUniformLocation(program, c"overlay")
  private val vertices = new Array[Float](16)
  private val limit = {
    val n = stackalloc[Int]()
    glGetIntegerv(0x0d33, n) // GL_MAX_TEXTURE_SIZE
    (!n).max(1)
  }
  private val ui = texture(smooth = false)
  private var cached = Option.empty[Frame]
  private var tiles = Vector.empty[Tile]
  private var ratio = 1.0
  private var width = 1
  private var height = 1

  glEnable(0x0be2) // GL_BLEND
  glBlendFunc(1, 0x0303) // premultiplied alpha
  glEnable(0x0c11) // GL_SCISSOR_TEST
  glEnableVertexAttribArray(0)

  private def scissor(b: Box): Unit = {
    def px(n: Double) = (n * ratio).round.toInt
    glScissor(
      px(b.x),
      height - px(b.bottom),
      px(b.right) - px(b.x),
      px(b.bottom) - px(b.y),
    )
  }

  private def fill(box: Box, rgb: Int): Unit = {
    scissor(box)
    glClearColor(
      (rgb >> 16) / 255f,
      ((rgb >> 8) & 255) / 255f,
      (rgb & 255) / 255f,
      1f,
    )
    glClear(0x4000)
  }

  private def quad(
      area: Box,
      source: Box,
      turns: Int,
      mirror: Boolean,
  ): Unit = {
    def vertex(i: Int, u: Double, v: Double): Unit = {
      val x = source.x + u * source.w
      val y = source.y + v * source.h
      val (s, t) = turns match {
        case 1 => (1 - y, x)
        case 2 => (1 - x, 1 - y)
        case 3 => (y, 1 - x)
        case _ => (x, y)
      }
      val px = area.x + (if (mirror) 1 - s else s) * area.w
      val py = area.y + t * area.h
      vertices(i) = (px * ratio * 2 / width - 1).toFloat
      vertices(i + 1) = (1 - py * ratio * 2 / height).toFloat
      vertices(i + 2) = u.toFloat
      vertices(i + 3) = v.toFloat
    }
    vertex(0, 0, 0)
    vertex(4, 1, 0)
    vertex(8, 0, 1)
    vertex(12, 1, 1)
    glVertexAttribPointer(0, 4, 0x1406, false, 0, vertices.at(0))
    glDrawArrays(5, 0, 4) // GL_TRIANGLE_STRIP
  }

  private def upload(frame: Frame, w: Int, h: Int): Unit = {
    val cols = (w - 1) / limit + 1
    val rows = (h - 1) / limit + 1
    val ids = tiles.map(_.id).toArray
    if (ids.nonEmpty) glDeleteTextures(ids.length, ids.at(0))
    tiles = Vector.tabulate(rows * cols) { i =>
      val x = i % cols * limit
      val y = i / cols * limit
      val tw = limit.min(w - x)
      val th = limit.min(h - y)
      val id = texture()
      if (tw == w) pixels(w, th, frame.rgba.at(y * w * 4))
      else {
        val bytes = new Array[Byte](tw * th * 4)
        var row = 0
        while (row < th) {
          System.arraycopy(
            frame.rgba,
            ((row + y) * w + x) * 4,
            bytes,
            row * tw * 4,
            tw * 4,
          )
          row += 1
        }
        pixels(tw, th, bytes.at(0))
      }
      Tile(
        id,
        Box(x.toDouble / w, y.toDouble / h, tw.toDouble / w, th.toDouble / h),
      )
    }
    cached = Some(frame)
  }

  def draw(viewer: Viewer, controls: Controls, w: Int, h: Int): Unit = {
    val view = viewer.view
    ratio = view.pixelRatio
    width = w
    height = h
    glViewport(0, 0, w, h)
    if (view.layer) {
      glScissor(0, 0, w, h)
      glClearColor(0, 0, 0, 0)
      glClear(0x4000)
    }
    fill(view.window, viewer.background.rgb)
    val frame = viewer.frame
    if (!cached.exists(_ eq frame))
      upload(frame, viewer.imageWidth, viewer.imageHeight)
    glUniform1i(overlay, 0)
    glUniform2f(tone, viewer.brightness / 100f, 1 + viewer.contrast / 100f)
    tiles.foreach { tile =>
      glBindTexture(Texture, tile.id)
      filter(viewer.smooth)
      quad(view.image, tile.source, view.rotation, view.mirror)
    }
    view.bars.foreach { bar =>
      def inset(b: Box) =
        if (bar.vertical) b.copy(x = b.x + 4, w = 6)
        else b.copy(y = b.y + 4, h = 6)
      fill(inset(bar.track), 0x434752)
      fill(
        inset(bar.thumb),
        if (bar.track.contains(controls.mouse)) 0x86e4d2 else 0xc3c7d1,
      )
    }
    controls.panel.foreach { panel =>
      scissor(view.window)
      glUniform1i(overlay, 1)
      glBindTexture(Texture, ui)
      val area =
        Overlay.paint(panel, controls.mouse, viewer.playback, ratio)(pixels)
      quad(area, Box(0, 0, 1, 1), 0, false)
    }
    val error = glGetError()
    if (error != 0) throw new java.io.IOException(f"GLES error 0x$error%04x")
    present()
  }
}

private object Renderer {
  private case class Tile(id: Int, source: Box)
  private val Texture = 0x0de1
  private val Rgba = 0x1908

  def filter(smooth: Boolean): Unit = {
    val mode = if (smooth) 0x2601 else 0x2600
    glTexParameteri(Texture, 0x2801, mode)
    glTexParameteri(Texture, 0x2800, mode)
  }

  def texture(smooth: Boolean = true): Int = {
    val id = stackalloc[Int]()
    glGenTextures(1, id)
    glBindTexture(Texture, !id)
    glTexParameteri(Texture, 0x2802, 0x812f) // GL_CLAMP_TO_EDGE
    glTexParameteri(Texture, 0x2803, 0x812f)
    filter(smooth)
    !id
  }

  def pixels(w: Int, h: Int, data: Ptr[Byte]): Unit =
    glTexImage2D(Texture, 0, Rgba, w, h, 0, Rgba, 0x1401, data)

  private val vertex =
    """attribute vec4 vertex;
      |varying mediump vec2 uv;
      |void main() {
      |  gl_Position = vec4(vertex.xy, 0.0, 1.0);
      |  uv = vertex.zw;
      |}""".stripMargin
  private val fragment =
    """precision mediump float;
      |varying mediump vec2 uv;
      |uniform sampler2D image;
      |uniform vec2 tone;
      |uniform bool overlay;
      |void main() {
      |  vec4 c = texture2D(image, uv);
      |  vec3 rgb = clamp((c.rgb - 0.5) * tone.y + 0.5 + tone.x, 0.0, 1.0);
      |  gl_FragColor = overlay ? c.bgra : vec4(rgb * c.a, c.a);
      |}""".stripMargin

  def link(): Int = Zone {
    val id = glCreateProgram()
    val status = stackalloc[Int]()
    val log = stackalloc[Byte](1024)
    def attach(kind: Int, text: String): Unit = {
      val shader = glCreateShader(kind)
      val code = stackalloc[CString]()
      !code = toCString(text)
      glShaderSource(shader, 1, code, null)
      glCompileShader(shader)
      glGetShaderiv(shader, 0x8b81, status)
      if (!status == 0) {
        glGetShaderInfoLog(shader, 1024, null, log)
        throw new java.io.IOException(fromCString(log))
      }
      glAttachShader(id, shader)
      glDeleteShader(shader)
    }
    attach(0x8b31, vertex)
    attach(0x8b30, fragment)
    glBindAttribLocation(id, 0, c"vertex")
    glLinkProgram(id)
    glGetProgramiv(id, 0x8b82, status)
    if (!status == 0) {
      glGetProgramInfoLog(id, 1024, null, log)
      throw new java.io.IOException(fromCString(log))
    }
    glUseProgram(id)
    id
  }
}
