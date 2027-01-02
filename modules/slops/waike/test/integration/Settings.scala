//| extends: mill.script.ScalaModule.Raw
//| scalaVersion: 3.10.1
//| moduleDeps: [VirtualInput.scala]
//| mvnDeps: [io.github.edadma::toml:0.2.2]

package integration

import Session.*
import Support.*
import io.github.edadma.toml.{TomlParser, TomlValue}
import scala.util.Using
import ujson.{Arr, Obj, Value}

final class Settings(session: Session, dragPointer: VirtualInput.Drag) {
  import session.*
  private val profile = root / "preferences.toml"
  private val text = config + "\n[gui]\nfixed = [\"services.network\", \"bar.side\"]\n"
  private val ephemeral = config + "\n[gui]\nremember = false\n"
  private val favorites = Arr("fixture.desktop", "probe.desktop")
  private def ready = frame().near(34, 21, accent) && frame(secondary).near(1114, 21, accent)
  private def snap(name: String): Unit = snapshot(s"settings-$name")
  private def back(): Unit = {
    run("wtype", "-s", "120", "-M", "alt", "-k", "Left", "-m", "alt")
    ()
  }
  private def fieldMenu(): Unit = {
    run("wtype", "-s", "120", "-M", "shift", "-k", "F10", "-m", "shift")
    ()
  }
  private def drag(x: Int, start: Int, stop: Int): Unit = {
    move(x, start)
    pause(80)
    dragPointer(0, stop - start)
    pause(100)
  }
  private def clipboard(): String = {
    val result = attempt("wl-paste", "-n")
    if (result.exitCode == 0) result.out.text() else ""
  }
  private def copied(label: String, marker: String): String = {
    var data = ""
    eventually(label) {
      data = clipboard()
      data.contains(marker)
    }
    data
  }
  private def toml(data: String): Value = {
    def convert(value: TomlValue): Value = value match {
      case TomlValue.Str(s) => ujson.Str(s)
      case TomlValue.Bool(b) => ujson.Bool(b)
      case TomlValue.Num(n) => ujson.Num(n.toDouble)
      case TomlValue.Arr(xs) => Arr.from(xs.map(convert))
      case TomlValue.Obj(xs) => Obj.from(xs.iterator.map((k, v) => k -> convert(v)))
      case other => sys.error(s"Unexpected TOML value $other")
    }
    convert(TomlValue.Obj(TomlParser.parse(data).fold(sys.error, _.root)))
  }
  private def read(path: os.Path) = ujson.read(os.read(path))
  private def value(group: Value, key: String): Option[Value] = group.obj.get(key).map(_("value"))

