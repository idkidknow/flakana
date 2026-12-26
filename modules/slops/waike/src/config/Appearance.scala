package waike.config

import java.nio.file.Path
import waike.graphics.Color
import waike.graphics.Color.rgb
import waike.ui.Palette

enum Tone(val get: Palette => Color, val set: (Palette, Color) => Palette) {
  case Base extends Tone(_.base, (p, c) => p.copy(base = c))
  case Surface extends Tone(_.surface, (p, c) => p.copy(surface = c))
  case Text extends Tone(_.text, (p, c) => p.copy(text = c))
  case Muted extends Tone(_.muted, (p, c) => p.copy(muted = c))
  case Accent extends Tone(_.accent, (p, c) => p.copy(accent = c))
  case Secondary extends Tone(_.secondary, (p, c) => p.copy(secondary = c))
  case Warm extends Tone(_.warm, (p, c) => p.copy(warm = c))
  case Danger extends Tone(_.danger, (p, c) => p.copy(danger = c))

  lazy val key = toString.toLowerCase(java.util.Locale.ROOT)
}

final case class Scheme(id: String, colors: Palette)

object Scheme {
  private def preset(
      name: String,
      base: Int,
      surface: Int,
      text: Int,
      muted: Int,
      accent: Int,
      secondary: Int,
      warm: Int,
      danger: Int,
  ): Scheme = Scheme(
    name,
    Palette(
      rgb(base),
      rgb(surface),
      rgb(text),
      rgb(muted),
      rgb(accent),
      rgb(secondary),
      rgb(warm),
      rgb(danger),
    ),
  )

  val Midnight = Scheme("midnight", Palette())
  val Fjord =
    preset("fjord", 0x252b39, 0x333d50, 0xeceff4, 0xaebbd0, 0x88c0d0, 0xc7a6c5, 0xebcb8b, 0xed929c)
  val Dawn =
    preset("dawn", 0xf7f6fc, 0xe8e9f3, 0x222840, 0x5f6680, 0x405ca0, 0x825487, 0xa14f29, 0xa52e52)
  val Plum =
    preset("plum", 0x291f2c, 0x403043, 0xfff1f8, 0xcdb8ce, 0xffb6c8, 0xc3bcff, 0xffd099, 0xff9e94)
  val Sage =
    preset("sage", 0xf3f5e9, 0xe2eadc, 0x1a302a, 0x506555, 0x19604e, 0x525789, 0x8c511e, 0xa33750)
  val Lagoon =
    preset("lagoon", 0x0e2429, 0x19383c, 0xe6f7f1, 0x9fbfbc, 0x66e4c2, 0x84c8ff, 0xf5cf79, 0xff9784)
  val Ember =
    preset("ember", 0x251d1b, 0x392c28, 0xfff1df, 0xcdb6a6, 0xffaa70, 0xd1b1f5, 0xf5d680, 0xff908e)
  val Linen =
    preset("linen", 0xfaf4e6, 0xeee5d3, 0x312a24, 0x6d5e50, 0x984324, 0x2a6065, 0x805414, 0xa12e45)
  val Sakura =
    preset("sakura", 0xfff6f6, 0xf4e5e9, 0x382331, 0x735967, 0xa12959, 0x6f5190, 0x914c19, 0xae2d2a)

  // Adapted for labels on both Waike surfaces, including muted and alert text.
  val Mocha =
    preset("mocha", 0x1e1e2e, 0x313244, 0xcdd6f4, 0xa6adc8, 0xcba6f7, 0x89b4fa, 0xfab387, 0xf38ba8)
  val Gruvbox = preset(
    "gruvbox",
    0x1d2021,
    0x32302f,
    0xebdbb2,
    0xbdae93,
    0xfabd2f,
    0x8ec07c,
    0xfe8019,
    0xff7865,
  )
  val Dracula = preset(
    "dracula",
    0x282a36,
    0x343746,
    0xf8f8f2,
    0xabb4d5,
    0xff79c6,
    0x50fa7b,
    0xf1fa8c,
    0xff7979,
  )

  val values =
    Vector(Midnight, Fjord, Dawn, Plum, Sage, Lagoon, Ember, Linen, Sakura, Mocha, Gruvbox, Dracula)
  def named(id: String): Option[Scheme] = values.find(_.id == id)
  def validName(id: String): Boolean =
    id.nonEmpty && !id.isBlank && id == id.trim && id.length <= 64 &&
      !id.exists(Character.isISOControl(_)) && named(id).isEmpty
}

enum Background(val source: String) {
  case External extends Background("none")
  case Landscape extends Background("landscape")
  case Aurora extends Background("aurora")
  case Dunes extends Background("dunes")
  case Solid(rgb: Int) extends Background(f"#$rgb%06X")
  case Image(path: Path) extends Background(path.toString)
}

object Background {
  val defaults: Vector[Background] = Vector(External, Landscape, Aurora, Dunes)
  val scenes = Vector(Landscape, Aurora, Dunes)
  def solid(input: String): Option[Solid] = {
    val hex = input.trim.stripPrefix("#")
    Option.when(hex.length == 6 && hex.forall(c => Character.digit(c, 16) >= 0))(
      Solid(Integer.parseInt(hex, 16))
    )
  }
  def parse(source: String): Option[Background] =
    defaults.find(_.source == source).orElse {
      if (source.startsWith("#")) solid(source)
      else if (source.startsWith("/") || source.startsWith("~/"))
        scala.util.Try(Image(PictureBrowser.absolute(source))).toOption
      else None
    }
}

final case class Playlist(items: Vector[Background]) {
  def add(images: Vector[Background]): Playlist = Playlist((items ++ images).distinct)
  def remove(image: Background): Playlist = Playlist(items.filterNot(_ == image))
  def move(image: Background, index: Int): Playlist =
    if (!items.contains(image)) this
    else Playlist(remove(image).items.patch(index.max(0), Vector(image), 0))
  def sources: Vector[String] = items.map(_.source)
  def valid: Boolean = items.distinct == items && items.forall(b =>
    b != Background.External && Background.parse(b.source).contains(b)
  )
}
object Playlist {
  val default = Playlist(Background.scenes)
  def parse(sources: Vector[String]): Option[Playlist] = {
    val parsed = sources.flatMap(Background.parse)
    Option.when(parsed.size == sources.size && !parsed.contains(Background.External))(
      Playlist(parsed.distinct)
    )
  }
}

enum Transition {
  case Ink, Glass, Eclipse, Zephyr, Fireflies, Relief, Silver, Opal, Silk, Mist
  def id: String = toString.toLowerCase(java.util.Locale.ROOT)
}

final case class Transitions(selected: Set[Transition]) {
  def names: Vector[String] = Transition.values.iterator.filter(selected).map(_.id).toVector
  def toggle(style: Transition): Transitions =
    Transitions(if (selected(style)) selected - style else selected + style)
  def pick(previous: Option[Transition]): Option[Transition] =
    if (selected.size <= 1) selected.headOption
    else {
      val candidates = selected.filterNot(previous.contains).toVector
      Some(candidates(scala.util.Random.nextInt(candidates.size)))
    }
}
object Transitions {
  val none = Transitions(Set.empty)
  val default = Transitions(Set(Transition.Ink))
  val all = Transitions(Transition.values.toSet)
  def parse(names: Iterable[String]): Option[Transitions] = {
    val values = names.flatMap(n => Transition.values.find(_.id.equalsIgnoreCase(n)))
    Option.when(values.size == names.size)(Transitions(values.toSet))
  }
}

enum PlayOrder { case Sequential, Shuffle, PingPong }
