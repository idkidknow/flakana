package waike.config

import io.github.edadma.toml.{TomlParser, TomlValue}
import scala.util.control.NonFatal
import ujson.Value

/** Quoted connector and palette names can contain dots. Keep them out of schema paths. */
private[config] object ConfigFile {
  import TomlValue.*
  private def value(v: TomlValue): Value = v match {
    case Str(s) => ujson.Str(s)
    case Bool(b) => ujson.Bool(b)
    case Num(n) => ujson.Num(n.toDouble)
    case Arr(items) => ujson.Arr.from(items.map(value))
    case Obj(items) => ujson.Obj.from(items.iterator.map((k, v) => k -> value(v)))
    case _ => throw new IllegalArgumentException("unsupported TOML value")
  }

  private def table(path: String, data: TomlValue): Map[String, TomlValue] = data match {
    case Obj(items) => items
    case _ => throw new IllegalArgumentException(s"$path: expected a table")
  }

  private def read(
      start: Preferences,
      prefix: String,
      root: Map[String, TomlValue],
      schema: Vector[Field[?]],
  ): Preferences = {
    val sections = schema.map(_.key.takeWhile(_ != '.')).toSet
    val entries = root.iterator.flatMap { (section, data) =>
      require(sections(section), s"unknown section '$prefix$section'")
      table(prefix + section, data).iterator.map((k, v) => s"$section.$k" -> v)
    }.toMap -- Fields.retired
    entries.keySet.diff(schema.map(_.key).toSet).headOption.foreach { key =>
      throw new IllegalArgumentException(s"unknown setting '$prefix$key'")
    }
    // A declaration equal to a built-in value still belongs to the file.
    val initial = if (prefix.isEmpty) start.copy(declared = entries.keySet) else start
    schema.foldLeft(initial) { (p, f) =>
      entries.get(f.key).fold(p) { data =>
        try f.read(p, value(data))
        catch {
          case NonFatal(e) =>
            val detail = Option(e.getMessage).filter(_.startsWith("[")).getOrElse("")
            throw new IllegalArgumentException(
              s"$prefix${f.key}$detail: expected ${f.codec.expected}",
              e,
            )
        }
      }
    }
  }

  def parse(input: String): Preferences = {
    val root =
      TomlParser.parse(input).fold(error => throw new IllegalArgumentException(error), _.root)
    val global =
      read(Preferences.from(Settings()), "", root - "outputs", Fields.global ++ Fields.defaults.all)
    val profiles = root.get("outputs").fold(Map.empty[String, TomlValue])(table("outputs", _))
    val parsed = profiles
      .foldLeft(global) { case (p, (name, data)) =>
        require(Fields.connector(name), s"outputs.$name: expected a connector name")
        read(p, s"outputs.$name.", table(s"outputs.$name", data), Fields.output(name).all)
      }
    parsed.copy(base = parsed.settings)
  }
}

private[waike] object Overrides {
  private def quote(s: String) = ujson.write(ujson.Str(s)).replace("\u007f", "\\u007F")
  private def literal(v: Value): String = v match {
    case ujson.Str(s) => quote(s)
    case ujson.Num(n) => n.toInt.toString
    case ujson.Arr(xs) => xs.map(literal).mkString("[", ", ", "]")
    case ujson.Obj(xs) =>
      xs.iterator.map((k, v) => s"${quote(k)} = ${literal(v)}").mkString("{ ", ", ", " }")
    case _ => v.bool.toString
  }

  private def assignments(header: String, values: Iterable[(String, Value)]): String = {
    val lines = values.iterator.map { (key, value) =>
      val result = value match {
        case ujson.Arr(items) if items.map(_.str.length).sum > 90 =>
          items.map(literal).mkString("[\n  ", ",\n  ", ",\n]")
        case _ => literal(value)
      }
      s"$key = $result"
    }
    (Iterator(header) ++ lines).mkString("\n")
  }

  def toml(p: Preferences, full: Boolean = false): String = {
    val fields =
      if (full)
        Fields.global ++ Fields.defaults.all ++
          p.allOutputs.toVector.sorted.flatMap(n => Fields.output(n).all.filterNot(_.inherited(p)))
      else p.differences(p.configured)
    render(p, fields)
  }

  def render(p: Preferences, fields: Vector[Field[?]]): String = {
    def section(f: Field[?]): String =
      f.output.filter(_.nonEmpty).fold("")(n => "outputs." + quote(n) + ".") + f.key.takeWhile(
        _ != '.'
      )
    fields
      .groupBy(section)
      .toVector
      .sortBy(_._1)
      .flatMap { (title, items) =>
        val tables = Vector.newBuilder[String]
        val simple = Vector.newBuilder[(String, Value)]
        val comments = Vector.newBuilder[String]
        items.foreach { f =>
          val key = f.key.split('.').last
          if (f.inherited(p)) comments += s"# Remove $key to inherit the default"
          else
            f.encoded(p) match {
              case ujson.Obj(values) if f.key == "bar.modules" =>
                tables += assignments(s"[$title.$key]", values)
              case ujson.Obj(values) if f == Fields.palettes && values.nonEmpty =>
                values.foreach { (id, data) =>
                  tables += assignments(s"[$title.$key.${quote(id)}]", data.obj)
                }
              case ujson.Obj(values) if f == Fields.fixedOutputs && values.nonEmpty =>
                tables += assignments(s"[$title.$key]", values.map((id, v) => quote(id) -> v))
              case ujson.Arr(rows) if rows.nonEmpty && rows.head.objOpt.isDefined =>
                rows.foreach(row => tables += assignments(s"[[$title.$key]]", row.obj))
              case value => simple += key -> value
            }
        }
        val values = simple.result()
        val notes = comments.result()
        val parent = Option.when(values.nonEmpty || notes.nonEmpty)(
          (assignments(s"[$title]", values) +: notes).mkString("\n")
        )
        parent.toVector ++ tables.result()
      }
      .mkString("\n\n")
  }
}
