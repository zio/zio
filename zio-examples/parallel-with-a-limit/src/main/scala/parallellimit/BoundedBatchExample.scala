package parallellimit

import zio._

/**
 * Limits one batch of calls with `withParallelism`.
 */
object BoundedBatchExample extends ZIOAppDefault {

  val ids: List[Int] = (1 to 100).toList

  val run =
    for {
      unlimited <- Probe.make
      _         <- ZIO.foreachPar(ids)(unlimited.fetchUser)
      before    <- unlimited.maxInFlight
      _         <- Console.printLine(s"No limit:         at most $before calls at once")

      limited <- Probe.make
      users   <- ZIO.foreachPar(ids)(limited.fetchUser).withParallelism(5)
      after   <- limited.maxInFlight
      _       <- Console.printLine(s"withParallelism(5): at most $after calls at once")
      _       <- Console.printLine(s"Results keep the input order: ${users.take(3).mkString(", ")}, ...")

      discarded <- Probe.make
      _         <- ZIO.foreachParDiscard(ids)(discarded.fetchUser).withParallelism(5)
      peak      <- discarded.maxInFlight
      _         <- Console.printLine(s"foreachParDiscard: at most $peak calls at once, no results kept")
    } yield ()
}