  def check(): Unit = {
    os.write(profile, text)
    layout()
    os.write(
      apps / "fixture.desktop",
      os.read(apps / "probe.desktop").replace("WaylandTest Probe", "Fixture Example"),
    )
    val initial = stateFiles
    shell("settings", profile) {
      eventually("settings rails", 25)(ready)
      toggle("launcher")
      ctrl("comma")
      eventually("open settings from launcher")(visible())
      snap("open")
      click(810, 184)
      run("wtype", "-s", "100", "FFBC73")
      snap("palette")
      assert(ready, "draft colors escaped the preview")
      key("Return")
      eventually("apply custom palette to both rails") {
        frame().near(34, 21, 0xffbc73) && frame(secondary).near(1114, 21, 0xffbc73)
      }
      val saved = newFile(initial)
      def local = read(saved)("settings")
      def outputs = read(saved)("outputs")
      val palette = local("theme.preset")("value").str
      assert(local("theme.palettes")("value")(palette)("accent").str == "#FFBC73")
      ctrl("z")
      eventually("undo palette")(ready)
      // Sample bare background on both sides of the join before releasing the slider.
      val initialColor = frame().rgb(65, 275)
      move(720, 448)
      pause(80)
      dragPointer(
        -90,
        0, {
          eventually("opacity changes on the settings panel and rail during a drag") {
            val image = frame()
            !image.near(65, 275, initialColor, 25) && image.near(55, 275, image.rgb(65, 275), 3)
          }
          snap("opacity-drag")
        },
      )
      ctrl("z")
      eventually("undo opacity drag")(frame().near(65, 275, initialColor, 2))
      ctrl("f")
      snap("search-directory")
      run("wtype", "-s", "90", "systray count")
      snap("search-tray")
      key("Return")
      back()
      key("Return")
      key("Right")
      eventually("Alt+Left restores the search selection") {
        outputs.obj.get(primary).flatMap(value(_, "modules.tray_limit")).contains(ujson.Num(5))
      }
      snap("tray")
      ctrl("z")
      find("notifications.toast_seconds")
      snap("notifications")
      val sky = frame().rgb(1110, 46)
      click(770, 403)
      eventually("preview on the focused display")(!frame().near(1110, 46, sky, 15))
      snap("notification-preview")
      find("notifications.rules")
      eventually("leaving the preview closes the test banner")(frame().near(1110, 46, sky, 4))
      run("wtype", "-s", "90", "example.mail")
      key("Return")
      snap("rule-draft")
      assert(!local.obj.contains("notifications.rules"))
      click(638, 273)
      eventually("first edit creates the selected app rule") {
        value(local, "notifications.rules").exists { rules =>
          rules(0)("app").str == "example.mail" && rules(0)("delivery").str == "quiet"
        }
      }
      snap("rule")
      ctrl("z")
      eventually("undo creation removes the rule")(!local.obj.contains("notifications.rules"))
      find("idle.lock_seconds")
      snap("idle")
      key("Return")
      snap("idle-presets")
      // Move from 5 minutes through the remaining presets to the custom picker.
      for (_ <- 1 to 6) key("Down")
      key("Return")
      pause(300)
      key("Left")
      run("wtype", "-s", "90", "995959")
      snap("idle-custom")
      assert(!local.obj.contains("idle.lock_seconds"))
      key("Return")
      eventually("custom idle timeout applies on save") {
        value(local, "idle.lock_seconds").contains(ujson.Num(359999))
      }
      ctrl("z")
      eventually("one undo restores the original timeout")(!local.obj.contains("idle.lock_seconds"))
      checkImages()
      eventually("selecting the same transition explicitly keeps it independent") {
        outputs.obj.get(primary).flatMap(value(_, "wallpaper.transitions")).contains(Arr("ink"))
      }
      find("wallpaper.transitions")
      fieldMenu()
      key("Up")
      key("Return")
      eventually("follow the default transitions again")(!outputs.obj.contains(primary))
      find("theme.radius")
      key("Right")
      eventually("auto-save radius")(value(local, "theme.radius").exists(_.num == 23))
      assert(visible())
      ctrl("z")
      key("Escape")
      eventually("close after undo")(!visible())
      assert(local == Obj())

      showSettings()
      find("theme.opacity")
      key("Left")
      ctrl("z")
      ctrl("y")
      click(1110, 380)
      eventually("outside click closes edited settings")(!visible())
      assert(local("theme.opacity")("value").num == 96)
      run(bin, "--reload")
      eventually("live changes survived reload")(ready)
      showSettings()
      click(135, 346)
      move(366, 499)
      eventually("hovering the reserve label highlights the row through both margins") {
        val image = frame()
        val fill = image.rgb(600, 499)
        image.near(303, 499, fill, 3) && image.near(851, 499, fill, 3) &&
        !image.near(303, 444, fill, 10)
      }
      snap("toggle-hover")
      move(322, 499)
      eventually("only the inheritance shortcut is highlighted under the pointer") {
        val image = frame()
        image.near(600, 499, image.rgb(303, 444), 3) &&
        (312 to 331).exists(x => (490 to 508).exists(y => image.near(x, y, accent, 20)))
      }
      snap("inherit-hover")
      val idle = frame()
      move(558, 390)
      eventually("a stepper reveals the chain without highlighting the numeric row") {
        val image = frame()
        val glyph = for (x <- 312 to 331; y <- 381 to 399) yield (x, y)
        image.near(303, 390, idle.rgb(303, 390), 3) &&
        glyph.count((x, y) => !image.near(x, y, idle.rgb(x, y), 32)) > 10
      }
      move(616, 390)
      pause(80)
      dragPointer(40, 0)
      eventually("host rail resized while editing") {
        outputs.obj.get(primary).flatMap(value(_, "bar.width")).exists(_.num > 58)
      }
      ctrl("z")
      eventually("resize kept keyboard focus")(!outputs.obj.contains(primary) && visible())
      find("bar.width")
      fieldMenu()
      snap("inheritance")
      key("Down")
      key("Return")
      eventually("pinning a default persists without changing the width") {
        outputs.obj.get(primary).flatMap(value(_, "bar.width")).exists(_.num == 52)
      }
      ctrl("z")
      eventually("undo returns to inheritance")(!outputs.obj.contains(primary))
      click(789, 190) // Select HEADLESS-2.
      snap("bar")
      find("bar.width")
      key("Right")
      find("bar.side")
      key("Left")
      key("Return")
      eventually("old gui.fixed does not block editing the side") {
        outputs.obj.get(secondary).flatMap(value(_, "bar.side")).exists(_.str == "left")
      }
      ctrl("z")
      eventually("undo restores the configured side")(!outputs(secondary).obj.contains("bar.side"))
      click(135, 395)
      drag(432, 270, 418) // Main menu below Clock on the selected display.
      snap("modules")
      click(140, 426)
      click(406, 191)
      for (query <- List("Probe", "Fixture")) {
        run("wtype", "-s", "90", query, "-s", "80", "-k", "Return")
        key("Escape")
      }
      drag(370, 283, 360)
      snap("favorites")
      click(140, 757)
      snap("review")
      move(852, 242)
      eventually("review hover covers the gaps on both sides of restore and stops at the divider") {
        val image = frame()
        val fill = image.rgb(600, 242)
        image.near(300, 242, fill, 2) && image.near(809, 242, fill, 2) &&
        image.near(852, 242, fill, 2) && !image.near(600, 302, fill, 10)
      }
      snap("review-hover")
      ctrl("c")
      val changes = toml(copied("copy local changes", "[theme]"))
      assert(changes.obj.keySet == Set("theme", "launcher", "outputs"))
      assert(changes("theme") == Obj("opacity" -> 96))
      assert(changes("launcher")("favorites") == favorites)
      assert(changes("outputs").obj.keySet == Set(secondary))
      val bar = changes("outputs")(secondary)("bar")
      assert(bar("modules")("center") == Arr("clock", "launcher") && bar("width").num == 49)
      click(420, 372) // Open the HEADLESS-2 group.
      snap("review-display")
      ctrl("c")
      eventually("copy just the secondary display") {
        val text = clipboard()
        text.contains("[outputs.") && !text.contains("[theme]") &&
        toml(text) == Obj("outputs" -> changes("outputs"))
      }
      click(771, 132)
      click(771, 132) // A double click on reset must not confirm it.
      pause(450)
      assert(outputs.obj.contains(secondary))
      snap("review-confirm-display")
      click(771, 132)
      eventually("reset only the secondary display") {
        outputs == Obj() && value(local, "theme.opacity").contains(ujson.Num(96))
      }
      ctrl("z")
      eventually("undo both display changes together") {
        outputs.obj
          .get(secondary)
          .exists(o =>
            value(o, "bar.width").contains(ujson.Num(49)) && o.obj.contains("bar.modules")
          )
      }
      back()
      eventually("favorites saved before close")(
        value(local, "launcher.favorites").contains(favorites)
      )
      assert(visible())
      val data = read(saved)
      assert(data("config").str == profile.toString && data("version").num == 3)
      assert(
        local("theme.opacity")("value").num == 96 && local("launcher.favorites")(
          "value"
        ) == favorites
      )
      assert(outputs.obj.keySet == Set(secondary))
      val screen = outputs(secondary)
      assert(screen("bar.width")("value").num == 49 && !screen.obj.contains("bar.side"))
      assert(screen("bar.modules")("value")("center") == Arr("clock", "launcher"))
      assert(!os.list(root / "state/waike").exists(_.ext == "tmp") && os.read(profile) == text)
      click(34, 261)
      eventually("blank rail closes sheet")(!visible())
    }
    restore(newFile(initial))
    checkOsd()
    checkMixed()
    retry()
    services()
    hotplug()
    temporary()
    move(1050, 500)
    switchProfile()
    largeCopy()
  }

