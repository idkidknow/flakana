package waike.shell.preferences

import waike.config.{Background, Field, Fields, NotificationRule, Preferences, Shortcut}

/** Drafts never enter history or the state file until the user accepts them. */
enum InputTarget {
  case Text(field: Field[String])
  case Number(field: Field[Int], bounds: Range.Inclusive)
  case Connector, Pin, Mute, Source, Track
  case RuleApp(index: Int)

  def valid(text: String, p: Preferences, output: String): Boolean = this match {
    case Text(f) => f.accepts(text)
    case Number(_, bounds) => text.toIntOption.exists(bounds.contains(_))
    case Connector => Fields.connector(text)
    case Pin => Fields.validText(text) && !p.settings.favorites.contains(text)
    case Mute => NotificationRule.validSource(text) && !p.settings.services.muted(text)
    case Source => Background.parse(text).exists(Fields.defaults.wallpaper.accepts)
    case Track =>
      Background.parse(text).exists { b =>
        b != Background.External && Fields.defaults.wallpaper.accepts(b) &&
        !p.bar(output).wallpaperPlaylist.items.contains(b)
      }
    case RuleApp(i) =>
      p.settings.services.notificationRules.lift(i).exists(_.copy(app = text).valid)
  }

  def initial(p: Preferences, name: String): String = this match {
    case Text(f) => f.get(p)
    case Number(f, _) => f.get(p).toString
    case Source => p.bar(name).wallpaper.source
    case RuleApp(i) => p.settings.services.notificationRules(i).app
    case _ => ""
  }
}

enum Destination {
  case Action(field: Field[List[String]])
  case Launcher(index: Option[Int])
}

object CommandDraft {
  def action(field: Field[List[String]], prefs: Preferences): CommandDraft =
    CommandDraft(Destination.Action(field), Shortcut("", field.get(prefs)))
}

final case class CommandDraft(target: Destination, item: Shortcut) {
  def launcher: Boolean = target.isInstanceOf[Destination.Launcher]
  def valid: Boolean = target match {
    case Destination.Action(field) => field.accepts(item.command)
    case Destination.Launcher(_) => Fields.shortcuts.accepts(Vector(item))
  }
  def commit(p: Preferences): Preferences = if (!valid) p
  else
    target match {
      case Destination.Action(field) => field.set(p, item.command)
      case Destination.Launcher(index) =>
        val items = Fields.shortcuts.get(p)
        Fields.shortcuts.set(p, index.fold(items :+ item)(items.updated(_, item)))
    }
}
