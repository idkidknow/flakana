package waike.config

import java.util.Locale
import ujson.{Arr, Obj, Str, Value}
import waike.graphics.Color

/** One codec validates a field across TOML, saved preferences and the editor. */
object Fields {
  private[config] val retired =
    Set(
      "modules.dock_limit",
      "modules.dock_running",
      "modules.session_overview",
      "general.focus_minutes",
    )
  private def lower(a: Any): String = a.toString.toLowerCase(Locale.ROOT)
  private val boolean = Codec[Boolean](ujson.Bool(_), _.bool, _ => true, "true or false")
  private def number(bounds: Range.Inclusive): Codec[Int] =
    Codec[Int](
      n => ujson.Num(n.toDouble),
      json => {
        val value = json.num
        require(value.isValidInt)
        value.toInt
      },
      bounds.contains(_),
      s"an integer in ${bounds.start}..${bounds.end}",
    )
  private def enumeration[A](values: Array[A], name: A => String = (a: A) => lower(a)): Codec[A] =
    Codec[A](
      a => Str(name(a)),
      v => values.find(a => name(a).equalsIgnoreCase(v.str)).get,
      values.contains(_),
      values.iterator.map(name).mkString(", "),
    )

  val lineLimit = 4096
  private def line(s: String): Boolean =
    s.length <= lineLimit && !s.exists(Character.isISOControl(_))
  def validText(s: String): Boolean = line(s) && !s.isBlank
  def connector(s: String): Boolean = validText(s) && s == s.trim && s != "focused"
  private val text = Codec[String](Str(_), _.str, validText, "a non-empty single line")
  private val target = text.copy(valid = s => s == "focused" || connector(s))
  private val iconName = text.copy(
    valid = s => validText(s) && !s.contains('/') && s != "." && s != "..",
    expected = "an icon theme name",
  )
  private def strings(xs: Iterable[String]): Value = Arr.from(xs.iterator.map(Str(_)))
  private def list(value: Value): Vector[String] = value.arr.toVector.map(_.str)
  private val transitionsCodec = Codec[Transitions](
    t => strings(t.names),
    v => Transitions.parse(list(v)).get,
    _ => true,
    Transitions.all.names.mkString(", "),
  )
  private val stringsCodec = Codec[Vector[String]](
    strings,
    list(_).distinct,
    v => v.distinct == v && v.forall(validText),
    "an array of names",
  )
  private val groupsCodec = Codec[Groups](
    g => Obj.from(Group.values.iterator.map(r => lower(r) -> strings(g(r).map(lower)))),
    json => {
      require(json.obj.size == 3)
      val groups = Group.values.toVector.map(r => list(json(lower(r))))
      // Preserve the position of the only module in a dock-only bar.
      val onlyDock = groups.flatten.map(lower) == Vector("dock")
      def modules(region: Group) =
        groups(region.ordinal).flatMap {
          case v if v.equalsIgnoreCase("dock") => Option.when(onlyDock)(Module.Workspaces)
          case v => Some(Module.values.find(_.toString.equalsIgnoreCase(v)).get)
        }
      Groups(modules(Group.Start), modules(Group.Center), modules(Group.End))
    },
    _.valid,
    "start, center and end with at least one module and no duplicates",
  )
  private val backgroundCodec = Codec[Background](
    b => Str(b.source),
    v => Background.parse(v.str).get,
    b => line(b.source) && Background.parse(b.source).contains(b),
    "none, a scene, #RRGGBB or an absolute image path",
  )

