package waike.shell.preferences

import java.util.Locale
import waike.config.*
import waike.shell.{Icons, Labels}

private[waike] object Catalog {
  final case class Title(english: String, chinese: String, icon: String, aliases: String = "") {
    def apply(words: Labels): String = words(english, chinese)
    lazy val keywords: String = s"$english $chinese $aliases".toLowerCase(Locale.ROOT)
  }

  def page(p: Page): Title = p match {
    case Page.Appearance => Title("Appearance", "外观", Icons.palette)
    case Page.Wallpaper => Title("Wallpaper", "壁纸", Icons.picture)
    case Page.Bar => Title("Sidebar", "侧栏", Icons.rail, "竖栏 side bar status bar")
    case Page.Modules => Title("Modules", "模块", Icons.overview, "组件 顺序 reorder")
    case Page.Favorites => Title("Favorites", "常用应用", Icons.star, "收藏 pin")
    case Page.Actions => Title("Commands", "命令与快捷方式", Icons.bolt)
    case Page.Services => Title("Services", "桌面服务", Icons.sliders)
    case Page.General => Title("General", "通用", Icons.gear)
    case Page.Notifications => Title("Notifications", "通知", Icons.bell)
    case Page.Osd => Title("OSD", "屏显提示", Icons.monitor, "浮层 屏幕显示 on-screen indicators")
    case Page.Review => Title("Local changes", "本地更改", Icons.list)
  }

  private val titles = Map(
    "launcher.shortcuts" -> Title("Custom shortcuts", "自定义快捷方式", Icons.star, "command 启动器 参数 关键词"),
    "commands.lock" -> Title("Lock screen", "锁屏", Icons.lock),
    "commands.suspend" -> Title("Suspend", "睡眠", Icons.moon),
    "commands.hibernate" -> Title("Hibernate", "休眠", Icons.hibernate),
    "idle.lock_seconds" -> Title("Lock after", "空闲锁屏", Icons.lock),
    "idle.off_seconds" -> Title("Turn displays off after", "空闲关屏", Icons.monitor),
    "idle.suspend_seconds" -> Title("Suspend after", "空闲睡眠", Icons.moon),
    "idle.lock_before_sleep" -> Title("Lock before sleep", "睡眠前锁屏", Icons.lock),
    "commands.logout" -> Title("Sign out", "注销", Icons.logout),
    "commands.reboot" -> Title("Restart", "重启", Icons.reset),
    "commands.poweroff" -> Title("Shut down", "关机", Icons.power),
    "theme.font" -> Title("Interface font", "界面字体", Icons.edit, "sans family 字体"),
    "theme.mono" -> Title("Monospace font", "等宽字体", Icons.terminal),
    "theme.icon_theme" -> Title("Icon theme", "图标主题", Icons.apps),
    "theme.palettes" -> Title(
      "Custom palettes",
      "自定义配色",
      Icons.picture,
      "色卡 调色板 颜色 accent base surface muted warm danger secondary text",
    ),
    "gui.remember" -> Title("Save changes", "自动保存更改", Icons.edit, "session 会话"),
    "gui.fixed" -> Title("Global locks", "全局锁定", Icons.lock, "固定 保护"),
    "gui.outputs" -> Title("Display locks", "按屏幕锁定", Icons.monitor, "固定 保护"),
    "modules.menu_tab" -> Title("Opening tab", "初始标签页", Icons.overview),
    "modules.window_icon" -> Title("Active window icon", "当前应用图标", Icons.windows),
    "modules.clock_12h" -> Title("12-hour clock", "12 小时制", Icons.clock),
    "modules.media_cover" -> Title("Album art", "专辑封面", Icons.music),
    "modules.stats_numbers" -> Title("CPU and RAM percentages", "显示 CPU 和内存百分比", Icons.pulse),
    "modules.tray_limit" -> Title("Visible icons", "常驻图标上限", Icons.apps, "数量 可见图标 limit count"),
    "modules.tray_size" -> Title("Icon size", "图标大小", Icons.apps, "尺寸 图标尺寸"),
    "modules.tray_apps" -> Title(
      "Tray apps",
      "托盘应用",
      Icons.apps,
      "系统托盘 常驻图标 优先显示 自动 始终收起 顺序 priority pin hidden order",
    ),
    "modules.unread_count" -> Title("Unread count", "显示未读数", Icons.bell),
    "modules.network_address" -> Title("Show IPv4 on hover", "悬停时显示 IPv4 地址", Icons.ethernet),
    "modules.show_network" -> Title("Network icon", "网络图标", Icons.wifi),
    "modules.show_volume" -> Title("Volume icon", "音量图标", Icons.speaker),
    "wallpaper.playlist" -> Title(
      "Playlist",
      "播放列表",
      Icons.list,
      "图片 纯色 添加 静态 本地 内置 files images color",
    ),
    "wallpaper.playing" -> Title("Autoplay", "自动播放", Icons.play),
    "wallpaper.order" -> Title(
      "Playback order",
      "播放顺序",
      Icons.swap,
      "随机 顺序 往返 shuffle pingpong",
    ),
    "wallpaper.duration_ms" -> Title("Transition duration", "转场时长", Icons.timer),
    "wallpaper.minutes" -> Title("Change every", "轮换间隔", Icons.timer),
    "wallpaper.transitions" -> Title(
      "Transitions",
      "转场效果",
      Icons.swap,
      "动画 效果 动效 随机 多选 random shuffle",
    ),
    "notifications.sound" -> Title(
      "Notification sound",
      "提示音",
      Icons.speaker,
      "通知声音 音效 sound",
    ),
    "notifications.muted_apps" -> Title("Muted apps", "已静音的应用", Icons.mute, "取消静音 unmute"),
    "notifications.toast_enabled" -> Title("Pop-up notifications", "弹出通知", Icons.bell),
    "notifications.toast_seconds" -> Title("Display time", "停留时长", Icons.timer),
    "notifications.toast_countdown" -> Title("Countdown bar", "消失进度条", Icons.clock),
    "notifications.toast_body" -> Title("Message preview", "预览正文", Icons.list),
    "notifications.toast_position" -> Title("Position", "弹出位置", Icons.monitor),
    "notifications.toast_limit" -> Title("Visible popups", "最多同时显示", Icons.list),
    "notifications.rules" -> Title("Application rules", "应用规则", Icons.apps),
    "notifications.history_limit" -> Title("History limit", "历史记录上限", Icons.list),
    "wallpaper.source" -> Title("Wallpaper", "壁纸", Icons.picture, "桌面背景 background"),
    "theme.preset" -> Title(
      "Color scheme",
      "配色方案",
      Icons.moon,
      "主题 颜色 明暗 自定义 theme palette light dark custom accent hex RGB",
    ),
    "theme.radius" -> Title("Corner radius", "圆角", Icons.windows, "弧度"),
    "theme.opacity" -> Title("Opacity", "不透明度", Icons.sun, "透明度 alpha transparency"),
    "theme.motion" -> Title("Animations", "动效", Icons.pulse, "动画 motion"),
    "bar.enabled" -> Title("Show bar", "显示侧栏", Icons.monitor, "开关 显示器 屏幕 display"),
    "bar.side" -> Title("Position", "停靠位置", Icons.rail, "左右 left right"),
    "bar.width" -> Title("Width", "宽度", Icons.swap, "宽窄 大小 size"),
    "bar.margin" -> Title("Outer gap", "边距", Icons.windows, "边缘 留白 间距 padding"),
    "bar.reserve" -> Title(
      "Reserve bar space",
      "为侧栏预留空间",
      Icons.rail,
      "避让窗口 overlap exclusive zone",
    ),
    "modules.workspace_style" -> Title(
      "Workspaces",
      "工作区样式",
      Icons.overview,
      "图标 数字 圆点 icons numbers dots",
    ),
    "modules.show_empty" -> Title("Show empty workspaces", "显示空工作区", Icons.overview),
    "modules.workspace_previews" -> Title("Window snapshots", "窗口快照", Icons.windows, "预览 previews"),
    "modules.clock_date" -> Title("Clock date", "时钟日期", Icons.calendar, "月日 时间 time"),
    "modules.hide_full_battery" -> Title("Hide full battery", "满电时隐藏电池", Icons.battery, "电量"),
    "modules.show_light" -> Title("Brightness slider", "显示亮度滑块", Icons.sun, "背光 light"),
    "bar.modules" -> Title(
      "Bar modules",
      "侧栏模块",
      Icons.overview,
      "顶部 中部 底部 隐藏 时钟 窗口 工作区 通知 托盘 电源 启动器 主菜单 home 性能 媒体 快捷设置 start center end clock tray stats session workspaces windows launcher media notifications",
    ),
    "launcher.favorites" -> Title(
      "Pinned apps",
      "固定的应用",
      Icons.star,
      "启动器 排序 favorites apps",
    ),
    "notifications.enabled" -> Title("Notifications", "接管通知", Icons.bell, "消息 弹窗 历史记录 server"),
    "notifications.output" -> Title(
      "Notification display",
      "通知屏幕",
      Icons.monitor,
      "焦点 屏幕 显示器 output notifications",
    ),
    "osd.enabled" -> Title(
      "Enable OSD",
      "启用屏显提示",
      Icons.monitor,
      "提示条 音量和亮度浮层 volume brightness",
    ),
    "osd.speaker" -> Title("Speaker volume and mute", "扬声器音量与静音", Icons.speaker, "输出"),
    "osd.microphone" -> Title(
      "Microphone gain and mute",
      "麦克风增益与静音",
      Icons.mic,
      "输入 音量 mic volume",
    ),
    "osd.audio_output" -> Title(
      "Output device",
      "音频输出设备",
      Icons.headphones,
      "扬声器 耳机 切换 audio sink headphones PipeWire",
    ),
    "osd.audio_input" -> Title(
      "Input device",
      "音频输入设备",
      Icons.mic,
      "麦克风 切换 audio source microphone PipeWire",
    ),
    "osd.brightness" -> Title("Brightness", "屏幕亮度", Icons.sun, "背光 backlight"),
    "osd.keyboard_backlight" -> Title(
      "Keyboard backlight",
      "键盘背光",
      Icons.keyboardLight,
      "亮度 keyboard brightness kbd",
    ),
    "osd.touchpad" -> Title("Touchpad", "触控板", Icons.touchpad, "触摸板 niri toggle"),
    "osd.do_not_disturb" -> Title("Do not disturb", "勿扰模式", Icons.moon, "免打扰 通知 DND quiet"),
    "osd.keyboard_layout" -> Title("Keyboard layout", "键盘布局", Icons.keyboard, "XKB niri"),
    "osd.input_method" -> Title(
      "Fcitx5 input method",
      "Fcitx5 输入法",
      Icons.globe,
      "键盘 拼音 keyboard IME Rime Mozc",
    ),
    "osd.output" -> Title("OSD display", "目标屏幕", Icons.monitor, "焦点 显示器"),
    "osd.position" -> Title("OSD position", "显示位置", Icons.windows, "顶部 居中 底部"),
    "osd.margin" -> Title("Top or bottom margin", "顶部或底部边距", Icons.rail),
    "osd.gauge_style" -> Title(
      "Gauge style",
      "数值提示样式",
      Icons.sliders,
      "value card capsule meter layout 数值优先 卡片 单行胶囊 进度条 布局",
    ),
    "osd.width" -> Title("OSD width", "浮层宽度", Icons.swap, "大小 size"),
    "osd.duration_ms" -> Title("OSD duration", "停留时长", Icons.timer, "时间 timeout"),
    "osd.percentage" -> Title("Show value", "显示数值", Icons.pulse, "数字 百分比 percentage"),
    "services.tray" -> Title("System tray", "系统托盘", Icons.apps, "状态栏 status notifier"),
    "services.audio" -> Title(
      "Audio controls",
      "音频控制",
      Icons.speaker,
      "声音 音量 扬声器 麦克风 sound volume mic",
    ),
    "services.brightness" -> Title("Backlight controls", "背光控制", Icons.sun, "亮度 brightness"),
    "services.network" -> Title(
      "Network",
      "网络",
      Icons.ethernet,
      "无线 有线 wifi wi-fi ethernet vpn ip",
    ),
    "services.media" -> Title("Media controls", "媒体控制", Icons.music, "音乐 播放器 music mpris"),
    "general.language" -> Title("Language", "界面语言", Icons.globe, "中文 英文 English locale"),
    "general.refresh_seconds" -> Title(
      "Stats refresh interval",
      "系统信息刷新间隔",
      Icons.pulse,
      "轮询 更新 stats",
    ),
  )

  def title(field: Field[?]): Title = titles(field.key)

  val typography = Title("Fonts & icons", "字体与图标", Icons.edit)
  val integrations = Title("Integrations", "系统集成", Icons.sliders)
  val idle = Title("Idle and sleep", "空闲与睡眠", Icons.moon)
  val saving = Title("Configuration & saving", "配置与保存", Icons.files)
  val locks = Title("Setting locks", "设置锁定", Icons.lock)
  val osdDisplay = Title("Appearance", "外观与位置", Icons.sliders, "style 样式")
  val osdSources = Title("Sources", "提示来源", Icons.list, "来源 source")

  private def subsection(section: Page, field: Field[?]): Option[Title] = section match {
    case Page.Modules => Page.moduleFor(field.key).map(name)
    case Page.Notifications if field == Fields.mutedApps => Some(title(Fields.notificationRules))
    case Page.Osd if Fields.osdSources.contains(field) => Some(osdSources)
    case Page.Osd if field != Fields.osd => Some(osdDisplay)
    case Page.Wallpaper if field.key == Fields.defaults.wallpaperDuration.key =>
      Some(title(Fields.defaults.wallpaperTransitions))
    case Page.Appearance if Fields.typography.contains(field) => Some(typography)
    case Page.Appearance if field == Fields.palettes => Some(title(Fields.scheme))
    case Page.Services => Some(if (field.key.startsWith("idle.")) idle else integrations)
    case Page.General if field == Fields.remember => Some(saving)
    case Page.General if field == Fields.fixed || field == Fields.fixedOutputs => Some(locks)
    case _ => None
  }

  def matchId(key: String): String = "match-" + key
  final case class Match(section: Page, field: Field[?], showKey: Boolean) {
    val subpage = subsection(section, field)
    def id: String = matchId(field.key)
    def open: Edit = Edit.Navigate(section, Some(field.key), field.output)
  }
  def search(editor: Editor): Vector[Match] = {
    val tokens = editor.filter.toLowerCase(Locale.ROOT).split("\\s+").filter(_.nonEmpty)
    val keyParts = tokens.filter(t => t.contains('.') || t.contains('_'))
    val matches = for {
      section <- Page.values.toVector
      field <- section.fields(editor.output)
      entry = Match(section, field, keyParts.exists(field.key.contains))
      keywords =
        s"${page(section).keywords} ${entry.subpage.fold("")(_.keywords)} ${field.key} ${title(field).keywords}"
      if tokens.forall(keywords.contains)
    } yield entry
    if (tokens.isEmpty) matches
    else
      matches.sortBy { entry =>
        val meta = title(entry.field)
        val names = Vector(meta.english.toLowerCase(Locale.ROOT), meta.chinese, entry.field.key)
        if (names.contains(tokens.mkString(" "))) 0
        else if (tokens.forall(t => names.exists(_.startsWith(t)))) 1
        else if (tokens.forall(t => names.exists(_.contains(t)))) 2
        else if (entry.subpage.exists(s => tokens.forall(s.keywords.contains))) 3
        else 4
      }
  }

  def name(m: Module): Title = m match {
    case Module.Launcher => Title("Main menu", "主菜单", Icons.overview, "启动器 应用菜单 launcher")
    case Module.Workspaces => Title("Workspaces", "工作区", Icons.overview)
    case Module.Windows => Title("Windows", "窗口", Icons.windows)
    case Module.Clock => Title("Clock", "时钟", Icons.clock)
    case Module.Media => Title("Media", "媒体", Icons.music)
    case Module.Stats => Title("Performance", "系统性能", Icons.pulse, "资源占用 stats")
    case Module.Tray => Title("System tray", "系统托盘", Icons.list, "托盘图标 通知区域 systray tray icons")
    case Module.Notifications => Title("Notifications", "通知", Icons.bell)
    case Module.Status => Title("Quick settings", "快捷设置", Icons.sliders, "快设 控制中心 quick controls")
    case Module.Session => Title("Session", "会话", Icons.power)
  }

  def palette(choice: Scheme, words: Labels): String = choice match {
    case Scheme.Dawn => words("Dawn", "晨雾")
    case Scheme.Plum => words("Plum", "梅紫")
    case Scheme.Sage => words("Sage", "青瓷")
    case Scheme.Fjord => words("Fjord", "峡湾")
    case Scheme.Midnight => words("Night", "夜色")
    case Scheme.Lagoon => words("Lagoon", "碧湾")
    case Scheme.Ember => words("Ember", "余烬")
    case Scheme.Linen => words("Linen", "亚麻")
    case Scheme.Sakura => words("Sakura", "樱雪")
    case Scheme.Mocha => "Mocha"
    case Scheme.Gruvbox => "Gruvbox"
    case Scheme.Dracula => "Dracula"
    case custom => custom.id
  }

  def background(source: Background, words: Labels): String = source match {
    case Background.Landscape => words("Stillwater", "静湖")
    case Background.Aurora => words("Northern lights", "极光")
    case Background.Dunes => words("Dunes", "流沙")
    case Background.External => words("System background", "保留原壁纸")
    case b: Background.Solid => b.source
    case Background.Image(path) => Option(path.getFileName).getOrElse(path).toString
  }

  type Choice = Side | WorkspaceStyle | ClockDate | Language | MenuTab | Transition | PlayOrder |
    ToastPosition | OsdPosition | GaugeStyle

  def valueName(value: Choice, words: Labels): String =
    value match {
      case s: Side => if (s == Side.Left) words("Left", "左侧") else words("Right", "右侧")
      case WorkspaceStyle.Icons => words("Icons", "图标")
      case WorkspaceStyle.Numbers => words("Numbers", "数字")
      case WorkspaceStyle.Dots => words("Dots", "圆点")
      case ClockDate.Day => words("Day", "日")
      case ClockDate.MonthDay => words("Month/day", "月 / 日")
      case ClockDate.None => words("Off", "隐藏")
      case MenuTab.Home => words("Home", "概览")
      case MenuTab.Launcher => words("Apps", "应用")
      case MenuTab.Windows => words("Windows", "窗口")
      case MenuTab.Tools => words("Actions", "操作")
      case PlayOrder.Sequential => words("In order", "顺序")
      case PlayOrder.Shuffle => words("Shuffle", "随机")
      case PlayOrder.PingPong => words("Bounce", "往返")
      case Transition.Ink => words("Ink wash", "洇墨")
      case Transition.Glass => words("Glass", "琉璃")
      case Transition.Eclipse => words("Eclipse", "月掩")
      case Transition.Zephyr => words("Zephyr", "风痕")
      case Transition.Fireflies => words("Fireflies", "流萤")
      case Transition.Relief => words("Relief", "叠峦")
      case Transition.Silver => words("Silver", "银盐")
      case Transition.Opal => words("Opal", "流彩")
      case Transition.Silk => words("Silk", "绢影")
      case Transition.Mist => words("Mist", "云渡")
      case ToastPosition.Auto => words("Auto", "自动")
      case ToastPosition.TopLeft => words("Top left", "左上")
      case ToastPosition.TopRight => words("Top right", "右上")
      case ToastPosition.BottomLeft => words("Bottom left", "左下")
      case ToastPosition.BottomRight => words("Bottom right", "右下")
      case OsdPosition.Top => words("Top", "顶部")
      case OsdPosition.Center => words("Center", "居中")
      case OsdPosition.Bottom => words("Bottom", "底部")
      case GaugeStyle.Value => words("Value", "数值优先")
      case GaugeStyle.Card => words("Card", "卡片")
      case GaugeStyle.Capsule => words("Capsule", "单行胶囊")
      case Language.Auto => words("System", "跟随系统")
      case Language.English => "English"
      case Language.Chinese => "中文"
    }

  def delivery(value: Delivery, words: Labels): String = value match {
    case Delivery.Standard => words("Default", "常规")
    case Delivery.Priority => words("Priority", "优先提醒")
    case Delivery.Quiet => words("Inbox only", "仅通知中心")
    case Delivery.Block => words("Block", "屏蔽")
  }

  def urgency(value: Urgency, words: Labels): String = value match {
    case Urgency.Normal => words("Normal", "普通")
    case Urgency.Low => words("Low", "低")
    case Urgency.Critical => words("Critical", "紧急")
  }

  // A single drag also shifts every intervening index.
  def listChanges[A](old: Vector[A], current: Vector[A])(describe: A => String): Vector[String] = {
    // Rules and shortcuts can contain identical entries.
    def numbered(items: Vector[A]) = {
      val seen = scala.collection.mutable.Map.empty[A, Int]
      items.map { item =>
        val n = seen.getOrElse(item, 0)
        seen.update(item, n + 1)
        (item, n)
      }
    }
    def name(id: (A, Int)) = describe(id._1)
    val before = numbered(old)
    val after = numbered(current)
    val from = before.zipWithIndex.toMap
    val to = after.zipWithIndex.toMap
    val added = after.filterNot(from.contains).map(id => "+ " + name(id))
    val removed = before.filterNot(to.contains).map(id => "− " + name(id))
    val oldOrder = before.filter(to.contains)
    val newOrder = after.filter(from.contains)
    val shifted = oldOrder.zip(newOrder).collect { case (a, b) if a != b => a }
    val moved = shifted.headOption.toVector.flatMap { first =>
      val single = Vector(first, shifted.last).find { id =>
        oldOrder.filterNot(_ == id) == newOrder.filterNot(_ == id)
      }
      single.fold(shifted)(Vector(_))
    }
    val order = moved.map(id => s"${name(id)}  ${from(id) + 1} → ${to(id) + 1}")
    added ++ removed ++ order
  }

  def transitions(pool: Transitions, words: Labels): String = pool.selected.size match {
    case 0 => words("Off", "关闭")
    case 1 => valueName(pool.selected.head, words)
    case n => words(s"Random · $n", s"随机 · $n")
  }

  def summary(field: Field[?], p: Preferences, words: Labels): String = {
    def count(n: Int, unit: String, zh: String): String =
      words(if (n == 1) s"1 $unit" else s"$n ${unit}s", s"$n $zh")
    field.get(p) match {
      case g: Groups => count(g.all.size, "module", "个模块")
      case list: Playlist => count(list.items.size, "image", "张壁纸")
      case pool: Transitions => transitions(pool, words)
      case apps: TrayApps =>
        val priority = apps.priority.size
        val hidden = apps.hidden.size
        words(s"$priority priority · $hidden hidden", s"优先 $priority · 收起 $hidden")
      case xs: Vector[?] if field == Fields.palettes => count(xs.size, "palette", "套配色")
      case xs: Vector[?] if field == Fields.favorites || field == Fields.mutedApps =>
        count(xs.size, "app", "个应用")
      case _ => format(field, p, words)
    }
  }

  def idleDuration(n: Int, words: Labels): String =
    if (n == 0) words("Off", "关闭")
    else if (n % 3600 == 0) words.hoursMinutes(n / 60)
    else if (n >= 3600) waike.shell.ClockTools.duration(n)
    else if (n % 60 == 0) words(s"${n / 60} min", s"${n / 60} 分钟")
    else if (n < 60) words(s"$n s", s"$n 秒")
    else words(s"${n / 60}m ${n % 60}s", s"${n / 60}分${n % 60}秒")

  def format(field: Field[?], p: Preferences, words: Labels): String = field.get(p) match {
    case v: Choice => valueName(v, words)
    case pool: Transitions =>
      if (pool.selected.isEmpty) transitions(pool, words)
      else Transition.values.iterator.filter(pool.selected).map(valueName(_, words)).mkString(" · ")
    case list: Playlist =>
      if (list.items.isEmpty) words("Empty", "空")
      else list.items.map(background(_, words)).mkString(" · ")
    case b: Background => background(b, words)
    case _ if field == Fields.scheme => palette(p.settings.theme.selected, words)
    case b: Boolean => if (b) words("On", "开启") else words("Off", "关闭")
    case n: Int =>
      field.key match {
        case key if key.startsWith("idle.") => idleDuration(n, words)
        case "theme.opacity" => s"$n%"
        case "osd.duration_ms" => s"$n ms"
        case "general.refresh_seconds" | "notifications.toast_seconds" => words(s"$n s", s"$n 秒")
        case "wallpaper.duration_ms" => s"$n ms"
        case "wallpaper.minutes" => words(s"$n min", s"$n 分钟")
        case "modules.tray_limit" | "notifications.history_limit" | "notifications.toast_limit" =>
          n.toString
        case _ => s"$n px"
      }
    case g: Groups =>
      Group.values.map(k => g(k).map(name(_)(words)).mkString(" · ")).mkString(" / ")
    case apps: TrayApps =>
      val priority = apps.priority.size
      val hidden = apps.hidden.size
      words(s"$priority priority · $hidden hidden", s"优先显示 $priority 个 · 始终收起 $hidden 个")
    case _: Vector[?] if field.key == "notifications.rules" =>
      val n = p.settings.services.notificationRules.size
      words(s"$n rules", s"$n 条规则")
    case _: Vector[?] if field == Fields.palettes =>
      p.settings.theme.palettes.map(_.id).mkString(" · ") match {
        case "" => words("None", "无")
        case s => s
      }
    case _: Vector[?] if field == Fields.shortcuts =>
      val n = p.settings.shortcuts.size
      words(s"$n shortcuts", s"$n 个快捷方式")
    case xs: List[?] => xs.headOption.fold(words("Hidden", "隐藏"))(_.toString)
    case xs: Set[?] => words(s"${xs.size} locked", s"锁定 ${xs.size} 项")
    case xs: Map[?, ?] => words(s"${xs.size} displays", s"${xs.size} 块屏幕")
    case apps: Vector[?] =>
      if (apps.isEmpty) words("None", "无")
      else apps.map(_.toString.stripSuffix(".desktop")).mkString(" · ")
    case "focused" => words("Focused display", "焦点屏幕")
    case other => other.toString
  }
}
