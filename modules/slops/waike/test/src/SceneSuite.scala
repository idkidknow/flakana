package waike.ui

import munit.FunSuite
import waike.graphics.*
import waike.ui.View.*

class SceneSuite extends FunSuite {
  private object Fixed extends Metrics {
    def width(s: String, font: Font) = s.codePointCount(0, s.length) * font.size
  }
  private val controls = new Widgets(Palette())
  private val primary = PointerButton.Primary
  private def item(id: String) = box(24, 32).keyed(id).onClick(id)
  private def list(ids: String*) = column(2)(ids.map(item)*)
  private val size = Size(120, 100)

  test("row allocates remaining space by weight and respects insets") {
    val scene = new Scene[String](Fixed)
    scene.update(row(4)(item("icon"), item("title").grow(2), space).pad(2), size)
    assertEquals(scene.bounds("icon"), Some(Rect(2, 2, 24, 96)))
    assertEquals(scene.bounds("title"), Some(Rect(30, 2, 56, 96)))
  }

  test("press cannot activate a different control or a replacement") {
    val s = new Scene[String](Fixed)
    s.update(list("a", "b"), size)
    s.move(Point(5, 10))
    s.press(primary)
    s.move(Point(5, 40))
    assertEquals(s.release(primary), None)
    s.press(primary)
    s.update(list("a", "x"), size)
    assertEquals(s.release(primary), None)
    assertEquals(s.focused, None)
  }

  test("keyed reconciliation preserves identity and refreshes action") {
    val s = new Scene[String](Fixed)
    s.update(list("a", "b"), size)
    s.move(Point(5, 10))
    s.press(primary)
    s.update(column()(item("b"), item("a").onClick("new")), size)
    assertEquals(s.focused, Some("a"))
    assertEquals(s.hovered, Some("b"))
    s.move(Point(5, 42))
    assertEquals(s.release(primary), Some("new"))
    assertEquals(s.key(Key.Enter), Some("new"))
  }

  test("Tab reveals focused rows and wheel scroll survives updates") {
    val s = new Scene[String](Fixed)
    val rows = list("a", "b", "c", "d", "e").scroll("list")
    s.update(rows, size)
    s.key(Key.Tab(true))
    assertEquals(s.focused, Some("e"))
    assertEquals(s.bounds("e").map(_.bottom), Some(100f))
    s.move(Point(3, 94))
    assertEquals(s.hovered, Some("e"))
    s.wheel(-10)
    assertEquals(s.hovered, Some("d"))
    val before = s.bounds("d")
    s.update(rows, size)
    assertEquals(s.bounds("d"), before)
    s.key(Key.Tab(false))
    assertEquals(s.bounds("a").map(_.y), Some(0f))
  }

  test("slider clamps while captured, ignores motion after leave") {
    val s = new Scene[Float](Fixed)
    s.update(controls.slider("gain", .5f)(identity), size)
    s.move(Point(60, 24))
    assertEquals(s.press(primary), Some(.5f))
    assertEquals(s.move(Point(300, 200)), Some(1f))
    s.leave()
    assertEquals(s.move(Point(-1, 40)), None)
    assertEquals(s.key(Key.Left), Some(.45f))
  }

  test(
    "a wheel follows a captured drag and coasts across zero to the same tick at any frame rate"
  ) {
    val ms = 1000000L
    def fling(interval: Int, motion: Boolean, pause: Int): Int = {
      val s = new Scene[Int](Fixed, motion)
      var selected = 58
      def layout(): Unit =
        s.update(controls.numberWheel("minute", selected, 60, 31)(identity), size)
      def update(next: Option[Int]): Unit = next.foreach { value =>
        selected = value
        layout()
      }
      layout()
      s.move(Point(60, 50), 0)
      s.press(primary, 0)
      update(s.move(Point(60, 85), 40 * ms))
      assertEquals(selected, 59)
      update(s.move(Point(180, 120), 80 * ms))
      assertEquals(selected, 0)
      assert(s.draggingWheel)
      val release = (80 + pause) * ms
      update(s.release(primary, release))
      assert(!s.capturing)
      for (i <- 0 to 1000 by interval) {
        val now = release + i * ms
        update(s.advanceWheel(now))
        s.advance(now)
      }
      assert(!s.needsFrame)
      selected
    }
    val fast = fling(8, true, 0)
    assert(fast >= 2 && fast <= 5)
    assertEquals(fling(33, true, 0), fast)
    assertEquals(fling(16, true, 160), 0)
    assertEquals(fling(16, false, 0), 0)
  }