  private def checkImages(): Unit = {
    val pictures = root / "Pictures"
    os.write(
      pictures / "Coast.svg",
      """<svg xmlns="http://www.w3.org/2000/svg" width="100" height="80"><rect width="100" height="80" fill="#27649a"/></svg>""",
      createFolders = true,
    )
    find("wallpaper.playlist")
    key("Return")
    pause(250)
    ctrl("a")
    run("wtype", "-s", "90", pictures.toString, "-s", "80", "-k", "Return")
    snap("images")
    pause(200)
    click(353, 268)
    click(797, 753)
    eventually("selected image wallpaper", 4)(frame().near(1090, 617, 0x27649a))
    snap("wallpaper")
    ctrl("z")
    eventually("undo playlist and wallpaper together")(!frame().near(1090, 617, 0x27649a))
    find("wallpaper.transitions")
    key("Return")
    pause(200)
    click(822, 404)
    for (i <- 0 until 10) {
      click(424 + i % 2 * 285, 464 + i / 2 * 56)
      pause(140)
    }
    snap("effects")
    click(822, 404)
    click(424, 464)
    back()
  }

  private def restore(saved: os.Path): Unit = shell("settings-restore", profile) {
    eventually("settings survived relaunch")(frame().near(34, 21, accent))
    move(1120, 500)
    showSettings()
    click(140, 644)
    snap("general")
    click(825, 432)
    eventually("copy TOML path")(clipboard() == profile.toString)
    click(825, 494)
    eventually("copy state path")(clipboard() == saved.toString)
    click(790, 556)
    val contents = copied("copy full TOML", "[commands]")
    val exported = toml(contents)
    assert(
      !exported("commands").obj.contains("terminal") && !exported("commands").obj.contains("files")
    )
    assert(exported("commands")("poweroff") == Arr())
    assert(exported("theme")("opacity").num == 96)
    assert(exported("gui") == Obj("remember" -> true))
    assert(exported("bar")("width").num == 52)
    val other = exported("outputs")(secondary)
    assert(other("bar")("width").num == 49 && !other.obj.contains("wallpaper"))
    val file = root / "export.toml"
    os.write(file, contents)
    run(bin, "--check-config", "-c", file.toString)
    click(140, 757)
    eventually("restored changes page")((frame().rgb(98, 747) >> 8 & 255) >= 64)
    snap("restored")
    click(805, 132)
    key("Escape")
    assert(visible() && read(saved)("outputs").obj.nonEmpty)
    click(805, 132)
    snap("review-confirm-all")
    click(743, 132)
    eventually("reset clears overrides")(read(saved)("outputs") == Obj())
    assert(read(saved)("settings") == Obj())
    eventually("reset applied on both outputs")(ready && visible())
    find("commands.logout")
    // Hover the last few pixels of Lock screen, beyond the chevron.
    val lockRow = 318
    move(852, lockRow)
    eventually("command hover reaches both edges and stops at the next row") {
      val image = frame()
      val fill = image.rgb(600, lockRow)
      image.near(300, lockRow, fill, 2) && image.near(852, lockRow, fill, 2) &&
      !image.near(600, lockRow + 46, fill, 10)
    }
    snap("command-hover")
    key("Return")
    run("wtype", "-s", "100", "open")
    click(840, 188)
    val literal = "  " + "项目 目录" * 400 + "  "
    copy(literal)
    ctrl("v")
    snap("command")
    pause(180)
    click(821, 774)
    eventually("long literal argument saved") {
      value(read(saved)("settings"), "commands.logout").contains(Arr("open", literal))
    }
    ctrl("z")
    eventually("command restored")(read(saved)("settings") == Obj())
    click(848, 132)
    eventually("close button dismisses settings")(!visible())
    assert(os.read(profile) == text)
    println("PASS  settings search, drag and drop, undo, auto-save, export and reset")
  }

