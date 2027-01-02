package waike.shell

import java.util.Locale
import waike.graphics.*

private object Icons {
  val mark =
    "M2 12 C9 11 11 8 12 1 C13 8 15 11 22 12 C15 13 13 16 12 23 C11 16 9 13 2 12 Z M18 3 L19 1 L20 3 L22 4 L20 5 L19 7 L18 5 L16 4 Z"
  val apps = "M4 4H10V10H4Z M14 4H20V10H14Z M4 14H10V20H4Z M14 14H20V20H14Z"
  val windows = "M4 5H20Q21 5 21 6V16Q21 17 20 17H4Q3 17 3 16V6Q3 5 4 5Z M9 5V17 M7 21H17"
  val gear =
    "M10 2H14L14.7 4.5L16.3 5.2L18.7 4.1L21 7.5L19.3 9.5L19.6 11L22 12V15L19.3 15.6L18.3 17.1L18.8 19.4L15.7 21.2L13.9 19.4L12 19.7L10.3 21.8L7 20.3L7.1 17.8L5.6 16.5L3.3 16.5L2 13L4.3 11.4L4.7 9.6L3.3 7.5L6 4.7L8.2 5.5L9.4 4.7Z M15.4 12A3.4 3.4 0 1 1 8.6 12A3.4 3.4 0 1 1 15.4 12"
  val rail = "M3 5Q3 3 5 3H19Q21 3 21 5V19Q21 21 19 21H5Q3 21 3 19Z M9 3V21 M6 7V9"
  val menu = "M4 6H20 M4 12H20 M4 18H20"
  val undo = "M8 5L3 10L8 15 M3 10H14A6 6 0 0 1 14 22"
  val redo = "M16 5L21 10L16 15 M21 10H10A6 6 0 0 0 10 22"
  val star = "M12 2L15 8.5L22 9.5L17 14.5L18.2 21.5L12 18L5.8 21.5L7 14.5L2 9.5L9 8.5Z"
  val minus = "M5 12H19"
  val plus = "M5 12H19M12 5V19"
  val copy =
    "M9 8H19Q21 8 21 10V19Q21 21 19 21H10Q8 21 8 19V9Z M5 16H4Q3 16 3 14V5Q3 3 5 3H14Q16 3 16 5"
  val list =
    "M9 6H21 M9 12H21 M9 18H21 M3 5.5L4 6.5L6 4.5 M3 11.5L4 12.5L6 10.5 M3 17.5L4 18.5L6 16.5"
  val info = "M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12 M12 11V17 M12 7V7.5"
  val overview = "M3 5H21 M3 19H21 M3 9H14V15H3Z M18 9H21V15H18Z"
  val search = "M17 10.5A6.5 6.5 0 1 1 4 10.5A6.5 6.5 0 1 1 17 10.5 M15 15L21 21"
  val terminal = "M3 5Q3 4 4 4H20Q21 4 21 5V19Q21 20 20 20H4Q3 20 3 19Z M7 9L10 12L7 15 M13 15H17"
  val files =
    "M2.5 6Q2.5 4 4.5 4H9L11.5 7H19.5Q21.5 7 21.5 9V18Q21.5 20 19.5 20H4.5Q2.5 20 2.5 18Z M3 10H21"
  val close = "M6 6L18 18 M18 6L6 18"
  val clear = "M4 6H20 M9 6V3H15V6 M6 6L7 20H17L18 6 M10 10V16 M14 10V16"
  val up = "M5 15L12 8L19 15"
  val down = "M5 9L12 16L19 9"
  val left = "M15 5L8 12L15 19"
  val right = "M9 5L16 12L9 19"
  val enter = "M20 6V14H5 M10 9L5 14L10 19"
  val check = "M4 12L9.5 17.5L20 6.5"
  val clock = "M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12 M12 7V12L15.5 14"
  val calendar =
    "M4 6Q4 5 5 5H19Q20 5 20 6V19Q20 20 19 20H5Q4 20 4 19Z M8 3V7 M16 3V7 M4 10H20 M8 14H10 M14 14H16 M8 17H10"
  val alarm =
    "M20 14A8 8 0 1 1 4 14A8 8 0 1 1 20 14 M4 3L1.5 6 M20 3L22.5 6 M12 10V14L15 16 M6 20L4 22 M18 20L20 22"
  val hourglass = "M5 3H19 M5 21H19 M6 3V6Q6 9 12 12Q18 15 18 18V21 M18 3V6Q18 9 12 12Q6 15 6 18V21"
  val timer = "M20 14A8 8 0 1 1 4 14A8 8 0 1 1 20 14 M9 2H15 M12 6V2 M18 8L20 6 M12 14L15 11"
  val reset = "M4 10A8.5 8.5 0 1 1 5 17 M4 4V10H10"
  val chain =
    "M9 15L15 9 M8 10L5 13A4.25 4.25 0 0 0 11 19L14 16 M10 8L13 5A4.25 4.25 0 0 1 19 11L16 14"
  val unchain =
    "M7 11L5 13A4.25 4.25 0 0 0 11 19L13 17 M11 7L13 5A4.25 4.25 0 0 1 19 11L17 13 M3 4L7 8 M17 16L21 20"
  val speaker = "M3 9H7L12 5V19L7 15H3Z M16 9Q19 12 16 15 M19 6Q25 12 19 18"
  val headphones =
    "M3 15V12A9 9 0 0 1 21 12V15 M3 14H7V21H5Q3 21 3 19Z M21 14H17V21H19Q21 21 21 19Z"
  val mute = "M3 9H7L12 5V19L7 15H3Z M16 9L22 15 M22 9L16 15"
  val mic = "M9 6A3 3 0 1 1 15 6V12A3 3 0 1 1 9 12Z M5 11A7 7 0 0 0 19 11 M12 18V21 M9 21H15"
  val micOff =
    "M3 3L21 21 M9 5A3 3 0 0 1 15 6V10 M9 9V12A3 3 0 0 0 14 14 M5 11A7 7 0 0 0 16.5 16.5 M19 11V13 M12 18V21"
  val sun =
    "M16 12A4 4 0 1 1 8 12A4 4 0 1 1 16 12 M12 2V4 M12 20V22 M2 12H4 M20 12H22 M5 5L6.5 6.5 M17.5 17.5L19 19 M19 5L17.5 6.5 M6.5 17.5L5 19"
  val moon = "M20 15.5A9 9 0 0 1 8.5 4A9 9 0 1 0 20 15.5Z"
  val hibernate =
    "M17 9.5A6 6 0 0 1 9.5 2A5.8 5.8 0 1 0 17 9.5Z M4 15H20Q22 15 22 17V19Q22 21 20 21H4Q2 21 2 19V17Q2 15 4 15Z M17 18H18"
  val scan = "M4 10A8 8 0 0 1 18 6L20 9 M20 4V9H15 M20 14A8 8 0 0 1 6 18L4 15 M4 20V15H9"
  val wifi = "M2 8Q12 0 22 8 M5 12Q12 6 19 12 M8 16Q12 12 16 16 M11.8 19.5H12.2"
  val wifiOff =
    "M3 3L21 21 M2 8Q4 6 6 6 M10 4Q17 4 22 8 M5 12Q7 10 10 10 M15 10L19 12 M8 16Q12 12 16 16 M11.8 19.5H12.2"
  val shield = "M12 2L21 6V11Q21 18 12 22Q3 18 3 11V6Z M8 11L11 14L16 9"
  val network = "M3 4H21V17H3Z M12 17V21 M8 21H16 M7 13V11 M12 13V8 M17 13V10"
  val layers = "M2 7L12 2L22 7L12 12Z M2 12L12 17L22 12 M2 17L12 22L22 17"
  def link(kind: waike.desktop.LinkKind): String = {
    import waike.desktop.LinkKind.*
    kind match {
      case Ethernet => network
      case Wireless => wifi
      case Vpn | WireGuard => shield
      case Other => layers
    }
  }
  val ethernet = "M3 4H21V16H3Z M12 16V20 M8 20H16 M6 12L9 9 M10 12L13 9"
  val battery = "M2 8Q2 6 4 6H17Q19 6 19 8V16Q19 18 17 18H4Q2 18 2 16Z M22 10V14"
  val bolt = "M13 2L5 14H11L10 22L19 10H13Z"
  val bell = "M5 15L6 13V10Q6 4 12 4Q18 4 18 10V13L20 17H4Z M10 20Q12 22 14 20 M12 4V2"
  val music =
    "M9 17V6L20 4V15 M9 17A3 3 0 1 1 3 17A3 3 0 1 1 9 17 M20 15A3 3 0 1 1 14 15A3 3 0 1 1 20 15 M9 10L20 8"
  val play = "M7 4Q7 2 9 3L21 11Q22.5 12 21 13L9 21Q7 22 7 20Z"
  val pause = "M6 5H10V19H6Z M14 5H18V19H14Z"
  val previous = "M6 6V18 M18 6L10 12L18 18Z"
  val next = "M18 6V18 M6 6L14 12L6 18Z"
  val chip =
    "M5 5H19V19H5Z M9 9H15V15H9Z M9 2V5 M15 2V5 M9 19V22 M15 19V22 M2 9H5 M2 15H5 M19 9H22 M19 15H22"
  val pulse = "M2 12H6L9 4L14 20L17 12H22"
  val swap = "M3 7H20L16 3 M21 17H4L8 21"
  val sliders =
    "M4 8H9 M14 8H20 M4 16H11 M16 16H20 M14 8A2.5 2.5 0 1 1 9 8A2.5 2.5 0 1 1 14 8 M16 16A2.5 2.5 0 1 1 11 16A2.5 2.5 0 1 1 16 16"
  val power = "M12 3V12 M6.4 6.4A8.5 8.5 0 1 0 17.6 6.4"
  val lock =
    "M5 10H19Q20 10 20 11V20Q20 21 19 21H5Q4 21 4 20V11Q4 10 5 10Z M7 10V7A5 5 0 0 1 17 7V10 M12 14V17"
  val logout = "M11 4H5Q3 4 3 6V18Q3 20 5 20H11 M10 12H21 M16 7L21 12L16 17"
  val monitor = "M4 4H20Q21 4 21 5V15Q21 16 20 16H4Q3 16 3 15V5Q3 4 4 4Z M12 16V20 M8 20H16"
  val keyboard =
    "M4 5H20Q22 5 22 7V17Q22 19 20 19H4Q2 19 2 17V7Q2 5 4 5Z M6 9H6.2 M10 9H10.2 M14 9H14.2 M18 9H18.2 M6 12H6.2 M10 12H10.2 M14 12H14.2 M18 12H18.2 M8 15H16"
  val keyboardLight = "M3 11H21V20H3Z M7 15H7.1 M12 15H12.1 M17 15H17.1 M12 3V7 M5 5L7 7 M19 5L17 7"
  val capsLock = "M12 3L3 12H7V16H17V12H21Z M7 20H17"
  val numLock = "M10 4L7 20 M17 4L14 20 M4 9H21 M3 15H20"
  val scrollLock = "M5 4H19 M12 8V20 M7 15L12 20L17 15"
  val touchpad =
    "M5 4H19Q21 4 21 6V18Q21 20 19 20H5Q3 20 3 18V6Q3 4 5 4Z M3 14H21 M12 14V20"