  test("number wheels accept high resolution scrolling and release the grab on focus changes") {
    val s = new Scene[Int](Fixed)
    def mount(value: Int) =
      s.update(
        row()(
          controls.numberWheel("digit", value, 60, 31)(identity).grow(),
          box(28, 20).keyed("other").onClick(-1),
        ),
        size,
      )
    mount(59)
    s.move(Point(35, 45))
    assertEquals(s.wheel(-4, 0), None)
    assertEquals(s.wheel(-4, 3000000L), Some(0))
    mount(0)
    s.press(primary)
    assert(s.draggingWheel)
    s.key(Key.Tab(false))
    assertEquals(s.focused, Some("other"))
    assert(!s.capturing)
    assertEquals(s.move(Point(40, 120)), None)
    assertEquals(s.release(primary), None)
  }

  test("a second press brakes a spinning column and unmounting drops its pending ticks") {
    val s = new Scene[Int](Fixed)
    def mount(n: Int) = s.update(controls.numberWheel("hour", n, 24, 31)(identity), size)
    mount(0)
    s.move(Point(60, 50), 0)
    s.press(primary, 0)
    assertEquals(s.move(Point(60, 15), 30000000L), Some(23))
    mount(23)
    s.release(primary, 30000000L)
    val caught = s.advanceWheel(130000000L).get
    assert(caught < 23)
    mount(caught)
    s.press(primary, 130000000L)
    assertEquals(s.release(primary, 150000000L), None)
    assert(!s.editingNumber)
    assertEquals(s.advanceWheel(800000000L), None)
    s.press(primary, 810000000L)
    mount(s.move(Point(60, 85), 865000000L).get)
    s.release(primary, 865000000L)
    s.update(box(1, 1).keyed("other"), size)
    assertEquals(s.advanceWheel(1000000000L), None)
  }

  test("input and ellipsis never split a surrogate pair") {
    val e = new Scene[String](Fixed)
    val query = "a🪴文"
    e.update(controls.textField("search", query, "Filter")(identity), size)
    e.requestFocus("search")
    e.key(Key.Left)
    assertEquals(e.key(Key.Backspace), Some("a文"))
    assertEquals(Fixed.fit(query + "x", Font(10), 30), "a🪴…")
    assertEquals(Fixed.fit(query, Font(10), 8), "")
  }

  test("motion settles, reduced motion snaps in one frame") {
    Seq(true, false).foreach { motion =>
      val s = new Scene[String](Fixed, motion)
      s.update(item("one"), size)
      s.move(Point(4, 5))
      s.advance(1000000L)
      assertEquals(s.needsFrame, motion)
      (1L to 25).foreach(i => s.advance(i * 16000000L))
      assert(!s.needsFrame)
    }
  }

  test("intrinsic measurement and wrapHeight center a text column in a larger row") {
    val scene = new Scene[String](Fixed)
    val description = column(1)(box(32, 12), box(40, 14)).wrapHeight.keyed("text")
    scene.update(row(4)(item("ring").size(34, 34), description)) { preferred =>
      assertEquals(preferred, Size(78, 34))
      Size(120, 80)
    }
    assertEquals(scene.bounds("text"), Some(Rect(38, 26.5f, 40, 27)))
  }

  test("secondary click bubbles up to a parent without activating a primary child") {
    val scene = new Scene[String](Fixed)
    scene.update(list("a", "b").onSecondary("overview"), size)
    scene.move(Point(4, 4))
    scene.press(PointerButton.Secondary)
    assertEquals(scene.release(PointerButton.Secondary), Some("overview"))
  }

  test("wrapped paragraphs preserve Unicode and explicit newlines") {
    val font = Font(10)
    assertEquals(Fixed.wrap("one two three", font, 50, 5), Vector("one", "two", "three"))
    assertEquals(Fixed.wrap("文🌷字\nabc", font, 20, 3), Vector("文🌷", "字", "a…"))
    assertEquals(Fixed.wrap("a\n\nb", font, 40, 8), Vector("a", "", "b"))
  }