  def checkOsd(): Unit = {
    layout()
    val osd = root / "osd.toml"
    os.write(
      osd,
      ephemeral.replace(
        "[services]",
        s"""[osd]
output = "$secondary"
width = 420
margin = 47
position = "top"
percentage = false
duration_ms = 2500
[services]""",
      ),
    )
    shell("settings-osd", osd) {
      eventually("OSD test rails")(ready)
      showSettings()
      find("osd.enabled")
      snap("osd-display")
      def play() = click(800, 387)
      play()
      def meter(y: Int) = {
        val image = frame(secondary)
        image.near(452, y, accent) && image.near(628, y, accent)
      }
      eventually("wide value OSD at top margin")(meter(100))
      snapshot("osd-value", secondary)
      click(406, 387) // Toggle
      snap("osd-toggle")
      click(673, 706) // Selecting a gauge style also switches the example back.
      play()
      eventually("card has a full-width track below the caption")(meter(104))
      snapshot("osd-card", secondary)
      click(473, 387) // Choice
      snap("osd-choice")
      click(783, 706)
      play()
      eventually("capsule centers its track")(meter(88))
      snapshot("osd-capsule", secondary)
      play()
      click(708, 495)
      eventually("live OSD repositioning")(meter(360))
      assert(!meter(88))
      eventually("OSD preview expiry", 4)(!meter(360))
      find("osd.input_method")
      snap("osd-sources")
      key("Tab")
      key("Return")
      eventually("input method preview on selected display") {
        val image = frame(secondary)
        val x = image.getWidth / 2
        val y = image.getHeight / 2
        image.near(x, y - 23, background) &&
        (x - 32 to x + 24).exists(i =>
          (y + 2 to y + 18).exists(j => image.near(i, j, lavender, 24))
        )
      }
      snapshot("osd-input-method", secondary)
      click(615, 192)
      pause(220)
      snap("osd-custom")
      ctrl("c")
      val command = copied("copy custom OSD", "waike --osd gauge")
      assert(command.contains("--unit ' RPM'") && !command.contains("--output"), command)
      click(799, 375)
      def fan = frame(secondary).near(540, 360, 0xffc3a4)
      eventually("custom preview follows the pinned display")(fan)
      click(350, 508)
      ctrl("a")
      run("wtype", "-s", "80", "Desk's $HOME")
      click(727, 376)
      val expected =
        """waike --osd gauge --label 'Desk'\''s $HOME' --value 1800 --max 2400 --unit ' RPM' --icon sliders --color warm"""
      eventually("copy edited command including literal shell characters")(clipboard() == expected)
      eventually("custom preview expires", 4)(!fan)
      // Let sh interpret only our fixed fixture, never unchecked clipboard contents.
      val args =
        run("sh", "-c", """set -- """ + expected + """; printf '%s\n' "$@" """).linesIterator.toList
      assert(args.take(5) == List("waike", "--osd", "gauge", "--label", "Desk's $HOME"))
      assert(args.sliding(2).contains(List("--unit", " RPM")))
      run((bin :: args.tail)*)
      eventually("generated command reproduces preview")(fan)
      assert(visible())
      key("Escape")
    }
    os.write.over(
      osd,
      ephemeral
        .replace("[general]", "[general]\nlanguage = \"zh\"")
        .replace("[services]", "[services]\naudio = false\ntray = false"),
    )
    os.write(
      root / "share/icons/hicolor/scalable/apps/waike-swatch.svg",
      """<svg xmlns="http://www.w3.org/2000/svg" width="24" height="24">
        <circle cx="12" cy="12" r="11" fill="#e423af"/></svg>""",
      createFolders = true,
    )
    shell("settings-osd-zh", osd) {
      eventually("OSD test rails")(ready)
      showSettings()
      find("osd.enabled")
      click(485, 192)
      def serviceHint(y: Int) = {
        val image = frame()
        (310 to 425).exists(x => (y - 8 to y + 8).exists(j => image.near(x, j, 0xffc3a4, 24)))
      }
      eventually("disabled audio and brightness services have links")(
        serviceHint(273) && serviceHint(600)
      )
      snap("osd-availability-zh")
      move(357, 317)
      eventually("source label lights the whole row up to the next divider") {
        val image = frame()
        val fill = image.rgb(600, 317)
        image.near(300, 317, fill, 3) && image.near(852, 317, fill, 3) &&
        !image.near(600, 372, fill, 10)
      }
      snap("osd-source-hover")
      click(789, 273)
      eventually("follow the audio service link")(!serviceHint(273))
      key("Return")
      back()
      eventually("return to Sources with only the brightness link in view")(
        !serviceHint(273) && serviceHint(566)
      )
      find("osd.input_method")
      snap("osd-input-zh")
      click(615, 192)
      pause(220)
      snap("osd-custom-zh")
      ctrl("c")
      val command = copied("localized gauge command", "风扇转速")
      assert(command.contains("--label '风扇转速'") && command.contains("--value 1800"), command)
      click(835, 508)
      snap("osd-icons-zh")
      click(835, 508)
      click(366, 436)
      pause(180)
      ctrl("c")
      val text = copied("custom text command", "waike --osd text")
      assert(text.contains("--icon copy") && !text.contains("--value"), text)
      click(660, 508)
      ctrl("a")
      run("wtype", "-s", "80", "waike-swatch")
      def swatch(x: Int, y: Int): Boolean = {
        val image = frame()
        (x - 100 to x).exists(i => (y - 22 to y + 22).exists(j => image.near(i, j, 0xe423af)))
      }
      eventually("theme icon in the live miniature")(swatch(576, 310))
      key("Return")
      eventually("Enter plays the same theme icon on screen")(swatch(720, 805))
      if (captures.isDefined) {
        try {
          sway(s"output $primary mode 420x480")
          pause(350)
          snap("osd-narrow")
          find("osd.input_method")
          snap("osd-sources-narrow")
        } finally sway(s"output $primary mode 1440x900")
      }
      closePanel()
    }
    println(
      "PASS  OSD service links, custom editor, clipboard command and fractional display preview"
    )
  }

