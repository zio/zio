package batchdebounce

import zio._
import zio.stream._

/**
 * Runs `debounce`, `throttleShape` and `groupedWithin` on the same events: a
 * burst of 4 events 100 ms apart, 1.5 seconds of quiet, and a second burst of 2
 * events.
 */
object CompareExample extends ZIOAppDefault {

  val events: ZStream[Any, Nothing, String] =
    Events.steps(
      (100.millis, "a1"),
      (100.millis, "a2"),
      (100.millis, "a3"),
      (100.millis, "a4"),
      (1500.millis, "b1"),
      (100.millis, "b2")
    )

  def show[A](label: String, f: ZStream[Any, Nothing, String] => ZStream[Any, Nothing, A]): UIO[Unit] =
    for {
      _        <- Console.printLine(label).orDie
      timeline <- Timeline.make
      _        <- f(events).tap(a => timeline.log(a.toString)).runDrain
    } yield ()

  val run =
    show("events.debounce(500.millis)", _.debounce(500.millis)) *>
      show("events.throttleShape(1, 500.millis)(_.size.toLong)", _.throttleShape(1, 500.millis)(_.size.toLong)) *>
      show("events.groupedWithin(10, 1.second)", _.groupedWithin(10, 1.second).map(_.mkString("[", ", ", "]")))
}