  test("text input exposes byte positions and deletes by UTF-8 byte count") {
    val s = new Scene[String](Fixed)
    s.update(controls.textField("query", "🫖中文x", "")(identity), size)
    s.requestFocus("query")
    s.key(Key.Left)
    assertEquals(s.editor.map(_.cursorBytes), Some(10))
    assertEquals(s.key(Key.DeleteAround(3, 1)), Some("🫖中"))
  }

  test("seek sliders preview on drag and commit once on release") {
    val s = new Scene[Float](Fixed)
    s.update(controls.slider("position", 0f, continuous = false)(identity), size)
    s.move(Point(12, 32))
    assertEquals(s.press(primary), None)
    assertEquals(s.move(Point(60, 32)), None)
    assertEquals(s.release(primary), Some(.5f))
    assertEquals(s.release(primary), None)
  }

  test("a mapped component translates nested clicks, ranges and editors") {
    val scene = new Scene[String](Fixed, motion = false)
    val sub = column()(
      box(32, 22).onClick(4),
      controls.slider("level", .3f)(v => (v * 100).round),
      controls.textField("field", "a", "")(_.length),
    )
    scene.update(sub.map(n => s"result $n"), size)
    scene.move(Point(5, 5))
    scene.press(primary)
    assertEquals(scene.release(primary), Some("result 4"))
    scene.requestFocus("level")
    assertEquals(scene.key(Key.Right), Some("result 35"))
    scene.requestFocus("field")
    assertEquals(scene.key(Key.Text("bc")), Some("result 3"))
  }

  test("sampled values cause one frame, ordinary values interpolate") {
    val scene = new Scene[String](Fixed)
    scene.update(box(20, 20), size)
    scene.advance(0L)
    scene.update(box(20, 20).value(.6f, animate = false), size)
    scene.advance(1000000L)
    assert(!scene.needsFrame)
    scene.update(box(20, 20).value(1f), size)
    scene.advance(2000000L)
    assert(scene.needsFrame)
  }

  test("selection respects Unicode and replaces text without splicing a surrogate pair") {
    val scene = new Scene[String](Fixed)
    scene.update(controls.textField("query", "日🫖本", "")(identity), size)
    scene.requestFocus("query")
    scene.key(Key.Left)
    scene.key(Key.Move(Motion.Left, true))
    assertEquals(scene.selectedText, Some("🫖"))
    assertEquals(scene.editor.map(i => i.cursorBytes -> i.anchorBytes), Some(3 -> 7))
    assertEquals(scene.key(Key.Text("语")), Some("日语本"))
    scene.update(controls.textField("query", "日语本", "")(identity), size)
    scene.key(Key.SelectAll)
    assertEquals(scene.key(Key.Text("a" * 255 + "🎨")), Some("a" * 255))
  }

  test("padded text fields share mouse, scrolling and input method coordinates") {
    val scene = new Scene[String](Fixed)
    val field = controls.textField("program", "abcdefghijk", "", Font(10))(identity)
    scene.update(field.pad(12, 0), Size(120, 40))
    scene.requestFocus("program")
    assertEquals(scene.editor.map(_.cursor.x), Some(106f))
    scene.key(Key.Home)
    assertEquals(scene.editor.map(_.cursor.x), Some(12f))
    scene.move(Point(22, 20))
    scene.press(primary)
    scene.move(Point(42, 20))
    scene.release(primary)
    assertEquals(scene.selectedText, Some("bc"))
    assertEquals(scene.editor.map(_.cursor.x), Some(42f))
  }

  test("mouse selection and invalid UTF-8 delete ranges") {
    val scene = new Scene[String](Fixed)
    scene.update(controls.textField("query", "a🍵bc", "", Font(10))(identity), size)
    scene.move(Point(14, 12))
    scene.press(primary)
    scene.move(Point(34, 12))
    scene.release(primary)
    assertEquals(scene.selectedText, Some("🍵b"))
    scene.key(Key.Left)
    assertEquals(scene.key(Key.DeleteAround(0, 2)), None)
    assertEquals(scene.key(Key.DeleteAround(0, 4)), Some("abc"))
  }

