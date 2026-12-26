package waike.examples

import munit.FunSuite
import waike.graphics.*
import waike.ui.*
import waike.ui.View.*

class ExampleSuite extends FunSuite {
  enum Msg {
    case Quiet(enabled: Boolean)
    case Volume(level: Float)
  }

  val colors = Palette()
  val widgets = new Widgets(colors)

  def sound(quiet: Boolean, level: Float): View[Msg] =
    column(12)(
      row(8)(
        label("Do not disturb", Font(14, 550), colors.text).grow(),
        widgets.switch("quiet", quiet)(Msg.Quiet.apply),
      ),
      widgets.slider("level", level)(Msg.Volume.apply),
    ).pad(16).surface(colors.surface, 18)

  test("the sound settings example retains focus across model updates") {
    val metrics = new Metrics {
      def width(text: String, font: Font) = text.length * font.size
    }
    val scene = new Scene[Msg](metrics)
    val size = Size(320, 104)
    scene.update(sound(false, .5f), size)
    scene.key(Key.Tab(false))
    assertEquals(scene.key(Key.Enter), Some(Msg.Quiet(true)))
    scene.update(sound(true, .5f), size)
    assertEquals(scene.key(Key.Enter), Some(Msg.Quiet(false)))
    scene.key(Key.Tab(false))
    assertEquals(scene.key(Key.Right), Some(Msg.Volume(.55f)))
  }
}
