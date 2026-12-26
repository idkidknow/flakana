package waike.graphics

import munit.FunSuite
import java.nio.file.Paths
import waike.bindings.Skia.{sk_image_ref, sk_image_unref}
import waike.config.{Background, Transitions}
import waike.desktop.bus.Pixmap
import waike.shell.WallpaperTransition
import waike.ui.Palette

class WallpaperSuite extends FunSuite {
  test("two full stacks of banners stay cached independently of tray icons and stale images") {
    val pictures = new BitmapCache(Graphics.pictureBudget)
    val tray = new BitmapCache(Graphics.iconBudget)
    val icon = Pixmap(256, 256, new Array[Int](256 * 256))
    val stack = Vector.fill(8)(Pixmap(480, 480, new Array[Int](480 * 480)))
    val extra = stack.head.copy()
    val replacement = stack.head.copy(argb = new Array[Int](480 * 480))
    try {
      val iconHandle = tray(icon)
      val handles = stack.map(p => pictures(p))
      stack.zip(handles).foreach { (p, handle) => assert(pictures(p) == handle) }
      // Hold a separate reference so the allocator cannot reuse a released address.
      val old = handles.head
      sk_image_ref(old)
      try {
        pictures(extra)
        pictures(replacement)
        assert(pictures(stack.head) != old)
      } finally sk_image_unref(old)
      val stale = pictures(extra)
      sk_image_ref(stale)
      try {
        val current = pictures(replacement)
        pictures.retain(Iterator(replacement))
        assert(pictures(replacement) == current)
        assert(pictures(extra) != stale)
      } finally sk_image_unref(stale)
      assert(tray(icon) == iconHandle)
    } finally {
      pictures.clear()
      tray.clear()
    }
  }

  test(
    "shared images wait for both configure events and merge physical dimensions in either order"
  ) {
    val demand = new WallpaperImages.DesktopDemand
    val wide = Size(2560, 1440)
    val tall = Size(1080, 1920)
    for ((first, second) <- List(wide -> tall, tall -> wide)) {
      demand.begin()
      demand.retain("wall", first)
      demand.retain("wall", Size(0, 0))
      assertEquals(demand.next(0L)((_, _) => true), None)
      assertEquals(demand.deadline, 50000000L)
      demand.begin()
      demand.retain("wall", second)
      demand.retain("wall", first)
      assertEquals(demand.next(1L)((_, _) => true), Some("wall" -> Size(2560, 1920)))
      assertEquals(demand.deadline, Long.MaxValue)
      assertEquals(demand.next(2L)((_, _) => false), None)
    }
  }

  test("a missing configure neither blocks other files nor renews its deadline") {
    val demand = new WallpaperImages.DesktopDemand
    val size = Size(1920, 1080)
    def waiting(): Unit = {
      demand.begin()
      demand.retain("shared", Size(0, 0))
      demand.retain("shared", size)
    }
    waiting()
    demand.retain("other", size)
    assertEquals(demand.next(1L)((_, _) => true), Some("other" -> size))
    waiting()
    assertEquals(demand.next(50000000L)((_, _) => true), None)
    assertEquals(demand.deadline, 50000001L)
    waiting()
    assertEquals(demand.next(50000001L)((_, _) => true), Some("shared" -> size))
    assertEquals(demand.deadline, Long.MaxValue)
    demand.begin()
    demand.retain("replacement", size)
    assertEquals(demand.next(50000002L)((_, _) => true), Some("replacement" -> size))
    assert(!demand.contains("shared"))
    waiting()
    assertEquals(demand.next(60000000L)((_, _) => true), None)
    demand.begin()
    demand.retain("shared", size)
    assertEquals(demand.next(60000001L)((_, _) => true), Some("shared" -> size))
  }

  test("GPU maintenance runs once after the last draw or window release") {
    val cleanup = new waike.platform.IdleCleanup
    var calls = 0
    def poll(now: Long) = cleanup.poll(now) { calls += 1 }
    assertEquals(poll(0L), Long.MaxValue)
    cleanup.schedule(0L)
    assertEquals(poll(100L), 3000000000L)
    cleanup.schedule(2000000000L)
    assertEquals(poll(3000000000L), 5000000000L)
    assertEquals(calls, 0)
    assertEquals(poll(5000000000L), Long.MaxValue)
    assertEquals(poll(6000000000L), Long.MaxValue)
    assertEquals(calls, 1)
  }

  test("a cover raster accounts for both physical dimensions and never upscales its source") {
    assertEquals(WallpaperImages.coverEdge(4047, 2160, Size(1440, 900)), 1687)
    assertEquals(WallpaperImages.coverEdge(4047, 2160, Size(3840, 2160)), 4047)
    assertEquals(WallpaperImages.coverEdge(1920, 1080, Size(1080, 1920)), 1920)
    assertEquals(WallpaperImages.coverEdge(2160, 3840, Size(900, 1440)), 1600)
    assertEquals(WallpaperImages.coverEdge(640, 480, Size(2560, 1440)), 640)
  }

  test("switching faster than the decoder keeps the current wallpaper and skips stale work") {
    val transition = new WallpaperTransition
    var available = Set("/first")
    var retained = Set.empty[String]
    def update(path: String, transitions: Transitions = Transitions.default): Boolean = {
      retained = Set.empty
      val image = Background.Image(Paths.get(path))
      transition.update(
        Some(image -> Palette()),
        transitions,
        12,
        file => {
          retained += file
          available(file)
        },
      )
    }
    assert(update("/first"))
    assert(!update("/second"))
    assertEquals(retained, Set("/first", "/second"))
    available += "/second"
    assert(!update("/third"))
    assertEquals(retained, Set("/first", "/third"))
    available += "/third"
    assert(update("/third"))
    assertEquals(retained, Set("/first", "/third"))
    assert(update("/second"))
    assertEquals(retained, Set("/third", "/second"))
    update("/second", Transitions.none)
    assertEquals(retained, Set("/second"))
    assert(!update("/second"))
    assert(transition.update(None, Transitions.none, 12, _ => fail("retained after disconnect")))
  }

  test("a thumbnail cache releases replaced and evicted handles exactly once") {
    var released = Vector.empty[Int]
    val cache = new Cache[String, Int](3, 9, _.toLong)(id => released = released :+ id)
    cache.put("a", 3)
    cache.put("b", 4)
    assertEquals(cache.get("a"), Some(3))
    cache.put("c", 5)
    assertEquals(released, Vector(4))
    cache.put("a", 1)
    assertEquals(released, Vector(4, 3))
    assertEquals(cache.get("b"), None)
    cache.clear()
    assertEquals(released, Vector(4, 3, 5, 1))
  }
}