  val code = "M7 7L2 12L7 17 M17 7L22 12L17 17 M14 4L10 20"
  val globe = "M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12 M2 12H22 M12 2Q3 12 12 22Q21 12 12 2"
  val edit = "M4 18L17 5Q19 3 21 6Q22 7 20 9L8 21H3Z M14 8L18 12"
  val palette =
    "M12 2A10 10 0 0 0 12 22C15 22 15.5 19.8 14.3 18C13 16 14 14 16.5 14H18C20.5 14 22 12.4 22 10C22 5.5 17 2 12 2Z M6.5 12v.2 M9 7.7v.2 M13.5 6.5v.2 M17.6 9v.2"
  val picture =
    "M5 3H19Q21 3 21 5V19Q21 21 19 21H5Q3 21 3 19V5Q3 3 5 3 M3 17L8 12L12 16L16 11L21 16 M16 7H16.3"
  val calc = "M4 7H10 M7 4V10 M14 7H20 M5 15L9 19 M5 19L9 15 M14 15H20 M14 19H20"
  val chat = "M4 18Q2 16 2 11Q2 3 12 3Q22 3 22 11Q22 19 12 19H10L4 22Z M7 9H17 M7 13H13"

  // Unrelated desktop entries can share an executable such as flatpak.
  private def category(raw: String): Option[String] = {
    val id = raw.toLowerCase(Locale.ROOT).stripSuffix(".desktop")
    val name = id.substring(id.lastIndexOf('.') + 1)
    name match {
      case "termi" | "terminal" | "alacritty" | "kitty" | "foot" | "wezterm" | "konsole" |
          "ghostty" =>
        Some(terminal)
      case "files" | "nautilus" | "thunar" | "dolphin" | "nemo" => Some(files)
      case "firefox" | "firefox-esr" | "librewolf" | "chromium" | "chrome" | "browser" | "brave" |
          "google-chrome" =>
        Some(globe)
      case "visual-studio-code" | "visual studio code" | "code" | "codium" | "vim" | "nvim" |
          "zed" =>
        Some(code)
      case "calculator" | "gnome-calculator" => Some(calc)
      case "calendar" | "gnome-calendar" => Some(calendar)
      case "music" | "mpv" | "vlc" | "spotify" => Some(music)
      case "settings" | "gnome-control-center" => Some(sliders)
      case "notes" | "inkscape" | "texteditor" | "obsidian" => Some(edit)
      case "imgv" | "blender" | "图片查看器" | "loupe" => Some(picture)
      case "chat" | "discord" | "telegram" | "telegram-desktop" | "signal" => Some(chat)
      case _ => None
    }
  }

  def fallback(id: String, command: String, title: String): Option[String] =
    category(id).orElse(category(command)).orElse(category(title))

  def symbol(
      c: Canvas,
      title: String,
      program: String,
      r: Rect,
      tint: Color,
      command: String = "",
  ): Unit = {
    fallback(program, command, title) match {
      case Some(path) => c.icon(path, r, tint)
      case None =>
        val letter =
          if (title.isEmpty) "?"
          else title.substring(0, title.offsetByCodePoints(0, 1)).toUpperCase(Locale.ROOT)
        c.text(letter, r, Font(15, 700), tint, Align.Center)
    }
  }
}
