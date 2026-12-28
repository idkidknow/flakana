package waike.shell

import waike.config.{Background, Settings, Side}
import waike.desktop.LocalClock
import waike.graphics.*

/** Only the public state crosses into the renderer. No credentials, notifications or app surfaces.
 */
private[waike] final case class LockScreen(
    digits: Int = 0,
    prompt: String = "",
    busy: Boolean = false,
    denied: Boolean = false,
    caps: Boolean = false,
) {
  def draw(c: Canvas, size: Size, settings: Settings, clock: LocalClock): Unit = {
    val words = new Labels(settings.language)
    val p = settings.theme.colors
    val scene = settings.bar.wallpaper match {
      case Background.Dunes => Background.Dunes
      case _ => Background.Landscape
    }
    c.clear(p.base)
    Wallpaper.paint(c, size, scene, p, Side.Left)
    c.rect(size.bounds, Color.Black.opacity(.40f))
    val scale = (size.w / 380).min(size.h / 380).min(1.25f)
    c.translate(size.w / 2, size.h / 2)
    c.scale(scale, scale)
    def line(s: String, y: Float, font: Font, color: Color) =
      c.text(s, Rect(-165, y - 18, 330, 36), font, color, Align.Center)
    c.icon(Icons.lock, Rect(-13, -153, 26, 26), Color.White)
    line(clock.clock, -75, Font(72, 550), Color.White)
    line(words.date(clock), -17, Font(16, 500), Color.White)
    val box = Rect(-165, 35, 330, 54)
    val tint = if (denied) p.danger else p.accent
    c.rect(box, p.base, 27)
    c.rect(box.inset(1), tint, 26, 1.5f)
    c.circle(137, box.cy, 19, tint)
    c.icon(Icons.enter, Rect(127, box.cy - 10, 20, 20), tint.foreground)
    if (digits > 0) {
      val visible = digits.min(20)
      for (i <- 0 until visible) c.circle(-19 + (i - (visible - 1) / 2f) * 11, box.cy, 3, p.text)
    } else {
      val text =
        if (busy) words("Checking…", "验证中…")
        else if (prompt.isEmpty) words("Password", "密码")
        else prompt
      c.text(text, Rect(-141, 36, 249, 52), Font(16), p.text)
    }
    val status =
      if (denied) words("Authentication failed · Try again", "认证失败，请重试")
      else if (caps) words("Caps Lock is on", "大写锁定已开启")
      else words("Enter to unlock  ·  Esc to clear", "回车解锁  ·  Esc 清空")
    line(status, 110, Font(14, 500), Color.White)
  }
}
