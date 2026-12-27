package batchdebounce

import zio._
import zio.stream._

/**
 * Groups a slow stream into batches of 3 with `grouped`. Events 1 to 3 arrive
 * 300 ms apart, event 4 arrives next, and then the stream stays open for 3
 * seconds without sending anything. The batch holding event 4 is not sent until
 * the stream ends.
 */
object GroupedExample extends ZIOAppDefault {

  val run =
    for {
      timeline <- Timeline.make
      events    = Events.every(300.millis, 4) ++ ZStream.fromZIO(ZIO.sleep(3.seconds)).drain
      _ <- events
             .tap(n => timeline.log(s"event $n arrives"))
             .grouped(3)
             .tap(batch => timeline.log(s"batch sent: ${batch.mkString("[", ", ", "]")}"))
             .runDrain
      _ <- timeline.log("stream ended")
    } yield ()
}
