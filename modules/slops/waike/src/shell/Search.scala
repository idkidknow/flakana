package waike.shell

import java.util.Locale
import waike.desktop.{Application, Applications, Desktop, Window, Workspace}

/** Capture before the layer takes keyboard focus. Current and recent are stable for this popup. */
final case class WindowFocus(current: Option[Long], times: Map[Long, Long]) {
  // The initial snapshot may arrive after the popup opens. Keep the first timestamp
  // observed for each live window and forget closed IDs, including on disconnect.
  def observe(desktop: Desktop): WindowFocus =
    if (times.isEmpty) WindowFocus.capture(desktop)
    else {
      val live = desktop.windows.iterator.map(w => w.id -> times.getOrElse(w.id, w.lastFocus)).toMap
      WindowFocus(current.filter(live.contains), live)
    }
}

object WindowFocus {
  def capture(desktop: Desktop): WindowFocus =
    WindowFocus(
      desktop.windows.find(_.focused).map(_.id),
      desktop.windows.iterator.map(w => w.id -> w.lastFocus).toMap,
    )
}

final case class Result(
    id: String,
    name: String,
    detail: String,
    icon: Option[String],
    action: Message,
    symbol: String = "",
    count: Int = 0,
    child: Boolean = false,
    launch: Option[Message.Launch] = None,
    glyph: Option[String] = None,
    section: String = "",
) {
  def expandable: Boolean = count > 1
  def disclosure: String = "windows-" + key

  // Key the mounted button by its target too, so a press cannot finish on a replacement.
  def key: String = action match {
    case Message.Window(w) => s"result-$id/$w/" + launch.fold("")(_.id)
    case _ if glyph.nonEmpty => "tool-" + id
    case _ => "result-" + id
  }
}

private[shell] object Search {
  def results(state: Model, popup: Popup): Vector[Result] = {
    val text = popup.query.trim
    popup.panel match {
      case Panel.Home if popup.homeCards => Vector.empty
      case Panel.Launcher | Panel.Home | Panel.Tools if text.startsWith(">") =>
        Applications.filter(state.shortcuts, text.tail).map(entry)
      case Panel.Launcher => Applications.filter(state.launcher, text).map(entry)
      case Panel.Tools if popup.groupedActions => grouped(state)
      case Panel.Home | Panel.Windows | Panel.Tools => new Search(state, popup, text).rows
      case _ => Vector.empty
    }
  }

  private def grouped(state: Model): Vector[Result] = {
    val actions = new HubActions(state)
    val words = state.labels
    def section(title: String, rows: Vector[Result]): Vector[Result] =
      if (rows.isEmpty) rows else rows.updated(0, rows.head.copy(section = title))
    section(words("Custom shortcuts", "自定义快捷方式"), state.shortcuts.map(entry)) ++
      section(words("Desktop actions", "桌面操作"), actions.desktop.map(_.result)) ++
      section(words("Open panels", "打开面板"), actions.panels.map(_.result))
  }

  private def entry(a: Application): Result = {
    val detail = if (a.generic.nonEmpty && a.generic != a.name) a.generic else a.command
    val launch: Message.Launch = Message.Launch(a.id)
    val action = a.shortcut.fold[Message](launch)(s => Message.Run(s.command))
    val symbol = a.shortcut
      .fold(a.id.stripSuffix(".desktop"))(s => if (s.icon.nonEmpty) s.icon else a.command)
    Result(
      a.id,
      a.name,
      detail,
      a.icon,
      action,
      symbol,
      launch = Option.when(a.shortcut.isEmpty)(launch),
    )
  }
}