  test("virtual rows mount a bounded window and support jumping to the end") {
    val scene = new Scene[String](Fixed)
    var builds = 0
    val list = lazyColumn(0 until 5000, 20)(i => s"row-$i") { i =>
      builds += 1
      box(80, 20).onClick(i)
    }.map(_.toString)
    scene.update(list, size)
    assertEquals(builds, 6)
    scene.reveal("row-4999")
    assertEquals(scene.bounds("row-4999"), Some(Rect(0, 80, size.w - scrollbarWidth, 20)))
    assertEquals(scene.bounds("row-0"), None)
    assert(builds <= 12)
    scene.requestFocus("row-4980")
    assertEquals(scene.key(Key.Enter), Some("4980"))
    scene.move(Point(40, 10))
    scene.press(primary)
    scene.wheel(100)
    assertEquals(scene.release(primary), None)
  }

  test("tab traversal mounts each following row in a long list") {
    val scene = new Scene[String](Fixed)
    val list = lazyColumn((1 to 24).toVector, 26, 4)(_.toString)(i => item(i.toString))
    scene.update(list, size)
    for (i <- 1 to 24) {
      scene.key(Key.Tab(false))
      assertEquals(scene.focused, Some(i.toString))
    }
    scene.key(Key.Tab(true))
    assertEquals(scene.focused, Some("23"))
  }

  test("scrollbar dragging captures the pointer without activating underlying rows") {
    val scene = new Scene[String](Fixed)
    val rows = lazyColumn(0 until 50, 20)(_.toString)(i => item(i.toString)).keyed("list")
    scene.update(rows, size)
    scene.move(Point(117, 10))
    assertEquals(scene.press(primary), None)
    assert(scene.capturing)
    scene.move(Point(7, 180))
    assertEquals(scene.bounds("49").map(_.bottom), Some(100f))
    assertEquals(scene.release(primary), None)
    assert(!scene.capturing)
    scene.move(Point(117, 1))
    scene.press(primary)
    scene.release(primary)
    assertEquals(scene.bounds("0").map(_.y), Some(0f))
  }

  test("PageDown scrolls a virtual list and clears focus for unmounted items") {
    val scene = new Scene[String](Fixed)
    scene.update(lazyColumn(0 until 500, 20)(_.toString)(i => item(i.toString)), size)
    scene.requestFocus("0")
    scene.key(Key.PageDown)
    assertEquals(scene.focused, None)
    assertEquals(scene.key(Key.Enter), None)
    assertEquals(scene.bounds("5").map(_.y), Some(10f))
    scene.key(Key.PageUp)
    assertEquals(scene.bounds("0").map(_.y), Some(0f))
  }

  test("dragging stops immediately when a list shrinks to fit its viewport") {
    val scene = new Scene[String](Fixed)
    scene.update(list("a", "b", "c", "d", "e").scroll("list"), size)
    scene.move(Point(118, 10))
    scene.press(primary)
    assert(scene.capturing)
    scene.update(list("a", "b").scroll("list"), size)
    assert(!scene.capturing)
    scene.move(Point(0, 99))
    assertEquals(scene.bounds("a").map(_.y), Some(0f))
    assertEquals(scene.release(primary), None)
  }

  test("only overflowing lists reserve a gutter for the scrollbar hit target") {
    val s = new Scene[String](Fixed)
    def rows(count: Int) =
      column()(Vector.fill(count)(box(0, 32))*).keyed("content").scroll("outer")
    s.update(rows(4), size)
    assertEquals(s.bounds("content").map(_.w), Some(112f))
    s.update(rows(3), size)
    assertEquals(s.bounds("content").map(_.w), Some(120f))
    s.update(lazyColumn(0 until 10, 20)(_.toString)(_ => stack()), size)
    assertEquals(s.bounds("0").map(_.w), Some(112f))
  }

  test("scrollable parents consume trackpad gestures over month selectors and volume controls") {
    val scene = new Scene[String](Fixed)
    val gain = controls.slider("level", .5f)(_ => "changed")
    val month = box(60, 30).onStep(_ => "next month").keyed("month")
    scene.update(column()(gain, month, box(0, 110)).scroll("viewport"), size)
    scene.move(Point(60, 15))
    assertEquals(scene.wheel(8), None)
    assertEquals(scene.bounds("level").map(_.y), Some(-28f))
    assertEquals(scene.wheel(8), None)
    assertEquals(scene.bounds("month").map(_.y), Some(-26f))
    scene.update(column()(gain, month).scroll("viewport"), size)
    assertEquals(scene.wheel(10), Some("changed"))
    scene.move(Point(60, 45))
    assertEquals(scene.wheel(10), Some("next month"))
  }

