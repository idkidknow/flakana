package waike.shell

import waike.config.{Field, Preferences}

enum SaveStatus {
  case Saved, Pending, Saving, Temporary, Failed
}

/** The display loop owns these snapshots. Only pending may be handed to the writer. */
final case class SaveState(
    saved: Option[Preferences] = None,
    pending: Option[Preferences] = None,
    error: Option[String] = None,
    slow: Boolean = false,
) {
  def edit(before: Preferences, current: Preferences, writing: Boolean): SaveState = {
    // Capture the initial state even when the first edit is temporary.
    val baseline = saved.getOrElse(before)
    if (!before.settings.gui.remember && !current.settings.gui.remember)
      copy(saved = Some(baseline))
    else if (!writing && current == baseline) SaveState(Some(baseline))
    else SaveState(Some(baseline), Some(current))
  }

  def completed(snapshot: Preferences, failure: Option[String]): SaveState = {
    val disk = if (failure.isEmpty) Some(snapshot) else saved
    if (pending == disk) SaveState(disk)
    else if (pending.contains(snapshot)) copy(error = failure, slow = false)
    else copy(saved = disk)
  }

  // Turning off automatic saving freezes the snapshot even while its write is pending.
  def snapshot: Option[Preferences] = pending.orElse(saved)

  def status(field: Field[?], current: Preferences): SaveStatus = {
    import SaveStatus.*
    if (snapshot.exists(field.differs(current, _))) Temporary
    else if (saved.forall(s => !field.differs(current, s))) Saved
    else if (error.nonEmpty) Failed
    else if (slow) Saving
    else Pending
  }

  def reload(current: Preferences, loaded: Preferences): Preferences =
    saved.fold(loaded)(current.reapplySession(_, loaded))
}
