package waike.shell

import waike.config.TrayApps
import waike.desktop.bus.{BusAction, MenuEntry, MenuKind, TrayItem}
import waike.ui.{Key, Scene, ViewPosition}

/** One partition per output. The keyboard follows the same group order as the list. */
private[waike] final case class TrayLayout(onRail: Vector[TrayItem], more: Vector[TrayItem]) {
  def groups(overflow: Boolean): Vector[Vector[TrayItem]] =
    (if (overflow) Vector(more) else Vector(more, onRail)).filter(_.nonEmpty)
}

private[waike] object TrayLayout {
  def arrange(items: Vector[TrayItem], apps: TrayApps, limit: Int): TrayLayout = {
    val (other, eligible) = items.partition(_.appId.exists(apps.isHidden))
    // Stable sorting retains registration order for automatic apps and multiple instances.
    val ordered =
      if (apps.priority.isEmpty) eligible
      else eligible.sortBy(_.appId.flatMap(apps.positions.get).getOrElse(Int.MaxValue))
    val (visible, overflow) = ordered.splitAt(limit)
    TrayLayout(visible, overflow ++ other)
  }
}

final case class TrayPage(
    parent: Int,
    title: String,
    rows: Option[Vector[MenuEntry]] = None,
) {
  def entries: Vector[MenuEntry] = rows.getOrElse(Vector.empty)
}

/** Keep the parent layout until its replacement arrives. Back can then restore the viewport
 *  immediately, even if the application builds its menu asynchronously.
 */
final case class TrayNavigation(
    item: TrayItem,
    fromList: Boolean,
    page: TrayPage = TrayPage(0, ""),
    parents: List[TrayPage] = Nil,
) {
  import Effect.Send

  def depth: Int = parents.size + (if (fromList) 1 else 0)
  private[shell] def refresh: Effect = Send(BusAction.Menu(item, page.parent, opening = false))

  private[shell] def show(state: Model, output: String): Update = {
    val overflow = fromList && state.popup.exists(p => p.output == output && p.trayOverflow)
    Update(
      state.withPopup(Popup(output, Panel.Tray, tray = Some(this), trayOverflow = overflow)),
      List(Send(BusAction.Menu(item, page.parent))),
    )
  }

  private[shell] def back(state: Model, output: String): Update = parents match {
    case previous :: rest => copy(page = previous, parents = rest).show(state, output)
    case Nil if fromList => Update(state.copy(popup = state.popup.map(_.copy(tray = None))))
    case Nil => Update(state.copy(popup = None))
  }

  private[shell] def choose(state: Model, output: String, id: Int): Update = {
    val click = Send(BusAction.Choose(item, id))
    page.entries.find(e => e.id == id && e.selectable).fold(Update(state)) { entry =>
      entry.kind match {
        case MenuKind.Submenu =>
          if (id == page.parent || parents.exists(_.parent == id) || parents.size >= 32)
            Update(state)
          else copy(page = TrayPage(id, entry.label), parents = page :: parents).show(state, output)
        case MenuKind.Checkmark | MenuKind.Radio =>
          // The application owns the whole radio group and may reject a toggle.
          Update(state, List(click, refresh))
        case MenuKind.Command => Update(state.copy(popup = None), List(click))
        case MenuKind.Separator => Update(state)
      }
    }
  }
}

object TrayNavigation {
  import Message.*

  private[shell] def key(
      layout: TrayLayout,
      popup: Popup,
      sheet: Scene[Message],
      key: Key,
  ): Option[Message] = {
    val menu = popup.tray
    lazy val items = layout.groups(popup.trayOverflow).flatten
    def selectedItem =
      items.find(i => sheet.focused.exists(k => k == "item-" + i.id || k == "menu-" + i.id))
    key match {
      case Key.Escape | Key.Left | Key.AltLeft | Key.Backspace => Some(TrayBack)
      case Key.Right | Key.ContextMenu if menu.isEmpty =>
        selectedItem.map(i => TrayMenu(i, fromList = true))
      case Key.Right =>
        menu
          .flatMap(
            _.page.entries.find(e =>
              e.selectable && e.kind == MenuKind.Submenu && sheet.focused.contains(e.key)
            )
          )
          .map(e => TrayChoose(e.id))
      case Key.Up | Key.Down | Key.Home | Key.End =>
        val keys = menu match {
          case Some(m) => m.page.entries.filter(_.selectable).map(_.key)
          case None => items.map(i => "item-" + i.id)
        }
        if (keys.nonEmpty) {
          val current = if (menu.isEmpty) selectedItem.map(i => "item-" + i.id) else sheet.focused
          val index = keys.indexWhere(k => current.contains(k))
          val next = key match {
            case Key.Home => 0
            case Key.End => keys.size - 1
            case Key.Up => if (index <= 0) keys.size - 1 else index - 1
            case _ => (index + 1) % keys.size
          }
          sheet.requestFocus(keys(next), showRing = true)
        }
        None
      case _ => sheet.key(key)
    }
  }

  /** Scroll and keyboard state belong to this output's scene, not to D-Bus menu entries. */
  final class Positions {
    private var history = List.empty[ViewPosition]

    def leaving(
        sheet: Scene[Message],
        last: Option[Popup],
        current: Option[Popup],
    ): Option[ViewPosition] = {
      def depth(p: Popup) = p.tray.fold(0)(_.depth)
      (last, current) match {
        case (Some(before), Some(after))
            if before.panel == Panel.Tray && after.panel == Panel.Tray &&
              before.trayOverflow == after.trayOverflow =>
          val delta = depth(after) - depth(before)
          if (delta > 0) history = sheet.position("tray-list") :: history
          if (delta < 0) {
            val restore = history.lift(-delta - 1)
            history = history.drop(-delta)
            restore
          } else None
        case _ =>
          history = Nil
          None
      }
    }

    def entered(
        sheet: Scene[Message],
        popup: Popup,
        last: Option[Popup],
        restore: Option[ViewPosition],
    ): Unit =
      restore match {
        case Some(position) =>
          sheet.restore(position)
          // Restoring focus reveals the whole row. A mouse click can come from a clipped row,
          // so give the original offset priority when no keyboard ring needs to be visible.
          if (!position.keyboard)
            position.offsets.get("tray-list").foreach(sheet.scrollTo("tray-list", _))
        case None =>
          for {
            menu <- popup.tray if history.headOption.exists(_.keyboard)
            if last
              .flatMap(_.tray)
              .forall(m => m.page.parent != menu.page.parent || m.page.rows.isEmpty)
            first <- menu.page.entries.find(_.selectable)
          } sheet.requestFocus(first.key, showRing = true)
      }
  }
}
