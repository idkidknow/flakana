package waike.shell.panels

import waike.shell.*
import waike.shell.Message.*
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*
import waike.desktop.{Track, Transport}

private final class MediaPanel(ctx: PanelView) {
  import ctx.*

  private def cover(t: Track, size: Float): View[Message] =
    paint(size, size) { (c, r, s) =>
      art(c, r, t)
      if (s.focusVisible) c.rect(r.inset(-3), palette.accent, 14, 1.5f)
    }.size(size, size)
      .keyed("cover")
      .onClick(Toggle(Panel.Media))
      .tip(words("Now playing", "正在播放"))

  def homeTrack(t: Track, height: Float, narrow: Boolean): View[Message] = {
    val buttons = playback(t, small = true)
    val face = cover(t, if (narrow) 40 else height - (if (height < 68) 16 else 22))
    val lines = Vector(label(t.title, strong, palette.text)) ++
      Option.when(t.artist.nonEmpty)(label(t.artist, small, palette.muted))
    val text = column(2)(lines*).wrapHeight.grow()
    val content =
      if (narrow) column(4)(row(9)(face, text).height(40), buttons).pad(10, 8)
      else
        row(if (height < 68) 7 else 10)(face, text, buttons.width(100))
          .pad(if (height < 68) 8 else 11, 0)
    card(content).height(height).keyed("hub-media")
  }

  def controlsTrack(t: Track, narrow: Boolean): View[Message] = {
    val face = cover(t, 38)
    val title = label(t.title, body, palette.text)
    val buttons = playback(t, small = true)
    if (narrow) column(4)(row(9)(face, title.grow()).height(38), buttons)
    else {
      val lines =
        Vector(title) ++ Option.when(t.artist.nonEmpty)(label(t.artist, small, palette.muted))
      row(10)(face, column(1)(lines*).wrapHeight.grow(), buttons.width(100))
    }
  }

  private def art(c: Canvas, r: Rect, track: Track): Unit = c.saved {
    c.roundClip(r, r.w * .17f)
    if (!track.art.exists(file => c.image(file, r, cover = true))) {
      c.gradient(
        Point(r.x, r.y),
        Point(r.right, r.bottom),
        palette.accent,
        palette.secondary,
        palette.warm,
      ) {
        c.rect(r, Color.White)
      }
      c.circle(r.cx, r.cy, r.w * .4f, palette.base)
      for (i <- 1 to 5)
        c.circle(r.cx, r.cy, r.w * (.17f + i * .04f), palette.muted.opacity(.18f), 1)
      c.circle(r.cx, r.cy, r.w * .16f, palette.secondary)
      c.circle(r.cx, r.cy, r.w * .04f, palette.base)
    }
  }

  private def playback(t: Track, small: Boolean): View[Message] = {
    val side = if (small) 30f else 44f
    val glyph = if (small) 16f else 20f
    row(if (small) 5 else 16)(
      space,
      widgets
        .iconButton(
          "previous",
          Icons.previous,
          Playback(Transport.Previous),
          words("Previous", "上一首"),
          palette.text,
          Color.Transparent,
          side,
          glyph,
        )
        .enabled(t.canGoBack),
      widgets
        .button("play", Playback(Transport.PlayPause), palette.accent, side / 2)(
          icon(if (t.playing) Icons.pause else Icons.play, glyph, palette.ink, 0)
        )
        .size(side, side)
        .enabled(t.canToggle),
      widgets
        .iconButton(
          "next",
          Icons.next,
          Playback(Transport.Next),
          words("Next", "下一首"),
          palette.text,
          Color.Transparent,
          side,
          glyph,
        )
        .enabled(t.canGoNext),
      space,
    ).height(side)
  }

  def media: View[Message] = info.track match {
    case None =>
      column()(
        heading(words("Media", "媒体"), Icons.music),
        empty(Icons.music, words("Nothing playing", "暂无播放内容")),
      )
    case Some(t) =>
      val timeline = Option.when(t.seconds > 0) {
        val amount = state.playhead.toFloat / t.seconds
        val progress =
          if (t.seekable)
            widgets.slider(
              "seek-" + t.id,
              amount,
              palette.secondary,
              step = 5f / t.seconds,
              continuous = false,
            )(v => Playback(Transport.Seek(v)))
          else widgets.meter(amount, palette.secondary)
        val font = Font(12, 500, mono = true)
        row(5)(
          label(Track.time(state.playhead), font, palette.muted),
          progress.grow(),
          label(Track.time(t.seconds), font, palette.muted, Align.End),
        ).height(30)
      }
      val change = Option.when(t.playerCount > 1)(
        widgets
          .iconButton(
            "cycle-player",
            Icons.swap,
            Playback(Transport.CyclePlayer),
            words("Switch player · Right-click for auto", "切换播放器 · 右键自动选择"),
            palette.secondary,
            palette.surface,
            32,
            17,
          )
          .onSecondary(Playback(Transport.AutoPlayer))
      )
      val player =
        if (change.isEmpty) t.player else s"${t.player}  ·  ${t.playerIndex + 1} / ${t.playerCount}"
      val rows = Vector(
        Some(heading(words("Now playing", "正在播放"), Icons.music, player, change)),
        Some(paint(156, 156)((c, r, _) => art(c, r, t)).size(156, 156)),
        Some(
          column(4)(
            label(t.title, Font(18, 650), palette.text, Align.Center),
            label(t.artist, body, palette.muted, Align.Center),
          ).height(52)
        ),
        timeline,
        Some(playback(t, small = false)),
        Some(
          keyButton("audio", words("Audio settings", "声音设置"), Icons.speaker, Show(Panel.Audio))
        ),
      )
      column(12)(rows.flatten*)
  }
}
