package waike.ui

import java.nio.charset.StandardCharsets.UTF_8
import waike.graphics.*

/** UTF-8 offsets for the platform input method. Geometry is in scene coordinates. */
final case class TextInput(value: String, cursorBytes: Int, anchorBytes: Int, cursor: Rect)

/** Preedit offsets count UTF-16 code units. Composition leaves the committed selection intact. */
final case class Preedit private (text: String, cursor: Int, anchor: Int, visible: Boolean) {
  def prefix: String = text.take(cursor)
  def nonEmpty: Boolean = text.nonEmpty
}

object Preedit {
  val empty = Preedit("", 0, 0, visible = true)

  def atEnd(text: String): Preedit = {
    val value = Editing.fit(text, Editing.limit)
    Preedit(value, value.length, value.length, visible = true)
  }

  def fromUtf8(text: String, begin: Int, end: Int): Preedit = {
    val value = Editing.fit(text, Editing.limit)
    if (value.isEmpty) empty
    else if (begin == -1 && end == -1)
      Preedit(value, value.length, value.length, visible = false)
    else {
      val bytes = value.getBytes(UTF_8)
      def index(offset: Int): Int = {
        var i = offset.max(0).min(bytes.length)
        while (i > 0 && i < bytes.length && (bytes(i) & 0xc0) == 0x80) i -= 1
        new String(bytes, 0, i, UTF_8).length
      }
      Preedit(value, index(begin), index(end), visible = true)
    }
  }
}

enum Motion { case Left, Right, Home, End, PreviousWord, NextWord }

private[ui] final case class Selection(caret: Int, anchor: Int) {
  def start: Int = caret.min(anchor)
  def end: Int = caret.max(anchor)
  def empty: Boolean = caret == anchor
  def clamp(text: String): Selection =
    Selection(Editing.boundary(text, caret), Editing.boundary(text, anchor))
}

private[ui] object Editing {
  val limit = 256

  def boundary(s: String, position: Int): Int = {
    val i = position.max(0).min(s.length)
    if (i > 0 && i < s.length && Character.isLowSurrogate(s.charAt(i))) i - 1 else i
  }
  def fit(text: String, length: Int): String = text.take(boundary(text, length))

  /** Find the nearest advance in O(log n) measurements. The editor scrolls horizontally to keep its
   *  active end visible while dragging.
   */
  def locate(metrics: Metrics, text: String, font: Font, area: Rect, caret: Int, at: Point): Int = {
    val before = metrics.width(text.take(caret), font)
    val x = at.x - area.x + (before - area.w + 2).max(0)
    var low = 0
    var high = text.codePointCount(0, text.length)
    while (low < high) {
      val mid = (low + high) / 2
      val i = text.offsetByCodePoints(0, mid)
      val j = text.offsetByCodePoints(i, 1)
      val split = (metrics.width(text.take(i), font) + metrics.width(text.take(j), font)) * .5f
      if (x < split) high = mid else low = mid + 1
    }
    text.offsetByCodePoints(0, low)
  }

  def edit(
      text: String,
      selection: Selection,
      key: Key,
      maximum: Int = limit,
  ): (String, Selection) = {
    val s = selection.clamp(text)
    val i = s.caret
    def at(v: Int) = Selection(v, v)
    def prev(n: Int) = if (n == 0) 0 else text.offsetByCodePoints(n, -1)
    def next(n: Int) = if (n == text.length) n else text.offsetByCodePoints(n, 1)
    def previousWord = {
      var p = i
      while (p > 0 && text.charAt(p - 1).isWhitespace) p = prev(p)
      while (p > 0 && !text.charAt(p - 1).isWhitespace) p = prev(p)
      p
    }
    def nextWord = {
      var p = i
      while (p < text.length && !text.charAt(p).isWhitespace) p = next(p)
      while (p < text.length && text.charAt(p).isWhitespace) p = next(p)
      p
    }
    def move(direction: Motion, extend: Boolean) = {
      val to = direction match {
        case Motion.Left if !extend && !s.empty => s.start
        case Motion.Right if !extend && !s.empty => s.end
        case Motion.Home => 0
        case Motion.End => text.length
        case Motion.Left => prev(i)
        case Motion.Right => next(i)
        case Motion.PreviousWord => previousWord
        case Motion.NextWord => nextWord
      }
      (text, if (extend) s.copy(caret = to) else at(to))
    }
    def splice(a: Int, b: Int, insert: String = "") =
      (text.take(a) + insert + text.drop(b), at(a + insert.length))
    key match {
      case Key.Move(to, extend) => move(to, extend)
      case Key.SelectAll => (text, Selection(text.length, 0))
      case Key.Left => move(Motion.Left, false)
      case Key.Right => move(Motion.Right, false)
      case Key.Home => move(Motion.Home, false)
      case Key.End => move(Motion.End, false)
      case Key.Text(value) if value.nonEmpty && !value.exists(_.isControl) =>
        val accepted = fit(value, maximum - text.length + s.end - s.start)
        if (accepted.isEmpty) (text, s) else splice(s.start, s.end, accepted)
      case Key.Clear => ("", at(0))
      case Key.Backspace | Key.Delete | Key.DeleteWord if !s.empty => splice(s.start, s.end)
      case Key.Backspace => splice(prev(i), i)
      case Key.Delete => splice(i, next(i))
      case Key.DeleteWord => splice(previousWord, i)
      case Key.DeleteAround(before, after) =>
        val prefix = text.take(s.start).getBytes(UTF_8)
        val suffix = text.drop(s.end).getBytes(UTF_8)
        def valid(bytes: Array[Byte], offset: Int) =
          offset >= 0 && offset <= bytes.length && (offset == bytes.length || (bytes(
            offset
          ) & 0xc0) != 0x80)
        val from = prefix.length - before
        if (before < 0 || !valid(prefix, from) || !valid(suffix, after)) (text, s)
        else {
          val left = new String(prefix.take(from), UTF_8)
          val middle = text.substring(s.start, s.end)
          val right = new String(suffix.drop(after), UTF_8)
          val shift = left.length - s.start
          (left + middle + right, Selection(s.caret + shift, s.anchor + shift))
        }
      case _ => (text, s)
    }
  }
}
