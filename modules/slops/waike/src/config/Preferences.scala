package waike.config

import scala.util.Try
import ujson.Value

final case class GuiSettings(
    remember: Boolean = true,
    fixed: Set[String] = Set.empty,
    outputs: Map[String, Set[String]] = Map.empty,
) {
  def lockRule(key: String, output: Option[String]): Option[LockRule] = {
    val section = key.takeWhile(_ != '.')
    def find(keys: Set[String], scope: Option[String]): Option[LockRule] =
      if (keys(section)) Some(LockRule(section, scope))
      else if (keys(key)) Some(LockRule(key, scope))
      else None
    find(fixed, None)
      .orElse(output.flatMap(outputs.get).flatMap(find(_, output)))
      .orElse(
        Option
          .when(key == "theme.palettes" && fixed("theme.preset"))(LockRule("theme.preset", None))
      )
  }
  def locked(key: String, output: Option[String] = None): Boolean = lockRule(key, output).nonEmpty
}
final case class LockRule(key: String, output: Option[String])

/** Save all three groups together so a TOML edit cannot duplicate a module across groups. */
enum Group {
  case Start, Center, End
}

final case class Groups(start: Vector[Module], center: Vector[Module], end: Vector[Module]) {
  def apply(section: Group): Vector[Module] = section match {
    case Group.Start => start
    case Group.Center => center
    case Group.End => end
  }
  private def updated(section: Group, entries: Vector[Module]): Groups = section match {
    case Group.Start => copy(start = entries)
    case Group.Center => copy(center = entries)
    case Group.End => copy(end = entries)
  }
  def all: Vector[Module] = start ++ center ++ end
  def valid: Boolean = all.nonEmpty && all.distinct == all
  def section(m: Module): Option[Group] = Group.values.find(g => apply(g).contains(m))
  def remove(m: Module): Groups = {
    val next = section(m).fold(this)(g => updated(g, apply(g).filterNot(_ == m)))
    if (next.valid) next else this
  }
  def place(m: Module, group: Group, index: Int = Int.MaxValue): Groups = {
    val rest = section(m).fold(this)(g => updated(g, apply(g).filterNot(_ == m)))
    val list = rest(group)
    rest.updated(group, list.patch(index.max(0).min(list.size), Vector(m), 0))
  }
  def shift(m: Module, delta: Int): Groups = section(m).fold(this) { g =>
    val list = apply(g)
    val i = list.indexOf(m) + delta
    if (list.indices.contains(i)) place(m, g, i) else this
  }
  def on(b: Bar): Bar = b.copy(start = start, center = center, end = end)
}

object Groups {
  def of(b: Bar): Groups = Groups(b.start, b.center, b.end)
}

/** Resets read from the TOML baseline even when the effective settings include local edits. */
final case class Preferences(
    base: Settings,
    settings: Settings,
    declared: Set[String] = Set.empty,
) {
  lazy val configured: Preferences = copy(settings = base)
  def bar(name: String): Bar = settings.display(name)
  def allOutputs: Set[String] = base.outputs.keySet ++ settings.outputs.keySet
  def differences(other: Preferences): Vector[Field[?]] = {
    val names = (allOutputs ++ other.allOutputs).toVector.sorted
    (Fields.global ++ Fields.defaults.all ++ names.flatMap(name => Fields.output(name).all))
      .filter(_.differs(this, other))
  }
  def restore(fields: Iterable[Field[?]]): Preferences =
    fields.foldLeft(this)((p, f) => f.reset(p))

  def enforceLocks: Preferences = {
    val locked = differences(configured).filter(_.locked(this))
    if (locked.isEmpty) this
    else {
      val restored = copy(settings = settings.copy(gui = GuiSettings())).restore(locked)
      restored.copy(settings = restored.settings.copy(gui = settings.gui))
    }
  }

  /** Replay only session edits, including resets of saved overrides. Apply locks before values. */
  def reapplySession(saved: Preferences, loaded: Preferences): Preferences =
    if (this == saved) loaded
    else {
      val (policy, values) = differences(saved).partition(Fields.policy.contains)
      def replay(p: Preferences, f: Field[?]) = f.restoreEntry(p, f.snapshot(this))
      val updated = policy.foldLeft(loaded)(replay)
      values.foldLeft(if (policy.isEmpty) updated else updated.enforceLocks)(replay)
    }

  private[config] def keys(name: String): Set[String] =
    settings.profileKeys.getOrElse(
      name, {
        if (!settings.outputs.contains(name) || !base.outputs.contains(name)) Set.empty
        else Fields.output(name).all.filter(_.distinctFromDefault(configured)).map(_.key).toSet
      },
    )

  def follows(name: String, key: String): Boolean = name.nonEmpty && !keys(name)(key)

  private[config] def setBar(
      name: String,
      key: String,
      update: Bar => Bar,
      inherit: Boolean,
  ): Preferences = {
    val next = update(bar(name))
    if (name.isEmpty) {
      val outputs = settings.outputs.map { (n, current) =>
        n -> (if (follows(n, key)) update(current) else current)
      }
      copy(settings = settings.copy(bar = next, outputs = outputs))
    } else {
      val explicit = if (inherit) keys(name) - key else keys(name) + key
      val remove = explicit.isEmpty
      val profiles = if (remove) settings.outputs - name else settings.outputs.updated(name, next)
      val original = configured.keys(name)
      val pins =
        if (remove || (original == explicit && !base.profileKeys.contains(name)))
          settings.profileKeys - name
        else settings.profileKeys.updated(name, explicit)
      copy(settings = settings.copy(outputs = profiles, profileKeys = pins))
    }
  }
}