  private def objects[A](allowed: String*)(encode: A => Value)(decode: Value => A)(
      valid: A => Boolean
  ) = Codec[Vector[A]](
    rows => Arr.from(rows.map(encode)),
    json =>
      json.arr.toVector.zipWithIndex.map { (v, i) =>
        v.obj.keysIterator
          .find(k => !allowed.contains(k))
          .foreach(k => throw new IllegalArgumentException(s"[$i].$k: unknown key"))
        val row = decode(v)
        require(valid(row), s"invalid item [$i]")
        row
      },
    _.forall(valid),
    "an array of tables",
  )
  private val rulesCodec = objects[NotificationRule](
    "app",
    "delivery",
    "preview",
    "seconds",
    "archive",
    "category",
    "urgency",
    "sound",
  ) { r =>
    val row = Obj(
      "app" -> r.app,
      "delivery" -> lower(r.delivery),
      "preview" -> r.preview,
      "seconds" -> r.seconds,
      "archive" -> r.archive,
      "sound" -> r.sound,
    )
    if (r.category.nonEmpty) row("category") = r.category
    r.urgency.foreach(u => row("urgency") = lower(u))
    row
  } { v =>
    NotificationRule(
      v("app").str,
      v.obj.get("delivery").fold(Delivery.Standard)(enumeration(Delivery.values).decode),
      v.obj.get("preview").forall(_.bool),
      v.obj.get("seconds").fold(0)(number(0 to 30).decode),
      v.obj.get("archive").forall(_.bool),
      v.obj.get("category").fold("")(_.str),
      v.obj.get("urgency").map(enumeration(Urgency.values).decode),
      v.obj.get("sound").forall(_.bool),
    )
  }(_.valid)

  private val argv = Codec[List[String]](
    strings,
    v => list(v).toList,
    args => args.headOption.forall(validText) && args.forall(line),
    "an argument array with a program name, or []",
  )
  private val shortcutsCodec =
    objects[Shortcut]("name", "command", "description", "icon", "keywords") { s =>
      Obj(
        "name" -> s.name,
        "command" -> strings(s.command),
        "description" -> s.description,
        "icon" -> s.icon,
        "keywords" -> strings(s.keywords),
      )
    } { v =>
      Shortcut(
        v("name").str,
        argv.decode(v("command")),
        v.obj.get("description").fold("")(_.str),
        v.obj.get("icon").fold("")(_.str),
        v.obj.get("keywords").fold(Vector.empty[String])(list),
      )
    }(s =>
      validText(s.name) && s.command.nonEmpty && argv.valid(s.command) &&
        line(s.description) && line(s.icon) && s.keywords.forall(validText)
    )

  private val palettesCodec = Codec[Vector[Scheme]](
    schemes =>
      Obj.from(schemes.map { scheme =>
        scheme.id -> Obj.from(Tone.values.iterator.map(t => t.key -> Str(t.get(scheme.colors).hex)))
      }),
    data =>
      data.obj.toVector.sortBy(_._1).map { (id, row) =>
        val start = Scheme.named(row.obj.get("preset").fold("midnight")(_.str)).get
        val colors = row.obj.iterator.filterNot(_._1 == "preset").foldLeft(start.colors) {
          case (p, (k, value)) =>
            Tone.values.find(_.key == k).get.set(p, Color.parse(value.str).get)
        }
        Scheme(id, colors)
      },
    xs => xs.forall(s => Scheme.validName(s.id)) && xs.distinctBy(_.id) == xs,
    "named palettes with a built-in preset and #RRGGBB colors",
  )

  private def field[A](name: String, format: Codec[A])(read: Settings => A)(
      write: (Settings, A) => Settings
  ): Field[A] = new Field(
    name,
    None,
    p => read(p.settings),
    (p, a) => p.copy(settings = write(p.settings, a)),
    format,
  )

  private def theme[A](key: String, format: Codec[A])(get: Theme => A)(
      put: (Theme, A) => Theme
  ) = field("theme." + key, format)(s => get(s.theme))((s, a) => s.copy(theme = put(s.theme, a)))

