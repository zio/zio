package batchdebounce

import zio._
import zio.stream._

/**
 * Builds streams that deliver events at chosen times, so the examples are the
 * same on every run. Every event is a chunk of its own.
 */
object Events {

  /** One event per `gap`, numbered from 1 to `count`. */
  def every(gap: Duration, count: Int): ZStream[Any, Nothing, Int] =
    steps((1 to count).map(i => (gap, i)): _*)

  /**
   * Events that each arrive after their own pause: `(pause, event)` pairs.
   */
  def steps[A](pairs: (Duration, A)*): ZStream[Any, Nothing, A] =
    ZStream
      .fromIterable(pairs)
      .rechunk(1)
      .mapZIO { case (pause, event) => ZIO.sleep(pause).as(event) }
      .rechunk(1)
}