private[shell] final class Search(state: Model, popup: Popup, text: String) {
  private val labels = state.labels
  private val words = text.toLowerCase(Locale.ROOT).split("\\s+").filter(_.nonEmpty).toList
  private lazy val focus = popup.focus.getOrElse(WindowFocus.capture(state.desktop))
  private lazy val spaces = state.desktop.workspaces.iterator.map(s => s.id -> s).toMap
  private def space(w: Window): Option[Workspace] = w.workspace.flatMap(spaces.get)
  private def current(w: Window): Boolean = focus.current.contains(w.id)

  // Apply this order only to equal text matches. It also determines the first child of a group.
  private lazy val windows = state.desktop.windows.sortBy { w =>
    (current(w), !space(w).exists(_.output == popup.output), -focus.times.getOrElse(w.id, 0L), w.id)
  }
  private lazy val order = windows.iterator.zipWithIndex.map((w, i) => w.id -> i).toMap
  private lazy val owners =
    windows.iterator.map(_.app).toSet.iterator.map(a => a -> state.appFor(a)).toMap

  private def location(w: Window): String =
    space(w).fold("") { s =>
      if (s.output.isEmpty || s.output == popup.output) labels.workspace(s)
      else s"${labels.workspace(s)}  ·  ${s.output}"
    }

  private def parts(values: String*): String = values.filter(_.nonEmpty).mkString("  ·  ")

  private def window(w: Window, child: Boolean = false): Result = {
    val app = owners(w.app)
    val name = app.fold(w.app)(_.name)
    val title =
      if (w.title.nonEmpty) w.title
      else if (name.nonEmpty) name
      else labels(s"Window ${w.id}", s"窗口 ${w.id}")
    val status = if (current(w)) labels("Current", "当前") else ""
    Result(
      s"window-${w.id}",
      title,
      parts(status, if (title == name) "" else name, location(w)),
      app.flatMap(_.icon),
      Message.Window(w.id),
      w.app,
      child = child,
      launch = app.map(a => Message.Launch(a.id)),
    )
  }

  private def scoreWindow(w: Window, terms: List[String]): Int = {
    val title = w.title.toLowerCase(Locale.ROOT)
    val workspace = space(w)
    val appId = w.app.toLowerCase(Locale.ROOT)
    val score = terms.foldLeft(0) { (sum, word) =>
      if (sum < 0) -1
      else if (title == word) sum + 160
      else if (title.startsWith(word)) sum + 120
      else if (title.contains(word)) sum + 85
      else if (
        workspace.exists(s =>
          s.output.equalsIgnoreCase(word) || s.index.toString == word ||
            labels.workspace(s).toLowerCase(Locale.ROOT).contains(word)
        )
      ) sum + 65
      else if (popup.panel == Panel.Windows && appId.contains(word)) sum + 40
      else if (word.length >= 3) {
        val fuzzy = Applications.fuzzy(word, title)
        if (fuzzy < 0) -1 else sum + fuzzy
      } else -1
    }
    if (score < 0 || terms.size < 2) score
    else {
      val phrase = terms.mkString(" ")
      if (title == phrase) score + 60
      else if (title.startsWith(phrase)) score + 30
      else if (title.contains(phrase)) score + 15
      else score
    }
  }

  private case class Hit(
      score: Int,
      rank: Int,
      row: Result,
      children: Vector[Window] = Vector.empty,
  )
  private def groupHits(id: String, members: Vector[Window]): Vector[Hit] = {
    val first = members.head
    val app = owners(first.app)
    val raw = first.app.toLowerCase(Locale.ROOT)
    def identity(word: String): Int = app match {
      case Some(a) => a.identityScore(word)
      case None if raw == word => 110
      case None if raw.contains(word) => 65
      case _ => -1
    }
    val (matched, remaining) = words.partition(word => identity(word) >= 0)
    val base = matched.map(identity).sum
    val flat = popup.panel == Panel.Windows
    // A repeated browser name in the title must not change the default window.
    // Only terms left unexplained by the app require a particular window.
    val direct =
      if (flat || remaining.nonEmpty)
        members.map(w => w -> scoreWindow(w, remaining)).filter(_._2 >= 0)
      else Vector.empty
    if (flat || direct.nonEmpty) {
      direct.map { (w, score) => Hit(base + score, order(w.id), window(w)) }
    } else {
      // Keywords and fuzzy app hits are a fallback when no window matches.
      val score = if (remaining.isEmpty) base else app.fold(-1)(_.score(words))
      if (score < 0) Vector.empty
      else {
        val verb = if (current(first)) labels("Current", "当前") else labels("Switch", "切换")
        val row = Result(
          id,
          app.fold(first.app)(_.name),
          parts(verb, location(first), first.title),
          app.flatMap(_.icon),
          Message.Window(first.id),
          first.app,
          count = members.size,
          launch = app.map(a => Message.Launch(a.id)),
        )
        Vector(Hit(score, order(first.id), row, members))
      }
    }
  }

  def rows: Vector[Result] = {
    val hits = Vector.newBuilder[Hit]
    val groups =
      if (popup.panel == Panel.Tools) Map.empty[String, Vector[Window]]
      else windows.groupBy(w => owners(w.app).fold("raw/" + w.app.toLowerCase(Locale.ROOT))(_.id))
    groups.foreach { (id, members) => hits ++= groupHits(id, members) }
    if (popup.panel != Panel.Windows) {
      val home = popup.panel == Panel.Home
      val entries = if (home) state.launcher else state.shortcuts
      entries.foreach { a =>
        if (!groups.contains(a.id)) {
          val score = a.score(words)
          if (score >= 0) {
            val row = Search.entry(a)
            val verb = if (a.shortcut.isEmpty) labels("Launch", "启动") else labels("Run", "运行")
            hits += Hit(
              score,
              Int.MaxValue,
              if (home) row.copy(detail = parts(verb, row.detail)) else row,
            )
          }
        }
      }
      // Stable ties keep launches and user shortcuts ahead of built-in actions.
      val actions = new HubActions(state)
      (actions.desktop ++ actions.panels).foreach { item =>
        val score = item.score(words)
        if (score >= 0) hits += Hit(score, Int.MaxValue, item.result)
      }
    }
    hits.result().sortBy(h => (-h.score, h.rank)).flatMap { hit =>
      if (hit.row.expandable && popup.openGroup.contains(hit.row.id))
        hit.row +: hit.children.map(w => window(w, child = true))
      else Vector(hit.row)
    }
  }
}
