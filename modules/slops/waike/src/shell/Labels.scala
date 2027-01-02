package waike.shell

import java.time.LocalDate
import waike.config.Language
import waike.desktop.{Battery, LocalClock, Workspace, NetworkError}

private[waike] final class Labels(language: Language) {
  private val chinese = language.chinese
  def apply(english: String, zh: String): String = if (chinese) zh else english

  val launcher = apply("Applications", "应用")
  val windows = apply("Windows", "窗口")
  val calendar = apply("Calendar", "日历")
  val settings = apply("Quick settings", "快捷设置")
  val notifications = apply("Notifications", "通知")
  val quiet = apply("Do not disturb", "勿扰模式")
  val stats = apply("Performance", "系统性能")
  val timer = apply("Timer", "计时器")
  val alarm = apply("Alarm", "闹钟")
  val stopwatch = apply("Stopwatch", "秒表")
  def clockPage(page: ClockPage): String = page match {
    case ClockPage.Calendar => calendar
    case ClockPage.Alarm => alarm
    case ClockPage.World => apply("World clock", "世界时钟")
    case ClockPage.Stopwatch => stopwatch
    case ClockPage.Timer => timer
  }
  val overview = apply("Workspace overview", "工作区概览")
  val session = apply("Session", "会话")
  val network = apply("Network", "网络")
  val wired = apply("Ethernet", "有线网络")
  val offline = apply("Offline", "未连接")
  def link(l: waike.desktop.NetworkLink): String =
    if (l.kind == waike.desktop.LinkKind.Ethernet) wired else l.name
  val volume = apply("Volume", "音量")
  val muted = apply("Muted", "已静音")
  val brightness = apply("Display brightness", "屏幕亮度")
  val close = apply("Close  ·  Esc", "关闭  ·  Esc")
  val dismiss = apply("Dismiss", "移除")
  val cancel = apply("Cancel", "取消")

  def networkError(problem: NetworkError): String = problem match {
    case NetworkError.Scan => apply("Scan failed. Wait a moment and try again.", "扫描失败，请稍后重试。")
    case NetworkError.Connection =>
      apply("Connection failed. Check the password and signal.", "连接失败，请检查密码和信号。")
    case NetworkError.Activation =>
      apply("Connection failed. Check the saved profile.", "连接失败，请检查已保存的配置。")
    case NetworkError.Disconnect => apply("Could not disconnect.", "无法断开连接。")
    case NetworkError.Forget => apply("Could not remove this network.", "无法移除此网络。")
    case NetworkError.Update => apply("Could not update this saved network.", "无法更新已保存的网络。")
    case NetworkError.Save =>
      apply("Connected, but the profile could not be saved.", "连接成功，但未能保存配置。")
    case NetworkError.Denied =>
      apply("NetworkManager denied permission.", "NetworkManager 拒绝了操作，请检查权限。")
    case NetworkError.Timeout =>
      apply("Request timed out. Check the network status.", "请求超时，请检查网络状态。")
  }

  def percent(value: Option[Int]): String = value.fold("—")(n => s"$n%")
  def unread(count: Int): String = apply(s"$count unread", s"$count 条未读")
  def workspace(s: Workspace): String =
    if (s.name.nonEmpty) s.name else apply(s.title, s"工作区 ${s.index}")
  def power(action: Power): String = if (!chinese) action.label
  else
    action match {
      case Power.Lock => "锁屏"
      case Power.Suspend => "睡眠"
      case Power.Hibernate => "休眠"
      case Power.Logout => "注销"
      case Power.Restart => "重启"
      case Power.Shutdown => "关机"
    }
  def battery(b: Battery): String = if (!chinese) b.status
  else
    b.status match {
      case "Charging" => "充电中"
      case "Discharging" => "使用电池"
      case "Full" => "已充满"
      case "Not charging" => "未充电"
      case _ => "电池"
    }
  def uptime(seconds: Long): String =
    apply(
      s"Up ${seconds / 3600}h ${seconds / 60 % 60}m",
      s"已运行 ${seconds / 3600} 小时 ${seconds / 60 % 60} 分钟",
    )

  val weekdays =
    if (chinese) Vector("一", "二", "三", "四", "五", "六", "日") else LocalClock.days.map(_.take(2))
  def relativeDay(epochDay: Long, now: LocalClock): String =
    (epochDay - now.date.toEpochDay) match {
      case -1 => apply("Yesterday", "昨天")
      case 0 => apply("Today", "今天")
      case 1 => apply("Tomorrow", "明天")
      case _ =>
        val index = LocalDate.ofEpochDay(epochDay).getDayOfWeek.getValue - 1
        apply(LocalClock.days(index), "周" + weekdays(index))
    }

  def hoursMinutes(minutes: Long): String = {
    val h = minutes / 60
    val m = minutes % 60
    if (h == 0) apply(s"${m}m", s"$m 分钟")
    else if (m == 0) apply(s"${h}h", s"$h 小时")
    else apply(s"${h}h ${m}m", s"$h 小时 $m 分钟")
  }

  def month(date: LocalDate): String =
    apply(
      s"${LocalClock.months(date.getMonthValue - 1)} ${date.getYear}",
      s"${date.getYear} 年 ${date.getMonthValue} 月",
    )
  def date(c: LocalClock, short: Boolean = false): String = {
    val d = c.date
    apply(
      if (short) c.shortDate else s"${c.weekday}, ${c.month} ${d.getDayOfMonth}",
      s"${d.getMonthValue} 月 ${d.getDayOfMonth} 日  ·  星期${weekdays(d.getDayOfWeek.getValue - 1)}",
    )
  }
}
