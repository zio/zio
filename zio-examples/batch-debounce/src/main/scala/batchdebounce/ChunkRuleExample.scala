package batchdebounce

import zio._
import zio.stream._

/**
 * Shows the chunk rule of `debounce`: elements that arrive in one chunk count
 * as one burst, so only the last element of the chunk is held. Six events
 * arrive 700 ms apart, which is longer than the quiet period of 500 ms. When
 * each event is its own chunk, every event comes out. When the stream is
 * regrouped into chunks of 3, only the last event of each chunk does.
 */
object ChunkRuleExample extends ZIOAppDefault {

  def show(label: String, events: ZStream[Any, Nothing, Int]): UIO[Unit] =
    for {
      _        <- Console.printLine(label).orDie
      timeline <- Timeline.make
      _ <- events
             .tap(n => timeline.log(s"event $n arrives"))
             .debounce(500.millis)
             .tap(n => timeline.log(s"debounce emits $n"))
             .runDrain
    } yield ()

  val events: ZStream[Any, Nothing, Int] = Events.every(700.millis, 6)

  val run =
    show("One event per chunk:", events) *>
      show("Chunks of 3 events (rechunk(3)):", events.rechunk(3))
}