  private def checkMixed(): Unit = {
    val mixed = root / "mixed.toml"
    os.write(mixed, ephemeral)
    val initial = stateFiles
    shell("mixed-settings", mixed) {
      eventually("mixed settings rails")(ready)
      click(34, 261, 3)
      eventually("right click on blank rail")(visible())
      click(140, 294)
      pause(250)
      click(440, 298)
      pause(150)
      snap("gallery")
      key("Down")
      key("Return")
      key("Escape")
      eventually("temporary wallpaper")((frame().rgb(1200, 286) >> 16) > 220)
      assert(stateFiles == initial && os.read(mixed) == ephemeral)
      click(34, 34, 2)
      eventually("middle click on launcher")(visible())
      find("gui.remember")
      key("Return")
      find("theme.opacity")
      key("Left")
      key("Escape")
      val saved = newFile(initial)
      eventually("opacity saved after enabling auto-save")(
        read(saved)("settings").obj.contains("theme.opacity")
      )
      val data = read(saved)
      assert(data("outputs")(primary)("wallpaper.source")("value").str == "dunes")
      assert(data("settings")("theme.opacity")("value").num == 96)
      eventually("close after mixed settings")(!visible())
      showSettings()
      find("gui.remember")
      key("Return")
      eventually("snapshot saved when disabling again") {
        !read(saved)("settings").obj.contains("gui.remember")
      }
      find("bar.side")
      key("Right")
      key("Return")
      eventually("temporary side after disabling again")(frame().near(1406, 21, accent))
      run(bin, "--reload")
      eventually("frozen wallpaper and temporary side") {
        val image = frame()
        image.near(1406, 21, accent) && (image.rgb(1200, 286) >> 16) > 220
      }
      assert(os.read(mixed) == ephemeral)
      move(1120, 500)
    }
    shell("mixed-restart", mixed) {
      eventually("only frozen wallpaper survives restart") {
        ready && (frame().rgb(1200, 286) >> 16) > 220
      }
    }
    println("PASS  rail gestures, wallpaper grid and enabling auto-save mid-session")
  }

