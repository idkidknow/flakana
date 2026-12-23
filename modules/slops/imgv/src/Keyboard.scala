package imgv

import cats.effect.{IO, Resource}
import imgv.bindings.Xkb.*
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

  def modifiers(down: Int, latched: Int, locked: Int, group: Int): Boolean =
    if (state == null) false
    else {
      xkb_state_update_mask(state, down, latched, locked, 0, 0, group)
      xkb_state_mod_name_is_active(state, c"Mod4", 8) > 0
    }

  def control: Boolean =
    state != null && xkb_state_mod_name_is_active(state, c"Control", 8) > 0

  def character(key: Int): Int =
    if (state == null) 0 else xkb_state_key_get_utf32(state, key + 8)

  def symbol(key: Int): Int =
    if (state == null) 0
    else xkb_keysym_to_lower(xkb_state_key_get_one_sym(state, key + 8))
}

private object Keyboard {
  val open = Resource.make(IO(new Keyboard))(kb => IO(kb.clear()))
}
