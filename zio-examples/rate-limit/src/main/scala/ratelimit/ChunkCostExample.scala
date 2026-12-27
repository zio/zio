package ratelimit

import zio._
import zio.stream._

/**
 * Shows why the throttled stream needs `rechunk(1)`: the cost function is
 * applied to whole chunks.
 */
object ChunkCostExample extends ZIOAppDefault {

  def callApi(timeline: Timeline, id: Int): UIO[Unit] =
    timeline.log(s"call $id")

  val ids: ZStream[Any, Nothing, Int] = ZStream.fromIterable(1 to 10)

  val run =
    for {
      sizes    <- ids.chunks.map(_.size).runCollect
      _        <- Console.printLine(s"Chunk sizes: ${sizes.mkString(", ")}")
      _        <- Console.printLine("No rechunk, cost = chunk size:")
      timeline <- Timeline.make
      _        <- ids.throttleShape(5, 1.second)(_.size.toLong).mapZIO(callApi(timeline, _)).runDrain
      _        <- Console.printLine("No rechunk, cost = 1 per chunk:")
      timeline <- Timeline.make
      _        <- ids.throttleShape(5, 1.second)(_ => 1L).mapZIO(callApi(timeline, _)).runDrain
    } yield ()
}
