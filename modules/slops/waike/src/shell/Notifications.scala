package waike.shell

import waike.config.{Delivery, NotificationRule, Services, Urgency}
import waike.desktop.bus.{BusAction, CloseReason, Notice}

final case class Entry(
    notice: Notice,
    time: String,
    expires: Long,
    active: Boolean,
    unread: Boolean,
    archive: Boolean = true,
    deferredFor: Long = 0L,
    receivedAt: Long = 0L,
) {
  def ordinary: Boolean =
    active && notice.timeout < 0 && !notice.transient && !notice.resident && !notice.critical
  def toastOnly: Boolean = ordinary && notice.actions.isEmpty
}

final case class Inbox(entries: Vector[Entry] = Vector.empty, quiet: Boolean = false) {
  lazy val groups: Vector[(String, Vector[Entry])] = {
    val grouped = entries.groupBy(_.notice.groupId)
    entries.map(_.notice.groupId).distinct.map(id => id -> grouped(id))
  }
  def unread = entries.count(_.unread)
  def read: Inbox = copy(entries = entries.map(_.copy(unread = false)))
  def remove(id: Int): Inbox = copy(entries = entries.filterNot(_.notice.id == id))
  def live(id: Int): Option[Entry] = entries.find(e => e.active && e.notice.id == id)

  // Only closed, read-only snapshots count towards the history preference.
  def trim(limit: Int): Inbox = {
    var remaining = limit
    copy(entries = entries.filter { e =>
      if (!e.active) remaining -= 1
      e.active || remaining >= 0
    })
  }

  def post(entry: Entry): Inbox = {
    val i = entries.indexWhere(_.notice.id == entry.notice.id)
    val next = if (i < 0) entry +: entries else entries.updated(i, entry)
    // Bound inline image storage independently of the lifetime of actions.
    var budget = 24 * 1024 * 1024
    copy(entries = next.map { e =>
      e.notice.image match {
        case Some(image) if image.argb.length * 4 > budget =>
          e.copy(notice = e.notice.copy(image = None))
        case Some(image) =>
          budget -= image.argb.length * 4
          e
        case None => e
      }
    })
  }

  /** Start a finite timeout at first presentation, including a notification opened in the inbox. */
  def presented(queue: ToastQueue, now: Long): Inbox = {
    def ready(e: Entry) = e.deferredFor > 0 && !queue.waiting.exists(_.id == e.notice.id)
    if (!entries.exists(ready)) this
    else
      copy(entries = entries.map { e =>
        if (ready(e)) e.copy(expires = now + e.deferredFor, deferredFor = 0L)
        else e
      })
  }

  def expire(ids: Set[Int], limit: Int): Inbox = copy(entries = entries.flatMap { e =>
    if (!ids(e.notice.id)) Some(e)
    else
      Option.when(e.archive && !e.notice.transient)(
        e.copy(active = false, notice = e.notice.copy(actions = Vector.empty))
      )
  }).trim(limit)
}

final case class Toast(
    output: String,
    title: String,
    body: String,
    until: Long,
    notice: Option[Int] = None,
    pausedAt: Option[Long] = None,
    duration: Long = 6000000000L,
    expanded: Boolean = false,
    menu: Boolean = false,
    priority: Boolean = false,
    preview: Boolean = true,
    clockPage: Option[ClockPage] = None,
    rangAt: Option[Long] = None,
    sample: Boolean = false,
) {
  def id: Int =
    if (sample) Int.MinValue else notice.getOrElse(clockPage.fold(0)(page => -1 - page.ordinal))
  def countdown: Boolean = (sample || notice.nonEmpty) && !sticky
  def key: String = "banner-" + id
  def sticky: Boolean = duration == Long.MaxValue
  def remaining(now: Long): Float =
    ((until - pausedAt.getOrElse(now)).toDouble / duration.max(1)).max(0).min(1).toFloat
  def deadline: Long = if (pausedAt.isDefined) Long.MaxValue else until
}

