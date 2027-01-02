package waike.shell

import java.util.Locale
import waike.shell.Message.*

/** Only explicit shell actions and configured commands can be selected by a query. */
private[shell] final class HubActions(state: Model) {
  private val words = state.labels
  private val commands = state.settings.commands

  final case class Item(
      id: String,
      title: String,
      glyph: String,
      action: Message,
      aliases: String,
  ) {
    def result = Result(id, title, "", None, action, glyph = Some(glyph))

    // Keep a prefix below an exact app ID or executable, and aliases below name fragments.
    def score(terms: List[String]): Int = {
      val name = title.toLowerCase(Locale.ROOT)
      terms.foldLeft(0) { (sum, term) =>
        if (sum < 0) -1
        else if (name == term) sum + 160
        else if (name.startsWith(term)) sum + 100
        else if (name.contains(term)) sum + 80
        else if (aliases.contains(term) && (term.length > 1 || term.head > 127)) sum + 40
        else -1
      }
    }
  }

  val quickLaunch: Vector[Item] = {
    val (title, terminal) =
      if (commands.terminal.isEmpty) (words("Set up terminal", "配置终端"), SetupTerminal)
      else (words("Terminal", "终端"), Run(commands.terminal))
    Vector(Item("terminal", title, Icons.terminal, terminal, "terminal 终端")) ++
      Option.when(commands.files.nonEmpty)(
        Item(
          "files",
          words("Files", "文件管理器"),
          Icons.files,
          Run(commands.files),
          "files file manager 文件管理器",
        )
      )
  }

  lazy val desktop = Vector(
    Item("quiet", words.quiet, Icons.moon, DoNotDisturb, "do not disturb dnd quiet 勿扰模式 免打扰"),
    Item("overview", words.overview, Icons.overview, Overview, "workspace overview niri 工作区概览"),
    Item(
      "appearance",
      words("Change wallpaper", "切换壁纸"),
      Icons.picture,
      Show(Panel.Appearance),
      "wallpaper appearance background theme 壁纸 外观 背景 主题 配色",
    ),
  ) ++ quickLaunch

  lazy val panels = Vector(
    Item(
      "calendar",
      words("Clock and calendar", "时钟与日历"),
      Icons.calendar,
      Show(Panel.Calendar),
      "clock calendar alarm timer stopwatch time 时钟 日历 时间 闹钟 计时器 秒表",
    ),
    Item(
      "controls",
      words.settings,
      Icons.sliders,
      Show(Panel.Controls),
      "quick settings controls brightness 快捷设置 控制 亮度",
    ),
    Item(
      "audio",
      words("Audio devices", "音频设备"),
      Icons.speaker,
      Show(Panel.Audio),
      "audio devices volume sound speaker microphone 音频设备 音量 声音 扬声器 麦克风",
    ),
    Item(
      "network",
      words.network,
      Icons.network,
      Show(Panel.Network),
      "network ethernet wifi wi-fi vpn ip 网络 有线 无线",
    ),
    Item(
      "notifications",
      words.notifications,
      Icons.bell,
      Show(Panel.Notifications),
      "notifications inbox 通知中心 消息",
    ),
    Item(
      "performance",
      words.stats,
      Icons.pulse,
      Show(Panel.Performance),
      "performance cpu ram memory processes 系统性能 处理器 内存 进程",
    ),
    Item(
      "media",
      words("Media", "媒体"),
      Icons.music,
      Show(Panel.Media),
      "media music playback player 媒体 音乐 播放器",
    ),
    Item(
      "tray",
      words("System tray", "系统托盘"),
      Icons.layers,
      Show(Panel.Tray),
      "system tray 系统托盘 常驻应用",
    ),
    Item(
      "settings",
      words("Waike settings", "Waike 设置"),
      Icons.gear,
      Show(Panel.Settings),
      "waike settings preferences 设置 偏好 配置",
    ),
    Item(
      "session",
      words.session,
      Icons.power,
      Show(Panel.Session),
      "session power lock logout restart shutdown suspend 会话 电源 锁屏 注销 重启 关机 挂起",
    ),
  )
}
