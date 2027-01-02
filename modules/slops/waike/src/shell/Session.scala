package waike.shell

import cats.effect.{Deferred, IO, Resource}
import cats.effect.std.{Queue, Supervisor}
import cats.syntax.all.*
import fs2.Stream
import fs2.concurrent.SignallingRef
import java.nio.file.Path
import scala.concurrent.ExecutionContext
import scala.concurrent.duration.*
import waike.config.{Fields, PreferenceStore, Preferences, Services, Settings}
import waike.desktop.{
  Action,
  Applications,
  Application,
  Audio,
  Backlight,
  Control,
  Desktop,
  KeyboardBacklight,
  LocalClock,
  Machine,
  NetworkInfo,
  Niri,
  PipeWire,
  PowerManager,
  Processes,
  SystemInfo,
  NetworkError,
}
import waike.desktop.bus.{BusAction, BusEvent, Logind, NetworkManager, SessionBus}
import waike.shell.preferences.CopyFeedback

// The display loop owns the model, Wayland objects and session bus. Workers publish events.
private[waike] final class Session private (
    initial: Model,
    path: Path,
    bus: SessionBus,
    power: PowerManager,
    supervisor: Supervisor[IO],
    worker: ExecutionContext,
    mailbox: Session.Mailbox,
    controls: SignallingRef[IO, Session.Controls],
    refreshApps: Queue[IO, String],
    networkVisible: SignallingRef[IO, Boolean],
    processInterval: SignallingRef[IO, Option[Int]],
    services: SignallingRef[IO, Services],
    clocks: SignallingRef[IO, ClockBook],
) {
  import Session.*
  private var state = initial
  private var waylandInterfaces: () => Set[String] = () => Set.empty
  private var outputs = Vector.empty[String]
  private var pointer = Option.empty[String]
  private var icons = new Applications.Icons(initial.settings.theme.iconTheme)
  private var toastPointer = Option.empty[Int]
  private var next = Option.empty[Preferences]
  private var saveAt = Long.MaxValue
  private var writing = Option.empty[Write]
  private var revision = 0L
  private var controlsBusy = false
  private var observed = initial.info
  private val feedback = new ControlFeedback

  private[waike] def wake: IO[Unit] = mailbox.signal.offer(())
  def imageReady(path: String, now: Long): Unit =
    state.editor
      .flatMap(e => e.resumePreview(state.wallpaper(e.output), path, now))
      .foreach(e => state = state.withEditor(e))

  def model: Model = state
  def reloaded: Option[Preferences] = next
  def enter(output: String): Unit = pointer = Some(output)
  def hover(id: Option[Int]): Unit = toastPointer = id
  def leave(): Unit = toastPointer = None

  def capacity(output: String, height: Float): Unit = {
    val slots = ((height.toInt - 32) / 170).max(1).min(4)
    if (!state.toastCapacity.get(output).contains(slots))
      state = state.copy(toastCapacity = state.toastCapacity.updated(output, slots))
  }

  def attach(
      names: Vector[String],
      connected: Vector[String],
      interfaces: () => Set[String],
  ): Unit = {
    waylandInterfaces = interfaces
    if (names != outputs || state.connected != connected) {
      outputs = names
      pointer = pointer.filter(names.contains)
      val popup = state.popup.flatMap { p =>
        if (names.contains(p.output)) Some(p)
        else if (p.panel == Panel.Settings) Some(target().fold(p)(name => p.copy(output = name)))
        else None
      }
      state = state.copy(
        connected = connected,
        popup = popup,
        toasts = state.toasts.filter(t => names.contains(t.output)),
        toastCapacity = state.toastCapacity.filter((name, _) => names.contains(name)),
        indicator = state.indicator.filter(i => names.contains(i.output)),
      )
    }
  }

  private def target(requested: String = ""): Option[String] =
    Controller.output(outputs, state.desktop, pointer, requested)

  private def notificationOutput = Controller.notificationOutput(outputs, state, pointer)

  private def showFailure(title: String, text: String): IO[Unit] = IO {
    target().foreach { output =>
      val now = System.nanoTime()
      val t = Toast(output, title, text, now + 5000000000L, duration = 5000000000L)
      state = state.copy(toasts = Notifications.fill(state, state.toasts.enqueue(t), now))
    }
  }

  private def failure(title: String, error: Throwable): IO[Unit] = {
    val detail = Option(error.getMessage).getOrElse(error.toString)
    val message = error match {
      case _: Niri.ProgramUnavailable =>
        state.labels(
          "Program not found or not executable. Check the command or path.",
          "找不到程序或没有执行权限，请检查程序名或路径。",
        )
      case _ => detail
    }
    IO(System.err.println(s"waike: $title: $detail")) *> showFailure(title, message)
  }

  private def run(title: String, io: IO[Unit]): IO[Unit] =
    supervisor
      .supervise(io.handleErrorWith(e => mailbox.publish(Event.Failed(title, e))).evalOn(worker))
      .void

  private def saveFailure(error: Throwable): String = error match {
    case e: java.nio.file.FileAlreadyExistsException =>
      state.labels("Expected a settings directory at ", "需要一个设置目录，但此路径已被占用 ") + e.getFile
    case e: java.nio.file.AccessDeniedException =>
      state.labels("Permission denied for ", "无权写入 ") + e.getFile
    case other => Option(other.getMessage).getOrElse(other.toString)
  }

  private def finishSave(snapshot: Preferences, result: Either[Throwable, Unit]): IO[Unit] = IO {
    writing = None
    val saves = state.saves.completed(snapshot, result.left.toOption.map(saveFailure))
    state = state.copy(saves = saves)
    if (saves.pending.isEmpty || saves.error.nonEmpty) saveAt = Long.MaxValue
    saves.error.foreach(detail => System.err.println(s"waike: could not save settings: $detail"))
  }

  // Never queue live settings behind a slow write. On completion pick up the latest eligible edit.
  private def saveDue: IO[Unit] = IO.defer {
    val now = System.nanoTime()
    writing match {
      case Some(job) =>
        job.done.tryGet.flatMap {
          case Some(result) =>
            finishSave(job.snapshot, result) *> IO.defer {
              state.saves.error.filter(_ => state.editor.isEmpty).traverse_ { detail =>
                showFailure(state.labels("Changes applied but not saved", "更改已生效，但未能保存"), detail)
              }
            } *> saveDue
          case None =>
            IO {
              if (now >= job.slowAt && !state.saves.slow)
                state = state.copy(saves = state.saves.copy(slow = true))
            }
        }
      case None if now >= saveAt =>
        saveAt = Long.MaxValue
        state.saves.pending.traverse_ { snapshot =>
          IO.uncancelable { _ =>
            Deferred[IO, Either[Throwable, Unit]].flatMap { done =>
              val write =
                PreferenceStore.save(path, snapshot).attempt.flatMap(done.complete) *> wake
              supervisor.supervise(write.evalOn(worker)) *>
                IO { writing = Some(Write(snapshot, done, now + 500000000L)) }
            }
          }
        }
      case _ => IO.unit
    }
  }

  // Reload and shutdown wait for the writer, then flush any newer snapshot exactly once.
  private def flush: IO[Unit] = IO.defer {
    val active = writing
    active.traverse_(job => job.done.get.flatMap(finishSave(job.snapshot, _))) *> IO.defer {
      saveAt = Long.MaxValue
      state.saves.pending.filterNot(p => active.exists(_.snapshot == p)).traverse_ { snapshot =>
        PreferenceStore.save(path, snapshot).attempt.flatMap(finishSave(snapshot, _))
      }
    }
  }

  private def themeIcon(name: String): IO[Option[Osd.ThemeIcon]] =
    IO.blocking(icons.notification(name).map(Osd.ThemeIcon(_)))

  private def applyPreferences(previous: Model): IO[Unit] = {
    val after = state.settings.services
    val before = previous.settings.services
    val theme = state.settings.theme.iconTheme
    val reloadIcons = theme != previous.settings.theme.iconTheme
    if (reloadIcons) icons = new Applications.Icons(theme)
    val icon = state.editor.flatMap(_.themeIconName)
    val resolve =
      if (icon == previous.editor.flatMap(_.themeIconName) && !reloadIcons) IO.unit
      else
        icon.flatTraverse(themeIcon).flatMap { file =>
          IO { state.editor.foreach(e => state = state.withEditor(e.copy(osdIcon = file))) }
        }
    if (previous.settings != state.settings) {
      val saves = state.saves.edit(previous.preferences, state.preferences, writing.nonEmpty)
      if (saves.pending != state.saves.pending)
        saveAt = saves.pending.fold(Long.MaxValue) { snapshot =>
          System.nanoTime() + (if (snapshot.settings.gui.remember) 220000000L else 0L)
        }
      state = state.copy(saves = saves)
    }
    val leaving = previous.popup.map(_.panel) != state.popup.map(_.panel)
    if (leaving && saveAt != Long.MaxValue) saveAt = System.nanoTime()
    val subscriptions =
      (before.notifications, before.tray, before.media) != (
        after.notifications,
        after.tray,
        after.media,
      )
    val update =
      if (!subscriptions) IO.unit
      else
        bus
          .configure(after)
          .handleErrorWith(e =>
            failure(state.labels("Could not update desktop services", "更新桌面服务失败"), e)
          ) *>
          IO { state = state.copy(notificationServer = bus.notifications) }
    resolve *> power.configure(state.settings).whenA(previous.settings != state.settings) *>
      refreshApps.offer(theme).whenA(reloadIcons) *> update *> (services.set(after) *> IO {
        observed = observed.enabled(after)
      })
        .whenA(before != after)
  }

  private def applyUpdate(result: Update, select: Selection = unavailable): IO[Unit] = {
    val previous = state
    state = result.model
    val menu = state.popup.exists(_.panel == Panel.Session) && !previous.popup.exists(
      _.panel == Panel.Session
    )
    val persist =
      if (previous.time.book eq state.time.book) IO.unit else clocks.set(state.time.book)
    val prepare = persist *> applyPreferences(previous) *> capabilities.whenA(menu)
    prepare *> result.effects.traverse_ {
      case Effect.SessionAction(p) => run(state.labels.power(p), power.perform(p))
      case Effect.Niri(action @ Action.Spawn(program :: _)) =>
        run(state.labels(s"Could not launch $program", s"无法启动 $program"), Niri.send(action))
      case Effect.Niri(action) => run("niri action failed", Niri.send(action))
      case Effect.Activate(id) =>
        run(state.labels("Unable to open application", "无法打开应用"), Applications.launch(id))
      // The settings page displays the error in place. Only D-Bus callers need it rethrown.
      case Effect.Reload => reload.attempt.void
      case Effect.RetrySave =>
        IO {
          state = state.copy(saves = state.saves.copy(error = None))
          saveAt = System.nanoTime()
        }
      case Effect.CopyAddress(output, id, value) =>
        select(value).handleError(_ => false).flatMap { ok =>
          IO {
            state = state.copy(networkCopy =
              Some(NetworkCopy(output, id, ok, System.nanoTime() + 1800000000L))
            )
          }
        }
      case Effect.CopyText(target, text) =>
        select(text).handleError(_ => false).flatMap { ok =>
          IO {
            val feedback = CopyFeedback(target, ok, System.nanoTime() + 1800000000L)
            state.editor.foreach(e => state = state.withEditor(e.copy(feedback = Some(feedback))))
          }
        }
      case Effect.Diagnose(token) =>
        val snapshot = Doctor.Live(waylandInterfaces(), state.reloadError.nonEmpty)
        run(
          "System diagnostics",
          Doctor
            .run(state.settings, path, Some(snapshot))
            .attempt
            .flatMap(result => mailbox.publish(Event.Diagnosed(token, result.toOption))),
        )
      case Effect.ScanFolder(path, token) =>
        run(
          "Wallpaper folder",
          IO.blocking(waike.config.PictureBrowser.list(path))
            .flatMap(result => mailbox.publish(Event.Directory(token, result))),
        )
      case Effect.RefreshApps => refreshApps.offer(state.settings.theme.iconTheme)
      case Effect.PlaySound(sound) => run("Notification sound", sound.play.handleError(_ => ()))
      case Effect.NetworkRequest(token, command) =>
        run(
          "NetworkManager",
          NetworkManager
            .execute(command)
            .flatMap(error => mailbox.publish(Event.NetworkRequest(token, error))),
        )
      case Effect.Change(control) =>
        val seq = revision + 1
        controls.modify(queue => enqueue(queue, seq -> control)).flatMap { accepted =>
          if (accepted) IO {
            revision = seq
            controlsBusy = false
            feedback.pending(seq, control)
          }
          else {
            // Do not leave a preview or wait for an acknowledgement for a rejected input.
            state = state.copy(
              info = previous.info,
              indicator = previous.indicator,
              popup = previous.popup,
            )
            val notify = !controlsBusy
            controlsBusy = true
            showFailure(
              state.labels("Controls are busy", "设备控制繁忙"),
              state.labels("Change not applied. Try again shortly.", "本次操作未生效，请稍后重试。"),
            ).whenA(notify)
          }
        }
      case Effect.Send(action) =>
        bus.send(action).handleErrorWith(failure("D-Bus action failed", _))
    }
  }

  private def capabilities =
    run(
      "Power",
      Logind
        .unavailable(state.settings.services.idle.lockBeforeSleep)
        .flatMap(u => mailbox.publish(Event.Capabilities(u))),
    )

  def idle(action: waike.platform.IdleAction, valid: IO[Boolean]): IO[Unit] = {
    import waike.platform.IdleAction
    val effect = action match {
      case IdleAction.Lock => power.perform(Power.Lock, false)
      case IdleAction.Off => Niri.send(Action.PowerOffMonitors)
      case IdleAction.On => Niri.send(Action.PowerOnMonitors)
      case IdleAction.Suspend => power.perform(Power.Suspend, false, valid)
    }
    run(state.labels("Idle action", "空闲操作"), valid.ifM(effect, IO.unit))
  }

  def dispatch(
      output: String,
      message: Message,
      select: Selection,
      activate: Activation = noToken,
  ): IO[Unit] = IO.defer {
    def deliver(token: Option[String]): IO[Unit] = IO.defer {
      val result = Controller.update(state, output, message, System.nanoTime())
      val effects = result.effects.map {
        case Effect.Send(BusAction.Invoke(id, key, _)) =>
          Effect.Send(BusAction.Invoke(id, key, token))
        case other => other
      }
      applyUpdate(result.copy(effects = effects), select)
    }
    message match {
      case Message.Invoke(id, key) =>
        state.inbox.live(id).filter(_.notice.actions.exists(_._1 == key)) match {
          case Some(entry) =>
            activate { token =>
              IO.defer {
                if (state.inbox.live(id).exists(_.notice eq entry.notice)) deliver(token)
                else IO.unit
              }
            }
          case None => deliver(None)
        }
      case _ => deliver(None)
    }
  }

  private def reload: IO[Unit] = {
    val load = flush *> IO.defer {
      state.saves.error match {
        case Some(detail) => IO.raiseError[Preferences](new java.io.IOException(detail))
        case None => PreferenceStore.open(path, optional = path == Settings.defaultPath)
      }
    }
    load.flatMap(settings => IO { next = Some(settings) }).onError { case error =>
      IO {
        state = state.copy(reloadError = Some(Option(error.getMessage).getOrElse(error.toString)))
      }
    }
  }

  private def receive(event: BusEvent): IO[Unit] = IO.defer {
    def deliver(requested: String, command: BusEvent): IO[Unit] = target(requested) match {
      case Some(name) =>
        applyUpdate(Controller.receive(state, Some(name), command, System.nanoTime()))
      case None =>
        IO.raiseError(
          new IllegalArgumentException(
            if (requested.isEmpty) "no enabled output" else s"no enabled output '$requested'"
          )
        )
    }
    event match {
      case BusEvent.Command("reload", _) =>
        reload.onError { case error =>
          failure(state.labels("Configuration unchanged", "重载失败，沿用当前配置"), error)
        }
      case BusEvent.Command(command, requested) if command != "close" =>
        if (Panel.parse(command).isEmpty)
          IO.raiseError(new IllegalArgumentException(s"unknown command '$command'"))
        else deliver(requested, event)
      case show @ BusEvent.ShowOsd(request, requested, _) =>
        val output = requested.getOrElse("")
        request.icon match {
          case Some(name) if request.builtin.isEmpty && state.settings.services.osd =>
            themeIcon(name).flatMap { file =>
              deliver(output, show.copy(themed = file))
            }
          case _ => deliver(output, event)
        }
      case BusEvent.Post(n) =>
        val resolve =
          if (
            (n.appIcon.isEmpty && n.imagePath.isEmpty) ||
            Notifications.rule(n, state.settings.services).delivery == waike.config.Delivery.Block
          ) IO.pure(n)
          else
            IO.blocking {
              n.copy(
                appIcon = icons.notification(n.appIcon).getOrElse(""),
                imagePath =
                  if (n.image.isDefined) "" else icons.notification(n.imagePath).getOrElse(""),
              )
            }
        resolve.flatMap { notice =>
          applyUpdate(
            Controller.receive(state, notificationOutput, BusEvent.Post(notice), System.nanoTime())
          )
        }
      case _ => applyUpdate(Controller.receive(state, target(), event, System.nanoTime()))
    }
  }

  // Keep collecting authoritative state during a drag. A late device event
  // should never pull a thumb away from the pointer or undo a newer click.
  private def report(info: SystemInfo): Unit = {
    // The last sample of a stopped source may already be in the mailbox.
    observed = info.enabled(state.settings.services)
    val now = System.nanoTime()
    state = Controller.readings(state, feedback.visible(observed, state.info, now), target(), now)
  }

  private def accept(event: Event): IO[Unit] = IO.defer {
    event match {
      case Event.Diagnosed(token, result) =>
        IO {
          state.editor.filter(_.diagnosis.pending.contains(token)).foreach { e =>
            state = state.withEditor(e.diagnosed(token, result))
          }
        }
      case Event.Directory(token, result) =>
        IO {
          state.editor
            .filter(e =>
              e.pane == waike.shell.preferences.Pane.Folders && e.folderPending.contains(token)
            )
            .foreach { e =>
              state = state.withEditor(
                e.copy(
                  folderPending = None,
                  listing = result,
                  folderText = result.fold(e.folderText)(_.path),
                )
              )
            }
        }
      case Event.Capabilities(unavailable) => IO { state = state.copy(unavailable = unavailable) }
      case Event.Failed(title, error) => failure(title, error)
      case Event.Time(clock) => IO { state = state.copy(clock = clock) }
      case Event.Sample(machine, sampledLight) =>
        IO {
          if (sampledLight)
            state = state.integrationSample(Fields.brightness, machine.light.nonEmpty)
          report(observed.copy(machine = machine))
          state = state.copy(history = (state.history :+ machine).takeRight(Machine.historyLimit))
        }
      case Event.Sound(audio) =>
        IO {
          state = state.integrationSample(Fields.audio, audio.devices.nonEmpty)
          report(observed.copy(audio = audio))
        }
      case Event.Ranking(ranking) =>
        IO {
          state.popup.filter(_.panel == Panel.Performance).foreach { popup =>
            state = state.copy(popup = Some(popup.copy(processes = Some(ranking))))
          }
        }
      case Event.Light(level) =>
        IO {
          state = state.integrationSample(Fields.brightness, level.nonEmpty)
          report(observed.copy(machine = observed.machine.copy(light = level)))
        }
      case Event.NetworkRequest(token, problem) =>
        state.popup.filter(_.network.pending.exists(_._1 == token)) match {
          case Some(p) =>
            IO {
              state =
                state.copy(popup = Some(p.copy(network = p.network.completed(token, problem))))
            }
          case None
              if !state.popup.exists(_.panel == Panel.Network) && state.settings.services.network =>
            problem
              .filterNot(_ == NetworkError.Scan)
              .traverse_(e =>
                failure("NetworkManager", new java.io.IOException(state.labels.networkError(e)))
              )
          case None => IO.unit
        }
      case Event.Network(network) =>
        IO {
          state = state.integrationSample(Fields.network, network.nonEmpty)
          report(observed.copy(network = network))
        }
      case Event.Applied(seq) => IO(feedback.applied(seq, System.nanoTime()))
      case Event.Apps(apps) =>
        IO {
          state =
            state.withResults(Applications.ordered(apps, state.settings.favorites), state.desktop)
        }
      case Event.KeyboardLight(event) =>
        IO {
          state = Controller.keyboardBacklight(state, event, target(), System.nanoTime())
        }
      case Event.Windows(desktop) =>
        IO { state = Controller.desktop(state, desktop, target(), System.nanoTime()) }
    }
  }

  def drain: IO[Unit] = for {
    events <- mailbox.events.tryTakeN(None)
    _ <- events.traverse_(accept)
    // On resume the monotonic sleep to the next minute may still be pending.
    _ <- IO.defer {
      if (System.currentTimeMillis() / 60000 == state.clock.epochMinute) IO.unit
      else LocalClock.read.flatMap(c => IO { state = state.copy(clock = c) })
    }
    _ <- bus.drain(state.settings.services)(receive)
    _ <- IO.defer {
      val now = System.nanoTime()
      if (feedback.deadline <= now) report(observed)
      state = Controller.hoverToast(state, toastPointer, now)
      applyUpdate(Controller.tick(state, notificationOutput, now))
    }
    _ <- saveDue
    visible = state.popup.exists(_.panel == Panel.Network)
    _ <- networkVisible.get.flatMap(current =>
      networkVisible.set(visible).whenA(current != visible)
    )
    interval = state.popup
      .filter(_.panel == Panel.Performance)
      .map(_ => state.settings.services.refresh)
    _ <- processInterval.get.flatMap(old => processInterval.set(interval).whenA(old != interval))
  } yield ()

  def await(deadline: Long): IO[Unit] = IO.defer {
    val saveDeadline =
      writing.fold(saveAt)(job => if (state.saves.slow) Long.MaxValue else job.slowAt)
    val due =
      deadline
        .min(saveDeadline)
        .min(Controller.deadline(state))
        .min(feedback.deadline)
    val wake = IO.race(mailbox.signal.take, bus.await).void
    if (due == Long.MaxValue) wake
    else {
      val delay = due - System.nanoTime()
      if (delay <= 0) IO.unit
      else IO.race(wake, IO.sleep(delay.nanos)).void
    }
  }
}