  test("a retained button that has scrolled out of sight cannot be activated") {
    val scene = new Scene[String](Fixed)
    scene.update(list("a", "b", "c", "d", "e", "f").scroll("items"), size)
    scene.requestFocus("a")
    scene.key(Key.PageDown)
    assert(scene.bounds("a").exists(_.bottom < 0))
    assertEquals(scene.focused, None)
    assertEquals(scene.key(Key.Enter), None)
  }

  test("arrows navigate by geometry without wrapping or activating a button") {
    val scene = new Scene[String](Fixed)
    def button(id: String) = item(id).grow()
    val panel = column(5)(
      row(5)(button("a"), button("b")).height(30),
      row(5)(button("c"), button("d")).height(30),
      item("wide").height(30),
    )
    scene.update(panel, size)
    scene.key(Key.Down)
    assertEquals(scene.focused, Some("a"))
    scene.key(Key.Right)
    scene.key(Key.Right)
    assertEquals(scene.focused, Some("b"))
    assertEquals(scene.key(Key.Down), None)
    assertEquals(scene.key(Key.Enter), Some("d"))
    scene.key(Key.Down)
    assertEquals(scene.focused, Some("wide"))
    scene.key(Key.Tab(true))
    scene.key(Key.Left)
    assertEquals(scene.key(Key.Text(" ")), Some("c"))
  }

  test("directional navigation reveals hidden rows, while sliders keep their arrows") {
    val scene = new Scene[String](Fixed)
    scene.update(list("a", "b", "c", "d", "e").scroll("items"), size)
    scene.requestFocus("c")
    scene.key(Key.Down)
    assertEquals(scene.bounds("d").map(_.bottom), Some(100f))
    val gain = controls.slider("volume", .5f)(_ => "changed")
    scene.update(column()(gain, item("button")), size)
    scene.requestFocus("volume")
    assertEquals(scene.key(Key.Down), Some("changed"))
    assertEquals(scene.focused, Some("volume"))
  }

  test("disabling a group cancels capture and removes its descendants from tab order") {
    val scene = new Scene[String](Fixed)
    def controls(enabled: Boolean) = column()(
      column()(item("previous"), item("next")).enabled(enabled),
      item("back"),
    )
    scene.update(controls(true), size)
    scene.move(Point(60, 16))
    scene.press(primary)
    assert(scene.capturing)
    scene.update(controls(false), size)
    assertEquals(scene.release(primary), None)
    assertEquals(scene.hovered, None)
    assertEquals(scene.focused, None)
    scene.key(Key.Tab(false))
    assertEquals(scene.focused, Some("back"))
    scene.update(controls(true), size)
    scene.key(Key.Tab(true))
    assertEquals(scene.focused, Some("next"))
  }

  test("preedit cursor and selection use byte offsets without editing committed text") {
    val scene = new Scene[String](Fixed)
    scene.update(controls.textField("query", "a", "Find", Font(10))(identity), size)
    scene.requestFocus("query")
    val text = "画🍵室"
    val range = Preedit.fromUtf8(text, 3, 7)
    assertEquals(range.prefix, "画")
    assertEquals(range.anchor, 3)
    assertEquals(Preedit.fromUtf8(text, 5, 5).prefix, "画")
    scene.compose(range)
    assertEquals(scene.editor.map(_.value), Some("a"))
    assertEquals(scene.editor.map(_.cursor.x), Some(24f))
    assertEquals(scene.editor.map(_.cursorBytes), Some(1))
    val hidden = Preedit.fromUtf8(text, -1, -1)
    assert(!hidden.visible)
    scene.compose(hidden)
    assertEquals(scene.editor.map(_.cursor.x), Some(44f))
    scene.compose("")
    assertEquals(scene.editor.map(_.cursor.x), Some(14f))
  }

