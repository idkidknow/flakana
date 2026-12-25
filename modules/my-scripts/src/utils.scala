package myscripts

import cats.effect.IO
import cats.effect.std.Env
import cats.syntax.all.*
import fs2.Stream
import fs2.io.file.Path
import fs2.io.process.Process
import fs2.io.process.ProcessBuilder
import fs2.io.process.Redirect
import io.circe.Decoder
import io.circe.derivation.Configuration
import io.circe.derivation.ConfiguredDecoder
import io.circe.parser.decode

extension (pb: ProcessBuilder) {
  private def checkExit(
      proc: Process[IO],
      acceptedExitCodes: Set[Int] = Set(0),
  ): IO[Unit] =
    proc.exitValue.flatMap { code =>
      IO.raiseUnless(acceptedExitCodes.contains(code)) {
        val command = (pb.command :: pb.args).mkString(" ")
        RuntimeException(s"$command: exit $code")
      }
    }

  def run: IO[Unit] =
    pb.inheritStdio.spawn[IO].use(proc => checkExit(proc))

  def runWithInput(input: Stream[IO, Byte]): IO[Unit] =
    pb.inheritStdio.withStdin(Redirect.Pipe).spawn[IO].use { proc =>
      val write = input.through(proc.stdin).compile.drain
      (write, checkExit(proc)).parTupled.void
    }

  /** Consume the full stream to check the exit code after stdout reaches EOF.
   */
  def stdoutBytes(acceptedExitCodes: Set[Int] = Set(0)): Stream[IO, Byte] = {
    val process = pb.withStderr(Redirect.Inherit).withStdout(Redirect.Pipe)
    Stream.resource(process.spawn[IO]).flatMap { proc =>
      Stream.empty.through(proc.stdin) ++ proc.stdout ++
        Stream.exec(checkExit(proc, acceptedExitCodes))
    }
  }

  def call: IO[String] =
    pb.stdoutBytes().through(fs2.text.utf8.decode).compile.string
}

def ensureEnv(name: String): IO[String] =
  Env[IO].get(name).map(_.toRight(Exception(s"missing ${"$"}$name"))).rethrow

def home: IO[Path] = ensureEnv("HOME").map(Path(_))

def hostname: IO[String] = ProcessBuilder("hostname").call.map(_.trim)

def githubApi[A: Decoder](endpoint: String): IO[A] =
  ProcessBuilder("gh", "api", "--hostname", "github.com", endpoint).call
    .flatMap { result =>
      decode[A](result).pure[IO].rethrow
    }

final case class RgMatch(path: Path, lineNumber: Long, line: String)

def rg(pattern: String, path: Path, fileType: String): Stream[IO, RgMatch] = {
  given Configuration = Configuration.default
    .withDiscriminator("type")
    .withSnakeCaseConstructorNames
    .withSnakeCaseMemberNames

  final case class Text(text: String) derives ConfiguredDecoder

  final case class MatchData(path: Text, lineNumber: Long, lines: Text)
      derives ConfiguredDecoder

  enum Event derives ConfiguredDecoder {
    case Match(data: MatchData)
    case Begin, End, Context, Summary
  }

  ProcessBuilder(
    "rg",
    "--json",
    "--color",
    "never",
    "--type",
    fileType,
    pattern,
    "--",
    path.toString,
  )
    .stdoutBytes(acceptedExitCodes = Set(0, 1)) // found or not found
    .through(fs2.text.utf8.decode)
    .through(fs2.text.lines)
    .filter(_.nonEmpty)
    .evalMap(line => decode[Event](line).pure[IO].rethrow)
    .collect { case Event.Match(data) =>
      RgMatch(
        Path(data.path.text),
        data.lineNumber,
        data.lines.text.stripSuffix("\n").stripSuffix("\r"),
      )
    }
}