  val palettes = theme("palettes", palettesCodec)(_.palettes) { (t, xs) =>
    val updated = t.copy(palettes = xs)
    updated.copy(preset = updated.selected.id)
  }
  val scheme = new Field[String](
    "theme.preset",
    None,
    _.settings.theme.preset,
    (p, id) => {
      val t = p.settings.theme
      // A one-field reset may need to bring back a deleted file palette.
      val missing = p.base.theme.custom.filter(s => s.id == id && !t.schemes.exists(_.id == id))
      val available = missing.fold(t)(s => t.copy(palettes = (t.palettes :+ s).sortBy(_.id)))
      if (available.schemes.exists(_.id == id))
        p.copy(settings = p.settings.copy(theme = available.copy(preset = id)))
      else p
    },
    text.copy(expected = "a built-in or named palette"),
  )
  val font = theme("font", text)(_.font)((t, v) => t.copy(font = v))
  val mono = theme("mono", text)(_.mono)((t, v) => t.copy(mono = v))
  val iconTheme = theme("icon_theme", iconName)(_.iconTheme)((t, v) => t.copy(iconTheme = v))
  val typography = Vector(font, mono, iconTheme)
  val shortcuts =
    field("launcher.shortcuts", shortcutsCodec)(_.shortcuts)((s, v) => s.copy(shortcuts = v))
  private def command(
      key: String
  )(get: Commands => List[String])(put: (Commands, List[String]) => Commands) =
    field("commands." + key, argv)(s => get(s.commands))((s, v) =>
      s.copy(commands = put(s.commands, v))
    )
  val terminal = command("terminal")(_.terminal)((c, v) => c.copy(terminal = v))
  val files = command("files")(_.files)((c, v) => c.copy(files = v))
  val lock = command("lock")(_.lock)((c, v) => c.copy(lock = v))
  val suspend = command("suspend")(_.suspend)((c, v) => c.copy(suspend = v))
  val hibernate = command("hibernate")(_.hibernate)((c, v) => c.copy(hibernate = v))
  val logout = command("logout")(_.logout)((c, v) => c.copy(logout = v))
  val reboot = command("reboot")(_.reboot)((c, v) => c.copy(reboot = v))
  val poweroff = command("poweroff")(_.poweroff)((c, v) => c.copy(poweroff = v))
  val commands = Vector(terminal, files, lock, suspend, hibernate, logout, reboot, poweroff)

  val remember =
    field("gui.remember", boolean)(_.gui.remember)((s, v) => s.copy(gui = s.gui.copy(remember = v)))
  private val fixedCodec = Codec[Set[String]](
    keys => strings(keys.toVector.sorted),
    v => list(v).toSet -- retired,
    _.subsetOf(lockable),
    "known setting keys or groups",
  )
  val fixed =
    field("gui.fixed", fixedCodec)(_.gui.fixed)((s, v) => s.copy(gui = s.gui.copy(fixed = v)))
  private val outputLocks = Codec[Map[String, Set[String]]](
    locks => Obj.from(locks.toVector.sortBy(_._1).map((n, keys) => n -> fixedCodec.encode(keys))),
    v => v.obj.iterator.map((n, keys) => n -> fixedCodec.decode(keys)).toMap,
    _.forall((n, keys) => connector(n) && keys.subsetOf(outputKeys)),
    "display names and known display settings",
  )
  val fixedOutputs = field("gui.outputs", outputLocks)(_.gui.outputs)((s, v) =>
    s.copy(gui = s.gui.copy(outputs = v))
  )
  val policy = Vector(remember, fixed, fixedOutputs)
  private def service[A](key: String, format: Codec[A])(get: Services => A)(
      put: (Services, A) => Services
  ) = field(key, format)(s => get(s.services))((s, a) => s.copy(services = put(s.services, a)))

