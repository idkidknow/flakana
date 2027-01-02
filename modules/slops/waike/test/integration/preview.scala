//| extends: mill.script.ScalaModule.Raw
//| scalaVersion: 3.10.1
//| moduleDeps: [Support.scala]

import integration.Support.*
import java.awt.image.BufferedImage

object Preview {
  def main(args: Array[String]): Unit = isolated { (root, env) =>
    val output = root / "preview.png"
    val config = examples / "config.example.toml"
    val fjord = examples / "examples/fjord.toml"
    val doctor = root / "doctor.toml"
    val marker = root / "should-not-run"
    os.write(
      doctor,
      s"""[general]
language = "en"
[commands]
logout = ["missing-private-program", "secret-argument"]
reboot = ["touch", "$marker"]
[services]
network = false
""",
    )
    def diagnose() = os
      .proc(binary, "--doctor", "-c", doctor)
      .call(
        cwd = root,
        env = env,
        propagateEnv = false,
        check = false,
        timeout = 8000,
        stderr = os.Pipe,
      )
    val checked = diagnose()
    val report = checked.out.text()
    assert(checked.exitCode == 0 && report.contains("[WARN] Sign out"))
    assert(report.contains("[OK] Restart") && !os.exists(marker))
    assert(!report.contains("Terminal") && !report.contains("File manager"))
    assert(report.contains("[OFF] NetworkManager") && report.contains("[N/A] Wayland"))
    assert(
      !report.contains("private-program") && !report.contains("secret-argument") && !report
        .contains(root.toString)
    )
    os.write.over(doctor, "[invalid")
    assert(diagnose().exitCode != 0)
    os.write.over(doctor, "#" + ("x" * (4 * 1024 * 1024)))
    val oversized = diagnose()
    assert(oversized.exitCode != 0 && oversized.err.text().contains("too large"))
    println("PASS  offline read-only diagnostics and invalid configuration")
    def render(file: os.Path, options: String*): BufferedImage = {
      os.remove(output)
      val size = if (options.contains("--size")) Nil else List("--size", "1040x760")
      os.proc(binary, "-c", file, "--preview", output, size, options)
        .call(cwd = root, env = env, propagateEnv = false, timeout = 12000)
      png(os.read.bytes(output))
    }
    def pixels(image: BufferedImage) =
      image.getRGB(0, 0, image.getWidth, image.getHeight, null, 0, image.getWidth)

    val plain = render(config)
    assert(plain.size == (1040, 760) && plain.rgb(34, 21) == accent)
    assert(pixels(plain).sameElements(pixels(render(config))), "non-deterministic sample state")
    val panels = List(
      "home",
      "launcher",
      "windows",
      "tools",
      "controls",
      "audio",
      "network",
      "media",
      "calendar",
      "notifications",
      "wallpaper",
      "performance",
      "session",
      "tray",
    )
    // The default rail ends at x=60. Only the selected entry should paint in its inner gutter.
    def railMarker(image: BufferedImage) =
      (0 until image.getHeight).filter(y => image.near(56, y, accent, 1))
    assert(railMarker(plain).isEmpty)
    for (panel <- panels) {
      val opened = render(config, "--panel", panel)
      def changed(x: Int, y: Int) = opened.getRGB(x, y) != plain.getRGB(x, y)
      val changes = (88 until 407 by 24).map(x => (68 until 710 by 24).count(changed(x, _))).sum
      assert(changes > 70, s"$panel missing or transparent")
      assert(!(0 until 760 by 23).exists(changed(642, _)), s"$panel drew outside the sheet")
      val ys = railMarker(opened)
      if (Set("home", "launcher", "tools")(panel))
        assert(ys.isEmpty, s"extra launcher marker on $panel")
      else {
        assert(
          (14 to 16).contains(ys.size) && ys.last - ys.head + 1 == ys.size,
          s"$panel marker: $ys",
        )
        val y = (ys.head + ys.last) / 2
        if (panel == "notifications" || panel == "session") {
          assert(changed(21, y) && !opened.near(21, y, accent), s"$panel lost its subtle tint")
        }
      }
    }
    val compact = root / "compact.toml"
    os.write(
      compact,
      """[bar.modules]
start = []
center = ["status"]
end = []
""",
    )
    for (panel <- List("controls", "audio", "network", "wallpaper")) {
      val image = render(compact, "--size", "840x480", "--panel", panel)
      assert(image.near(56, 240, accent, 1), s"compact status missing for $panel")
    }
    val compactSettings = render(compact, "--size", "840x480", "--panel", "settings")
    assert(railMarker(compactSettings).isEmpty, "settings selected compact status")
    println("PASS  rail selection, launcher exception and compact status group")
    val pages = List(
      "appearance",
      "wallpaper",
      "bar",
      "modules",
      "favorites",
      "services",
      "general",
      "notifications",
      "osd",
      "actions",
      "review",
    )
    // Compare the button interiors, away from the changing rail outline.
    def controls(frame: BufferedImage) = frame.getRGB(15, 15, 38, 730, null, 0, 38)
    val idleControls = controls(plain)
    val fingerprints = pages.map { page =>
      val image = render(config, "--panel", "settings", "--page", page)
      assert(image.rgb(106, 56) == accent, page)
      assert(railMarker(image).isEmpty, s"settings selected a rail entry on $page")
      assert(controls(image).sameElements(idleControls), s"settings tinted the rail on $page")
      assert((0 until 760 by 40).forall(y => image.getRGB(970, y) == plain.getRGB(970, y)), page)
      // Compare the body alone so a highlighted navigation tab cannot distinguish two pages.
      java.util.Arrays.hashCode(image.getRGB(290, 114, 551, 493, null, 0, 551))
    }
    assert(fingerprints.distinct.size == pages.size, "indistinguishable settings pages")
    val joints = root / "joints.toml"
    def configure(side: String, margin: Int): Unit =
      os.write.over(
        joints,
        s"""[bar]
side = "$side"
width = 48
margin = $margin
[theme]
radius = 32
opacity = 60
[wallpaper]
source = "#F4EEE9"
""",
      )
    for (side <- List("left", "right"); margin <- List(0, 6, 40)) {
      configure(side, margin)
      for (scale <- List(1.0, 1.25, 1.5)) {
        def check(panel: String): Unit = {
          val image =
            render(joints, "--panel", panel, "--size", "780x660", "--scale", scale.toString)
          def x(dx: Int) = {
            val x = ((48 + margin + dx) * scale).toInt
            if (side == "left") x else image.getWidth - 1 - x
          }
          def pixel(dx: Int, y: Int) = image.rgb(x(dx), (y * scale).toInt)
          // Compare both sides of the split, as well as the two pixels on the seam itself.
          for (y <- List(220, 355)) {
            val reference = pixel(6, y)
            // 60% Night background (#181E29) over #F4EEE9, including the settings panel.
            assert(image.near(x(6), (y * scale).toInt, 0x707176, 1), s"$panel ignored opacity")
            for (dx <- -3 to 3)
              assert(
                image.near(x(dx), (y * scale).toInt, reference, 1),
                s"$panel $side $margin $scale at ($dx, $y)",
              )
          }
          if (panel == "settings" && margin == 40) {
            assert(pixel(0, 12) == 0xf4eee9)
            assert(pixel(0, 648) == 0xf4eee9)
            assert(image.near(x(-2), (44 * scale).toInt, pixel(6, 44), 1))
          }
          if (panel == "calendar") {
            assert(pixel(-4, 330) == accent, s"clock marker at $side $margin $scale")
            assert(pixel(-4, 340) != accent, "clock marker too long")
          }
          if (panel == "calendar" && margin == 0) {
            val idle = render(joints, "--size", "780x660", "--scale", scale.toString)
            for (dx <- -1 to 20) {
              val y = (9 * scale).toInt
              assert(image.near(x(dx), y, idle.rgb(x(dx), y), 1), "idle edge changed")
            }
          }
        }
        check("settings")
        check("calendar")
      }
    }
    println("PASS  continuous rail joints at both edges and fractional scales")
    configure("left", 6)
    for (scale <- List(1.0, 1.25, 1.5)) {
      def px(n: Int) = (n * scale).toInt
      def panel(name: String, size: String) =
        render(joints, "--panel", name, "--size", size, "--scale", scale.toString)
      // A gap between groups crosses the bottom fade. The mask must leave the panel intact.
      val settings = panel("settings", "840x748")
      val bg = settings.rgb(px(500), px(728))
      for (y <- 704 to 721)
        assert(settings.near(px(500), px(y), bg, 1), s"tinted gap at $scale, y=$y")

      // The inbox spans y = 140 to height - 82. Exercise both 12% depth and the 20 px cap.
      for ((height, depth) <- List(382 -> 19.2, 420 -> 20.0)) {
        val inbox = panel("notifications", s"480x$height")
        val edge = height - 82
        val scaleY = inbox.getHeight.toDouble / height
        // Sample both shoulders of the S-curve inside the second Night card (#252D3B).
        for (y <- List(edge - 15, edge - 5)) {
          val t = (edge - (px(y) + 0.5) / scaleY) / depth
          val opacity = t * t * (3 - 2 * t)
          val expected = 0x25 * opacity + (bg >> 16) * (1 - opacity)
          val red = inbox.rgb(px(280), px(y)) >> 16
          assert(math.abs(red - expected) <= 2, s"unexpected fade at $scale, y=$y")
        }
        assert(inbox.near(px(280), px(edge) - 1, bg, 6), s"opaque edge at $scale, height=$height")
      }
    }
    // The last visible row is centered on the clip boundary (299 * 1.5 = 448.5).
    configure("left", 7)
    val halfPixel =
      render(joints, "--panel", "notifications", "--size", "480x382", "--scale", "1.5")
    assert(halfPixel.near(420, 448, halfPixel.rgb(420, 449), 1), "residual line at fractional edge")
    println("PASS  scroll fades preserve translucent backgrounds and soften clipped cards")
    val tiny = render(
      fjord,
      "--size",
      "360x480",
      "--panel",
      "settings",
      "--page",
      "modules",
      "--scale",
      "1.25",
    )
    assert(tiny.size == (450, 600))
    for (connector <- List("DP-1", "eDP-1")) {
      val rounded = render(
        fjord,
        "--size",
        "690x770",
        "--output",
        connector,
        "--panel",
        "settings",
        "--scale",
        "1.25",
      )
      assert(rounded.size == (863, 963))
      assert(pixels(rounded).forall(p => (p >>> 24) == 255), s"translucent seam on $connector")
    }
    val light = render(
      examples / "examples/dawn.toml",
      "--scale",
      "1.25",
      "--output",
      "eDP-1",
      "--panel",
      "calendar",
    )
    assert(light.size == (1300, 950) && light.rgb(1270, 18) == dawn)
    assert(render(fjord, "--size", "420x480", "--panel", "controls").size == (420, 480))
    def aurora() = render(fjord, "--output", "eDP-1", "--panel", "wallpaper")
    val sky = aurora()
    assert((sky.rgb(100, 120) & 255) > (sky.rgb(100, 120) >> 16))
    assert(pixels(sky).sameElements(pixels(aurora())))
    assert(
      pixels(sky).sameElements(pixels(render(fjord, "--output", "eDP-1", "--panel", "appearance")))
    )
    val wall = root / "wall.toml"
    def wallpaper(settings: String, options: String*) = {
      os.write.over(wall, s"[wallpaper]\n$settings\n")
      render(wall, options*)
    }
    val playlist = wallpaper("playing=true\nplaylist=[\"#384FA4\", \"aurora\"]")
    assert(playlist.rgb(980, 680) == 0x384fa4)
    val warm = wallpaper("source=\"dunes\"\n[theme]\npreset=\"plum\"", "--panel", "wallpaper")
    assert((warm.rgb(740, 280) >> 16) > 220)
    val svg = root / "surface.svg"
    os.write(
      svg,
      """<svg xmlns="http://www.w3.org/2000/svg" width="120" height="60"><rect width="120" height="60" fill="#dd3399"/></svg>""",
    )
    def image(path: os.Path) = wallpaper(s"source=\"$path\"\n[bar]\nenabled=false")
    val vector = image(svg)
    assert(vector.rgb(520, 380) == 0xdd3399)
    val raster = root / "raster.png"
    os.move(output, raster)
    assert(image(raster).getRGB(520, 380) == vector.getRGB(520, 380))
    println("PASS  raster previews, panels, settings pages, fractional scale, SVG and PNG")
  }
}
