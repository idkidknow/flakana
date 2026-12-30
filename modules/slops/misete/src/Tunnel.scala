package misete

import cats.effect.{ExitCode, IO}
import java.nio.file.{Files, Path, Paths}
import scala.scalanative.posix.unistd
import scala.scalanative.unsafe.*
import scala.util.Try

object Tunnel {
  // Ignore ambient tunnel-client settings, especially profiles, API keys and
  // control-plane URL overrides. Keep the Nix wrapper's PATH for the stdio child.
  private val inherited = Set(
    "HOME",
    "PATH",
    "TMPDIR",
    "LANG",
    "XDG_CONFIG_HOME",
    "SSL_CERT_FILE",
    "SSL_CERT_DIR",
    "NIX_SSL_CERT_FILE",
    "HTTP_PROXY",
    "HTTPS_PROXY",
    "NO_PROXY",
    "http_proxy",
    "https_proxy",
    "no_proxy",
  )

  def start(directory: Path, check: Boolean = false): IO[ExitCode] = IO.blocking {
    val config = directory.toAbsolutePath
    val tunnel = Config
      .section(config, "tunnel")
      .getOrElse(
        throw Failure(s"Set tunnel.id and tunnel.api_key in ${config.resolve("config.json")}.")
      )
    val (id, key) = Try {
      val id = tunnel("id").str
      val key = tunnel("api_key").str
      require(id.matches("tunnel_[A-Za-z0-9_-]+"))
      require(key.nonEmpty && !key.exists(c => c.isControl || c.isWhitespace))
      (id, key)
    }.getOrElse(throw Failure("Invalid tunnel.id or tunnel.api_key in config.json."))
    val client = sys
      .env("PATH")
      .split(':')
      .iterator
      .map(dir => Paths.get(dir, "tunnel-client"))
      .find(path => Files.isRegularFile(path) && Files.isExecutable(path))
      .getOrElse(throw Failure("tunnel-client not found on PATH."))
    val self = Files.readSymbolicLink(Paths.get("/proc/self/exe"))
    val command = List(
      client.toString,
      if (check) "doctor" else "run",
      "--control-plane.tunnel-id",
      id,
      "--control-plane.api-key",
      "env:CONTROL_PLANE_API_KEY",
      "--health.listen-addr",
      "127.0.0.1:0",
      "--mcp.command",
      s"$self stdio",
    )
    // Pass the directory separately so whitespace and commas survive command parsing.
    val environment = sys.env.filter((name, _) => inherited(name)) ++ Map(
      "MISETE_CONFIG_DIR" -> config.toString,
      "CONTROL_PLANE_API_KEY" -> key,
    )

    // Replace this process so the terminal controls tunnel-client directly.
    Zone {
      def strings(values: List[String]): Ptr[CString] = {
        val ptr = alloc[CString](values.size + 1)
        values.zipWithIndex.foreach((s, i) => ptr(i) = toCString(s))
        ptr(values.size) = null
        ptr
      }
      val argv = strings(command)
      val envp = strings(environment.toList.map((k, v) => s"$k=$v"))
      unistd.execve(argv(0), argv, envp)
      throw Failure(s"Cannot execute $client.")
    }
  }
}