  private def retry(): Unit = {
    val dir = root / "retry"
    val blocker = dir / "waike"
    os.write(blocker, "not a directory", createFolders = true)
    Using.resource(
      startWith(
        env.updated("XDG_STATE_HOME", dir.toString),
        "settings-retry",
        bin,
        "-c",
        profile.toString,
      )
    ) { _ =>
      eventually("retry test rails")(ready)
      showSettings()
      find("osd.enabled")
      key("Return")
      eventually("settings write failure")(
        os.read(root / "settings-retry.log").contains("could not save settings")
      )
      find("gui.remember")
      key("Return")
      find("theme.opacity")
      key("Left")
      val failed = attempt(bin, "--reload")
      assert(failed.exitCode != 0 && failed.err.text().contains(blocker.toString))
      assert(visible())
      snap("retry")
      click(140, 644)
      snap("reload-error")
      def failures = os
        .read(root / "settings-retry.log")
        .linesIterator
        .count(_.contains("could not save settings"))
      val before = failures
      click(810, 313)
      eventually("reload retries the pending snapshot and stays open on failure") {
        failures > before && visible()
      }
      os.move(blocker, dir / "blocker")
      click(825, 775)
      val saved = newFile(Set.empty, blocker)
      val data = read(saved)
      assert(!data("settings")("osd.enabled")("value").bool)
      assert(!data("settings")("gui.remember")("value").bool)
      assert(!data("settings").obj.contains("theme.opacity"))
      assert(os.read(profile) == text && visible())
      run(bin, "--reload")
      eventually("successful reload closes settings")(ready && !visible())
      showSettings()
      click(140, 757)
      ctrl("c")
      val live = toml(copied("copy temporary changes after retry", "[osd]"))
      assert(live("theme")("opacity").num == 96 && !live("osd")("enabled").bool)
      assert(read(saved) == data)
      snap("session-changes")
      key("Escape")
      eventually("close after retry")(!visible())
    }
    println("PASS  failed write blocks reload, retry excludes later session edits")
  }

  private def services(): Unit = shell("settings-services", profile) {
    def notifications = run(
      "dbus-send",
      "--session",
      "--print-reply",
      "--dest=org.freedesktop.DBus",
      "/org/freedesktop/DBus",
      "org.freedesktop.DBus.NameHasOwner",
      "string:org.freedesktop.Notifications",
    ).contains("boolean true")
    eventually("services test rails")(ready)
    eventually("notification name acquired")(notifications)
    service("notifications.enabled")
    eventually("notification name released")(!notifications)
    service("notifications.enabled")
    eventually("notification name restored")(notifications)
    val id = run("notify-send", "-p", "-t", "0", "Live change")
    val disk = run(bin, "--doctor", "-c", profile.toString)
    assert(disk.contains("[OK] Wayland") && disk.contains("[OK] Notification server"))
    showSettings()
    click(140, 600)
    snap("services")
    move(356, 257)
    eventually("an unscoped toggle fills the first row up to the divider") {
      val image = frame()
      val fill = image.rgb(600, 257)
      image.near(303, 257, fill, 3) && image.near(851, 257, fill, 3) &&
      !image.near(600, 316, fill, 10)
    }
    click(410, 555)
    // A fresh Ctrl+C can replace the selection while wl-paste is still requesting it.
    // Read the previous attempt before asking for another copy.
    eventually("diagnostic report includes folded rows and notification ownership") {
      val report = clipboard()
      if (!report.contains("[OK] Notification server")) {
        ctrl("c")
        false
      } else
        report.contains("[OFF] Sign out") && report.contains("[OFF] NetworkManager") &&
        !report.contains(root.toString)
    }
    snap("diagnostics")
    key("Escape")
    eventually("diagnostics closed")(!visible())
    service("services.media")
    assert(run("notify-send", "-p", "-r", id, "-t", "0", "Updated") == id)
    service("services.media")
    assert(os.read(profile) == text)
    println("PASS  D-Bus ownership and notification IDs across service changes")
  }

