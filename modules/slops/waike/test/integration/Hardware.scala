//| extends: mill.script.ScalaModule.Raw
//| scalaVersion: 3.10.1
//| moduleDeps: [Services.scala]

package integration

import Session.*
import Support.*
import java.nio.{ByteBuffer, ByteOrder}
import scala.util.Using

final class Hardware(session: Session) {
  import session.*
  private val sink = "@DEFAULT_AUDIO_SINK@"
  private val source = "@DEFAULT_AUDIO_SOURCE@"
  private val trackY = 839
  private def wp(args: String*) = run(("wpctl" +: args)*)
  private def volume(device: String) = wp("get-volume", device)
  private def set(level: Int, device: String = sink) = wp("set-volume", device, s"$level%")

  def check(): Unit = {
    require(env("PIPEWIRE_RUNTIME_DIR") == root.toString && env("PIPEWIRE_REMOTE") == "pipewire-0")
    os.write.over(settings, config.replace("network = false", "network = true"))
    sway(s"output $primary scale 1")
    sway(s"focus output $primary")
    move(34, 450)
    val narrow = root / "narrow-osd.toml"
    os.write(
      narrow,
      config + """
        |[bar.modules]
        |start = ["launcher", "notifications"]
        |center = ["clock"]
        |end = ["status"]
        |[osd]
        |width = 220
        |""".stripMargin,
    )
    shell("narrow-osd", narrow) {
      eventually("narrow OSD shell")(frame().near(34, 21, accent))
      def moon(color: Int) = {
        val image = frame()
        (636 until 658).exists(x => (816 until 838).exists(y => image.near(x, y, color, 24)))
      }
      click(34, 80, 3)
      eventually("Do Not Disturb on from the rail")(moon(lavender))
      snapshot("osd-do-not-disturb")
      click(34, 80, 3)
      eventually("Do Not Disturb off from the rail")(moon(0xa9b4c7))
      move(34, 450)
    }
    val conf = root / "config/pipewire/pipewire.conf.d/40-test.conf"
    os.write(
      conf,
      """context.objects = [
 { factory = adapter args = { factory.name = support.null-audio-sink
   node.name = waike-test node.description = Studio media.class = Audio/Sink audio.position = [ FL FR ] } }
 { factory = adapter args = { factory.name = support.null-audio-sink
   node.name = waike-speakers node.description = Speakers media.class = Audio/Sink audio.position = [ FL FR ] } }
 { factory = adapter args = { factory.name = support.null-audio-sink
   node.name = waike-test-mic node.description = Microphone media.class = Audio/Source/Virtual audio.position = [ FL FR ] } }
]
""",
      createFolders = true,
    )
    Using.Manager { use =>
      use(start("pipewire", "pipewire"))
      eventually("private audio graph")(os.exists(root / "pipewire-0"))
      // The policy profile skips host device discovery. Only the three virtual nodes exist.
      use(start("wireplumber", "wireplumber", "-p", "policy"))
      eventually("default virtual sink")(
        attempt("wpctl", "get-volume", sink).out.text().contains("Volume:")
      )
      Services(session, Service.Network) { network =>
        val privateBus = env.updated("DBUS_SYSTEM_BUS_ADDRESS", address)
        Using.resource(startWith(privateBus, "hardware-shell", bin)) { _ =>
          eventually("hardware session")(frame().near(34, 21, accent))
          network.expect("network snapshot failed")
          eventually("network snapshot retried without a signal", 7)(
            network.received("network snapshot")
          )
          pause(600)
          checkSound()
          val before = frame().rgb(740, trackY)
          set(35)
          eventually("volume OSD", 4)(frame().near(663, trackY, accent))
          assert(!frame().near(740, trackY, accent))
          snapshot("osd-volume")
          set(88)
          eventually("OSD follows hotkey repeats", 2)(frame().near(740, trackY, accent))
          wp("set-mute", sink, "1")
          eventually("mute preserves the level in gray")(frame().near(740, trackY, 0xa9b4c7))
          snapshot("osd-muted")
          wp("set-mute", sink, "0")
          eventually("unmute restores the meter")(frame().near(740, trackY, accent))
          eventually("OSD expiry", 3)(frame().near(740, trackY, before))
          toggle("controls")
          checkPlayback()
          checkWallpaper()
          checkNetwork(network)
          checkAudio()
        }
      }
    }.get
    os.write.over(settings, config)
  }

