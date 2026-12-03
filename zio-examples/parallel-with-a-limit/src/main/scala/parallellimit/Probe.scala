package parallellimit

import zio._

/**
 * A stand-in for a remote service that also counts how many calls are running
 * at the same moment, so the examples can show that a limit holds.
 *
 * Each call sleeps for a short, id-dependent time. No network is used.
 */
final class Probe private (current: Ref[Int], peak: Ref[Int]) {

  /** Runs one simulated call and records how many calls overlap with it. */
  def fetchUser(id: Int): UIO[String] =
    ZIO
      .acquireReleaseWith(
        current.updateAndGet(_ + 1).flatMap(n => peak.update(_ max n))
      )(_ => current.update(_ - 1))(_ => ZIO.sleep((10 + (id % 5) * 20).millis))
      .as(s"user-$id")

  /** The highest number of calls that were running at the same time. */
  def maxInFlight: UIO[Int] = peak.get
}

object Probe {
  val make: UIO[Probe] =
    for {
      current <- Ref.make(0)
      peak    <- Ref.make(0)
    } yield new Probe(current, peak)
}