  test("drag handles use stable drop keys, distinguish click and emit once on release") {
    val scene = new Scene[String](Fixed)
    val handle =
      item("a").dragHandle("A", Color.White)((key, side) => Some(key + ":" + side.toString))
    val rows = column()(handle, item("b").dropTarget("target"), item("c").dropTarget("other"))
    scene.update(rows.map("picked " + _), size)
    scene.move(Point(8, 12))
    assert(scene.overHandle)
    scene.press(primary)
    scene.move(Point(9, 15))
    assertEquals(scene.release(primary), Some("picked a"))
    scene.press(primary)
    scene.move(Point(8, 47))
    assert(scene.reordering && scene.capturing)
    assertEquals(scene.release(primary), Some("picked target:Before"))
    assert(!scene.reordering && !scene.capturing)
    assertEquals(scene.release(primary), None)
    scene.move(Point(8, 12))
    scene.press(primary)
    scene.move(Point(8, 90))
    assertEquals(scene.release(primary), Some("picked other:After"))
  }

  test("Escape, disabled sources, and pointer leave safely cancel reordering") {
    val scene = new Scene[String](Fixed)
    def rows(active: Boolean) = column()(
      item("source").dragHandle("Source", Color.White)((key, _) => Some(key)).enabled(active),
      item("target").dropTarget("target"),
    )
    def fullDrag(): Unit = {
      scene.update(rows(true), size)
      scene.move(Point(8, 12))
      scene.press(primary)
      scene.move(Point(8, 49))
      assert(scene.reordering)
    }
    fullDrag()
    scene.key(Key.Escape)
    assertEquals(scene.release(primary), None)
    fullDrag()
    scene.update(rows(false), size)
    assertEquals(scene.release(primary), None)
    fullDrag()
    scene.leave()
    assertEquals(scene.release(primary), None)
    assert(!scene.capturing)
  }

  test("a drag through a virtual list keeps scrolling after its handle leaves the viewport") {
    val scene = new Scene[String](Fixed)
    val list = lazyColumn(0 until 64, 25)(i => "row-" + i) { i =>
      item("item-" + i)
        .dragHandle("move", Color.White)((key, _) => Some(key))
        .dropTarget(i.toString)
    }
    scene.update(list, size)
    scene.move(Point(10, 8))
    scene.press(primary)
    scene.move(Point(10, 97))
    for (i <- 1 to 52) scene.advance(i * 16000000L)
    assert(scene.bounds("row-0").isEmpty)
    assert(scene.reordering)
    val destination = scene.release(primary)
    assert(destination.flatMap(_.toIntOption).exists(_ > 4), destination.toString)
    assert(!scene.capturing)
  }

  test("ellipsis at the start preserves output numbers and whole Unicode codepoints") {
    val font = Font(10)
    assertEquals(Fixed.fit("HEADLESS-2", font, 40, keepEnd = true), "…S-2")
    assertEquals(Fixed.fit("XX屏🖥1", font, 30, keepEnd = true), "…🖥1")
    assertEquals(Fixed.fit("HEADLESS-2", font, 40), "HEA…")
  }

  test("keyboard focus clears viewport fades without adding space at the start or end") {
    val scene = new Scene[String](Fixed)
    scene.update(list("a", "b", "c", "d", "e", "f").scroll("items").fadeEdges, size)
    scene.requestFocus("c")
    assertEquals(scene.bounds("c").map(_.bottom), Some(88f))
    scene.requestFocus("b")
    assert(scene.bounds("b").exists(_.y >= 12))
    scene.requestFocus("a")
    assertEquals(scene.bounds("a").map(_.y), Some(0f))
    scene.requestFocus("f")
    assertEquals(scene.bounds("f").map(_.bottom), Some(size.h))
  }

  test("making a control read-only cancels active presses and never enables a disabled child") {
    val scene = new Scene[String](Fixed)
    val view = column()(item("enabled"), item("off").enabled(false))
    scene.update(view, size)
    scene.move(Point(11, 11))
    scene.press(primary)
    assertEquals(scene.focused, Some("enabled"))
    scene.update(view.readOnly(true), size)
    assertEquals(scene.release(primary), None)
    assertEquals(scene.focused, None)
    scene.key(Key.Tab(false))
    assertEquals(scene.focused, None)
    scene.update(view.readOnly(false), size)
    scene.key(Key.Tab(true))
    assertEquals(scene.focused, Some("enabled"))
  }