  private def checkSound(): Unit = {
    val pcm = root / "monitor.raw"
    Using.resource(
      start(
        "monitor",
        "pw-record",
        "--raw",
        "--format",
        "s16",
        "--channels",
        "2",
        "-P",
        "{ stream.capture.sink = true }",
        pcm.toString,
      )
    ) { _ =>
      eventually("null sink monitor")(os.exists(pcm) && os.size(pcm) > 16384)
      def peak: Int = {
        val samples =
          ByteBuffer.wrap(os.read.bytes(pcm)).order(ByteOrder.nativeOrder()).asShortBuffer()
        var max = 0
        while (samples.hasRemaining) max = math.max(max, samples.get().toInt)
        max
      }
      run("notify-send", "-u", "low", "-t", "500", "Quiet")
      run("notify-send", "-h", "boolean:suppress-sound:true", "-t", "500", "Silent")
      pause(650)
      assert(peak < 8, "low or suppressed notice played a sound")
      run("notify-send", "-t", "500", "Message")
      eventually("notification reached virtual sink", 4)(peak > 100)
    }
    println("PASS  PipeWire notification sounds and suppression")
  }

  private def checkPlayback(): Unit = {
    def playButton = frame().near(378, 663, accent)
    assert(!playButton)
    Services(session, Service.Other) { player =>
      eventually("playback controls replace the input device")(playButton)
      click(368, 663)
      player.expect("status Playing")
      snapshot("controls-playing")
      click(113, 663)
      pause(350)
      // The last focusable control in Media opens Audio devices directly.
      run("wtype", "-M", "shift", "-k", "Tab", "-m", "shift", "-s", "80", "-k", "Return")
      eventually("audio device volume and microphone sliders") {
        val image = frame()
        image.near(165, 647, accent) && image.near(165, 786, lavender)
      }
      key("BackSpace")
      eventually("back to quick settings from audio devices")(playButton)
    }
    eventually("input row returns when the player exits")(!playButton)
    println("PASS  playback in quick settings")
  }

  private def checkWallpaper(): Unit = {
    val original = frame().rgb(890, 320)
    val other = frame(secondary).rgb(240, 320)
    click(401, 739)
    eventually("next wallpaper from quick settings")(!frame().near(890, 320, original))
    assert(frame(secondary).near(240, 320, other))
    key("Left")
    eventually("previous wallpaper with the picker focused")(frame().near(890, 320, original))
    click(120, 739)
    pause(350)
    click(103, 851)
    eventually("appearance footer returns to quick settings")(frame().near(165, 577, accent))
    println("PASS  quick wallpaper controls, keyboard focus and appearance footer")
  }