final case class ToastQueue(
    visible: Vector[Toast] = Vector.empty,
    waiting: Vector[Toast] = Vector.empty,
) {
  def filter(f: Toast => Boolean): ToastQueue = ToastQueue(visible.filter(f), waiting.filter(f))
  def menu(id: Option[Int]): ToastQueue =
    copy(visible = visible.map(t => t.copy(menu = id.contains(t.id))))
  def remove(id: Int): ToastQueue = filter(_.id != id)
  def contains(id: Int): Boolean = visible.exists(_.id == id) || waiting.exists(_.id == id)
  def held: Option[Int] = visible.find(_.pausedAt.isDefined).flatMap(_.notice)
  def on(name: String): Vector[Toast] = visible.filter(_.output == name)

  def enqueue(t: Toast): ToastQueue = {
    val i = visible.indexWhere(_.id == t.id)
    val q = waiting.indexWhere(_.id == t.id)
    if (i >= 0) {
      val old = visible(i)
      copy(visible =
        visible.updated(i, t.copy(output = old.output, expanded = old.expanded, menu = old.menu))
      )
    } else if (q >= 0) copy(waiting = waiting.updated(q, t))
    else copy(waiting = waiting :+ t)
  }

  /** Keep visible cards in place when a new notice arrives on the same output. */
  def fill(limit: String => Int, now: Long, inbox: Inbox): ToastQueue = {
    var shown = Vector.empty[Toast]
    val deferred = Vector.newBuilder[Toast]
    visible.foreach { t =>
      if (t.notice.isEmpty || shown.count(_.output == t.output) < limit(t.output))
        shown = shown :+ t
      else {
        val remaining =
          if (t.sticky) Long.MaxValue else (t.until - t.pausedAt.getOrElse(now)).max(1L)
        deferred += t.copy(pausedAt = None, duration = remaining, menu = false)
      }
    }
    if (waiting.isEmpty && shown.size == visible.size) return this
    val pending = Vector.newBuilder[Toast]
    val (important, regular) = (deferred.result() ++ waiting).partition(_.priority)
    (important ++ regular).foreach { t =>
      val capacity = if (t.notice.isEmpty) limit(t.output).max(1) else limit(t.output)
      val full = shown.count(_.output == t.output) >= capacity
      val replace =
        if (full && capacity > 0 && t.priority)
          shown.lastIndexWhere(a =>
            a.output == t.output && !a.priority && a.pausedAt.isEmpty && !a.expanded && !a.menu
          )
        else -1
      if (!full || replace >= 0) {
        val end = t.notice.flatMap(inbox.live).fold(Long.MaxValue)(_.expires)
        val until = if (t.sticky) end else (now + t.duration).min(end)
        val next =
          t.copy(until = until, duration = if (until == Long.MaxValue) until else until - now)
        if (replace >= 0) {
          val old = shown(replace)
          pending += old.copy(duration = (old.until - now).max(1L))
          shown = shown.updated(replace, next)
        } else shown = shown :+ next
      } else pending += t
    }
    // Bursts should not replay minutes of stale popups.
    val trimmed = pending.result().foldLeft(Vector.empty[Toast]) { (queue, t) =>
      if (queue.count(_.output == t.output) < 12) queue :+ t
      else {
        val drop = queue.indexWhere(a => a.output == t.output && !a.priority)
        if (drop < 0) queue else queue.patch(drop, Nil, 1) :+ t
      }
    }
    val result = ToastQueue(shown, trimmed)
    if (result == this) this else result
  }
}

