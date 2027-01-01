package zio.stream

import zio._
import zio.stream.ZStream.Handoff
import zio.test._

object HandoffSpec extends ZIOBaseSpec {

  // A fiber that spins also looks suspended each time it yields, but then it isn't blocked on a promise.
  private def awaitSuspended(fiber: Fiber.Runtime[Any, Any]): UIO[Unit] =
    fiber.status.repeatUntil {
      case Fiber.Status.Suspended(_, _, blockingOn) => blockingOn != FiberId.None
      case _                                        => false
    }.unit

  def spec =
    suite("HandoffSpec")(
      suite("offer and take")(
        test("take returns the offered value") {
          for {
            handoff <- Handoff.make[Int]
            offer   <- handoff.offer(1).fork
            value   <- handoff.take
            _       <- offer.join
          } yield assertTrue(value == 1)
        },
        test("take waits for an offer") {
          for {
            handoff <- Handoff.make[Int]
            take    <- handoff.take.fork
            _       <- awaitSuspended(take)
            _       <- handoff.offer(1).fork
            value   <- take.join
          } yield assertTrue(value == 1)
        },
        test("offer waits until its value is taken") {
          for {
            handoff    <- Handoff.make[Int]
            offer      <- handoff.offer(1).fork
            _          <- awaitSuspended(offer)
            beforeTake <- offer.poll
            value      <- handoff.take
            _          <- offer.join
          } yield assertTrue(beforeTake.isEmpty, value == 1)
        },
        test("a second offer waits until the first value is taken") {
          for {
            handoff <- Handoff.make[Int]
            first   <- handoff.offer(1).fork
            _       <- awaitSuspended(first)
            second  <- handoff.offer(2).fork
            _       <- awaitSuspended(second)
            value1  <- handoff.take
            value2  <- handoff.take
            _       <- first.join
            _       <- second.join
          } yield assertTrue(value1 == 1, value2 == 2)
        },
        test("a second take waits for a second offer") {
          for {
            handoff <- Handoff.make[Int]
            first   <- handoff.offer(1).fork
            value1  <- handoff.take
            _       <- first.join
            take    <- handoff.take.fork
            _       <- awaitSuspended(take)
            second  <- handoff.offer(2).fork
            value2  <- take.join
            _       <- second.join
          } yield assertTrue(value1 == 1, value2 == 2)
        },
        test("a waiting offer is blocked on its own fiber id") {
          for {
            handoff <- Handoff.make[Int]
            offer   <- handoff.offer(1).fork
            _       <- awaitSuspended(offer)
            status  <- offer.status
            _       <- handoff.take
            _       <- offer.join
          } yield assertTrue(status match {
            case Fiber.Status.Suspended(_, _, blockingOn) => blockingOn == offer.id
            case _                                        => false
          })
        },
        test("hands over every value in order") {
          for {
            handoff  <- Handoff.make[Int]
            producer <- ZIO.foreachDiscard(1 to 1000)(handoff.offer(_)).fork
            values   <- handoff.take.replicateZIO(1000)
            _        <- producer.join
          } yield assertTrue(values.toList == (1 to 1000).toList)
        }
      ),
      suite("poll")(
        test("returns None on an empty handoff") {
          for {
            handoff <- Handoff.make[Int]
            value   <- handoff.poll
          } yield assertTrue(value.isEmpty)
        },
        test("returns the offered value and lets the offer complete") {
          for {
            handoff <- Handoff.make[Int]
            offer   <- handoff.offer(1).fork
            _       <- awaitSuspended(offer)
            value   <- handoff.poll
            _       <- offer.join
            next    <- handoff.poll
          } yield assertTrue(value.contains(1), next.isEmpty)
        },
        test("a take after a poll waits for the next offer") {
          for {
            handoff <- Handoff.make[Int]
            first   <- handoff.offer(1).fork
            _       <- awaitSuspended(first)
            value1  <- handoff.poll
            _       <- first.join
            take    <- handoff.take.fork
            _       <- awaitSuspended(take)
            second  <- handoff.offer(2).fork
            value2  <- take.join
            _       <- second.join
          } yield assertTrue(value1.contains(1), value2 == 2)
        },
        test("leaves the handoff ready for the next offer and take") {
          for {
            handoff <- Handoff.make[Int]
            first   <- handoff.offer(1).fork
            _       <- awaitSuspended(first)
            value1  <- handoff.poll
            _       <- first.join
            second  <- handoff.offer(2).fork
            value2  <- handoff.take
            _       <- second.join
          } yield assertTrue(value1.contains(1), value2 == 2)
        }
      ),
      suite("shutdown")(
        test("interrupts a waiting offer") {
          for {
            handoff <- Handoff.make[Int]
            offer   <- handoff.offer(1).fork
            _       <- awaitSuspended(offer)
            _       <- handoff.shutdown
            exit    <- offer.await
          } yield assertTrue(exit.isInterrupted)
        },
        test("interrupts a waiting take") {
          for {
            handoff <- Handoff.make[Int]
            take    <- handoff.take.fork
            _       <- awaitSuspended(take)
            _       <- handoff.shutdown
            exit    <- take.await
          } yield assertTrue(exit.isInterrupted)
        },
        test("interrupts a later offer") {
          for {
            handoff <- Handoff.make[Int]
            _       <- handoff.shutdown
            exit    <- handoff.offer(1).exit
          } yield assertTrue(exit.isInterrupted)
        },
        test("interrupts a later take") {
          for {
            handoff <- Handoff.make[Int]
            _       <- handoff.shutdown
            exit    <- handoff.take.exit
          } yield assertTrue(exit.isInterrupted)
        },
        test("interrupts a later poll") {
          for {
            handoff <- Handoff.make[Int]
            _       <- handoff.shutdown
            exit    <- handoff.poll.exit
          } yield assertTrue(exit.isInterrupted)
        },
        test("does nothing the second time") {
          for {
            handoff <- Handoff.make[Int]
            _       <- handoff.shutdown
            exit    <- handoff.shutdown.exit
          } yield assertTrue(exit == Exit.unit)
        }
      )
    )
}
