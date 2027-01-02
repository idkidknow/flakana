package waike.shell

import munit.FunSuite
import waike.config.Settings
import waike.desktop.*
import waike.graphics.*
import waike.ui.{Key, PointerButton}

class WifiSuite extends FunSuite {
  private val name = "eDP-1"
  private val sample = Preview.sample(Settings(), name, Some(Panel.Network))
  private val network = sample.info.network.get
  private val data = network.details.get
  private val ap = data.nearby.head
  private val other = InterfaceRef("/usb", "wlan1")

  test("scans group only compatible radios, raw SSIDs and security, preferring the strongest AP") {
    val weak = ap.copy(path = "/weak", strength = 1)
    val open = ap.copy(path = "/open", security = WifiSecurity.Open)
    val second = ap.copy(path = "/second", device = other)
    val saved = WifiSaved("/home", "Custom name", ap.ssid, ap.security, true)
    val profile = WifiProfile(saved, ap.device, WifiState.Available)
    val found = WifiNetworks.merge(
      data.devices :+ other,
      Vector(profile),
      Vector(weak, open, second, ap),
      Vector(saved),
    )
    assertEquals(found.profiles.head.point, Some(ap))
    assertEquals(found.nearby.toSet, Set(open, second))
    val bytes = ap.copy(ssid = Vector(-1))
    val sameLabel = ap.copy(path = "/other", ssid = Vector(-2))
    assertEquals(bytes.name, sameLabel.name)
    val scan =
      WifiNetworks.merge(data.devices, Vector.empty, Vector(bytes, sameLabel), Vector.empty)
    assertEquals(scan.nearby.size, 2)
  }

  test("AP security flags distinguish open, obsolete, enterprise and personal networks") {
    import WifiSecurity.*
    assertEquals(advertised(0, 0, 0), Open)
    assertEquals(advertised(1, 0, 0), Unsupported)
    assertEquals(advertised(0, 0, 0x40), Unsupported)
    assertEquals(advertised(1, 0x100, 0x400), Personal)
    assertEquals(advertised(1, 0, 0x400), Sae)
    assertEquals(advertised(1, 0, 0x2000), Enterprise)
    assertEquals(advertised(1, 0, 0x800), EnhancedOpen)
    assert(!Enterprise.accepts(""))
    assert(!Unsupported.accepts("abc12345"))
    assert(!Open.accepts("abc12345"))
    assert(!Personal.accepts("1234567"))
    assert(Personal.accepts("12345678"))
    assert(Personal.accepts("0f" * 32))
    assert(!Personal.accepts("g" * 64))
    assert(!Personal.accepts("密码" * 11))
    assert(!Sae.accepts(""))
    assert(Sae.accepts("short"))
  }

  test("stale APs cannot turn a password submission into a hidden or open connection") {
    val secret = new WifiSecret("test-phrase")
    val form = WifiForm(ap.device, Some(ap), ap.name, ap.security, secret)
    assert(form.request(data).isDefined)
    assert(form.request(data.copy(nearby = Vector.empty)).isEmpty)
    assert(form.request(data.copy(devices = Vector.empty)).isEmpty)
    val impostor = ap.copy(security = WifiSecurity.Open)
    assert(form.request(data.copy(nearby = Vector(impostor))).isEmpty)
    val changed = ap.copy(path = "/new", strength = 70)
    assertEquals(form.request(data.copy(nearby = Vector(changed))).flatMap(_.point), Some(changed))
    assert(!form.toString.contains(secret.value))
    val hidden = form.copy(point = None, name = "网" * 11)
    assert(hidden.request(data).isEmpty)
    assert(hidden.copy(name = "网" * 10 + "02").request(data).isDefined)
  }

