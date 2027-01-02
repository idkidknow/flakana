//| extends: mill.script.ScalaModule.Raw
//| scalaVersion: 3.10.1
//| moduleDeps: [Settings.scala, Hardware.scala, Locking.scala, Outputs.scala, Desktop.scala]
//| forkArgs: ["--enable-native-access=ALL-UNNAMED"]

import integration.*
import integration.Support.*
import integration.Session.*
import scala.util.Using

object Smoke {
  def main(args: Array[String]): Unit = isolated { (dir, base) =>
    val cycles = sys.env.get("WAIKE_STRESS_CYCLES").fold(0)(_.toInt)
    def enabled(name: String) = sys.env.get(name).exists(_.nonEmpty)
    Session(dir, base, timeoutSeconds = 300L + 2L * cycles.max(0)) { session =>
      VirtualInput.pointer(session) { drag =>
        val hardware = new Hardware(session)
        val settings = new Settings(session, drag)
        if (cycles > 0) stress(session, cycles)
        else if (enabled("WAIKE_ONLY_OSD")) settings.checkOsd()
        else if (enabled("WAIKE_ONLY_OVERLAY")) new Outputs(session).overlayLifecycle()
        else if (enabled("WAIKE_ONLY_MAP")) {
          val outputs = new Outputs(session)
          outputs.dual()
          outputs.niri()
        } else if (enabled("WAIKE_ONLY_LOCK")) {
          new Locking(session).check()
          new Outputs(session).idle()
        } else if (enabled("WAIKE_ONLY_HARDWARE")) hardware.check()
        else if (enabled("WAIKE_ONLY_WALLPAPER")) {
          val desktop = new Desktop(session)
          session.layout()
          desktop.appearance()
          desktop.images()
        } else if (enabled("WAIKE_ONLY_SETTINGS")) settings.check()
        else {
          val desktop = new Desktop(session)
          val outputs = new Outputs(session)
          new Locking(session).check()
          outputs.idle()
          desktop.swayShell()
          desktop.appearance()
          desktop.images()
          settings.check()
          outputs.overlayLifecycle()
          outputs.dual()
          desktop.coexistence()
          desktop.busRestart()
          hardware.check()
          outputs.niri()
        }
      }
    }
  }

  private def stress(session: Session, cycles: Int): Unit = {
    import session.*
    sway(s"output $primary mode 2560x1440 pos 0 0")
    sway(s"output $secondary mode 1920x1080 pos 2560 0 scale 1.25")
    os.write.over(settings, config.replace("\"landscape\"", "\"none\""))
    Using.resource(start("lifetime", bin)) { app =>
      eventually("primary rail")(frame().near(34, 21, accent))
      eventually("secondary rail")(frame(secondary).near(1499, 28, accent))
      val proc = os.Path(s"/proc/${app.pid}")
      def sample(label: String): Int = {
        val fds = os.list(proc / "fd").size
        val ticks = os.read(proc / "stat").split(" ").slice(13, 15).map(_.toLong).sum
        val memory = os.read
          .lines(proc / "smaps_rollup")
          .tail
          .map { line =>
            val parts = line.split(":\\s+")
            parts(0) -> parts(1)
          }
          .toMap
        println(
          s"$label  fd=$fds cpu_ticks=$ticks RSS=${memory("Rss")} PSS=${memory("Pss")} Pss_Anon=${memory("Pss_Anon")}"
        )
        fds
      }
      val panels = List(
        "controls",
        "settings",
        "launcher",
        "calendar",
        "notifications",
        "session",
        "wallpaper",
      )
      val outputs = List(primary, secondary)
      var warm = Option.empty[Int]
      for (i <- 1 to cycles) {
        run(bin, "--toggle", panels((i - 1) % panels.length), "--output", outputs((i - 1) % 2))
        pause(300)
        closePanel()
        pause(240)
        if (i % 10 == 0 || i == 1 || i == cycles) {
          val fds = sample(s"$i cycles")
          if (i == 10) warm = Some(fds)
        }
      }
      def cpu = ProcessHandle.of(app.pid).orElseThrow().info().totalCpuDuration().orElseThrow()
      val before = cpu
      pause(5000)
      val seconds = cpu.minus(before).toMillis / 1000.0
      val after = sample(f"5s idle CPU=$seconds%.3fs")
      // Driver caches and GC make memory and CPU unsuitable as pass/fail thresholds.
      warm.foreach(n => assert(after <= n + 3, s"open descriptors grew from $n to $after"))
      println("PASS  repeated mixed-scale panel lifecycle")
    }
  }
}
