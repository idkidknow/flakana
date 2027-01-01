package waike.desktop

import cats.effect.IO
import fs2.Stream
import java.io.{File, FileInputStream}
import java.nio.charset.StandardCharsets
import scala.concurrent.duration.*
import scala.io.Source
import scala.scalanative.posix.unistd
import scala.util.Using

object Processes {
  final case class Load(name: String, cpu: Option[Double], rssKiB: Long)
  final case class Ranking(cpu: Vector[Load], memory: Vector[Load])

  private[desktop] final case class Task(name: String, start: Long, ticks: Long, rssKiB: Long)
  private[desktop] final case class Snapshot(total: Long, tasks: Map[Int, Task])

  // The second field of /proc/<pid>/stat is in parentheses and can itself contain
  // spaces, newlines and ')'. Only read the short process name, never its arguments.
  private[desktop] def parse(stat: String, pageKiB: Long): Option[Task] = {
    val open = stat.indexOf('(')
    val close = stat.lastIndexOf(')')
    if (open < 0 || close <= open || close + 2 >= stat.length) return None
    val fields = stat.substring(close + 2).split(" ", 23)
    if (fields.length < 22) return None
    for {
      user <- fields(11).toLongOption
      system <- fields(12).toLongOption
      start <- fields(19).toLongOption
      pages <- fields(21).toLongOption if pages >= 0
    } yield {
      val name = stat.substring(open + 1, close).filterNot(_.isControl).trim
      Task(name, start, user + system, pages * pageKiB)
    }
  }

  private def snapshot: IO[Snapshot] = IO.blocking {
    val pageKiB = unistd.sysconf(unistd._SC_PAGESIZE).toLong / 1024
    require(pageKiB > 0)
    val total = Using.resource(Source.fromFile("/proc/stat")) { src =>
      SystemInfo.times(src.getLines().next()).total
    }
    val buffer = new Array[Byte](4096)
    val tasks = new File("/proc").list().iterator.flatMap { id =>
      id.toIntOption.flatMap { pid =>
        // A task can exit or become inaccessible between listing and reading.
        Using(new FileInputStream(s"/proc/$id/stat"))(_.read(buffer)).toOption
          .filter(_ > 0)
          .flatMap(n => parse(new String(buffer, 0, n, StandardCharsets.UTF_8), pageKiB))
          .map(pid -> _)
      }
    }
    Snapshot(total, tasks.toMap)
  }

  private[desktop] def rank(before: Snapshot, after: Snapshot): Ranking = {
    // Normalize against all logical CPUs, just like the main CPU graph.
    val elapsed = after.total - before.total
    val loads = after.tasks.iterator.map { (pid, current) =>
      val cpu = for {
        prior <- before.tasks.get(pid) if prior.start == current.start && elapsed > 0
        ticks = current.ticks - prior.ticks if ticks >= 0
      } yield (100d * ticks / elapsed).min(100d)
      val name = if (current.name.isBlank) pid.toString else current.name
      Load(name, cpu, current.rssKiB)
    }.toVector
    Ranking(
      loads.filter(_.cpu.isDefined).sortBy(p => (-p.cpu.getOrElse(0d), -p.rssKiB, p.name)).take(3),
      loads.filter(_.rssKiB > 0).sortBy(p => (-p.rssKiB, p.name)).take(3),
    )
  }

  /** Start a fresh pair of readings on open, then follow the configured refresh interval. */
  def monitor(interval: FiniteDuration): Stream[IO, Ranking] = {
    val delays = Stream.emit(1.second) ++ Stream.constant(interval)
    (Stream.emit(()) ++ delays.evalMap(d => IO.sleep(d)))
      .evalMap(_ => snapshot.attempt)
      .zipWithPrevious
      .collect {
        case (Some(Right(before)), Right(after)) => rank(before, after)
        case (Some(_), _) => Ranking(Vector.empty, Vector.empty)
      }
  }
}
