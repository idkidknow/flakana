package waike.bindings

import scala.scalanative.unsafe.*

@extern
@link("xkbcommon")
private[waike] object Xkb {
  type Handle = Ptr[Byte]
  def xkb_context_new(flags: Int): Handle = extern
  def xkb_context_unref(ctx: Handle): Unit = extern
  def xkb_keymap_new_from_buffer(
      ctx: Handle,
      data: CString,
      size: CSize,
      format: Int,
      flags: Int,
  ): Handle = extern
  def xkb_keymap_unref(map: Handle): Unit = extern
  def xkb_state_new(map: Handle): Handle = extern
  def xkb_state_unref(state: Handle): Unit = extern
  def xkb_state_update_mask(
      state: Handle,
      down: Int,
      latched: Int,
      locked: Int,
      a: Int,
      b: Int,
      group: Int,
  ): Int = extern
  def xkb_state_mod_name_is_active(
      state: Handle,
      name: CString,
      component: Int,
  ): Int = extern
  def xkb_state_key_get_one_sym(state: Handle, key: Int): Int = extern
  def xkb_state_key_get_utf32(state: Handle, key: Int): Int = extern
  def xkb_keysym_to_lower(key: Int): Int = extern
}
