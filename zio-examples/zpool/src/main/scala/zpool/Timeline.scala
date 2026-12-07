package zpool

import zio._

/**
 * Prints each message with the time since the timeline was made, so the
 * examples show when every connection opens, closes and is used.
 */
final class Timeline private (start: Long) {

  /** Prints `message` after the elapsed time in milliseconds. */
  def log(message: String): UIO[Unit] =
    Clock.nanoTime.flatMap { now =>
      Console.printLine(f"${(now - start) / 1000000}%5d ms  $message").orDie
    }
}

object Timeline {
  val make: UIO[Timeline] = Clock.nanoTime.map(new Timeline(_))

  val layer: ULayer[Timeline] = ZLayer(make)
}
