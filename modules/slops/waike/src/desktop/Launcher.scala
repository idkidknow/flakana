package waike.desktop

import cats.effect.IO
import java.nio.file.Path
import scala.scalanative.libc.signal.{signal, SIG_IGN}
import scala.scalanative.posix.{fcntl, unistd}
import scala.scalanative.posix.errno.*
import scala.scalanative.posix.poll.*
import scala.scalanative.posix.signal.{kill, SIGKILL, SIGPIPE}
import scala.scalanative.posix.spawn.*
import scala.scalanative.posix.sys.wait.{waitpid, WNOHANG}
import scala.scalanative.unsafe.*
import scala.scalanative.unsigned.*
import waike.bindings.Linux

private[waike] object Launcher {
  final class Child(val pid: Int, fd: Int, builtin: Boolean) {
    // The built-in locker closes its pipe before unlock, even if EGL teardown keeps it alive.
    def confirmed: Boolean = fd >= 0 && (!builtin || pollReady(fd, 0) == 0)
    def release(): Unit = if (fd >= 0) unistd.close(fd)
  }

  def lock(path: Path): IO[Unit] =
    start(builtin(path)).bracket(child =>
      IO.raiseUnless(child.confirmed)(
        new java.io.IOException("locker did not confirm session lock")
      )
    )(child => IO(child.release()))

  def builtin(path: Path): List[String] =
    List("/proc/self/exe", "--lock", "--notify-parent", "-c", path.toString)

  private def pollReady(fd: Int, timeout: Int): Int = {
    val p = stackalloc[struct_pollfd]()
    p._1 = fd
    p._2 = POLLIN.toShort
    p._3 = 0
    poll(p, 1.toUSize, timeout)
  }

  def notifyReady(): Unit = {
    // The launcher may have already exited. Never let SIGPIPE kill the locker.
    signal(SIGPIPE, SIG_IGN)
    unistd.write(1, c"\n", 1.toUSize)
    val fd = fcntl.open(c"/dev/null", fcntl.O_WRONLY)
    if (fd >= 0) {
      unistd.dup2(fd, 2)
      if (fd > 2) unistd.close(fd)
    }
  }

  private def waitFor(pid: Int, flags: Int): Boolean = {
    var result = waitpid(pid, null, flags)
    while (result < 0 && errno == EINTR) result = waitpid(pid, null, flags)
    result != 0
  }

  def reaped(pid: Int): Boolean = waitFor(pid, WNOHANG)
  def stopHelper(pid: Int): Unit = if (!reaped(pid)) {
    kill(pid, SIGKILL)
    waitFor(pid, 0)
  }

  def pamHelper(socket: Int): Int =
    spawn(List("/proc/self/exe", "--pam-helper"), socket, 0)

  // Spawn in a separate executable. Never leak Wayland, D-Bus or inhibitor descriptors.
  private def spawn(command: List[String], src: Int, dst: Int): Int = Zone {
    val argv = alloc[CString](command.size + 1)
    command.zipWithIndex.foreach((s, i) => argv(i) = toCString(s))
    argv(command.size) = null
    val pid = stackalloc[Int]()
    val actions = stackalloc[posix_spawn_file_actions_t]()
    def check(error: Int): Unit =
      if (error != 0) throw new java.io.IOException(s"cannot start ${command.head} (errno $error)")
    check(posix_spawn_file_actions_init(actions))
    try {
      check(posix_spawn_file_actions_adddup2(actions, src, dst))
      // Keep PAM diagnostics off the readiness channel and release capture pipes.
      if (dst == 0) {
        check(posix_spawn_file_actions_addopen(actions, 1, c"/dev/null", fcntl.O_WRONLY, 0.toUInt))
        check(posix_spawn_file_actions_addopen(actions, 2, c"/dev/null", fcntl.O_WRONLY, 0.toUInt))
      }
      check(Linux.posix_spawn_file_actions_addclosefrom_np(actions, 3))
      check(posix_spawnp(pid, argv(0), actions, null, argv, unistd.environ))
      !pid
    } finally posix_spawn_file_actions_destroy(actions)
  }

  // A locked session survives reloading or stopping the shell. Only a newline confirms readiness.
  def start(command: List[String], waitReady: Boolean = true): IO[Child] = IO.blocking {
    val builtin = command.head == "/proc/self/exe"
    if (!waitReady) {
      val fd = fcntl.open(c"/dev/null", fcntl.O_WRONLY | fcntl.O_CLOEXEC)
      require(fd >= 0, "cannot open /dev/null")
      try new Child(spawn(command, fd, 1), -1, builtin)
      finally unistd.close(fd)
    } else {
      val pipe = stackalloc[Int](2)
      require(unistd.pipe2(pipe, fcntl.O_CLOEXEC) == 0, "cannot create lock readiness pipe")
      val fd = pipe(0)
      var keep = false
      try {
        val pid = try spawn(command, pipe(1), 1)
        finally unistd.close(pipe(1))
        val ch = stackalloc[Byte]()
        keep = pollReady(fd, 4000) > 0 && unistd.read(fd, ch, 1.toUSize) == 1 && !ch == '\n'
        new Child(pid, if (keep) fd else -1, builtin)
      } finally if (!keep) unistd.close(fd)
    }
  }
}
