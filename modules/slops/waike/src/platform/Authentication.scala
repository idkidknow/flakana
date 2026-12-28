package waike.platform

import cats.effect.{IO, Resource}
import scala.concurrent.duration.*
import scala.scalanative.unsafe.*
import waike.bindings.Pam
import waike.shell.LockScreen

/** Only the helper speaks PAM. Its private socket stays open across multi-prompt challenges. */
private final class Authentication(client: PamClient, val socket: Readiness) {
  private var state = LockScreen()
  private var submitted = false
  private var prompted = false
  private var ready = false
  private var clearAt = Long.MaxValue

  def screen: LockScreen = state
  def deadline: Long = clearAt
  def expire(now: Long): Unit = if (now >= clearAt) clear()

  def clear(): Unit = {
    client.password.clear()
    state = state.copy(digits = 0)
    clearAt = Long.MaxValue
    submitted = false
  }
  def caps(value: Boolean): Unit = state = state.copy(caps = value)

  private def submit(): Unit = {
    require(client.password.submit(client.fd), "PAM connection closed")
    clear()
    prompted = false
    state = state.copy(busy = true, prompt = "")
  }

  def press(cp: Int): Unit = if (!state.busy) {
    cp match {
      case 27 => clear()
      case 13 if ready && (state.digits > 0 || !prompted) =>
        if (prompted) submit()
        else {
          require(client.begin(), "cannot start PAM conversation")
          submitted = state.digits > 0
          state = state.copy(busy = true, denied = false)
        }
      case 13 => ()
      case _ =>
        val delta = client.password.key(cp)
        if (delta != 0) {
          state = state.copy(digits = state.digits + delta, denied = false)
          clearAt = System.nanoTime() + 30.seconds.toNanos
        }
    }
  }

  // Only a success record from an in-flight authentication attempt can unlock.
  def poll(): Boolean = {
    val buf = stackalloc[Byte](Pam.MessageSize + 1)
    client.event(buf) match {
      case '\u0000' => false
      case 'R' => // pam_start succeeded
        ready = true
        state = state.copy(busy = false)
        false
      case 'P' if state.busy => // prompt
        if (submitted) submit()
        else {
          prompted = true
          state = state.copy(busy = false, prompt = fromCString(buf + 1))
        }
        false
      case 'D' => // denied
        clear()
        ready = false
        prompted = false
        state = state.copy(busy = true, denied = true, prompt = "")
        false
      case 'A' if ready && state.busy => true
      case _ => throw new java.io.IOException("PAM unavailable. Check /etc/pam.d/waike or swaylock")
    }
  }

  def preflight: IO[Unit] =
    socket.readable.timeout(3.seconds) *> IO {
      poll()
      require(ready, "PAM helper did not initialize")
    }
}

private object Authentication {
  def open: Resource[IO, Authentication] = for {
    client <- PamClient.open
    socket <- Readiness.watch(client.fd)
    auth = new Authentication(client, socket)
    _ <- Resource.eval(auth.preflight)
  } yield auth
}
