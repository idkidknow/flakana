package waike.platform

import scala.scalanative.libc.stdlib.{calloc, free}
import scala.scalanative.libc.string.{memchr, memcpy, strcmp}
import scala.scalanative.posix.{pwd, unistd}
import scala.scalanative.posix.errno.*
import scala.scalanative.posix.string.{strdup, strnlen}
import scala.scalanative.posix.sys.socket.*
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*
import waike.bindings.Linux
import waike.bindings.Pam.*
import waike.bindings.Pam.Api.*

/** The PAM helper is a separate exec. Its only channel to the locker is the socket on stdin. */
private[waike] object PamHelper {
  def disableDumps(): Boolean = {
    val PrSetDumpable = 4
    Linux.prctl(PrSetDumpable, 0.toUSize, 0.toUSize, 0.toUSize, 0.toUSize) == 0
  }

  private def status(record: CString): Boolean =
    send(0, record, 1.toUSize, MSG_NOSIGNAL).toInt == 1

  // Send one prompt and receive exactly one response, including multi-factor conversations.
  private def prompt(text: CString, response: Ptr[Response]): Boolean = {
    val label = if (text == null || !text == 0) c"Password" else text
    val packet = stackalloc[Byte](MessageSize)
    packet(0) = 'P'.toByte
    val len = strnlen(label, (MessageSize - 1).toUSize)
    memcpy(packet + 1, label, len)
    val size = len.toInt + 1
    if (send(0, packet, size.toUSize, MSG_NOSIGNAL).toInt != size) return false
    val bytes = calloc(1, ResponseSize)
    if (bytes == null) return false
    response._1 = bytes
    val n = recv(0, bytes, ResponseSize.toUSize, MSG_TRUNC).toInt
    n > 0 && n < ResponseSize && memchr(bytes, 0, n.toUSize) == null
  }

  private def converse(count: Int, messages: Ptr[Ptr[Message]], out: Ptr[Ptr[Response]]): Int = {
    if (count < 1 || count > MaxMessages || messages == null || out == null)
      return ConversationError
    val replies = calloc(count.toUSize, sizeof[Response]).asInstanceOf[Ptr[Response]]
    if (replies == null) return BufferError
    var handedOff = false
    try {
      var i = 0
      while (i < count) {
        val message = messages(i)
        if (message == null) return ConversationError
        message._1 match {
          case PromptEchoOff | PromptEchoOn =>
            if (!prompt(message._2, replies + i)) return ConversationError
          case TextInfo | ErrorMessage => ()
          case _ => return ConversationError
        }
        i += 1
      }
      !out = replies
      handedOff = true // PAM owns all responses from here.
      Success
    } finally
      if (!handedOff) {
        var i = 0
        while (i < count) {
          val bytes = replies(i)._1
          if (bytes != null) {
            Linux.explicit_bzero(bytes, ResponseSize.toUSize)
            free(bytes)
          }
          i += 1
        }
        free(replies)
      }
  }

  private def authenticate(service: CString, user: CString, conv: Ptr[Conversation]): Int = {
    val handle = stackalloc[Handle]()
    val start = stackalloc[Byte]()
    val authenticated = stackalloc[CString]()
    while (pam_start(service, user, conv, handle) == Success) {
      var result = ConversationError
      val ok = try {
        if (!status(c"R") || recv(0, start, 1.toUSize, 0).toInt != 1 || !start != 'B') return 1
        result = pam_authenticate(!handle, DisallowNullToken)
        val matched = result == Success && pam_get_item(!handle, User, authenticated) == Success &&
          !authenticated != null && strcmp(!authenticated, user) == 0
        if (matched) pam_setcred(!handle, RefreshCredentials)
        matched
      } finally pam_end(!handle, result)
      if (ok) return if (status(c"A")) 0 else 1
      if (!status(c"D")) return 1
      unistd.sleep(1.toUInt)
    }
    1
  }

  def run(): Int = {
    if (!disableDumps() || unistd.getuid() != unistd.geteuid()) return 1
    // Only an absent waike service allows fallback. Never retry a failed policy as swaylock.
    val service =
      if (unistd.access(c"/etc/pam.d/waike", unistd.F_OK) == 0) c"waike"
      else if (errno == ENOENT && unistd.access(c"/etc/pam.d/swaylock", unistd.F_OK) == 0)
        c"swaylock"
      else return 1
    val pw = stackalloc[pwd.passwd]()
    if (pwd.getpwuid(unistd.getuid(), pw) != 0) return 1
    val user = strdup(pw._1)
    if (user == null) return 1
    try {
      val conv = stackalloc[Conversation]()
      // No Scala exception may cross PAM's C callback boundary.
      @scala.annotation.nowarn("msg=Catching Throwable")
      val callback = CFuncPtr4.fromScalaFunction {
        (n: Int, messages: Ptr[Ptr[Message]], out: Ptr[Ptr[Response]], _: Ptr[Byte]) =>
          try converse(n, messages, out)
          catch { case _: Throwable => ConversationError }
      }
      conv._1 = callback
      conv._2 = null
      authenticate(service, user, conv)
    } finally free(user)
  }
}
