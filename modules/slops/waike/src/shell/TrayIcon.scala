package waike.shell

import waike.desktop.bus.TrayItem
import waike.ui.View

private[shell] object TrayIcon {
  private def label(item: TrayItem): String =
    if (item.title.nonEmpty) item.title else item.appId.getOrElse("")

  def title(item: TrayItem, state: Model): String = {
    val name = label(item)
    if (name.isEmpty) state.labels("Tray item", "托盘应用")
    else state.appFor(name).fold(name)(_.name)
  }

  def view(item: TrayItem, state: Model, size: Float): View[Nothing] = {
    val file = item.icon.orElse(state.appIcon(label(item)))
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