  private def hotplug(): Unit = {
    val plugged = root / "displays.toml"
    os.write(plugged, config)
    val initial = stateFiles
    shell("settings-unplug", plugged) {
      eventually("dual settings rails")(ready)
      showSettings(secondary)
      find("bar.width")
      key("Right")
      sway(s"output $secondary disable")
      eventually("editor migrated to primary")(visible())
      snap("unplugged")
      key("Escape")
      val saved = newFile(initial)
      def outputs = read(saved)("outputs")
      assert(
        outputs.obj.keySet == Set(secondary) && outputs(secondary)("bar.width")("value").num == 49
      )
      sway(s"output $secondary enable")
      eventually("right rail restored")(ready)
      showSettings()
      find("bar.enabled")
      key("Return")
      eventually("primary hidden")(!frame().near(34, 21, accent))
      eventually("settings followed other rail")(visible(secondary))
      key("Escape")
      eventually("primary visibility recorded") {
        outputs.obj.get(primary).flatMap(value(_, "bar.enabled")).exists(!_.bool)
      }
      sway(s"output $secondary disable")
      eventually("rail remains hidden")(!frame().near(34, 21, accent))
      toggle("settings", primary)
      eventually("recover without a visible rail")(frame().near(51, 136, accent, 25))
      find("bar.enabled")
      key("Return")
      key("Escape")
      eventually("primary re-enabled independently") {
        outputs.obj.get(primary).flatMap(value(_, "bar.enabled")).exists(_.bool) &&
        frame().near(34, 21, accent)
      }
      sway(s"output $secondary enable")
      eventually("both displays ready")(ready)
      assert(os.read(plugged) == config)
    }
    println("PASS  offline connector edits and recovery with all rails hidden")
  }

  private def temporary(): Unit = {
    val file = root / "session.toml"
    os.write(file, ephemeral)
    val initial = stateFiles
    def unchanged(): Unit = assert(
      stateFiles == initial && os.read(file) == ephemeral && os.read(profile) == text
    )
    shell("session-settings", file) {
      eventually("session-only rails")(ready)
      showSettings()
      find("theme.radius")
      key("Right")
      click(140, 644)
      snap("temporary")
      click(470, 425)
      snap("temporary-details")
      back()
      pause(300)
      os.write.over(file, "[bar]\nwidth = 0")
      click(810, 313)
      snap("invalid-reload")
      assert(visible())
      os.write.over(file, ephemeral)
      click(810, 313)
      eventually("a successful reload closes settings")(!visible() && ready)
      showSettings()
      click(140, 644)
      click(790, 542)
      val reloaded = toml(copied("full settings include temporary changes", "[theme]"))
      assert(reloaded("theme")("radius").num == 23)
      unchanged()
      find("bar.side")
      key("Right")
      key("Return")
      eventually("rail moved")(frame().near(1406, 21, accent))
      ctrl("z")
      eventually("undo move")(frame().near(34, 21, accent))
      ctrl("y")
      eventually("redo move")(frame().near(1406, 21, accent))
      key("Escape")
      os.write.over(file, "[bar]\nwidth = 0")
      val invalid = attempt(bin, "--reload")
      assert(invalid.exitCode != 0 && invalid.err.text().contains("bar.width"))
      os.write.over(file, ephemeral.replace("refresh_seconds = 30", "refresh_seconds = 20"))
      run(bin, "--reload")
      eventually("unrelated reload keeps temporary side")(frame().near(1406, 21, accent))
      os.write.over(file, ephemeral + "\n[outputs.HEADLESS-1.bar]\nside = \"left\"\n")
      run(bin, "--reload")
      eventually("an explicit side replaces the temporary override")(ready)
      os.write.over(file, ephemeral)
      run(bin, "--reload")
      eventually("restoring inheritance does not resurrect the temporary side")(ready)
      toggle("appearance")
      key("Right")
      key("Return")
      pause(300)
      unchanged()
    }
    shell("session-restart", file) {
      eventually("session defaults on restart")(ready)
      unchanged()
    }
    println("PASS  session edits survive reload, respect TOML inheritance and expire on restart")
  }