private[shell] object Notifications {
  val perSourceLimit = 64
  val activeLimit = 256

  // One post can exceed either limit by one. A replacement refreshes its age without
  // moving the card in the list, so list order alone cannot identify the oldest entry.
  private def overflow(state: Model, incoming: Entry, queue: ToastQueue): Option[Int] = {
    val entries = state.inbox.entries
    if (!incoming.ordinary || entries.size <= perSourceLimit) return None
    val active =
      entries.filter(e => e.ordinary && (e.notice.actions.nonEmpty || queue.contains(e.notice.id)))
    if (active.size <= perSourceLimit) return None
    val source = incoming.notice.groupId
    val local = active.filter(_.notice.groupId == source)
    val candidates =
      if (local.size > perSourceLimit) local
      else if (active.size > activeLimit) active
      else return None
    val reading = state.popup.filter(_.panel == Panel.Notifications)
    def protectedId(id: Int): Boolean =
      id == incoming.notice.id ||
        reading.exists(p => p.expanded.contains(id) || p.noticeMenu.contains(id)) ||
        state.toasts.visible.exists(t =>
          t.id == id && (t.pausedAt.isDefined || t.menu || t.expanded)
        )
    candidates.reverseIterator
      .filterNot(e => protectedId(e.notice.id))
      .minByOption(e => (e.unread, e.receivedAt))
      .map(_.notice.id)
  }

  def fill(state: Model, queue: ToastQueue, now: Long): ToastQueue =
    queue.fill(state.toastSlots, now, state.inbox)

  def rule(n: Notice, options: Services): NotificationRule =
    options.notificationRules
      .find(_.matches(n.app, n.desktopEntry, n.category, n.urgency))
      .getOrElse(NotificationRule("*"))

  /** A plain informational notice needs a live ID only while its banner can still be updated. This
   *  also covers silent delivery and cards dropped from a full queue.
   */
  def present(
      state: Model,
      queued: ToastQueue,
      now: Long,
      expired: Vector[Int] = Vector.empty,
      incoming: Option[Entry] = None,
  ): Update = {
    val shown = fill(state, queued, now)
    val victim = incoming.flatMap(overflow(state, _, shown))
    // Refill from the original queue. Evicting a visible card can free a slot for the
    // oldest waiting card that would otherwise be dropped by the popup queue limit.
    val queue =
      victim.filter(queued.contains).fold(shown)(id => fill(state, queued.remove(id), now))
    val finished = state.inbox.entries.collect {
      case e if e.toastOnly && !queue.contains(e.notice.id) => e.notice.id
    }
    val ids = (expired ++ finished ++ victim).distinct
    val inbox =
      if (ids.isEmpty) state.inbox
      else state.inbox.expire(ids.toSet, state.settings.services.historyLimit)
    val presented = inbox.presented(queue, now)
    val next =
      if ((presented eq state.inbox) && (queue eq state.toasts)) state
      else state.copy(inbox = presented, toasts = queue)
    Update(next, ids.map(id => Effect.Send(BusAction.Close(id, CloseReason.Expired))).toList)
  }

  def post(state: Model, output: Option[String], n: Notice, now: Long): Update = {
    val options = state.settings.services
    val policy = rule(n, options)
    if (policy.delivery == Delivery.Block)
      return Update(
        state.copy(inbox = state.inbox.remove(n.id), toasts = state.toasts.remove(n.id)),
        List(Effect.Send(BusAction.Close(n.id, CloseReason.Other))),
      )

    val seen = state.readingInbox
    val priority = n.critical || policy.delivery == Delivery.Priority
    val seconds =
      if (policy.seconds > 0) policy.seconds
      else if (n.urgency == Urgency.Low) options.toastSeconds.min(3)
      else options.toastSeconds
    val delay = seconds * 1000000000L
    val expires =
      if (n.timeout > 0) now + n.timeout * 1000000L
      else if (n.timeout < 0 && n.transient && !n.resident && !n.critical) now + delay
      else Long.MaxValue
    val alert = !seen && !options.muted(n.source) && policy.delivery != Delivery.Quiet &&
      (!state.inbox.quiet || priority)
    val sound = n.sound.filter(_ =>
      alert && options.notificationSound && policy.sound && n.urgency != Urgency.Low &&
        state.inbox.live(n.id).isEmpty && state.lastSound.forall(at => now - at >= 1000000000L)
    )
    val popup = output.filter(_ => options.toastEnabled && alert)
    val defer = popup.isDefined && expires != Long.MaxValue
    val entry = Entry(
      n,
      state.clock.clock,
      if (defer) Long.MaxValue else expires,
      active = true,
      unread = !seen,
      archive = policy.archive,
      deferredFor = if (defer) expires - now else 0L,
      receivedAt = now,
    )
    val next = popup match {
      case None => state.toasts.remove(n.id)
      case Some(name) =>
        val until = if (n.critical) expires else (now + delay).min(expires)
        val duration = if (until == Long.MaxValue) until else until - now
        state.toasts.enqueue(
          Toast(
            name,
            n.summary,
            if (n.body.isBlank) n.app else n.body,
            until,
            Some(n.id),
            duration = duration,
            priority = priority,
            preview = policy.preview,
          )
        )
    }
    val posted = state.copy(
      inbox = state.inbox.post(entry),
      lastSound = sound.map(_ => now).orElse(state.lastSound),
    )
    val result = present(posted, next, now, incoming = Some(entry))
    result.copy(effects = result.effects ++ sound.map(Effect.PlaySound.apply))
  }
}
