package waike.shell

import waike.desktop.Window
import waike.graphics.Rect
import WorkspaceLayout.Frame

/** The image and label share a tile. Their layout never feeds back into the hit target. */
private[shell] object WorkspacePreview {
  val padding = 3f
  enum Caption {
    case Beside, Below, Overlay, Hidden
  }
  final case class Fit(image: Rect, label: Rect, caption: Caption)

  def fit(tile: Rect, aspect: Float, fading: Boolean = false): Option[Fit] = {
    if (!aspect.isFinite || aspect <= 0) return None
    val inner = tile.inset(padding)
    val w = inner.w.min(inner.h * aspect)
    val h = inner.h.min(inner.w / aspect)
    val dx = inner.w - w
    val dy = inner.h - h
    if (tile.w < 84 || tile.h < 50 || w < 41 || h < 36)
      Option.when(fading && w > 0 && h > 0)(Fit(tile.center(w, h), inner, Caption.Hidden))
    else if (dx >= 80) {
      val gap = if (dx > 202) 24 else if (dx >= 124) 13 else 8
      val width = (dx - gap - 6).min(184)
      val group = tile.center(w + gap + width, h)
      Some(Fit(group.copy(w = w), group.copy(x = group.right - width, w = width), Caption.Beside))
    } else if (dy >= 24) {
      val group = tile.center(w, h + 24)
      Some(Fit(group.copy(h = h), group.copy(y = group.y + h, h = 24), Caption.Below))
    } else {
      val label = Rect(tile.x + 9, tile.bottom - 26, tile.w - 18, 18)
      Some(Fit(tile.center(w, h), label, Caption.Overlay))
    }
  }

  def demand(frame: Frame): Vector[Window] =
    frame.rows.flatMap { row =>
      row.tiles.collect {
        case (window, tile)
            if (frame.spread > .65f || row.space.id == frame.main.id) &&
              tile.intersection(frame.body).h >= 32 &&
              fit(tile, window.layout.aspect.getOrElse(1.0).toFloat).isDefined =>
          window
      }
    }
}
