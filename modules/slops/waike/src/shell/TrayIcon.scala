package waike.shell

import waike.desktop.bus.TrayItem
import waike.ui.View

private[shell] object TrayIcon {
  def title(item: TrayItem, state: Model): String =
    if (item.title.isEmpty) state.labels("Tray item", "托盘应用")
    else state.appFor(item.title).fold(item.title)(_.name)

  def view(item: TrayItem, state: Model, size: Float): View[Nothing] = {
    val file = item.icon.orElse(state.appIcon(item.title))
    val name = title(item, state)
    val p = state.theme.colors
    View
      .paint(size, size) { (canvas, bounds, _) =>
        val area = bounds.center(size, size)
        item.pixels match {
          case Some(b) => canvas.icon(b, area)
          case None if !file.exists(path => canvas.image(path, area)) =>
            Icons.symbol(canvas, name, item.title, area, p.accent)
          case _ => ()
        }
      }
      .size(size, size)
  }
}