object Preferences {
  def from(base: Settings): Preferences = Preferences(base, base)
}

private[config] final case class Codec[A](
    encode: A => Value,
    decode: Value => A,
    valid: A => Boolean,
    expected: String = "a valid value",
)

/** Missing connector values are represented by null only in local state. In TOML they are omitted.
 *  This keeps inherited changes out of the review list and the next saved snapshot.
 */
final class Field[A] private[config] (
    val key: String,
    val output: Option[String],
    val get: Preferences => A,
    write: (Preferences, A) => Preferences,
    val codec: Codec[A],
    default: Option[Bar => A] = None,
    follow: Option[Preferences => Preferences] = None,
) {
  def locked(p: Preferences): Boolean = p.settings.gui.locked(key, output)
  def accepts(value: A): Boolean = codec.valid(value)
  private[config] def distinctFromDefault(p: Preferences): Boolean =
    default.exists(_(p.settings.bar) != get(p))
  def inherited(p: Preferences): Boolean =
    output.exists(p.follows(_, key))
  def inherit(p: Preferences): Preferences =
    if (locked(p)) p else follow.fold(p)(_(p))
  def pin(p: Preferences): Preferences =
    if (locked(p) || !inherited(p)) p else write(p, get(p))
  // Matching the default is still an independent choice. Only inherit/reset removes the pin.
  def set(p: Preferences, value: A): Preferences =
    if (locked(p) || value == get(p) || !accepts(value)) p else write(p, value)
  def differs(a: Preferences, b: Preferences): Boolean =
    if (inherited(a)) !inherited(b) else inherited(b) || get(a) != get(b)
  def changed(p: Preferences): Boolean = differs(p, p.configured)
  def copyFrom(p: Preferences, other: Preferences): Preferences = set(p, get(other))
  def reset(p: Preferences): Preferences =
    if (inherited(p.configured)) inherit(p)
    else if (locked(p)) p
    else write(p, get(p.configured))
  def matches(other: Field[?]): Boolean = key == other.key && output == other.output

  private[config] def encoded(p: Preferences): Value =
    if (inherited(p)) ujson.Null else codec.encode(get(p))
  private[config] def read(p: Preferences, data: Value): Preferences = {
    val a = codec.decode(data)
    require(accepts(a), codec.expected)
    val result = write(p, a)
    require(get(result) == a, codec.expected)
    result
  }
  private[config] def snapshot(p: Preferences): Value = {
    val data = ujson.Obj("base" -> codec.encode(get(p.configured)), "value" -> encoded(p))
    if (output.exists(_.nonEmpty)) data("inherited") = inherited(p.configured)
    data
  }
  private[config] def entry(p: Preferences): Option[Value] =
    Option.when(changed(p) && !locked(p))(snapshot(p))
  private[config] def restoreEntry(p: Preferences, data: Value): Preferences =
    Try {
      val base = data("base")
      val normalized = if (key == "bar.modules") codec.encode(codec.decode(base)) else base
      if (
        locked(p) || normalized != codec.encode(get(p.configured)) ||
        data.obj.get("inherited").exists(_.bool != inherited(p.configured))
      ) p
      else if (data("value") == ujson.Null) inherit(p)
      else read(p, data("value"))
    }.getOrElse(p)
}
