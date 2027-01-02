package waike.shell.preferences

import waike.config.{Fields, Limits, Side, ToastPosition}
import waike.graphics.*
import waike.shell.{Banner, Icons, Message}
import waike.shell.preferences.Edit.*
import waike.ui.{Insets, Scene, View}
import waike.ui.View.*

private[preferences] final class NotificationPage(form: Form) {
  import form.*
  private val options = prefs.settings.services
  private val target = state.notificationTarget
  private val spacing = if (short) 9f else 12f

  // Render the same card as the overlay, without putting it in the interactive toast scene.
  private def illustration(h: Float): View[Nothing] = {
    val scene = new Scene[Message](metrics, false)
    val sample = Banner.sample(state, target, editor.previewAt)
    val position = options.toastPosition
    val bar = state.bar(target)
    val left = position match {
      case ToastPosition.Auto => bar.side == Side.Right
      case ToastPosition.TopLeft | ToastPosition.BottomLeft => true
      case _ => false
    }
    val bottom = position == ToastPosition.BottomLeft || position == ToastPosition.BottomRight
    val background = state.wallpaper(target)
    val w = 376f
    var at = 0L
    var cardHeight = 0f
    scene.update(Banner.toast(sample, state, metrics, w, at)) { preferred =>
      cardHeight = preferred.h
      Size(w, cardHeight)
    }
    paint(0, h) { (c, r, _) =>
      at = if (editor.previewAt == 0L) sample.duration / 4 else System.nanoTime()
      val scale = .82f.min(r.w * .84f / w).min((r.h - 6) / cardHeight)
      val x = if (left) r.x + 4 else r.right - w * scale - 4
      val y = if (bottom) r.bottom - cardHeight * scale - 3 else r.y + 3
      c.saved {
        c.roundClip(r, widgets.radius)
        preview.photo(c, r, background, bar.side)
        c.rect(r.inset(.5f), p.line, widgets.radius, 1)
        c.translate(x, y)
        c.scale(scale, scale)
        scene.paint(c)
      }
    }.height(h).keyed("notification-illustration")
  }

  private def previewCard: View[Edit] = {
    val replay = symbol(
      "notification-replay",
      Icons.reset,
      ReplayNotification,
      words("Replay countdown", "重播倒计时"),
      32,
      p.accent,
      p.base.opacity(.55f),
    ).enabled(options.toastCountdown)
    val title = words("Preview on screen", "在屏幕上预览")
    val full = !state.canPreviewNotification
    val caption =
      if (full) words("No space", "暂无空位") else if (narrow) words("Preview", "预览") else title
    val play = widgets
      .button("notification-preview", PreviewNotification, p.accent, 11)(
        row(6)(icon(Icons.play, 15, p.ink), label(caption, Font(13, 650), p.ink)).pad(12, 0)
      )
      .height(34)
      .wrapWidth
      .enabled(!full)
      .tip(title + " · " + target, words("Silent preview, no history", "试发不响铃，不进入通知中心"))
    val controls =
      row(9)(replay, label(target, body, p.muted, keepEnd = true).grow().tip(target), play)
        .height(50)
        .pad(10, 0)
    val h = (width * .36f).min(if (short) 112 else 154).max(90)
    column()(illustration(h), controls).surface(p.surface, widgets.radius)
  }

  private def general: View[Edit] = {
    val controls = column(spacing)(
      group(
        outputSelector("notify", Fields.notificationOutput),
        choices(Fields.toastPosition, ToastPosition.values.toVector),
      ),
      buttonGroup(
        toggle(Fields.toastEnabled),
        toggle(Fields.notificationSound),
        toggle(Fields.toastBody),
        toggle(Fields.toastCountdown),
        number(Fields.toastSeconds, Limits.toastSeconds),
        number(Fields.toastLimit, Limits.toastLimit),
      ),
      group(number(Fields.historyLimit, Limits.historyLimit)),
    )
    if (height < 446) scroll(column(spacing)(previewCard, controls))
    else column(spacing)(stack(previewCard).pad(Insets(0, 0, 9, 0)), scroll(controls)).grow()
  }

  def view: View[Edit] = {
    val tabs = tabBar(
      "notice-tab-",
      editor.noticeTab,
      Vector(
        (NoticeTab.General, Icons.bell, words("Notifications", "通知")),
        (
          NoticeTab.Rules,
          Icons.list,
          if (tiny) words("Rules", "规则") else title(Fields.notificationRules),
        ),
      ),
      Fields.notifications,
      words("Off clears history", "关闭会清空历史"),
    )(ShowNoticeTab.apply)
    val body = if (editor.showingRules) new RuleList(form).view else general
    column(spacing)(tabs, body.keyed("notice-" + editor.noticeTab)).grow()
  }
}
