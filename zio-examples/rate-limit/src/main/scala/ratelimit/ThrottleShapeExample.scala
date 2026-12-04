package ratelimit

import zio._
import zio.stream._

/**
 * Limits a stream of calls to 5 per second with `throttleShape`, first with
 * `mapZIOPar` and then with `mapZIO`, when each call takes 300 milliseconds.
 * The last run spaces the calls evenly, one every 200 milliseconds.
 */
object ThrottleShapeExample extends ZIOAppDefault {

  def callApi(timeline: Timeline, id: Int): UIO[String] =
    timeline.log(s"call $id") *> ZIO.sleep(300.millis).as(s"result $id")

  val ids: ZStream[Any, Nothing, Int] = ZStream.fromIterable(1 to 10)

  val run =
    for {
      _        <- Console.printLine("throttleShape(5, 1.second) then mapZIOPar(8):")
      timeline <- Timeline.make
      _ <- ids
             .rechunk(1)
             .throttleShape(5, 1.second)(_.size.toLong)
             .mapZIOPar(8)(callApi(timeline, _))
             .runDrain
      _        <- Console.printLine("throttleShape(5, 1.second) then mapZIO:")
      timeline <- Timeline.make
      _ <- ids
             .rechunk(1)
             .throttleShape(5, 1.second)(_.size.toLong)
             .mapZIO(callApi(timeline, _))
             .runDrain
      _        <- Console.printLine("throttleShape(1, 200.millis) then mapZIOPar(8):")
      timeline <- Timeline.make
      _ <- ids
             .rechunk(1)
             .throttleShape(1, 200.millis)(_.size.toLong)
             .mapZIOPar(8)(callApi(timeline, _))
             .runDrain
    } yield ()
}
