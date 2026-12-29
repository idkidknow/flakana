package waike.shell

import waike.config.{Fields, Theme}
import waike.desktop.bus.Notice
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*

private[shell] final class Appearance[K](motion: => Boolean) {
  private val reveal = new Spring()
  private var current = Option.empty[K]
  private var until = 0L
  private val fall = 166000000L
  private var retiring = false
  private var short = false
  private def exitAt = if (short || until == Long.MaxValue) until else until - fall

  def update(entry: Option[(K, Long)], now: Long): Unit = {
    val key = entry.map(_._1)
    val changed = key != current
    current = key
    until = entry.fold(0L)(_._2)
    retiring = false
    if (changed || short) short = until != Long.MaxValue && until - now < fall + 100000000L
    if (key.isEmpty || now >= until) reveal.snap(0)
    else if (!motion || short) reveal.snap(1)
    else if (changed || (reveal.target == 0 && now < exitAt)) {
      if (changed) reveal.snap(0)
      reveal.to(1, now, Spring.Feedback)
    }
  }

  def retire(now: Long): Unit = {
    retiring = true
    reveal.to(0, now, Spring.Exit, motion)
  }

  def deadline(now: Long): Long =
    if (motion && !retiring && now < exitAt && reveal.target != 0) exitAt else Long.MaxValue

  def needsFrame(now: Long): Boolean = current.nonEmpty && motion &&
    (reveal.moving || (!retiring && reveal.target != 0 && now >= exitAt))

  def opacity(now: Long): Float = {
    if (current.isEmpty || now >= until || (retiring && !motion)) reveal.snap(0)
    else if (!motion) reveal.snap(1)
    else if (!retiring && now >= exitAt && reveal.target != 0)
      reveal.to(0, exitAt, Spring.Exit)
    reveal.advance(now)
  }

  def paint[A](c: Canvas, size: Size, scene: Scene[A], now: Long, travel: Float): Unit = {
    val amount = opacity(now)
    scene.advance(now)
    c.saved {
      c.translate(0, travel * (1 - amount))
      c.opacity(size.bounds, amount)(scene.paint(c))
    }
  }
}