  val language: Field[Language] =
    field(
      "general.language",
      enumeration(
        Language.values,
        {
          case Language.Auto => "auto"; case Language.English => "en"; case Language.Chinese => "zh"
        },
      ),
    )(_.language)((s, a) => s.copy(language = a))
  val motion: Field[Boolean] = theme("motion", boolean)(_.motion)((t, a) => t.copy(motion = a))
  val radius: Field[Int] =
    theme("radius", number(Limits.radius))(_.radius)((t, a) => t.copy(radius = a))
  val opacity: Field[Int] = theme("opacity", number(Limits.opacity))(t => (t.opacity * 100).round)(
    (t, a) => t.copy(opacity = a / 100f)
  )
  val favorites: Field[Vector[String]] =
    field("launcher.favorites", stringsCodec)(_.favorites)((s, a) => s.copy(favorites = a))
  private val trayAppsCodec = Codec[TrayApps](
    apps => Obj("priority" -> strings(apps.priority), "hidden" -> strings(apps.hidden)),
    value => {
      require(value.obj.keysIterator.forall(k => k == "priority" || k == "hidden"))
      def ids(name: String) = value.obj.get(name).fold(Vector.empty[String])(list)
      TrayApps(ids("priority"), ids("hidden"))
    },
    apps =>
      stringsCodec.valid(apps.priority ++ apps.hidden) &&
        (apps.priority ++ apps.hidden).forall(id => id == id.trim),
    "a table with disjoint priority and hidden lists of unique tray IDs",
  )
  val trayApps: Field[TrayApps] =
    field("modules.tray_apps", trayAppsCodec)(_.trayApps)((s, a) => s.copy(trayApps = a))
  val notifications: Field[Boolean] =
    service("notifications.enabled", boolean)(_.notifications)((s, a) => s.copy(notifications = a))
  val notificationOutput: Field[String] = service("notifications.output", target)(
    _.notificationOutput
  )((s, a) => s.copy(notificationOutput = a))
  val notificationSound: Field[Boolean] =
    service("notifications.sound", boolean)(_.notificationSound)((s, v) =>
      s.copy(notificationSound = v)
    )
  private val mutedCodec = stringsCodec.copy(
    decode = v => list(v).distinctBy(NotificationRule.appKey),
    valid = apps =>
      apps.distinctBy(NotificationRule.appKey) == apps && apps.forall(NotificationRule.validSource),
  )
  val mutedApps: Field[Vector[String]] =
    service("notifications.muted_apps", mutedCodec)(_.mutedApps)((s, v) => s.copy(mutedApps = v))
  val toastEnabled: Field[Boolean] =
    service("notifications.toast_enabled", boolean)(_.toastEnabled)((b, a) =>
      b.copy(toastEnabled = a)
    )
  val toastSeconds: Field[Int] =
    service("notifications.toast_seconds", number(Limits.toastSeconds))(_.toastSeconds)((b, a) =>
      b.copy(toastSeconds = a)
    )
  val toastCountdown: Field[Boolean] =
    service("notifications.toast_countdown", boolean)(_.toastCountdown)((b, a) =>
      b.copy(toastCountdown = a)
    )
  val toastBody: Field[Boolean] =
    service("notifications.toast_body", boolean)(_.toastBody)((b, a) => b.copy(toastBody = a))
  val toastPosition: Field[ToastPosition] =
    service("notifications.toast_position", enumeration(ToastPosition.values))(_.toastPosition)(
      (b, a) => b.copy(toastPosition = a)
    )
  val toastLimit: Field[Int] =
    service("notifications.toast_limit", number(Limits.toastLimit))(_.toastLimit)((s, v) =>
      s.copy(toastLimit = v)
    )
  val notificationRules: Field[Vector[NotificationRule]] =
    service("notifications.rules", rulesCodec)(_.notificationRules)((s, v) =>
      s.copy(notificationRules = v)
    )
  val historyLimit: Field[Int] =
    service("notifications.history_limit", number(Limits.historyLimit))(_.historyLimit)((b, a) =>
      b.copy(historyLimit = a)
    )
  val tray: Field[Boolean] = service("services.tray", boolean)(_.tray)((s, a) => s.copy(tray = a))
  val audio: Field[Boolean] =
    service("services.audio", boolean)(_.audio)((s, a) => s.copy(audio = a))
  val brightness: Field[Boolean] =
    service("services.brightness", boolean)(_.brightness)((s, a) => s.copy(brightness = a))
  val network: Field[Boolean] =
    service("services.network", boolean)(_.network)((s, a) => s.copy(network = a))
  val media: Field[Boolean] =
    service("services.media", boolean)(_.media)((s, a) => s.copy(media = a))
  val refresh: Field[Int] =
    service("general.refresh_seconds", number(Limits.refresh))(_.refresh)((s, a) =>
      s.copy(refresh = a)
    )
  val osd: Field[Boolean] = service("osd.enabled", boolean)(_.osd)((s, a) => s.copy(osd = a))
  private def indicator[A](key: String, format: Codec[A])(get: OsdSettings => A)(
      put: (OsdSettings, A) => OsdSettings
  ): Field[A] = service("osd." + key, format)(s => get(s.indicators))((s, a) =>
    s.copy(indicators = put(s.indicators, a))
  )
  val osdSpeaker = indicator("speaker", boolean)(_.speaker)((s, a) => s.copy(speaker = a))
  val osdMicrophone =
    indicator("microphone", boolean)(_.microphone)((s, a) => s.copy(microphone = a))
  val osdAudioOutput =
    indicator("audio_output", boolean)(_.audioOutput)((s, a) => s.copy(audioOutput = a))
  val osdAudioInput =
    indicator("audio_input", boolean)(_.audioInput)((s, a) => s.copy(audioInput = a))
  val osdBrightness =
    indicator("brightness", boolean)(_.brightness)((s, a) => s.copy(brightness = a))
  val osdKeyboardBacklight =
    indicator("keyboard_backlight", boolean)(_.keyboardBacklight)((s, a) =>
      s.copy(keyboardBacklight = a)
    )
  val osdTouchpad = indicator("touchpad", boolean)(_.touchpad)((s, a) => s.copy(touchpad = a))
  val osdDoNotDisturb =
    indicator("do_not_disturb", boolean)(_.doNotDisturb)((s, a) => s.copy(doNotDisturb = a))
  val osdKeyboardLayout =
    indicator("keyboard_layout", boolean)(_.keyboardLayout)((s, a) => s.copy(keyboardLayout = a))
  val osdInputMethod =
    indicator("input_method", boolean)(_.inputMethod)((s, a) => s.copy(inputMethod = a))
  val osdOutput = indicator("output", target)(_.output)((s, a) => s.copy(output = a))
  val osdPosition = indicator("position", enumeration(OsdPosition.values))(_.position)((s, a) =>
    s.copy(position = a)
  )
  val osdMargin =
    indicator("margin", number(Limits.osdMargin))(_.margin)((s, a) => s.copy(margin = a))
  val osdWidth = indicator("width", number(Limits.osdWidth))(_.width)((s, a) => s.copy(width = a))
  val osdDurationMs = indicator("duration_ms", number(Limits.osdDurationMs))(_.durationMs)((s, a) =>
    s.copy(durationMs = a)
  )
  val osdPercentage =
    indicator("percentage", boolean)(_.percentage)((s, a) => s.copy(percentage = a))
  val osdGaugeStyle = indicator("gauge_style", enumeration(GaugeStyle.values))(_.gaugeStyle)(
    (s, a) => s.copy(gaugeStyle = a)
  )
  val osdSources: Vector[Field[Boolean]] = Vector(
    osdSpeaker,
    osdMicrophone,
    osdAudioOutput,
    osdAudioInput,
    osdBrightness,
    osdKeyboardBacklight,
    osdTouchpad,
    osdDoNotDisturb,
    osdKeyboardLayout,
    osdInputMethod,
  )
  val osdFields: Vector[Field[?]] = Vector(osd) ++ osdSources ++ Vector(
    osdOutput,
    osdPosition,
    osdMargin,
    osdGaugeStyle,
    osdWidth,
    osdDurationMs,
    osdPercentage,
  )
  // Resolve custom palette names only after their definitions have loaded.
  val appearanceFields: Vector[Field[?]] =
    Vector(palettes, scheme, radius, opacity, motion) ++ typography
  val notificationFields: Vector[Field[?]] = Vector(
    notifications,
    notificationOutput,
    toastEnabled,
    notificationSound,
    mutedApps,
    toastSeconds,
    toastCountdown,
    toastBody,
    toastPosition,
    historyLimit,
    toastLimit,
    notificationRules,
  )
  private def idle[A](key: String, codec: Codec[A])(get: IdleSettings => A)(
      put: (IdleSettings, A) => IdleSettings
  ) = service("idle." + key, codec)(s => get(s.idle))((s, v) => s.copy(idle = put(s.idle, v)))
  val idleLock = idle("lock_seconds", number(Limits.idleSeconds))(_.lockSeconds)((s, v) =>
    s.copy(lockSeconds = v)
  )
  val idleOff =
    idle("off_seconds", number(Limits.idleSeconds))(_.offSeconds)((s, v) => s.copy(offSeconds = v))
  val idleSuspend = idle("suspend_seconds", number(Limits.idleSeconds))(_.suspendSeconds)((s, v) =>
    s.copy(suspendSeconds = v)
  )
  val lockBeforeSleep =
    idle("lock_before_sleep", boolean)(_.lockBeforeSleep)((s, v) => s.copy(lockBeforeSleep = v))
  val serviceFields =
    Vector(tray, audio, media, network, brightness, lockBeforeSleep, idleLock, idleOff, idleSuspend)
  val generalFields: Vector[Field[?]] = Vector(language, refresh) ++ policy
  val actionFields: Vector[Field[?]] = shortcuts +: commands
  val global: Vector[Field[?]] = appearanceFields ++ Vector(favorites, trayApps) ++ actionFields ++
    notificationFields ++ osdFields ++ serviceFields ++ generalFields

