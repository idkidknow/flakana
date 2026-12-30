package waike.shell

import munit.FunSuite
import waike.config.{Fields, Preferences, Settings}

class SaveStateSuite extends FunSuite {
  import SaveStatus.*
  private val initial = Preferences.from(Settings())
  private val width = Fields.output("DP-1").width
  private val margin = Fields.output("DP-1").margin
  private val wide = width.set(initial, 63)
  private val disabled = Fields.remember.set(wide, false)
  private val temp = margin.set(disabled, 9)

  test("a failed disable freezes its snapshot across temporary changes and retry") {
    val saved = SaveState(Some(wide))
    val staged = saved.edit(wide, disabled, writing = false)
    assertEquals(staged.status(Fields.remember, disabled), Pending)
    val slow = staged.copy(slow = true).edit(disabled, temp, writing = true)
    assertEquals(slow.status(Fields.remember, temp), Saving)
    val failed = slow.completed(disabled, Some("full"))
    assertEquals(failed.status(width, temp), Saved)
    assertEquals(failed.status(margin, temp), Temporary)
    assertEquals(failed.status(Fields.remember, temp), Failed)
    val latest = width.set(temp, 65)
    val retry = failed.edit(temp, latest, writing = false)
    assertEquals(retry.pending, Some(disabled))
    assertEquals(retry.error, Some("full"))
    val done = retry.completed(disabled, None)
    assertEquals(done, SaveState(Some(disabled)))
    assertEquals(done.status(width, latest), Temporary)
    assertEquals(done.reload(latest, disabled), latest)
  }

  test("enabling automatic saves includes earlier session edits and pin-only changes") {
    val off = Fields.remember.set(initial, false)
    val pinned = width.pin(off)
    val first = SaveState().edit(off, pinned, writing = false)
    assertEquals(first.saved, Some(off))
    assertEquals(first.pending, None)
    assertEquals(first.status(width, pinned), Temporary)
    val on = Fields.remember.set(pinned, true)
    val pending = first.edit(pinned, on, writing = false)
    assertEquals(pending.pending, Some(on))
    assertEquals(pending.completed(on, Some("full")).status(width, on), Failed)
    assertEquals(pending.completed(on, None).status(width, on), Saved)
  }

  test("a slow writer cannot acknowledge or fail a newer snapshot") {
    val first = SaveState().edit(initial, wide, writing = false)
    val newer = first.edit(wide, disabled, writing = true)
    assertEquals(newer.completed(wide, Some("old error")), newer)
    val pending = newer.completed(wide, None)
    assertEquals(pending.saved, Some(wide))
    assertEquals(pending.pending, Some(disabled))
    assertEquals(pending.status(width, disabled), Saved)
    assertEquals(pending.status(Fields.remember, disabled), Pending)
    assertEquals(pending.completed(disabled, None), SaveState(Some(disabled)))
  }

  test("undo must compensate for an in-flight write only if that write succeeds") {
    val first = SaveState().edit(initial, wide, writing = false)
    assertEquals(first.edit(wide, initial, writing = false).pending, None)
    val undo = first.edit(wide, initial, writing = true)
    assertEquals(undo.completed(wide, Some("failed")), SaveState(Some(initial)))
    val compensate = undo.completed(wide, None)
    assertEquals(compensate.pending, Some(initial))
    assertEquals(compensate.completed(initial, None), SaveState(Some(initial)))
  }
}
