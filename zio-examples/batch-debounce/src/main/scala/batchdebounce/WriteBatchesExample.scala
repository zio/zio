package batchdebounce

import zio._
import zio.stream._

/**
 * Writes each batch of events to a simulated database with one call. A write
 * takes 400 ms, and the events arrive every 50 ms, faster than the writes can
 * keep up with. The log shows what the stream does while a write runs.
 */
object WriteBatchesExample extends ZIOAppDefault {

  final case class Event(id: Int)

  def writeBatch(timeline: Timeline, batch: Chunk[Event]): UIO[Unit] =
    timeline.log(s"write starts: ${batch.size} rows (${batch.head.id} to ${batch.last.id})") *>
      ZIO.sleep(400.millis) *>
      timeline.log("write done")

  val run =
    for {
      timeline <- Timeline.make
      _ <- Events
             .every(50.millis, 20)
             .tap(n => timeline.log(s"event $n arrives"))
             .map(Event(_))
             .groupedWithin(5, 500.millis)
             .mapZIO(writeBatch(timeline, _))
             .runDrain
    } yield ()
}