  test("paragraphs reserve their line budget without widening a constrained column") {
    val scene = new Scene[String](Fixed)
    val caption = paragraph("A long service description", Font(12), Color.White, 2).keyed("detail")
    scene.update(column(4)(caption, item("next")), size)
    assertEquals(scene.bounds("detail"), Some(Rect(0, 0, 120, 34)))
    assertEquals(scene.bounds("next").map(_.y), Some(38f))
    intercept[IllegalArgumentException](paragraph("text", Font(), Color.White, 0))
  }

  test("a short press rebounds even between callbacks while the hit area stays fixed") {
    val n = new Node(controls.button("key", "click")(box(40, 30)), Fixed)
    n.arrange(size.bounds)
    n.press()
    assert(n.advance(0, None, None, true))
    assert(n.depression > 0)
    n.advance(87000000, None, None, true)
    assert(n.depression < 0)
    assertEquals(n.shown, size.bounds)
    assert(!n.advance(500000000, None, None, true))
    assertEquals(n.depression, 0f)
    n.press()
    assert(!n.advance(510000000, None, None, false))
    assertEquals(n.depression, 0f)
  }

  test("switch thumb has a small overshoot and settles") {
    val n = new Node(controls.switchTrack(false), Fixed)
    n.reconcile(controls.switchTrack(true))
    n.advance(0, None, None, true)
    n.advance(110000000, None, None, true)
    assert(n.value > 1 && n.value < 1.06f)
    assert(!n.advance(700000000, None, None, true))
    assertEquals(n.value, 1f)
  }

  test("tabs move horizontally, settings siblings vertically and Back reverses the direction") {
    val s = new Scene[String](Fixed)
    def page(depth: Int, i: Int, vertical: Boolean, now: Long) = {
      s.update(stack(item("button")).page(depth, i, vertical), size)
      s.advance(now)
      s.paintedBounds("button").get
    }
    val start = page(0, 0, false, 0)
    val right = page(0, 1, false, 1000000)
    assert(right.x > start.x && right.y == start.y)
    s.advance(50000000)
    val midway = s.paintedBounds("button").get
    assert(midway.x > start.x && midway.x < right.x)
    assertEquals(page(0, 1, false, 500000000), start)
    val below = page(0, 2, true, 510000000)
    assert(below.y > start.y && below.x == start.x)
    assert(page(1, 2, true, 700000000).x > start.x)
    assert(page(0, 2, true, 900000000).x < start.x)
  }

  test("keyed results track a reflow, use painted hit targets and scroll without lag") {
    val s = new Scene[String](Fixed)
    def rows(ids: String*) =
      lazyColumn(ids.toIndexedSeq, 30)(identity)(item).selection(1, Color.White).keyed("list")
    s.update(rows("a", "b", "c"), size)
    s.advance(0)
    s.update(rows("x", "a", "b", "c", "d", "e"), size)
    s.advance(1000000)
    assertEquals(s.paintedBounds("b").get.y, 30f)
    s.advance(20000000)
    val box = s.paintedBounds("b").get
    assert(box.y > 30 && box.y < 60)
    s.move(Point(10, box.y + 7))
    s.press(primary)
    assertEquals(s.release(primary), Some("b"))
    s.advance(600000000)
    s.wheel(10)
    s.advance(610000000)
    assertEquals(s.paintedBounds("b").get.y, 25f)
  }

  test("selection background retargets continuously and snaps with animations off") {
    def view(i: Int) =
      lazyColumn(Vector("a", "b", "c"), 30)(identity)(item).selection(i, Color.White)
    val n = new Node(view(0), Fixed)
    def step(i: Int, now: Long, enabled: Boolean = true) = {
      n.reconcile(view(i))
      n.arrange(size.bounds)
      n.advance(now, None, None, enabled)
      n.selectionY.get
    }
    assertEquals(step(0, 0), 0f)
    assertEquals(step(2, 1000000), 0f)
    val mid = step(2, 40000000)
    assert(mid > 0 && mid < 60)
    assertEquals(step(1, 40000000), mid)
    assertEquals(step(1, 41000000, false), 30f)
  }
}
