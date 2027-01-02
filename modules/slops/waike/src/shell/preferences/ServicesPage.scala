package waike.shell.preferences

import java.nio.file.Path
import scala.util.Try
import waike.config.{Field, Fields, Limits, Settings}
import waike.desktop.PowerManager
import waike.graphics.*
import waike.platform.IdleAction
import waike.shell.Icons
import waike.shell.preferences.Edit.*
import waike.ui.{Insets, View}
import waike.ui.View.*

private[preferences] object ServicesPage {
  val presets = Vector(0, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200)
  val wheels = Set("hour", "minute", "second")
}

private[preferences] final class ServicesPage(form: Form) {
  import form.*

  private def integrations: View[Edit] = {
    def service(field: Field[Boolean], unavailable: String): View[Edit] = {
      toggle(field, if (state.unavailableIntegrations(field)) unavailable else "")
    }
    val list = group(
      toggle(Fields.tray),
      service(Fields.audio, words("No audio devices detected", "未检测到音频设备")),
      service(Fields.brightness, words("No backlight detected", "未检测到背光设备")),
      service(Fields.network, words("No NetworkManager data", "未收到 NetworkManager 数据")),
      toggle(Fields.media),
    )
    val diagnostic = widgets.button("diagnostics", Diagnose, p.surface, widgets.radius)(
      row(10)(
        icon(Icons.pulse, 18, p.accent),
        column(2)(
          label(words("System diagnostics", "系统诊断"), body, p.text),
          paragraph(
            words("Check services, protocols and dependencies", "检查桌面服务、协议和外部依赖"),
            small,
            p.muted,
            measureAt = Some(width - 2 * inset - 63),
          ),
        ).wrapHeight.grow(),
        icon(Icons.right, 16, p.muted),
      ).pad(inset, 12)
    )
    scroll(column(gap)(list, diagnostic))
  }

  private def actionName(action: IdleAction): String = action match {
    case IdleAction.Lock => words("Lock", "锁屏")
    case IdleAction.Off => words("Display off", "关屏")
    case IdleAction.Suspend => words("Suspend", "睡眠")
    case IdleAction.On => words("Display on", "亮屏")
  }

  private def timeline(settings: Settings): View[Edit] = {
    // Each timeout is measured from the same origin. Use evenly spaced stops for legibility,
    // including when two times are a second apart or several actions happen together.
    val stops = IdleAction.timers(settings).groupMap(_._2)(_._1).toVector.sortBy(_._1)
    if (stops.isEmpty) {
      val note = words("All idle timers are off", "当前没有启用的空闲计时器")
      row(9)(icon(Icons.clock, 17, p.muted), label(note, body, p.muted).grow())
        .pad(inset, 0)
        .height(60)
        .surface(p.surface, widgets.radius)
        .keyed("idle-empty")
    } else {
      val nodes = (0 -> List.empty[IdleAction]) +: stops
      val cellWidth = (width - 2 * inset) / nodes.size
      val vertical = cellWidth < 86 || stops.exists { (_, actions) =>
        metrics.width(actions.map(actionName).mkString(" · "), small) > cellWidth - 4
      }
      val entries = nodes.zipWithIndex.map { case ((seconds, actions), i) =>
        val initial = i == 0
        val last = i == nodes.size - 1
        val tone = if (initial) p.muted else p.accent
        val time = if (initial) "00:00" else Catalog.idleDuration(seconds, words)
        val description =
          if (initial) words("Last activity", "上次活动")
          else actions.map(actionName).mkString(" · ")
        val id = "idle-stop-" + seconds
        val point = paint(18, 18) { (c, r, _) =>
          if (vertical) {
            if (!initial) c.rect(Rect(r.cx - 1, r.y, 2, r.h / 2 - 6), p.line)
            if (!last) c.rect(Rect(r.cx - 1, r.cy + 6, 2, r.h / 2 - 6), p.line)
          } else {
            if (!initial) c.rect(Rect(r.x, r.cy - 1, r.w / 2 - 6, 2), p.line)
            if (!last) c.rect(Rect(r.cx + 6, r.cy - 1, r.w / 2 - 6, 2), p.line)
          }
          c.circle(r.cx, r.cy, 7, tone.opacity(.13f))
          c.circle(r.cx, r.cy, 3.5f, tone)
        }
        if (vertical)
          row(9)(
            point.width(18),
            label(time, small, tone).width(64),
            paragraph(description, small, p.text, measureAt = Some(width - 2 * inset - 109))
              .grow()
              .pad(0, 6),
          )
            .keyed(id)
        else
          column(3)(
            label(time, Font(14, 650), tone, Align.Center),
            point.height(18),
            label(description, small, if (initial) p.muted else p.text, Align.Center),
          ).grow().keyed(id)
      }
      val chart = if (vertical) column()(entries*) else row()(entries*)
      chart.pad(inset, if (vertical) 8 else 15).surface(p.surface, widgets.radius)
    }
  }

  private def timer(field: Field[Int]): View[Edit] = {
    val value = field.get(prefs)
    val caption = Catalog.idleDuration(value, words)
    val control = widgets
      .menuButton(
        "edit-" + field.key,
        at => OpenMenu(SettingsMenu.IdleTime(field, at)),
        p.base.opacity(.6f),
        10,
      )(
        row(8)(
          label(caption, body, if (value == 0) p.muted else p.accent, Align.Center).grow(),
          icon(Icons.down, 15, p.muted),
        ).pad(10, 0)
      )
      .height(34)
    setting(field, if (tiny) control else control.width(if (narrow) 116 else 140), stacked = tiny)
  }

  private def warning(id: String, message: String, field: Field[List[String]]): View[Edit] =
    widgets
      .button(id, Navigate(Page.Actions, Some(field.key)), p.warm.opacity(.09f), 12)(
        row(9)(
          icon(Icons.info, 17, p.warm),
          paragraph(message, small, p.warm, 4, measureAt = Some(width - 2 * inset - 62)).grow(),
          icon(Icons.right, 16, p.warm),
        ).pad(inset, 10)
      )
      .tip(words("Show in Commands", "在「命令与快捷方式」中查看"), field.key)

  private def idle: View[Edit] = {
    val s = prefs.settings
    val options = s.services.idle
    val actions = s.commands
    val needsLock =
      options.lockBeforeSleep && (actions.suspend.nonEmpty || actions.hibernate.nonEmpty)
    val lock = Option
      .when(options.lockSeconds > 0 || needsLock) {
        if (actions.lock.isEmpty)
          Some(words("No lock command. Configure one to enable locking.", "未设置锁屏命令，点击配置锁屏方式。"))
        else
          Try(
            PowerManager.locker(Path.of(state.configPath.getOrElse("")), actions.lock)
          ).toOption match {
            case None => Some(words("Check the arguments for the lock command.", "锁屏命令的参数无效，请检查。"))
            case Some((_, false)) if needsLock =>
              Some(
                words(
                  "Waike cannot confirm the lock before sleep. Use the built-in locker or foreground swaylock.",
                  "当前命令无法确认锁屏就绪，睡眠前锁屏需要内置锁屏或前台运行的 swaylock。",
                )
              )
            case _ => None
          }
      }
      .flatten
      .map(warning("idle-lock-warning", _, Fields.lock))
    val suspend = Option.when(options.suspendSeconds > 0 && actions.suspend.isEmpty)(
      warning(
        "idle-suspend-warning",
        words(
          "No suspend command. Configure one to enable automatic sleep.",
          "未设置睡眠命令，空闲睡眠不会触发。点击配置睡眠方式。",
        ),
        Fields.suspend,
      )
    )
    val off = Option.when(options.offSeconds > 0 && !state.desktop.connected)(
      widgets.button("idle-display-warning", Diagnose, p.warm.opacity(.09f), 12)(
        row(9)(
          icon(Icons.info, 17, p.warm),
          paragraph(
            words("Display power needs niri. Check the connection.", "空闲关屏需要连接 niri，点击检查连接。"),
            small,
            p.warm,
            3,
            measureAt = Some(width - 2 * inset - 62),
          ).grow(),
          icon(Icons.right, 16, p.warm),
        ).pad(inset, 10)
      )
    )
    val timers = group(ServiceTab.timers.map(timer)*)
    val beforeSleep = group(
      toggle(Fields.lockBeforeSleep, words("Wait for lock confirmation", "等待锁屏程序确认就绪"))
    )
    scroll(column(gap)((Vector(timeline(s), timers, beforeSleep) ++ lock ++ off ++ suspend)*))
  }

  def custom(field: Field[Int], seconds: Int): View[Edit] = {
    val hint =
      if (seconds == 0) words("Zero turns off this timer.", "设为零将关闭这项计时器。")
      else words("Time since last activity", "从最后一次活动开始计时")
    val picker = widgets.durationPicker(
      seconds,
      Limits.durationHourCount,
      if (tiny) 25 else 31,
      short,
      (words("Hours", "时"), words("Minutes", "分"), words("Seconds", "秒")),
      small,
    )(SetIdleTime.apply)
    val example = timeline(field.set(prefs, seconds).settings)
    val note = paragraph(
      hint,
      small,
      p.muted,
      2,
      Align.Center,
      measureAt = Some(width),
    ).keyed("idle-time-hint")
    val content = column(gap)(picker, note, example)
    val footer = draftFooter(valid = !field.locked(prefs))
    if (height < 416) column(10)(scroll(content), footer).grow()
    else column(gap)(stack(content).pad(Insets(0, 0, 9, 0)), footer, space).grow()
  }

  def view: View[Edit] = {
    val tabs = tabStrip(
      "services-tab-",
      editor.serviceTab,
      Vector(
        (ServiceTab.Integrations, Icons.sliders, Catalog.integrations(words)),
        (ServiceTab.Idle, Icons.moon, Catalog.idle(words)),
      ),
    )(ShowServiceTab.apply)
    val contents = if (editor.showingIdle) idle else integrations
    column(gap)(
      stack(tabs).pad(Insets(0, 0, 9, 0)),
      contents.keyed("services-" + editor.serviceTab),
    ).grow()
  }
}
