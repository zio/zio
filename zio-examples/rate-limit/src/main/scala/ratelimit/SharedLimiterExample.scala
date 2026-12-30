package ratelimit

import zio._

/**
 * Three parts of a program call the same service through one shared
 * `RateLimiter`. The last part shows what a waiting caller sees when the
 * limiter's scope closes.
 */
object SharedLimiterExample extends ZIOAppDefault {

  def callApi(timeline: Timeline, caller: String, n: Int): UIO[Unit] =
    timeline.log(s"$caller call $n")

  def loadAll(timeline: Timeline, caller: String): ZIO[RateLimiter, Nothing, Unit] =
    ZIO.serviceWithZIO[RateLimiter] { limiter =>
      ZIO.foreachDiscard(1 to 4)(n => limiter(callApi(timeline, caller, n)))
    }

  val program: ZIO[RateLimiter, Nothing, Unit] =
    for {
      timeline <- Timeline.make
      _        <- ZIO.foreachParDiscard(List("users", "orders", "invoices"))(loadAll(timeline, _))
    } yield ()

  val shutdown =
    for {
      timeline <- Timeline.make
      callers <- ZIO.scoped {
                   for {
                     limiter <- RateLimiter.make(2, 1.second)
                     callers <- ZIO.foreach(1 to 4)(n => limiter(timeline.log(s"call $n")).fork)
                     _       <- ZIO.sleep(100.millis)
                   } yield callers
                 }
      exits <- ZIO.foreach(callers)(_.await)
      _ <- Console.printLine(
             exits.zipWithIndex.map { case (exit, i) =>
               s"call ${i + 1}: ${if (exit.isInterrupted) "interrupted" else "done"}"
             }.mkString(", ")
           )
    } yield ()

  val run =
    for {
      _ <- Console.printLine("RateLimiter.layer(5, 1.second):")
      _ <- program.provide(RateLimiter.layer(5, 1.second))
      _ <- Console.printLine("RateLimiter.layer(1, 200.millis):")
      _ <- program.provide(RateLimiter.layer(1, 200.millis))
      _ <- Console.printLine("Scope closes while calls 3 and 4 wait:")
      _ <- shutdown
    } yield ()
}