  private val playlistCodec = Codec[Playlist](
    list => ujson.Arr.from(list.sources.map(ujson.Str(_))),
    data => Playlist.parse(data.arr.toVector.map(_.str)).get,
    list => list.valid && list.sources.forall(line),
    "an array of scenes, #RRGGBB colors or absolute image paths",
  )

  final class Output private[config] (val name: String) {
    private def bar[A](id: String, codec: Codec[A])(read: Bar => A)(write: (Bar, A) => Bar) =
      new Field[A](
        id,
        Some(name),
        p => read(p.bar(name)),
        (p, a) => p.setBar(name, id, b => write(b, a), inherit = false),
        codec,
        Some(read),
        Some(p => p.setBar(name, id, b => write(b, read(p.settings.bar)), inherit = true)),
      )
    val enabled: Field[Boolean] = bar("bar.enabled", boolean)(_.enabled)((b, a) =>
      if (a && Groups.of(b).all.isEmpty) b else b.copy(enabled = a)
    )
    val side: Field[Side] =
      bar("bar.side", enumeration(Side.values))(_.side)((b, a) => b.copy(side = a))
    val width: Field[Int] =
      bar("bar.width", number(Limits.width))(_.width)((b, a) => b.copy(width = a))
    val margin: Field[Int] =
      bar("bar.margin", number(Limits.margin))(_.margin)((b, a) => b.copy(margin = a))
    val reserve: Field[Boolean] =
      bar("bar.reserve", boolean)(_.reserve)((b, a) => b.copy(reserve = a))
    val workspace: Field[WorkspaceStyle] =
      bar("modules.workspace_style", enumeration(WorkspaceStyle.values))(_.workspaceStyle)((b, a) =>
        b.copy(workspaceStyle = a)
      )
    val empty: Field[Boolean] =
      bar("modules.show_empty", boolean)(_.showEmpty)((b, a) => b.copy(showEmpty = a))
    val previews: Field[Boolean] =
      bar("modules.workspace_previews", boolean)(_.workspacePreviews)((b, a) =>
        b.copy(workspacePreviews = a)
      )
    val date: Field[ClockDate] =
      bar(
        "modules.clock_date",
        enumeration(ClockDate.values, d => if (d == ClockDate.MonthDay) "month_day" else lower(d)),
      )(_.clockDate)((b, a) => b.copy(clockDate = a))
    val battery: Field[Boolean] =
      bar("modules.hide_full_battery", boolean)(_.hideFullBattery)((b, a) =>
        b.copy(hideFullBattery = a)
      )
    val light: Field[Boolean] =
      bar("modules.show_light", boolean)(_.showLight)((b, a) => b.copy(showLight = a))
    val menuTab: Field[MenuTab] =
      bar("modules.menu_tab", enumeration(MenuTab.values))(_.menuTab)((b, a) => b.copy(menuTab = a))
    val windowIcon: Field[Boolean] =
      bar("modules.window_icon", boolean)(_.windowIcon)((b, a) => b.copy(windowIcon = a))
    val clock12H: Field[Boolean] =
      bar("modules.clock_12h", boolean)(_.clock12H)((b, a) => b.copy(clock12H = a))
    val mediaCover: Field[Boolean] =
      bar("modules.media_cover", boolean)(_.mediaCover)((b, a) => b.copy(mediaCover = a))
    val statsNumbers: Field[Boolean] =
      bar("modules.stats_numbers", boolean)(_.statsNumbers)((b, a) => b.copy(statsNumbers = a))
    val trayLimit: Field[Int] =
      bar("modules.tray_limit", number(Limits.trayLimit))(_.trayLimit)((b, a) =>
        b.copy(trayLimit = a)
      )
    val traySize: Field[Int] =
      bar("modules.tray_size", number(Limits.traySize))(_.traySize)((b, a) => b.copy(traySize = a))
    val unreadCount: Field[Boolean] =
      bar("modules.unread_count", boolean)(_.unreadCount)((b, a) => b.copy(unreadCount = a))
    val networkAddress: Field[Boolean] =
      bar("modules.network_address", boolean)(_.networkAddress)((b, a) =>
        b.copy(networkAddress = a)
      )
    val showNetwork: Field[Boolean] =
      bar("modules.show_network", boolean)(_.showNetwork)((b, a) => b.copy(showNetwork = a))
    val showVolume: Field[Boolean] =
      bar("modules.show_volume", boolean)(_.showVolume)((b, a) => b.copy(showVolume = a))
    val wallpaperPlaylist: Field[Playlist] =
      bar("wallpaper.playlist", playlistCodec)(_.wallpaperPlaylist)((b, a) =>
        b.copy(wallpaperPlaylist = a)
      )
    val wallpaperOrder: Field[PlayOrder] =
      bar("wallpaper.order", enumeration(PlayOrder.values))(_.wallpaperOrder)((b, a) =>
        b.copy(wallpaperOrder = a)
      )
    val wallpaperPlaying: Field[Boolean] =
      bar("wallpaper.playing", boolean)(_.wallpaperPlaying)((b, a) => b.copy(wallpaperPlaying = a))
    val wallpaperDuration: Field[Int] =
      bar("wallpaper.duration_ms", number(Limits.wallpaperDuration))(_.wallpaperDuration)((b, a) =>
        b.copy(wallpaperDuration = a)
      )
    val wallpaperMinutes: Field[Int] =
      bar("wallpaper.minutes", number(Limits.wallpaperMinutes))(_.wallpaperMinutes)((b, a) =>
        b.copy(wallpaperMinutes = a)
      )
    val wallpaperTransitions: Field[Transitions] =
      bar("wallpaper.transitions", transitionsCodec)(_.wallpaperTransitions)((b, a) =>
        b.copy(wallpaperTransitions = a)
      )
    val groups: Field[Groups] = bar("bar.modules", groupsCodec)(Groups.of)((b, a) =>
      if (b.enabled && a.all.isEmpty) b else a.on(b)
    )
    val wallpaper =
      bar("wallpaper.source", backgroundCodec)(_.wallpaper)((b, a) => b.copy(wallpaper = a))
    val layout: Vector[Field[?]] = Vector(enabled, side, width, margin, reserve)
    def options(module: Module): Vector[Field[?]] = module match {
      case Module.Launcher => Vector(menuTab)
      case Module.Workspaces => Vector(workspace, empty, previews)
      case Module.Windows => Vector(windowIcon)
      case Module.Clock => Vector(date, clock12H)
      case Module.Media => Vector(mediaCover)
      case Module.Stats => Vector(statsNumbers)
      case Module.Tray => Vector(trayLimit, traySize)
      case Module.Notifications => Vector(unreadCount)
      case Module.Status => Vector(showNetwork, networkAddress, showVolume, battery, light)
      case Module.Session => Vector.empty
    }
    val moduleOptions: Vector[Field[?]] =
      Module.values.toVector.flatMap(options)
    val slideshow: Vector[Field[?]] = Vector(
      wallpaperPlaylist,
      wallpaperPlaying,
      wallpaperOrder,
      wallpaperMinutes,
      wallpaperTransitions,
      wallpaperDuration,
    )
    val all: Vector[Field[?]] = layout ++ moduleOptions ++ slideshow ++ Vector(groups, wallpaper)
  }

  val defaults = new Output("")
  def output(name: String): Output = if (name.isEmpty) defaults else new Output(name)
  private def keys(fields: Vector[Field[?]]): Set[String] =
    fields.flatMap(f => Vector(f.key, f.key.takeWhile(_ != '.'))).toSet
  lazy val outputKeys: Set[String] = keys(defaults.all)
  lazy val lockable: Set[String] = keys(global.filterNot(policy.contains)) ++ outputKeys
}