private[shell] object Banner {
  def indicator(data: Indicator, theme: Theme, percentage: Boolean): View[Nothing] = {
    val p = theme.colors
    val (path, tint) = data.gauge match {
      case Gauge.Speaker => (if (data.muted) Icons.mute else Icons.speaker, p.accent)
      case Gauge.Microphone => (if (data.muted) Icons.micOff else Icons.mic, p.secondary)
      case Gauge.Light => (Icons.sun, p.warm)
    }
    val color = if (data.muted) p.muted else tint
    val glyph = stack(icon(path, 18, if (data.muted) p.warm else tint))
      .size(34, 34)
      .surface(p.surface, 17)
    val meter = new Widgets(p).meter(data.level / 100f, color, 6).grow()
    val caption = Option.when(percentage)(
      label(s"${data.level}%", Font(13, 650), color, Align.End).width(41)
    )
    val card = row(12)((Vector(glyph, meter) ++ caption)*)
      .pad(Insets(12, 0, 19, 0))
      .surface(p.base.opacity(theme.opacity), 29, p.line)
    stack(card)
      .pad(12)
      .behind { (c, r, _) =>
        c.shadow(6)(c.rect(r.inset(12).offset(0, 2), Color.Black.opacity(.25f), 29))
      }
      .keyed(data.gauge.toString)
  }

  def iconFor(n: Notice, state: Model, side: Float): View[Nothing] = {
    val p = state.theme.colors
    val tint = if (n.critical) p.warm else p.accent
    val file = Option
      .when(n.appIcon.nonEmpty)(n.appIcon)
      .orElse(state.appIcon(n.desktopEntry.stripSuffix(".desktop")))
      .orElse(state.appIcon(n.app))
    paint(side, side) { (c, r, _) =>
      if (!file.exists(path => c.image(path, r))) c.icon(Icons.bell, r, tint)
    }.size(side, side)
  }

  def hasImage(n: Notice): Boolean = n.image.isDefined || n.imagePath.nonEmpty
  def picture(n: Notice, thumbnail: Boolean): View[Nothing] =
    paint(0, 0) { (c, r, _) =>
      c.saved {
        c.roundClip(r, if (thumbnail) 13 else 10)
        n.image match {
          case Some(b) => c.bitmap(b, r, cover = thumbnail)
          case None => c.image(n.imagePath, r, cover = thumbnail)
        }
      }
    }

  def menu(n: Notice, state: Model, background: Color): View[Message] = {
    val p = state.theme.colors
    val widgets = new Widgets(p)
    val words = state.labels
    val muted = state.settings.services.muted(n.source)
    def action(key: String, path: String, title: String, msg: Message) =
      widgets
        .button(key + n.id, msg, background, 10)(
          row(6)(icon(path, 15, p.accent), label(title, Font(13, 600), p.text)).wrapWidth
        )
        .grow()
        .tip(title + " · " + n.sourceLabel)
    val mute = action(
      "mute-app-",
      if (muted) Icons.speaker else Icons.mute,
      if (muted) words("Unmute", "取消静音") else words("Mute app", "静音应用"),
      Message.MuteApp(n.id),
    )
      .enabled(!Fields.mutedApps.locked(state.preferences) && n.configurable)
    val rules =
      action("notice-rule-", Icons.sliders, words("App rules", "应用规则"), Message.NoticeRule(n.id))
    row(7)(mute, rules).height(34).keyed("notice-menu-" + n.id)
  }

  def actions(
      n: Notice,
      state: Model,
      metrics: Metrics,
      width: Float,
      background: Color,
  ): Option[View[Message]] = {
    val p = state.theme.colors
    val widgets = new Widgets(p)
    val tint = if (n.critical) p.warm else p.accent
    val font = Font(13, 600)
    val choices = n.actions.distinctBy(_._1).map { (key, caption) =>
      val title =
        if (caption.nonEmpty) caption else if (key == "default") state.labels("Open", "打开") else key
      (key, title)
    }
    val rows = choices.foldLeft(Vector.empty[Vector[(String, String)]]) { (acc, item) =>
      val last = acc.lastOption.getOrElse(Vector.empty)
      if (
        last.size == 1 && (last :+ item)
          .forall((_, s) => metrics.width(s, font) + 20 < (width - 7) / 2)
      )
        acc.init :+ (last :+ item)
      else acc :+ Vector(item)
    }
    Option.when(rows.nonEmpty) {
      column(6)(rows.map { items =>
        val buttons = items.map { (key, name) =>
          val primary = key == "default"
          widgets
            .button(
              "action-" + key,
              Message.Invoke(n.id, key),
              if (primary) tint.opacity(.17f) else background,
              11,
            )(
              label(name, font, tint, Align.Center).pad(8, 0)
            )
            .grow()
            .tip(name)
        }
        row(7)(buttons*).height(34)
      }*)
    }
  }

  def toast(
      data: Toast,
      state: Model,
      metrics: Metrics,
      width: Float,
      now: => Long,
      queued: Int = 0,
  ): View[Message] = {
    val theme = state.theme
    val p = theme.colors
    val widgets = new Widgets(p)
    val options = state.settings.services
    val words = state.labels
    val notice =
      data.notice.flatMap(id => state.inbox.entries.find(_.notice.id == id).map(_.notice))
    val menu = notice.filter(_ => data.menu).map(n => Banner.menu(n, state, p.surface))
    val message =
      if (menu.isDefined) Message.NoticeMenu(data.id)
      else data.notice.fold[Message](Message.Dismiss(0))(id => Message.Invoke(id, "default"))
    val tint = if (notice.exists(_.critical)) p.warm else p.accent
    val glyph = notice.fold(View.icon(Icons.mark, 20, p.accent, 0))(n => iconFor(n, state, 20))
    val showBody = (options.toastBody && data.preview) || notice.isEmpty
    val photo = notice.filter(n => showBody && hasImage(n))
    val avatar = photo
      .filterNot(_ => data.expanded)
      .fold(stack(glyph).surface(tint.opacity(.11f), 14).size(42, 42)) { n =>
        stack(
          picture(n, true).size(42, 42),
          stack(iconFor(n, state, 13))
            .surface(p.base, 10)
            .size(20, 20)
            .at(27, 27),
        ).size(42, 42)
      }
    val bodyFont = Font(13)
    val short = if (showBody) metrics.wrap(data.body, bodyFont, width - 148, 2) else Vector.empty
    val titleWidth = width - 146 - (if (queued > 0) 40 else 0)
    val longTitle = metrics.width(data.title, Font(15, 650)) > titleWidth
    val more =
      notice.nonEmpty && (photo.nonEmpty || data.expanded || longTitle || short.lastOption.exists(
        _.endsWith("…")
      ))
    val summary =
      if (menu.isDefined) notice.toVector.map(_.sourceLabel)
      else if (data.expanded) Vector.empty
      else short
    val caption = label(data.title, Font(15, 650), p.text).grow()
    val moreWaiting = Option.when(queued > 0) {
      widgets
        .button("queued", Message.Show(Panel.Notifications), p.secondary.opacity(.14f), 8)(
          label("+" + queued, Font(11, 650), p.secondary, Align.Center)
        )
        .size(34, 20)
        .tip(words.notifications)
    }
    val title = row(6)((Vector(caption) ++ moreWaiting)*).height(21)
    val body = summary.map(s => label(s, bodyFont, p.muted).height(17))
    val progress =
      notice
        .flatMap(_.progress)
        .map(amount =>
          row(8)(
            widgets.meter(amount / 100f, p.secondary, 4).height(8).grow(),
            label(s"$amount%", Font(11, 600), p.secondary, Align.End).width(36),
          ).height(14)
        )
    val lines = (title +: body) ++ progress
    val text = column(2)(lines*).wrapHeight.grow()
    val close = widgets.iconButton(
      "dismiss",
      Icons.close,
      if (menu.isDefined) Message.NoticeMenu(data.id) else Message.Dismiss(data.id),
      if (menu.isDefined) words.close else words.dismiss,
      p.muted,
      p.surface,
      28,
      14,
    )
    val expand = Option.when(more && menu.isEmpty)(
      widgets.iconButton(
        "expand",
        if (data.expanded) Icons.up else Icons.down,
        Message.ExpandToast(data.notice.get),
        if (data.expanded) words("Collapse", "收起") else words("Expand", "展开"),
        p.muted,
        Color.Transparent,
        26,
        16,
      )
    )
    val controls = column(1)((Vector(close) ++ expand)*).width(28).wrapHeight
    val header = row(11)(avatar, text, controls).height(
      (if (progress.isDefined) 62f else 52f) + (summary.size - 1).max(0) * 19
    )
    val details = Option.when(data.expanded) {
      val description =
        Vector(Option.when(longTitle)(data.title), Option.when(showBody)(data.body)).flatten
          .mkString("\n")
      val lines = metrics.wrap(description, bodyFont, width - 57, 1280)
      column(2)(lines.map(s => label(s, bodyFont, p.text).height(18))*)
    }
    val buttons = notice.flatMap(n => actions(n, state, metrics, width - 50, p.surface))
    val extra = details.toVector ++ photo
      .filter(_ => data.expanded)
      .map(n => picture(n, false).height(164)) ++ buttons
    val content =
      if (menu.isDefined) column(8)(header.grow(), menu.get)
      else if (extra.isEmpty) header.grow()
      else column(8)(header, column(8)(extra*).scroll("toast-details").grow())
    val track = paint(0, 3) { (c, r, _) =>
      c.rect(r, p.muted.opacity(.15f), 1.5f)
      c.rect(
        r.copy(w = r.w * data.remaining(now)),
        if (progress.nonEmpty) p.muted.opacity(.65f) else tint,
        1.5f,
      )
    }.height(3)
    val countdown = Option.when(options.toastCountdown && notice.nonEmpty && !data.sticky)(track)
    val bodyView = column(8)((Vector(content.grow()) ++ countdown)*).pad(Insets(15, 9, 15, 11))
    val card =
      widgets.button("toast", message, p.base.opacity(theme.opacity), theme.radius.toFloat)(
        bodyView
      )
    val interactive = notice.fold(card)(n => card.onSecondary(Message.NoticeMenu(n.id)))
    stack(interactive)
      .pad(10)
      .behind { (c, r, _) =>
        c.shadow(6) {
          c.rect(r.inset(10).offset(0, 3), Color.Black.opacity(.28f), theme.radius.toFloat)
        }
      }
      .keyed(data.key)
  }
}