private[waike] object Session {
  private final case class Write(
      snapshot: Preferences,
      done: Deferred[IO, Either[Throwable, Unit]],
      slowAt: Long,
  )

  // Only a key or pointer event can offer a selection on the current seat.
  type Activation = (Option[String] => IO[Unit]) => IO[Unit]
  val noToken: Activation = send => send(None)
  type Selection = String => IO[Boolean]
  val unavailable: Selection = _ => IO.pure(false)

  private enum Event {
    case Diagnosed(token: Long, result: Option[Doctor.Report])
    case Directory(token: Long, result: Option[waike.config.FolderListing])
    case Capabilities(unavailable: Set[Power])
    case Time(clock: LocalClock)
    case Windows(desktop: Desktop)
    case KeyboardLight(event: KeyboardBacklight.Event)
    case Sample(machine: Machine, sampledLight: Boolean)
    case Ranking(ranking: Processes.Ranking)
    case Sound(audio: Audio)
    case Network(network: Option[NetworkInfo])
    case NetworkRequest(token: Long, problem: Option[NetworkError])
    case Light(level: Option[Int])
    case Applied(revision: Long)
    case Apps(apps: Vector[Application])
    case Failed(title: String, error: Throwable)
  }

  // Racing a queue take against a timeout can lose the event. Race only the wake-up signal.
  private final class Mailbox(val events: Queue[IO, Event], val signal: Queue[IO, Unit]) {
    def publish(event: Event): IO[Unit] = events.offer(event) *> signal.offer(())
  }

  private def clock(box: Mailbox): IO[Unit] =
    (IO.realTime.flatMap(t => IO.sleep((60010 - t.toMillis % 60000).millis)) *>
      LocalClock.read.flatMap(t => box.publish(Event.Time(t)))).foreverM

  private def applications(
      settings: Settings,
      box: Mailbox,
      refresh: Queue[IO, String],
  ): IO[Unit] = {
    def load(theme: String) = new Applications.Catalog(theme).load
      .flatMap(a => box.publish(Event.Apps(a)))
      .handleErrorWith(e => box.publish(Event.Failed("Cannot read desktop entries", e)))
    load(settings.theme.iconTheme) *> refresh.take.flatMap(load).foreverM
  }

  private[shell] type Controls = Vector[(Long, Control)]
  private[shell] val controlLimit = 32

  /** Owned by the display loop. Protect only the preview for the device being changed. A slow audio
   *  command must not hold back battery, brightness or network readings.
   */
  private[shell] final class ControlFeedback {
    private enum Device { case Audio, Light, Radio }
    private case class Pending(seq: Long, until: Long = Long.MaxValue)
    private var waiting = Map.empty[Device, Pending]

    def pending(seq: Long, control: Control): Unit = {
      val device = control match {
        case Control.Brightness(_) => Device.Light
        case Control.Wifi(_) => Device.Radio
        case _ => Device.Audio
      }
      waiting = waiting.updated(device, Pending(seq))
    }

    def applied(seq: Long, now: Long): Unit =
      waiting.find(_._2.seq == seq).foreach { (device, request) =>
        waiting = waiting.updated(device, request.copy(until = now + 120000000L))
      }

    def deadline: Long = waiting.valuesIterator.map(_.until).minOption.getOrElse(Long.MaxValue)

    def visible(sample: SystemInfo, current: SystemInfo, now: Long): SystemInfo = {
      waiting = waiting.filter(_._2.until > now)
      sample.copy(
        machine =
          if (waiting.contains(Device.Light)) sample.machine.copy(light = current.machine.light)
          else sample.machine,
        audio = if (waiting.contains(Device.Audio)) current.audio else sample.audio,
        network = if (waiting.contains(Device.Radio)) current.network else sample.network,
        track = current.track,
      )
    }
  }

  // Coalesce on arrival, even while the worker is waiting for a slow external command.
  // Never replace a toggle, a device selection, or a change on the other side of one.
  private[shell] def enqueue(queue: Controls, entry: (Long, Control)): (Controls, Boolean) =
    (queue.lastOption.map(_._2), entry._2) match {
      case (Some(Control.Volume(_)), Control.Volume(_)) |
          (Some(Control.MicVolume(_)), Control.MicVolume(_)) |
          (Some(Control.Brightness(_)), Control.Brightness(_)) =>
        queue.updated(queue.size - 1, entry) -> true
      case _ if queue.size >= controlLimit => queue -> false
      case _ => (queue :+ entry) -> true
    }

  private def sample(options: Services, box: Mailbox): IO[Unit] = {
    val sampler = new SystemInfo.Sampler(options)
    val update = sampler.machine
      .flatMap(m => box.publish(Event.Sample(m, options.brightness)))
      .handleErrorWith(e => box.publish(Event.Failed("System monitor unavailable", e)))
    (update *> IO.sleep(options.refresh.seconds)).foreverM
  }

  private def adjust(box: Mailbox, commands: SignallingRef[IO, Controls]): IO[Unit] = {
    def execute(command: Control) = {
      val refresh = command match {
        case Control.Brightness(_) =>
          SystemInfo.brightness.flatMap(b => box.publish(Event.Light(b)))
        case _ => IO.unit
      }
      (SystemInfo.execute(command) *> refresh).handleErrorWith(e =>
        box.publish(Event.Failed("Control failed", e))
      )
    }
    // The signal only wakes the single consumer. Take the latest batch atomically after debounce.
    commands.discrete
      .collect { case pending if pending.nonEmpty => pending.head._2 }
      .evalMap { first =>
        val delay = first match {
          case Control.Volume(_) | Control.MicVolume(_) | Control.Brightness(_) =>
            IO.sleep(28.millis)
          case _ => IO.unit
        }
        delay *> commands.getAndSet(Vector.empty).flatMap { batch =>
          batch.traverse_((seq, command) => execute(command) *> box.publish(Event.Applied(seq)))
        }
      }
      .compile
      .drain
  }

  private def watch(
      options: SignallingRef[IO, Services],
      enabled: Services => Boolean,
      box: Mailbox,
  )(
      stream: => Stream[IO, Event]
  ): IO[Unit] =
    options.discrete
      .map(enabled)
      .changes
      .switchMap(on => if (on) stream else Stream.empty)
      .evalMap(box.publish)
      .compile
      .drain

  private def clockWriter(
      path: Path,
      books: SignallingRef[IO, ClockBook],
      initial: ClockBook,
      mailbox: Mailbox,
      worker: ExecutionContext,
  ): Resource[IO, Unit] = {
    // One writer coalesces edits. Stop it before flushing the last snapshot on reload or exit.
    var saved = initial
    def write(book: ClockBook): IO[Unit] = IO.defer {
      if (book == saved) IO.unit
      else IO.uncancelable(_ => ClockStore.save(path, book) *> IO { saved = book })
    }
    val writes = books.discrete
      .evalMap(b =>
        write(b).handleErrorWith { e =>
          mailbox.publish(Event.Failed("Could not save clocks", e))
        }
      )
      .compile
      .drain
    Resource.onFinalize(
      books.get
        .flatMap(write)
        .handleErrorWith(e => IO(System.err.println(s"waike: cannot save clocks: ${e.getMessage}")))
    ) *>
      writes.evalOn(worker).background.void
  }

  def open(
      initial: Model,
      path: Path,
      bus: SessionBus,
      worker: ExecutionContext,
      power: PowerManager,
  ): Resource[IO, Session] =
    for {
      supervisor <- Supervisor[IO]
      events <- Resource.eval(Queue.bounded[IO, Event](256))
      signal <- Resource.eval(Queue.circularBuffer[IO, Unit](1))
      mailbox = new Mailbox(events, signal)
      controls <- Resource.eval(SignallingRef[IO, Controls](Vector.empty))
      refresh <- Resource.eval(Queue.circularBuffer[IO, String](1))
      networkVisible <- Resource.eval(SignallingRef[IO, Boolean](false))
      processInterval <- Resource.eval(SignallingRef[IO, Option[Int]](None))
      services <- Resource.eval(SignallingRef[IO, Services](initial.settings.services))
      clocks <- Resource.eval(SignallingRef[IO, ClockBook](initial.time.book))
      _ <- clockWriter(path, clocks, initial.time.book, mailbox, worker)
      session = new Session(
        initial,
        path,
        bus,
        power,
        supervisor,
        worker,
        mailbox,
        controls,
        refresh,
        networkVisible,
        processInterval,
        services,
        clocks,
      )
      settings = initial.settings
      tasks = List(
        Niri.events.evalMap(d => mailbox.publish(Event.Windows(d))).compile.drain,
        clock(mailbox),
        power.failure.flatMap(e => mailbox.publish(Event.Failed("Lock", e))).foreverM,
        applications(settings, mailbox, refresh),
        processInterval.discrete
          .switchMap {
            case Some(seconds) => Processes.monitor(seconds.seconds)
            case None => Stream.empty
          }
          .evalMap(r => mailbox.publish(Event.Ranking(r)))
          .compile
          .drain,
        services.discrete
          .changesBy(s => (s.refresh, s.brightness))
          .switchMap(s => Stream.eval(sample(s, mailbox)))
          .compile
          .drain,
        adjust(mailbox, controls),
        watch(services, _.audio, mailbox)(PipeWire.events.map(Event.Sound.apply)),
        watch(services, _.brightness, mailbox)(Backlight.changes.map(Event.Light.apply)),
        watch(services, s => s.osd && s.indicators.keyboardBacklight, mailbox)(
          KeyboardBacklight.changes.map(Event.KeyboardLight.apply)
        ),
        watch(services, _.network, mailbox)(
          networkVisible.discrete.changes.switchMap(NetworkManager.events).map(Event.Network.apply)
        ),
      )
      _ <- Resource.eval(tasks.traverse_(io => supervisor.supervise(io.evalOn(worker))))
      _ <- Resource.onFinalize(session.flush)
    } yield session
}
