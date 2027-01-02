package waike.shell

import cats.effect.IO
import java.time.LocalDate
import waike.config.{Background, Settings}
import waike.desktop.*
import waike.desktop.bus.Notice
import waike.graphics.*
import waike.shell.preferences.{Editor, Page}

private[waike] object Preview {
  def sample(settings: Settings, name: String, panel: Option[Panel]): Model = {
    val services = settings.services
    val order = settings.favorites.zipWithIndex.toMap
    val spaces = Vector.tabulate(5) { i =>
      Workspace(
        i + 10L,
        i + 1,
        Vector("Studio", "Code", "Notes", "Chat", "")(i),
        name,
        i == 1,
        i == 1,
        false,
        if (i < 4) Some(i + 1L) else None,
      )
    }
    val apps = Vector(
      "Alacritty",
      "Blender",
      "Calculator",
      "Calendar",
      "Chromium",
      "Files",
      "Firefox",
      "Inkscape",
      "Music",
      "Notes",
      "Settings",
      "Terminal",
      "Visual Studio Code",
      "图片查看器",
    ).map { app =>
      val exe = app.toLowerCase(java.util.Locale.ROOT).replace(" ", "-")
      app match {
        case "Terminal" => Application("termi.desktop", app, "termi", None)
        case "Files" => Application("org.gnome.Nautilus.desktop", app, "nautilus", None)
        case _ => Application(exe + ".desktop", app, exe, None)
      }
    }.sortBy(a => order.getOrElse(a.id, Int.MaxValue))
    val windows = Vector(
      Window(1, "Quiet light  ·  Field notes", "notes", Some(10), false, false),
      Window(2, "Canvas.scala  —  Waike", "visual-studio-code", Some(11), true, false),
      Window(3, "桌面设计参考", "firefox", Some(12), false, false),
      Window(4, "Conversations", "chat", Some(13), false, false),
    )
    val machine = Machine(
      Some(27),
      Memory(16384000L, 6225920L, 8388608L, 7987200L),
      12560,
      Some(Battery(84, "Charging")),
      Option.when(services.brightness)(67),
      Vector(12, 26, 9, 17, 96, 34, 6, 21, 39, 15, 31, 18).map(Some(_)),
    )
    val history = Vector.tabulate(Machine.historyLimit - 1) { i =>
      val burst = if (i >= 21 && i <= 29) 46 - (i - 25).abs * 7 else 0
      val cpu = (21 + math.sin(i * .78) * 12 + i % 6 * 3).toInt + burst
      val used = 50 + i / 5 + (if (i >= 22 && i < 37) 9 else 0)
      machine.copy(
        cpu = Some(cpu),
        memory = machine.memory.copy(available = machine.memory.total * (100 - used) / 100),
        uptime = machine.uptime - (Machine.historyLimit - 1 - i) * services.refresh,
      )
    } :+ machine
    val processes = Vector(
      Processes.Load("firefox", Some(9.4), 1835008L),
      Processes.Load("clang", Some(7.6), 584704L),
      Processes.Load("niri", Some(3.1), 167936L),
      Processes.Load("code", Some(1.8), 1163264L),
    )
    val ranking = Processes.Ranking(processes.take(3), processes.sortBy(-_.rssKiB).take(3))
    val audio = Audio(
      Vector(
        AudioDevice(12, "headset", "Headphones", false, 46, false),
        AudioDevice(17, "internal", "Built-in speakers", false, 72, false),
        AudioDevice(21, "mic", "Built-in microphone", true, 100, false),
      ),
      "headset",
      "mic",
    )
    val info = SystemInfo(
      machine,
      if (services.audio) audio else Audio(),
      Option.when(services.network)(
        NetworkInfo(
          radio = true,
          blocked = false,
          primaryPath = "/active",
          links = Vector(
            NetworkLink(
              LinkRef("/active", "/saved/0", ""),
              "Atelier",
              LinkKind.Wireless,
              default4 = true,
              default6 = true,
              ipv4 =
                IPConfig(Vector(Address("192.168.1.21", 24)), "192.168.1.1", Vector("192.168.1.1")),
              ipv6 = IPConfig(
                Vector(Address("2001:db8:50::21", 64), Address("fe80::42:39ff:fe7a:b021", 64)),
                "fe80::1",
              ),
            )
          ),
          inventory = Some {
            val device = InterfaceRef("/devices/0", "wlan0")
            val points = Vector(
              ("Atelier", WifiSecurity.Sae, 94, 5180),
              ("Library", WifiSecurity.Personal, 78, 2437),
              ("Studio 5G", WifiSecurity.Personal, 86, 5240),
              ("Winter Garden", WifiSecurity.Open, 65, 2462),
              ("工坊", WifiSecurity.Enterprise, 47, 2412),
              ("Guest", WifiSecurity.EnhancedOpen, 32, 2412),
            ).zipWithIndex.map { case ((name, security, strength, frequency), i) =>
              AccessPoint(
                "/ap/" + i,
                device,
                name.getBytes("UTF-8").toVector,
                security,
                strength,
                frequency,
                "02:00:00:00:00:0" + i,
              )
            }
            val saved = points.take(2).zipWithIndex.map { (p, i) =>
              WifiSaved("/saved/" + i, p.name, p.ssid, p.security, true)
            }
            val profiles = Vector(
              WifiProfile(
                saved.head,
                device,
                WifiState.Connected,
                "/active",
                Some(points.head),
              ),
              WifiProfile(saved(1), device, WifiState.Available),
            )
            NetworkInventory(
              Vector(
                NetworkDevice(
                  device,
                  LinkKind.Wireless,
                  "/active",
                  mac = "02:42:39:7A:B0:21",
                  mtu = 1500,
                )
              ),
              saved.map(s =>
                NetworkProfile(
                  s.path,
                  s.uuid,
                  s.name,
                  LinkKind.Wireless,
                  s.autoConnect,
                  "auto",
                  "auto",
                  Some(s),
                )
              ),
              WifiNetworks.merge(Vector(device), profiles, points, saved),
            )
          },
        )
      ),
      Option.when(services.media)(
        Track(
          "Stillwater",
          "The Low Isles",
          true,
          "Music",
          None,
          232000000,
          82000000,
          seekable = true,
        )
      ),
    )
    val inbox = Inbox(
      Vector(
        Entry(
          Notice(
            2,
            "Calendar",
            "Design review",
            "Studio  ·  10:30 – 11:00",
            Vector("open" -> "Open calendar"),
          ),
          "09:24",
          Long.MaxValue,
          true,
          true,
        ),
        Entry(
          Notice(1, "Files", "Transfer complete", "12 photos saved to Pictures"),
          "09:16",
          0,
          false,
          true,
        ),
      )
    )
    val date = LocalDate.of(2026, 12, 17)
    val model = Model(
      settings,
      LocalClock(date, 9, 41, date.toEpochDay * 1440 + 9 * 60 + 41),
      ClockTools(),
      Desktop(spaces, windows, connected = true),
      info,
      history,
      apps,
      if (services.notifications) inbox else Inbox(),
      items =
        if (panel.contains(Panel.Tray))
          Vector("Terminal", "Files", "Telegram", "Music", "Calendar").map(n =>
            waike.desktop.bus.TrayItem(n, "/StatusNotifierItem", n, n, menu = Some("/Menu"))
          )
        else Vector.empty,
      popup =
        panel.map(p => Popup(name, p, processes = Option.when(p == Panel.Performance)(ranking))),
      notificationServer = services.notifications,
      playhead = 82,
      connected = (Vector(name) ++ settings.outputs.keys.toVector.sorted).distinct,
    )
    model
  }

  def render(
      file: String,
      settings: Settings,
      name: String,
      panel: Option[Panel],
      size: Size,
      scale: Float,
      page: Option[Page] = None,
  ): IO[Unit] = {
    val theme = settings.theme
    Raster.png(file, size, scale, theme.font, theme.mono) { c =>
      val base = sample(settings, name, panel)
      val model = page.fold(base)(p =>
        base.copy(popup =
          base.popup.map(_.copy(editor = Some(Editor.start(base.preferences, name, p))))
        )
      )
      val profile = settings.display(name)
      val wallpaper =
        model.wallpaper(name) match {
          case Background.External => Background.Landscape
          case image => image
        }
      Wallpaper.paint(c, size, wallpaper, theme.colors, profile.side)
      if (profile.enabled || model.popup.isDefined) {
        val screen = new Screen(name, profile, theme, c)
        screen.update(model, size, size, Size(360, 100), 0)
        screen.paintRail(c, 300000000L, screen.advanceSheet(300000000L))
        screen.paintSheet(c, 300000000L)
      }
    }
  }
}