  test("navigation, permission loss and stale completions cannot reuse a pending password") {
    import NetworkEdit.*
    def act(pick: NetworkPicker, edit: NetworkEdit) = pick.update(edit, network, 5)
    val selected = act(NetworkPicker(), Select(ap))._1
    val entered = act(selected, Password(new WifiSecret("test-phrase")))._1
    val (connecting, effects) = act(entered, Submit)
    assertEquals(effects.size, 1)
    assert(!effects.toString.contains("test-phrase"))
    assertEquals(connecting.page.asInstanceOf[NetworkPage.Join].form.password.value, "")
    assertEquals(act(connecting, Submit)._2, Nil)
    assertEquals(connecting.completed(4, None), connecting)
    assertEquals(connecting.completed(5, None), NetworkPicker())
    val failed = connecting.completed(5, Some(NetworkError.Connection))
    assertEquals(failed.focus, Some("password"))
    assertEquals(act(failed, Submit)._2, Nil)
    assertEquals(act(entered, Back)._1, NetworkPicker())
    assertEquals(entered.reconcile(None), NetworkPicker())
    assertEquals(entered.reconcile(Some(network.copy(blocked = true))), NetworkPicker())
    val stale = Message.Network(Select(ap))
    assertEquals(Controller.update(sample, "other", stale, 6).model, sample)
  }

  test("forget requires a live saved profile and explicit confirmation, including after changes") {
    val s = data.saved.head
    val manage = NetworkPicker(NetworkPage.Details(s, None, false))
    val (confirm, effects) = manage.update(NetworkEdit.AskForget, network, 1)
    assertEquals(effects, Nil)
    assertEquals(confirm.focus, Some("cancel"))
    assertEquals(manage.update(NetworkEdit.Forget, network, 2)._2, Nil)
    assertEquals(confirm.update(NetworkEdit.Back, network, 2)._1, manage)
    assertEquals(
      confirm.update(NetworkEdit.Forget, network, 2)._2,
      List(Effect.NetworkRequest(2, NetworkCommand.Forget(s))),
    )
    val replaced = data.copy(saved = Vector(s.copy(uuid = "different")))
    val changed = network.copy(inventory = network.inventory.map(_.copy(wifi = replaced)))
    assertEquals(confirm.update(NetworkEdit.Forget, changed, 2)._2, Nil)
    assertEquals(
      confirm.reconcile(Some(changed)).page,
      NetworkPage.Saved,
    )
    val inactive = data.profiles(1)
    val page = NetworkPicker(NetworkPage.Details(inactive.saved, Some(inactive.device), false))
    assertEquals(page.update(NetworkEdit.Disconnect, network, 2)._2, Nil)
  }

  private object Fixed extends Metrics {
    def width(s: String, font: Font): Float = s.length * font.size * .55f
  }

  test("compact keyboard and pointer flows mask credentials and keep Backspace in the field") {
    val screen = new Screen(name, sample.bar(name), sample.theme, Fixed)
    val sheet = screen.sheet
    val size = Size(360, 480)
    var model = sample
    var effects = List.empty[Effect]
    def layout() = screen.update(model, size, size, Size(376, 100), 0L)
    def emit(action: Message): Unit = {
      val result = Controller.update(model, name, action, 7)
      model = result.model
      effects = result.effects
      layout()
    }
    def click(id: String): Unit = {
      sheet.reveal(id)
      val rect = sheet.bounds(id).getOrElse(fail("missing " + id))
      assert(rect.h > 0 && rect.w > 0 && rect.bottom <= screen.panelBounds.h)
      sheet.move(Point(rect.cx, rect.cy))
      sheet.press(PointerButton.Primary).foreach(emit)
      sheet.release(PointerButton.Primary).foreach(emit)
    }
    def key(k: Key): Unit =
      model.popup.get.network.key(k, sheet.editing).orElse(sheet.key(k)).foreach(emit)
    layout()
    click(ap.path)
    assertEquals(sheet.focused, Some("password"))
    key(Key.Text("example-1"))
    assert(sheet.editing)
    assertEquals(sheet.editor, None)
    key(Key.SelectAll)
    assertEquals(sheet.selectedText, None)
    key(Key.End)
    key(Key.Backspace)
    key(Key.Enter)
    effects match {
      case List(Effect.NetworkRequest(_, NetworkCommand.Join(join))) =>
        assertEquals(join.secret.value, "example-")
      case _ => fail("no join")
    }
    emit(Message.Close)
    emit(Message.Show(Panel.Network))
    click("hidden")
    key(Key.Text("Hidden"))
    assertEquals(sheet.editor.map(_.value), Some("Hidden"))
    key(Key.Escape)
    assertEquals(model.popup.get.network.page, NetworkPage.Overview)
    click("saved")
    click("saved-" + data.saved.head.path)
    click("ask-forget")
    assertEquals(sheet.focused, Some("cancel"))
    key(Key.Enter)
    assertEquals(effects, Nil)
  }
}
