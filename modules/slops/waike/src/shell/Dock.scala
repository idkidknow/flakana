package waike.shell

import java.util.Locale
import waike.desktop.{Application, Window}
import waike.graphics.*
import waike.ui.View
import waike.ui.View.*

/** A favorite launches locally when all its windows are on other monitors. Only the window switcher
 *  deliberately crosses output boundaries.
 */
private[shell] final case class DockItem(
    id: String,
    title: String,
    app: Option[Application],
    windows: Vector[Window],
) {
  def focused: Boolean = windows.exists(_.focused)
  def urgent: Boolean = windows.exists(_.urgent)

  def focus(step: Int): Option[Message] = {
    val i = windows.indexWhere(_.focused)
    if (windows.isEmpty) app.map(a => Message.Launch(a.id))
    else {
      val index =
        if (i >= 0) Math.floorMod(i + step, windows.size) else if (step < 0) windows.size - 1 else 0
      Some(Message.Window(windows(index).id))
    }
  }

  def view(theme: waike.ui.Palette, size: Float): View[Message] = {
    val tint = if (urgent) theme.warm else if (focused) theme.accent else theme.muted
    val canvas = paint(size, size) { (c, r, s) =>
      val iconArea = r.center(21 + s.hover * 2, 21 + s.hover * 2).offset(0, -1.5f)
      val fill = if (s.pressed) .25f else .12f * s.hover + .1f * s.value
      c.rect(r.inset(1), tint.opacity(fill), r.w * .33f)
      if (!app.flatMap(_.icon).exists(path => c.image(path, iconArea)))
        Icons.symbol(c, title, id, iconArea, tint, app.fold("")(_.command))
      if (windows.nonEmpty) {
        val y = r.bottom - 4
        val w = if (focused) 10f else 4f
        c.rect(Rect(r.cx - w / 2, y - 1, w, 2.5f), tint, 1.25f)
        if (windows.size > 1) c.circle(r.cx + w / 2 + 3.5f, y + .25f, 1.25f, tint)
      }
    }.keyed("dock-" + id)
      .size(size, size)
      .value(if (focused) 1 else 0)
      .tip(if (windows.size > 1) s"$title  ·  ${windows.size}" else title)
    val primary = focus(1).fold[View[Message]](canvas)(canvas.onClick)
    val middle = app.fold(primary)(a => primary.onMiddle(Message.Launch(a.id)))
    windows.headOption.fold(middle)(w =>
      middle
        .onSecondary(Message.FindWindows(w.app))
        .onStep(step => focus(step).getOrElse(Message.FindWindows(w.app)))
    )
  }
}

private[shell] object Dock {
  def items(state: Model, output: String, capacity: Int = Int.MaxValue): Vector[DockItem] = {
    val ids = state.desktop.on(output).iterator.map(_.id).toSet
    val local =
      state.desktop.windows.filter(w => w.app.nonEmpty && w.workspace.exists(ids)).sortBy(_.id)
    val pins = state.settings.favorites.flatMap(id => state.apps.find(_.id == id))
    val pinned = pins.map(a => DockItem(a.id, a.name, Some(a), Vector.empty))
    val groups = local.foldLeft(pinned) { (items, window) =>
      val app = state.appFor(window.app)
      val key = app.fold(window.app.toLowerCase(Locale.ROOT))(_.id)
      val i = items.indexWhere(_.id == key)
      if (i < 0 && !state.bar(output).dockRunning) items
      else if (i < 0) items :+ DockItem(key, app.fold(window.app)(_.name), app, Vector(window))
      else items.updated(i, items(i).copy(windows = items(i).windows :+ window))
    }
    val count = state.bar(output).dockLimit.min(capacity)
    if (count <= 0) return Vector.empty
    val visible = groups.take(count)
    groups.drop(count).find(_.focused).fold(visible)(focused => visible.dropRight(1) :+ focused)
  }
}
