package batchdebounce

import zio._
import zio.stream._

/**
 * Shows both triggers of `groupedWithin(4, 1.second)`: a fast burst that fills
 * batches by size, and a trickle where the timer ends each batch.
 */
object GroupedWithinExample extends ZIOAppDefault {

  def show(label: String, events: ZStream[Any, Nothing, Int]): UIO[Unit] =
    for {
      _        <- Console.printLine(label).orDie
      timeline <- Timeline.make
      _ <- events
             .tap(n => timeline.log(s"event $n arrives"))
             .groupedWithin(4, 1.second)
             .tap(batch => timeline.log(s"batch sent: ${batch.mkString("[", ", ", "]")}"))
             .runDrain
      _ <- timeline.log("stream ended")
    } yield ()

  val run =
    show("A burst: 10 events, 20 ms apart", Events.every(20.millis, 10)) *>
      show("A trickle: 6 events, 400 ms apart", Events.every(400.millis, 6))
}
