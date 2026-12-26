package waike.graphics

import scala.collection.mutable
import scala.scalanative.unsafe.*
import waike.bindings.Skia.*
import waike.bindings.HarfBuzz.{Handle as _, *}

private final class Cache[K, V](
    limit: Int,
    budget: Long = Long.MaxValue,
    weight: V => Long = (_: V) => 1L,
)(release: V => Unit) {
  private var used = 0L
  private val items = mutable.LinkedHashMap.empty[K, V]
  def get(key: K): Option[V] = items.remove(key).map { v =>
    items.update(key, v)
    v
  }
  def apply(key: K)(create: => V): V = get(key).getOrElse(put(key, create))
  private def remove(key: K): Unit =
    items.remove(key).foreach { old =>
      used -= weight(old)
      release(old)
    }
  def retain(keys: Set[K]): Unit = items.keysIterator.filterNot(keys).toList.foreach(remove)
  def put(key: K, value: V): V = {
    remove(key)
    items.update(key, value)
    used += weight(value)
    while (items.size > limit || (items.size > 1 && used > budget)) remove(items.head._1)
    value
  }
  def clear(): Unit = {
    items.valuesIterator.foreach(release)
    items.clear()
    used = 0L
  }
}

private final case class Line(blob: Handle, width: Float, baseline: Float)

/** Shape the exact same SkTypeface used by the renderer, including fonts from collections. HarfBuzz
 *  asks for individual tables on demand.
 */
private final class Fonts(
    manager: Handle,
    buffer: Handle,
    private var sans: String,
    private var mono: String,
) {
  def select(normal: String, fixed: String): Unit =
    if (normal != sans || fixed != mono) {
      clear()
      sans = normal
      mono = fixed
    }

  private final class Face(val sk: Handle) {
    val hb = {
      val read = CFuncPtr3.fromScalaFunction { (_: Handle, tag: Int, tf: Handle) =>
        val table = sk_typeface_copy_table_data(tf, tag)
        if (table == null) null: Handle
        else {
          // HB_MEMORY_MODE_DUPLICATE. Do not retain pointers into SkData.
          val blob =
            hb_blob_create(sk_data_get_data(table), sk_data_get_size(table).toInt, 0, null, null)
          sk_data_unref(table)
          blob
        }
      }
      val face = hb_face_create_for_tables(read, sk, null)
      try hb_font_create(face)
      finally hb_face_destroy(face)
    }
    def supports(cp: Int) = sk_typeface_unichar_to_glyph(sk, cp) != 0
    def close(): Unit = {
      hb_font_destroy(hb)
      sk_typeface_unref(sk)
    }
  }

  private final class Family(fixed: Boolean, weight: Int) {
    private val name = if (fixed) mono else sans
    private val generic = if (fixed) "monospace" else "sans-serif"
    private val fallback = if (fixed) "DejaVu Sans Mono" else "DejaVu Sans"
    private def resolve(cp: Option[Int]): Handle = Zone {
      val style = checked("SkFontStyle", sk_fontstyle_new(weight, 5, 0))
      try
        cp match {
          case None =>
            // Minimal fontconfig setups may lack generic aliases even when usable fonts exist.
            Iterator(name, generic, fallback).distinct
              .map(f => sk_fontmgr_legacy_create_typeface(manager, toCString(f), style))
              .find(_ != null)
              .getOrElse(
                sk_fontmgr_match_family_style_character(manager, null, style, null, 0, 'M'.toInt)
              )
          case Some(c) => sk_fontmgr_match_family_style_character(manager, null, style, null, 0, c)
        }
      finally sk_fontstyle_delete(style)
    }

    val primary = new Face(checked(s"typeface '$name'", resolve(None)))
    private val others = mutable.ArrayBuffer.empty[Face]
    private val missing = mutable.Set.empty[Int]
    def apply(cp: Int): Face =
      if (primary.supports(cp) || missing(cp)) primary
      else
        others.find(_.supports(cp)).getOrElse {
          if (others.size >= 24) primary
          else {
            val face = resolve(Some(cp))
            if (face == null) {
              if (missing.size < 2048) missing += cp
              primary
            } else {
              val f = new Face(face)
              others += f
              f
            }
          }
        }
    def close(): Unit = {
      others.foreach(_.close())
      primary.close()
    }
  }

  private val families = new Cache[(Boolean, Int), Family](12)(_.close())
  private val lines =
    new Cache[(String, Font), Line](512)(l => if (l.blob != null) sk_textblob_unref(l.blob))

  def clear(): Unit = {
    lines.clear()
    families.clear()
  }
  def line(text: String, font: Font): Line = lines((text, font)) {
    if (text.isEmpty) Line(null, 0, 0)
    else {
      val family = families((font.mono, font.weight)) {
        new Family(font.mono, font.weight)
      }
      val builder = checked("SkTextBlobBuilder", sk_textblob_builder_new())
      try {
        var x = 0f
        var baseline = 0f
        var start = 0
        var last = family.primary
        def run(end: Int): Unit = if (end > start) {
          val f = checked("SkFont", sk_font_new_with_values(last.sk, font.size, 1, 0))
          try {
            sk_font_set_subpixel(f, true)
            sk_font_set_linear_metrics(f, true)
            if (start == 0) {
              val metrics = stackalloc[Float](16)
              sk_font_get_metrics(f, metrics)
              baseline = -(metrics(2) + metrics(3)) / 2
            }
            x = shape(builder, f, last.hb, font.size, text.substring(start, end), x)
          } finally sk_font_delete(f)
          start = end
        }
        var i = 0
        while (i < text.length) {
          val cp = text.codePointAt(i)
          val join = cp == 0x200d || cp == 0xfe0f || cp == 0xfe0e
          val face = if (join && i > 0) last else family(cp)
          if (last ne face) {
            run(i)
            last = face
          }
          i += Character.charCount(cp)
        }
        run(i)
        Line(sk_textblob_builder_make(builder), x, baseline)
      } finally sk_textblob_builder_delete(builder)
    }
  }

  private def shape(
      builder: Handle,
      sk: Handle,
      hb: Handle,
      size: Float,
      text: String,
      x: Float,
  ): Float = Zone {
    val scale = (size * 64).round
    hb_font_set_scale(hb, scale, scale)
    hb_buffer_reset(buffer)
    hb_buffer_add_utf8(buffer, toCString(text), -1, 0, -1)
    hb_buffer_guess_segment_properties(buffer)
    hb_shape(hb, buffer, null, 0)
    val len = stackalloc[Int]()
    val glyphs = hb_buffer_get_glyph_infos(buffer, len)
    val positions = hb_buffer_get_glyph_positions(buffer, null)
    var pen = x
    if (!len > 0) {
      val run = stackalloc[Run]()
      sk_textblob_builder_alloc_run_pos(builder, sk, !len, null, run)
      var i = 0
      while (i < !len) {
        val pos = positions(i)
        run._1(i) = glyphs(i)._1.toShort
        run._2(2 * i) = pen + pos._3 / 64f
        run._2(2 * i + 1) = -pos._4 / 64f
        pen += pos._1 / 64f
        i += 1
      }
    }
    pen
  }
}
