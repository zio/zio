package parallellimit

import zio._

/**
 * Shows what happens to the other calls when one call fails.
 */
object FirstFailureExample extends ZIOAppDefault {

  val ids: List[Int] = (1 to 20).toList

  /** Call 6 fails after a short delay. All other calls take longer. */
  def call(started: Ref[Int], interrupted: Ref[Int])(id: Int): IO[String, Int] =
    (started.update(_ + 1) *>
      (if (id == 6) ZIO.sleep(20.millis) *> ZIO.fail(s"call $id failed")
       else ZIO.sleep(200.millis).as(id)))
      .onInterrupt(interrupted.update(_ + 1))

  val run =
    for {
      started     <- Ref.make(0)
      interrupted <- Ref.make(0)
      result      <- ZIO.foreachPar(ids)(call(started, interrupted)).withParallelism(4).either
      s           <- started.get
      i           <- interrupted.get
      _           <- Console.printLine(s"Result:      $result")
      _           <- Console.printLine(s"Started:     $s of ${ids.size} calls")
      _           <- Console.printLine(s"Interrupted: $i calls")

      // To keep going after a failure, turn each failure into a value first.
      all <- ZIO.foreachPar(ids)(id => call(started, interrupted)(id).either).withParallelism(4)
      _   <- Console.printLine(s"With .either: ${all.count(_.isRight)} succeeded, ${all.count(_.isLeft)} failed")
    } yield ()
}
