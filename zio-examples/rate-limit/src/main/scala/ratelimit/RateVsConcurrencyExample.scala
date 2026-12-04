package ratelimit

import zio._

/**
 * Shows that a `Semaphore` limits how many calls run at once, not how many
 * start per second.
 */
object RateVsConcurrencyExample extends ZIOAppDefault {

  def callApi(timeline: Timeline): UIO[Unit] =
    timeline.log("call starts") *> ZIO.sleep(200.millis)

  val run =
    for {
      timeline <- Timeline.make
      permits  <- Semaphore.make(5)
      _        <- ZIO.foreachParDiscard(1 to 15)(_ => permits.withPermit(callApi(timeline)))
    } yield ()
}
