package ratelimit

import zio._
import zio.stream._

/**
 * Drops the calls that go over 5 per second with `throttleEnforce`, when ids
 * arrive 10 times per second.
 */
object ThrottleEnforceExample extends ZIOAppDefault {

  def callApi(timeline: Timeline, id: Int): UIO[Int] =
    timeline.log(s"call $id").as(id)

  // One id every 100 milliseconds: 10 per second.
  val ids: ZStream[Any, Nothing, Int] =
    ZStream.fromIterable(1 to 20).schedule(Schedule.spaced(100.millis))

  val run =
    for {
      timeline <- Timeline.make
      called <- ids
                  .rechunk(1)
                  .throttleEnforce(5, 1.second)(_.size.toLong)
                  .mapZIO(callApi(timeline, _))
                  .runCollect
      _ <- Console.printLine(s"Called ${called.size} of 20: ${called.mkString(", ")}")
    } yield ()
}
