package waike.platform

import waike.ui.{Key, Motion}
import cats.effect.{IO, Resource}
import waike.bindings.Xkb.*
import scala.scalanative.posix.sys.{mman, stat}
import scala.scalanative.posix.sys.statOps.*
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*

private final class Keyboard {
  private var state: Handle = null

  def clear(): Unit = {
    if (state != null) xkb_state_unref(state)
    state = null
  }

  def keymap(fd: Int, length: Int): IO[Unit] = IO.blocking {
    val info = stackalloc[stat.stat]()
    require(
      length > 0 && stat.fstat(fd, info) == 0 && info.st_size.toLong >= length,
      "invalid keymap size",
    )
    val data = mman.mmap(
      null,
      length.toUSize,
      mman.PROT_READ,
      mman.MAP_PRIVATE,
      fd,
      0.toSize,
    )
    require(data != mman.MAP_FAILED, "cannot map XKB keymap")
    try {
      val ctx = xkb_context_new(0)
      require(ctx != null, "cannot initialize XKB")
      val size = if (data(length - 1) == 0) length - 1 else length
      val map = try xkb_keymap_new_from_buffer(ctx, data, size.toUSize, 1, 0)
      finally xkb_context_unref(ctx)
      require(map != null, "invalid XKB keymap")
      clear()
      try state = xkb_state_new(map)
      finally xkb_keymap_unref(map)
      require(state != null, "cannot initialize XKB state")
    } finally mman.munmap(data, length.toUSize)
  }

  def modifiers(down: Int, latched: Int, locked: Int, group: Int): Unit =
    if (state != null) {
      xkb_state_update_mask(state, down, latched, locked, 0, 0, group)
      ()
    }

  private def active(name: CString): Boolean =
    state != null && xkb_state_mod_name_is_active(state, name, 8) > 0

  // The locker consumes code points directly, without allocating Key.Text or enabling paste.
  def secret(key: Int): Int =
    if (state == null || active(c"Mod4") || active(c"Mod1")) 0
    else {
      val sym = xkb_keysym_to_lower(xkb_state_key_get_one_sym(state, key + 8))
      if (active(c"Control")) { if (sym == 'u') 27 else 0 }
      else
        sym match {
          case 0xff1b => 27
          case 0xff08 => 8
          case 0xff0d | 0xff8d => 13
          case _ => xkb_state_key_get_utf32(state, key + 8)
        }
    }

  def caps: Boolean = active(c"Lock")

  def decode(key: Int): Option[Key] = {
    if (state == null || active(c"Mod4")) None
    else {
      val symbol = xkb_keysym_to_lower(xkb_state_key_get_one_sym(state, key + 8))
      val control = active(c"Control")
      val shift = active(c"Shift")
      def arrow(normal: Key, move: Motion, word: Motion): Option[Key] =
        Some(if (shift || control) Key.Move(if (control) word else move, shift) else normal)
      symbol match {
        case 0xff51 if active(c"Mod1") && !control && !shift => Some(Key.AltLeft)
        case 0xff52 if active(c"Mod1") && !control && !shift => Some(Key.AltUp)
        case 0xff54 if active(c"Mod1") && !control && !shift => Some(Key.AltDown)
        case _ if active(c"Mod1") => None
        case 0xff1b => Some(Key.Escape)
        case 0xffc7 if shift && !control => Some(Key.ContextMenu)
        case 0xff67 if !shift && !control => Some(Key.ContextMenu)
        case 0xff09 | 0xfe20 if control => Some(Key.SwitchTab)
        case 0xff09 | 0xfe20 => Some(Key.Tab(active(c"Shift")))
        case 0xff0d | 0xff8d => Some(if (shift && !control) Key.ShiftEnter else Key.Enter)
        case 0xff08 => Some(if (control) Key.DeleteWord else Key.Backspace)
        case 0xffff => Some(Key.Delete)
        case 0xff50 => arrow(Key.Home, Motion.Home, Motion.Home)
        case 0xff51 => arrow(Key.Left, Motion.Left, Motion.PreviousWord)
        case 0xff52 => Some(Key.Up)
        case 0xff53 => arrow(Key.Right, Motion.Right, Motion.NextWord)
        case 0xff54 => Some(Key.Down)
        case 0xff55 => Some(Key.PageUp)
        case 0xff56 => Some(Key.PageDown)
        case 0xff57 => arrow(Key.End, Motion.End, Motion.End)
        case 0xff63 if shift => Some(Key.Paste)
        case _ if control =>
          symbol match {
            case ',' => Some(Key.Preferences)
            case 'f' => Some(Key.Find)
            case 'z' => Some(if (shift) Key.Redo else Key.Undo)
            case 'y' => Some(Key.Redo)
            case 'u' => Some(Key.Clear)
            case 'w' => Some(Key.DeleteWord)
            case 'a' => Some(Key.SelectAll)
            case 'v' => Some(Key.Paste)
            case 'c' => Some(Key.Copy)
            case 'x' => Some(Key.Cut)
            case 'e' => Some(Key.End)
            case 'n' => Some(Key.Down)
            case 'p' => Some(Key.Up)
            case _ => None
          }
        case _ =>
          val cp = xkb_state_key_get_utf32(state, key + 8)
          Option.when(cp > 0 && !Character.isISOControl(cp))(
            Key.Text(new String(Character.toChars(cp)))
          )
      }
    }
  }

}

private object Keyboard {
  val open = Resource.make(IO(new Keyboard))(kb => IO(kb.clear()))
}