  private def switchProfile(): Unit = {
    val link = root / "Home Manager profile.toml"
    val first = root / "generation-1.toml"
    val second = root / "generation-2.toml"
    val switched = config.replace("width = 48", "width = 66") + """
[outputs.HEADLESS-2.wallpaper]
source = "aurora"
[gui.outputs]
HEADLESS-2 = ["bar.margin"]
"""
    for ((file, data) <- List(first -> config, second -> switched)) {
      os.write(file, data)
      os.perms.set(file, "r--r--r--")
    }
    os.symlink(link, first)
    val existing = stateFiles
    def dunes = (frame(secondary).rgb(335, 236) >> 16) > 220
    shell("settings-generations", link) {
      eventually("initial generation")(frame().near(34, 21, accent))
      toggle("wallpaper", secondary)
      key("Left")
      key("Escape")
      eventually("first wallpaper override")(frame().near(34, 21, accent) && dunes)
      showSettings(secondary)
      for (
        (name, step) <- List(
          "theme.opacity" -> "Left",
          "bar.width" -> "Right",
          "bar.margin" -> "Right",
        )
      ) {
        find(name)
        key(step)
      }
      key("Escape")
      val saved = newFile(existing)
      eventually("margin saved on close") {
        read(saved)("outputs").obj.get(secondary).exists(_.obj.contains("bar.margin"))
      }
      val data = read(saved)
      val screen = data("outputs")(secondary)
      assert(data("config").str == link.toString)
      assert(screen("wallpaper.source")("value").str == "dunes")
      assert(data("settings")("theme.opacity")("value").num == 96)
      assert(screen("bar.width")("value").num == 49 && screen("bar.margin")("value").num == 1)
      eventually("local wallpaper and rail") {
        val image = frame(secondary)
        image.near(1114, 21, accent) && !image.near(331, 48, accent, 25) && dunes
      }
      val next = root / "new-link"
      os.symlink(next, second)
      java.nio.file.Files.move(next.toNIO, link.toNIO, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
      run(bin, "--reload")
      eventually("new generation") {
        val image = frame(secondary)
        val red = image.rgb(335, 236) >> 16
        image.near(1107, 21, accent) && red > 15 && red < 200
      }
      showSettings()
      find("general.refresh_seconds")
      key("Right")
      key("Escape")
      eventually("settings updated in same file")(
        read(saved)("settings").obj.contains("general.refresh_seconds")
      )
      val result = read(saved)
      eventually("close after switch")(!visible())
      assert(result("config").str == link.toString)
      assert(result("outputs") == Obj(secondary -> Obj("bar.margin" -> screen("bar.margin"))))
      assert(result("settings")("theme.opacity")("value").num == 96)
      assert(result("settings")("general.refresh_seconds")("value").num == 31)
      assert(stateFiles == existing + saved)
      assert(os.isLink(link) && os.read(first) == config && os.read(second) == switched)
    }
    println("PASS  read-only symlink switch, retired connector rules and TOML precedence")
  }

  private def largeCopy(): Unit = {
    val ids = Vector.tabulate(900)(i => s"local.应用-$i-" + "x" * 70 + ".desktop")
    val file = root / "clipboard.toml"
    val contents = config + "\n[launcher]\nfavorites = " + ujson.write(Arr.from(ids))
    os.write(file, contents)
    val initial = stateFiles
    shell("settings-clipboard", file) {
      eventually("large profile")(frame().near(34, 21, accent))
      showSettings()
      click(140, 426)
      eventually("favorites page")((frame().rgb(98, 426) >> 8 & 255) >= 64)
      run("wtype", "-s", "90", "Probe", "-s", "80", "-k", "Return")
      eventually("favorite changed")((frame().rgb(247, 426) >> 16) > 180)
      click(140, 757)
      eventually("review page")((frame().rgb(98, 747) >> 8 & 255) >= 64)
      click(666, 134)
      val snippet = copied("TOML selection", "[launcher]")
      val payload = snippet.getBytes
      assert(payload.length > 65536)
      assert(
        toml(snippet) == Obj("launcher" -> Obj("favorites" -> Arr.from(ids :+ "probe.desktop")))
      )
      VirtualInput.pausedSelection(session)(_ => ())
      // A reader that started before Ctrl+C must finish with its original snapshot.
      VirtualInput.pausedSelection(session) { slow =>
        assert(clipboard() == snippet)
        ctrl("c")
        assert(slow.read().sameElements(payload))
      }
      VirtualInput.pausedSelection(session) { stalled =>
        ctrl("z")
        eventually("undo with stalled paste")((frame().rgb(247, 426) >> 16) < 180)
        stalled.awaitHangup()
        val prefix = stalled.read()
        assert(prefix.nonEmpty && prefix.length < payload.length && payload.startsWith(prefix))
      }
      val saved = newFile(initial)
      eventually("undo persisted after stalled paste")(read(saved)("settings") == Obj())
      assert(os.read(file) == contents)
      key("Escape")
      eventually("undo after copy")(!visible())
    }
    println("PASS  Unicode clipboard over 64 KiB, slow and stalled readers")
  }
}
