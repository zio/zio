package ratelimit

import zio._
import zio.stream._

/**
 * Shows the `burst` parameter of `throttleShape`: tokens saved while the stream
 * is idle let a few extra calls start at once.
 */
object BurstExample extends ZIOAppDefault {

  def callApi(timeline: Timeline, id: Int): UIO[Unit] =
    timeline.log(s"call $id")

  // The first ids arrive after two quiet seconds.
  val ids: ZStream[Any, Nothing, Int] =
    ZStream.fromZIO(ZIO.sleep(2.seconds)).drain ++ ZStream.fromIterable(1 to 14)

  val run =
    for {
      _        <- Console.printLine("throttleShape(5, 1.second, burst = 5):")
      timeline <- Timeline.make
      _ <- ids
             .rechunk(1)
             .throttleShape(5, 1.second, burst = 5)(_.size.toLong)
             .mapZIO(callApi(timeline, _))
             .runDrain
    } yield ()
}