  private def checkNetwork(peer: Services): Unit = {
    import peer.*
    def warningVisible = {
      val image = frame()
      (90 until 410).exists(x => (390 until 680).exists(y => image.near(x, y, 0xff9ba8, 12)))
    }
    assert(!received("list devices"), "queried network list with the picker closed")
    click(130, 517)
    expect("saved Office")
    pause(300)
    assert(!received("wifi false"), "opening details switched Wi-Fi off")
    snapshot("network-wifi")
    click(157, 753)
    expect("connect Office")
    eventually("active connection refreshed", 3)(count("list devices") >= 2)
    pause(250)
    click(348, 707)
    expect("requested scan")
    pause(650)
    snapshot("network-scan")
    click(157, 796)
    pause(200)
    run("wtype", "bad-test", "-k", "Return")
    expect("activation 4")
    eventually("retry prompt after failed Wi-Fi authentication", 4)(warningVisible)
    assert(!received("save New"))
    run("wtype", "good-testX", "-k", "BackSpace", "-k", "Return")
    expect("save New")
    pause(350)
    click(157, 550)
    pause(180)
    snapshot("network-details")
    click(160, 644)
    expect("updated autoconnect")
    pause(350)
    click(160, 745)
    pause(200)
    copy(" new-test ")
    run("wtype", "-s", "150", "-M", "ctrl", "-k", "v", "-m", "ctrl", "-s", "180", "-k", "Return")
    expect("updated password")
    pause(350)
    click(160, 693)
    expect("disconnect /Office")
    pause(350)
    key("Page_Down")
    click(185, 796)
    pause(180)
    click(155, 734)
    pause(180)
    click(155, 797)
    pause(180)
    assert(!received("delete Away"))
    click(345, 850)
    expect("delete Away")
    pause(250)
    key("Escape")
    pause(180)
    key("Page_Down")
    click(356, 796)
    pause(180)
    run("wtype", "Hidden")
    click(156, 641)
    pause(180)
    click(156, 641)
    pause(240)
    click(345, 850)
    expect("hidden join")
    expect("save rejected")
    eventually("connected but not saved warning", 3)(warningVisible)
    val log = os.read(root / "hardware-shell.log")
    assert(!List("bad-test", "good-test", "new-test").exists(log.contains))
    eventually("the connected profile replaces the offline card") {
      frame().near(390, 618, accent)
    }
    click(397, 618)
    expect("wifi false")
    pause(550)
    move(60, 500)
    snapshot("network-wired")
    def copied(value: String): Unit = eventually("clipboard contains " + value, 3) {
      attempt("wl-paste", "-n").out.trim() == value
    }
    click(300, 629)
    copied("192.168.50.24")
    click(300, 671)
    copied("2001:db8:50::24")
    click(34, 757, 2)
    copied("192.168.50.24")
    click(140, 577)
    pause(250)
    move(62, 520)
    snapshot("network-addresses")
    click(320, 389)
    copied("192.168.50.24")
    click(320, 513)
    copied("2001:db8:50::24")
    click(320, 589)
    copied("2001:db8::1")
    def endOfDetails(): Unit = {
      key("Page_Down")
      pause(300)
    }
    endOfDetails()
    snapshot("network-actions")
    click(360, 664)
    expect("wired auto false")
    pause(350)
    click(140, 743)
    expect("activate /Lab")
    pause(350)
    click(140, 795)
    pause(250)
    click(140, 795)
    expect("activate /Work")
    pause(350)
    move(62, 520)
    snapshot("network-vpn")
    click(140, 723)
    pause(250)
    snapshot("network-vpn-details")
    click(140, 797)
    expect("disconnect vpn")
    pause(350)
    click(140, 533)
    pause(250)
    endOfDetails()
    click(140, 797)
    expect("disconnect wired")
    pause(350)
    snapshot("network-disconnected")
    click(140, 623)
    pause(250)
    click(140, 751)
    expect("activate /Desk")
    pause(400)
    click(397, 688)
    expect("wifi true")
    key("BackSpace")
    pause(350)
    println(
      "PASS  Wi-Fi scan, WPA retry, hidden join, profile changes, disconnect, forget and radio"
    )
    println(
      "PASS  Ethernet reconnect, switching, autoconnect, IPv4/IPv6, DNS, clipboard and VPN"
    )
  }

  private def checkAudio(): Unit = {
    click(252, 577)
    eventually("volume slider", 3)(volume(sink).contains("Volume: 0.50"))
    click(104, 577)
    eventually("mute", 3)(volume(sink).contains("[MUTED]"))
    set(64, source)
    eventually("controls show mic mute but still allow gain feedback")(
      frame().near(663, trackY, lavender)
    )
    snapshot("controls-microphone-gain")
    click(180, 617)
    eventually("the audio panel takes over gain feedback", 1)(!frame().near(663, trackY, lavender))
    pause(300)
    def current =
      wp("inspect", sink).linesIterator.find(_.contains("node.name =")).get.split('"')(1)
    val initial = current
    val initialId = wp("inspect", sink).stripPrefix("id ").takeWhile(_.isDigit)
    click(183, if (initial == "waike-test") 604 else 560)
    eventually("output switch", 3)(current != initial)
    click(111, 786)
    eventually("microphone mute", 3)(volume(source).contains("[MUTED]"))
    closePanel()
    def outputChoice = {
      val image = frame()
      image.near(720, 805, background) &&
      (690 to 775).exists(x => (827 to 846).exists(y => image.near(x, y, accent, 20)))
    }
    assert(!outputChoice, "panel device selection also produced an OSD")
    wp("set-default", initialId)
    eventually("external output change shows the device name")(current == initial && outputChoice)
    snapshot("osd-output-device")
    service("services.audio")
    pause(1600)
    wp("set-mute", sink, "0")
    set(58)
    pause(350)
    assert(!frame().near(663, trackY, accent), "stopped audio listener produced an OSD")
    service("services.audio")
    pause(850)
    set(73)
    eventually("audio listener resumed", 4)(frame().near(663, trackY, accent))
    service("osd.speaker")
    set(59)
    pause(350)
    assert(!frame().near(663, trackY, accent), "disabled speaker OSD was visible")
    wp("set-mute", source, "0")
    set(54, source)
    eventually("microphone OSD still enabled", 4)(frame().near(663, trackY, lavender))
    println("PASS  audio controls, output selection, listener restart and OSD")
  }
}
