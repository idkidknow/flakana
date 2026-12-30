package waike.shell.preferences

import waike.config.Field
import waike.shell.{Doctor, Icons}
import waike.shell.Doctor.Status
import waike.shell.preferences.Edit.*
import waike.ui.View
import waike.ui.View.*

private[preferences] final class DiagnosticsPage(form: Form) {
  import form.*

  private def heading(status: Status) = status match {
    case Status.Warning => words("Needs attention", "需要处理")
    case Status.Unknown => words("Could not verify", "暂时无法确认")
    case Status.Ok => words("Passed", "检查通过")
    case Status.Disabled => words("Disabled", "已关闭")
    case Status.Skipped => words("Not applicable", "不适用")
  }

  private def markStatus(status: Status) = status match {
    case Status.Warning => icon(Icons.info, 17, p.warm)
    case Status.Unknown => icon(Icons.clock, 17, p.muted)
    case Status.Ok => icon(Icons.check, 17, p.accent)
    case _ => icon(Icons.minus, 17, p.muted)
  }

  private def item(check: Doctor.Check, id: String): View[Edit] = {
    val target = check.target.map {
      case page: Page => page -> Navigate(page)
      case field: Field[?] =>
        val page = Page.containing(field)
        page -> Navigate(page, Some(field.key))
    }
    val textWidth = width - inset * 2 - 17 - 10 - (if (target.isDefined) 26 else 0)
    val detail = paragraph(check.detail, small, p.muted, 5, measureAt = Some(textWidth))
    val text = column(2)(label(check.title, body, p.text), detail).wrapHeight.grow()
    val arrow = target.map(_ => icon(Icons.right, 16, p.muted))
    val content = row(10)((Vector(markStatus(check.status), text) ++ arrow)*).pad(inset, 9)
    target.fold(content.keyed(id)) { (section, event) =>
      val page = Catalog.page(section)(words)
      widgets
        .button(id, event, fillRow = true)(content)
        .tip(words(s"Show in $page", s"在「$page」中查看"))
    }
  }

  private def groupView(status: Status, checks: Vector[Doctor.Check], expanded: Set[Status]) = {
    val id = "checks-" + status.code
    val open = status.attention || expanded(status)
    val rows =
      if (!open) Vector.empty
      else
        checks.zipWithIndex.map { (check, i) =>
          item(check, s"$id-$i")
        }
    val count = label(checks.size.toString, body, p.muted)
    if (status.attention)
      column(7)(
        row(8)(section(heading(status)).grow(), count),
        buttonGroup(rows*),
      )
    else {
      val toggle = widgets
        .button(id, ToggleChecks(status), fillRow = true)(
          row(10)(
            markStatus(status),
            label(heading(status), body, p.text).grow(),
            count,
            icon(if (open) Icons.up else Icons.down, 16, p.muted),
          ).pad(inset, 0)
        )
        .height(46)
      buttonGroup((toggle +: rows)*)
    }
  }

  def view: View[Edit] = {
    val busy = editor.diagnosis.pending.nonEmpty
    val result = editor.report
    val total = result.fold(0)(_.checks.count(_.status.attention))
    val summary =
      if (busy) words("Checking…", "正在检查…")
      else if (result.isEmpty) words("Check failed", "检查失败")
      else if (total == 0) words("No problems found", "未发现问题")
      else words(s"To review · $total", s"有 $total 项待查看")
    val refresh = words("Check again", "重新检查")
    val copy = words(
      "Copy full report without paths or command arguments  ·  Ctrl+C",
      "复制完整报告，省略路径和命令参数  ·  Ctrl+C",
    )
    val tools = row(8)(
      label(summary, body, if (total > 0 || (!busy && result.isEmpty)) p.warm else p.muted).grow(),
      symbol("check-again", Icons.reset, Diagnose, refresh, titleButton, p.text, p.surface)
        .enabled(!busy),
      copyControl(
        "copy-report",
        CopyTarget.Report,
        copy,
        if (narrow) "" else words("Copy report", "复制报告"),
      )
        .enabled(result.isDefined),
    )
    val content = editor.diagnosis match {
      case Diagnosis.Complete(report, expanded) =>
        val groups = report.groups.map((status, checks) => groupView(status, checks, expanded))
        scroll(column(gap)(groups*))
      case Diagnosis.Failed => empty(Icons.info, words("Please try again", "请重新检查")).grow()
      case _ => box(0, 0).grow()
    }
    column(gap)(tools, content).grow()
  }
}
