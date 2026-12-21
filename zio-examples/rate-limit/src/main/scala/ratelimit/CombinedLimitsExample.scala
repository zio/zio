package ratelimit

import zio._

/**
 * Keeps calls under 5 per second and under 2 at once, with calls that take 100
 * milliseconds.
 */
object CombinedLimitsExample extends ZIOAppDefault {

  def callApi(timeline: Timeline, id: Int): UIO[Unit] =
    timeline.log(s"call $id starts") *> ZIO.sleep(100.millis)

  val run =
    ZIO.scoped {
      for {
        timeline <- Timeline.make
        limiter  <- RateLimiter.make(5, 1.second)
        permits  <- Semaphore.make(2)
        _        <- ZIO.foreachParDiscard(1 to 10)(id => permits.withPermit(limiter(callApi(timeline, id))))
      } yield ()
    }
}
