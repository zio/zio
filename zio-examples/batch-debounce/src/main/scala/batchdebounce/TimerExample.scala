package batchdebounce

import zio._
import zio.stream._

/**
 * Measures the edge cases of `groupedWithin(10, 1.second)`: when the timer
 * starts, whether a batch is ever empty, and what happens to a partial batch
 * when the stream ends.
 *
 * Events 1 and 2 arrive 1.5 seconds after the start, then nothing arrives for
 * 3.5 seconds, then event 3 arrives and the stream ends.
 */
object TimerExample extends ZIOAppDefault {

  val run =
    for {
      timeline <- Timeline.make
      _ <- Events
             .steps[Int]((1500.millis, 1), (50.millis, 2), (3500.millis, 3))
             .tap(n => timeline.log(s"event $n arrives"))
             .groupedWithin(10, 1.second)
             .tap(batch => timeline.log(s"batch sent: ${batch.mkString("[", ", ", "]")}"))
             .runDrain
      _ <- timeline.log("stream ended")
    } yield ()
}
