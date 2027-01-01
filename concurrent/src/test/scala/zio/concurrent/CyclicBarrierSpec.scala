package zio.concurrent

import zio._
import zio.test.Assertion._
import zio.test.TestAspect._
import zio.test._

import java.util.concurrent.atomic.AtomicInteger

object CyclicBarrierSpec extends ZIOSpecDefault {
  private val parties = 100

  /** An action whose first run waits for `finish`. Later runs do nothing. */
  private final case class SlowFirstAction(
    runs: Ref[Int],
    running: Promise[Nothing, Unit],
    finish: Promise[Nothing, Unit],
    firstResult: UIO[Any]
  ) {
    val action: UIO[Any] =
      runs.updateAndGet(_ + 1).flatMap { n =>
        if (n == 1) running.succeed(()) *> finish.await *> firstResult
        else ZIO.unit
      }
  }

  private object SlowFirstAction {
    def make(firstResult: UIO[Any]): UIO[SlowFirstAction] =
      for {
        runs    <- Ref.make(0)
        running <- Promise.make[Nothing, Unit]
        finish  <- Promise.make[Nothing, Unit]
      } yield SlowFirstAction(runs, running, finish, firstResult)
  }

  /** Lets two parties arrive one after the other at a barrier for two. */
  private def fullCycle(barrier: CyclicBarrier): UIO[(Fiber[Unit, Int], Fiber[Unit, Int])] =
    for {
      first <- barrier.await.fork
      _     <- barrier.waiting.repeatUntil(_ == 1)
      last  <- barrier.await.fork
      _     <- barrier.waiting.repeatUntil(_ == 0)
    } yield (first, last)

  val spec =
    suite("CyclicBarrierSpec")(
      test("Construction") {
        for {
          barrier  <- CyclicBarrier.make(parties)
          isBroken <- barrier.isBroken
          waiting  <- barrier.waiting
        } yield assert(barrier.parties)(equalTo(parties)) &&
          assert(isBroken)(equalTo(false)) &&
          assert(waiting)(equalTo(0))
      } @@ exceptJS(nonFlaky(10000)),
      test("Releases the barrier") {
        for {
          barrier <- CyclicBarrier.make(2)
          f1      <- barrier.await.fork
          _       <- f1.status.repeatWhile(!_.isInstanceOf[Fiber.Status.Suspended])
          f2      <- barrier.await.fork
          ticket1 <- f1.join
          ticket2 <- f2.join
        } yield assert(ticket1)(equalTo(1)) &&
          assert(ticket2)(equalTo(0))
      } @@ exceptJS(nonFlaky(10000)),
      test("Releases the barrier and performs the action") {
        for {
          promise    <- Promise.make[Nothing, Unit]
          barrier    <- CyclicBarrier.make(2, promise.succeed(()))
          f1         <- barrier.await.fork
          _          <- f1.status.repeatWhile(!_.isInstanceOf[Fiber.Status.Suspended])
          f2         <- barrier.await.fork
          _          <- f1.join
          _          <- f2.join
          isComplete <- promise.isDone
        } yield assert(isComplete)(isTrue)
      } @@ exceptJS(nonFlaky(10000)),
      test("Releases the barrier and cycles") {
        for {
          barrier <- CyclicBarrier.make(2)
          f1      <- barrier.await.fork
          _       <- f1.status.repeatWhile(!_.isInstanceOf[Fiber.Status.Suspended])
          f2      <- barrier.await.fork
          ticket1 <- f1.join
          ticket2 <- f2.join
          f3      <- barrier.await.fork
          _       <- f3.status.repeatWhile(!_.isInstanceOf[Fiber.Status.Suspended])
          f4      <- barrier.await.fork
          ticket3 <- f3.join
          ticket4 <- f4.join
        } yield assert(ticket1)(equalTo(1)) &&
          assert(ticket2)(equalTo(0)) &&
          assert(ticket3)(equalTo(1)) &&
          assert(ticket4)(equalTo(0))
      } @@ exceptJS(nonFlaky(10000)),
      test("Breaks on reset") {
        for {
          barrier <- CyclicBarrier.make(parties)
          f1      <- barrier.await.fork
          f2      <- barrier.await.fork
          _       <- f1.status.repeatWhile(!_.isInstanceOf[Fiber.Status.Suspended])
          _       <- f2.status.repeatWhile(!_.isInstanceOf[Fiber.Status.Suspended])
          _       <- barrier.reset
          res1    <- f1.await
          res2    <- f2.await
        } yield assert(res1)(fails(isUnit)) && assert(res2)(fails(isUnit))
      } @@ exceptJS(nonFlaky(1000)),
      test("Breaks on party interruption") {
        for {
          latch     <- Promise.make[Nothing, Unit]
          barrier   <- CyclicBarrier.make(parties)
          f1        <- barrier.await.timeout(1.second).tap(_ => latch.succeedUnit).fork
          f2        <- barrier.await.fork
          _         <- f1.status.repeatWhile(!_.isInstanceOf[Fiber.Status.Suspended])
          _         <- f2.status.repeatWhile(!_.isInstanceOf[Fiber.Status.Suspended])
          isBroken1 <- barrier.isBroken
          _         <- TestClock.adjust(1.second)
          _         <- latch.await
          isBroken2 <- barrier.isBroken
          res1      <- f1.await
          res2      <- f2.await
        } yield assert(isBroken1)(isFalse) &&
          assert(isBroken2)(isTrue) &&
          assert(res1)(succeeds(isNone)) &&
          assert(res2)(fails(isUnit))
      } @@ exceptJS(nonFlaky),
      test("Breaks when the action dies") {
        for {
          barrier  <- CyclicBarrier.make(2, ZIO.dieMessage("boom"))
          first    <- barrier.await.fork
          _        <- barrier.waiting.repeatUntil(_ == 1)
          last     <- barrier.await.exit
          res      <- first.await
          isBroken <- barrier.isBroken
        } yield assert(last)(dies(hasMessage(equalTo("boom")))) &&
          assert(res)(fails(isUnit)) &&
          assert(isBroken)(isTrue)
      },
      suite("A party that arrives while the action runs")(
        test("waits for the next cycle") {
          for {
            running  <- Promise.make[Nothing, Unit]
            finish   <- Promise.make[Nothing, Unit]
            barrier  <- CyclicBarrier.make(2, running.succeed(()) *> finish.await)
            f1       <- barrier.await.fork
            _        <- barrier.waiting.repeatUntil(_ == 1)
            f2       <- barrier.await.fork
            _        <- running.await
            f3       <- barrier.await.fork
            _        <- barrier.waiting.repeatUntil(_ == 1)
            _        <- finish.succeed(())
            ticket1  <- f1.join
            ticket2  <- f2.join
            waiting1 <- barrier.waiting
            ticket4  <- barrier.await
            ticket3  <- f3.join
            waiting2 <- barrier.waiting
          } yield assertTrue(
            ticket1 == 1,
            ticket2 == 0,
            waiting1 == 1,
            ticket3 == 1,
            ticket4 == 0,
            waiting2 == 0
          )
        },
        test("breaks only the next cycle when it is interrupted") {
          for {
            running  <- Promise.make[Nothing, Unit]
            finish   <- Promise.make[Nothing, Unit]
            barrier  <- CyclicBarrier.make(2, running.succeed(()) *> finish.await)
            f1       <- barrier.await.fork
            _        <- barrier.waiting.repeatUntil(_ == 1)
            f2       <- barrier.await.fork
            _        <- running.await
            f3       <- barrier.await.fork
            _        <- barrier.waiting.repeatUntil(_ == 1)
            _        <- f3.interrupt
            _        <- finish.succeed(())
            res1     <- f1.await
            res2     <- f2.await
            isBroken <- barrier.isBroken
          } yield assert(res1)(succeeds(equalTo(1))) &&
            assert(res2)(succeeds(equalTo(0))) &&
            assert(isBroken)(isTrue)
        },
        test("fails when the action dies") {
          for {
            running  <- Promise.make[Nothing, Unit]
            finish   <- Promise.make[Nothing, Unit]
            barrier  <- CyclicBarrier.make(2, running.succeed(()) *> finish.await *> ZIO.dieMessage("boom"))
            f1       <- barrier.await.fork
            _        <- barrier.waiting.repeatUntil(_ == 1)
            f2       <- barrier.await.fork
            _        <- running.await
            f3       <- barrier.await.fork
            _        <- barrier.waiting.repeatUntil(_ == 1)
            _        <- finish.succeed(())
            res1     <- f1.await
            res2     <- f2.await
            res3     <- f3.await
            isBroken <- barrier.isBroken
          } yield assert(res1)(fails(isUnit)) &&
            assert(res2)(dies(hasMessage(equalTo("boom")))) &&
            assert(res3)(fails(isUnit)) &&
            assert(isBroken)(isTrue)
        }
      ) @@ exceptJS(nonFlaky) @@ timeout(30.seconds),
      suite("A cycle whose action runs still completes")(
        test("when the barrier is reset") {
          for {
            running  <- Promise.make[Nothing, Unit]
            finish   <- Promise.make[Nothing, Unit]
            barrier  <- CyclicBarrier.make(2, running.succeed(()) *> finish.await)
            f1       <- barrier.await.fork
            _        <- barrier.waiting.repeatUntil(_ == 1)
            f2       <- barrier.await.fork
            _        <- running.await
            _        <- barrier.reset
            _        <- finish.succeed(())
            ticket1  <- f1.join
            ticket2  <- f2.join
            isBroken <- barrier.isBroken
          } yield assertTrue(ticket1 == 1, ticket2 == 0, !isBroken)
        },
        test("when a waiting party is interrupted") {
          for {
            running  <- Promise.make[Nothing, Unit]
            finish   <- Promise.make[Nothing, Unit]
            barrier  <- CyclicBarrier.make(3, running.succeed(()) *> finish.await)
            f1       <- barrier.await.fork
            _        <- barrier.waiting.repeatUntil(_ == 1)
            f2       <- barrier.await.fork
            _        <- barrier.waiting.repeatUntil(_ == 2)
            f3       <- barrier.await.fork
            _        <- running.await
            _        <- f1.interrupt
            isBroken <- barrier.isBroken
            _        <- finish.succeed(())
            res2     <- f2.await
            res3     <- f3.await
          } yield assert(isBroken)(isFalse) &&
            assert(res2)(succeeds(equalTo(1))) &&
            assert(res3)(succeeds(equalTo(0)))
        }
      ) @@ exceptJS(nonFlaky) @@ timeout(30.seconds),
      test("Completes every full cycle when more fibers than parties arrive") {
        for {
          barrier <- CyclicBarrier.make(2)
          tickets <- ZIO.foreachPar(List.fill(4)(()))(_ => barrier.await)
          waiting <- barrier.waiting
        } yield assertTrue(tickets.sorted == List(0, 0, 1, 1), waiting == 0)
      } @@ exceptJS(nonFlaky(1000)) @@ timeout(30.seconds),
      suite("An action that does not succeed")(
        test("breaks the barrier when the last party is interrupted") {
          for {
            running  <- Promise.make[Nothing, Unit]
            barrier  <- CyclicBarrier.make(2, running.succeed(()) *> ZIO.never)
            f1       <- barrier.await.fork
            _        <- barrier.waiting.repeatUntil(_ == 1)
            f2       <- barrier.await.fork
            _        <- running.await
            res2     <- f2.interrupt
            res1     <- f1.await
            isBroken <- barrier.isBroken
          } yield assert(res1)(fails(isUnit)) &&
            assert(res2)(isInterrupted) &&
            assert(isBroken)(isTrue)
        },
        test("does not break a barrier that was reset in the meantime") {
          for {
            running  <- Promise.make[Nothing, Unit]
            finish   <- Promise.make[Nothing, Unit]
            barrier  <- CyclicBarrier.make(2, running.succeed(()) *> finish.await *> ZIO.dieMessage("boom"))
            f1       <- barrier.await.fork
            _        <- barrier.waiting.repeatUntil(_ == 1)
            f2       <- barrier.await.fork
            _        <- running.await
            _        <- barrier.reset
            _        <- finish.succeed(())
            res1     <- f1.await
            res2     <- f2.await
            isBroken <- barrier.isBroken
          } yield assert(res1)(fails(isUnit)) &&
            assert(res2)(dies(hasMessage(equalTo("boom")))) &&
            assert(isBroken)(isFalse)
        }
      ) @@ exceptJS(nonFlaky) @@ timeout(30.seconds),
      suite("A full cycle whose predecessor still runs its action")(
        test("waits for its turn") {
          for {
            slow     <- SlowFirstAction.make(ZIO.unit)
            barrier  <- CyclicBarrier.make(2, slow.action)
            first    <- fullCycle(barrier)
            _        <- slow.running.await
            second   <- fullCycle(barrier)
            _        <- ZIO.yieldNow.repeatN(10)
            runs1    <- slow.runs.get
            polled   <- second._1.poll
            _        <- slow.finish.succeed(())
            tickets1 <- first._1.join.zip(first._2.join)
            tickets2 <- second._1.join.zip(second._2.join)
            runs2    <- slow.runs.get
          } yield assertTrue(
            runs1 == 1,
            polled.isEmpty,
            tickets1 == ((1, 0)),
            tickets2 == ((1, 0)),
            runs2 == 2
          )
        },
        test("fails without running the action when the earlier action dies") {
          for {
            slow     <- SlowFirstAction.make(ZIO.dieMessage("boom"))
            barrier  <- CyclicBarrier.make(2, slow.action)
            first    <- fullCycle(barrier)
            _        <- slow.running.await
            second   <- fullCycle(barrier)
            _        <- slow.finish.succeed(())
            res1     <- first._1.await
            isBroken <- barrier.isBroken
            res2     <- first._2.await
            res3     <- second._1.await
            res4     <- second._2.await
            runs     <- slow.runs.get
          } yield assert(res1)(fails(isUnit)) &&
            assert(res2)(dies(hasMessage(equalTo("boom")))) &&
            assert(res3)(fails(isUnit)) &&
            assert(res4)(fails(isUnit)) &&
            assert(runs)(equalTo(1)) &&
            assert(isBroken)(isTrue)
        },
        test("does not fail when the earlier action dies but the barrier was reset in between") {
          for {
            slow     <- SlowFirstAction.make(ZIO.dieMessage("boom"))
            barrier  <- CyclicBarrier.make(2, slow.action)
            first    <- fullCycle(barrier)
            _        <- slow.running.await
            _        <- barrier.reset
            second   <- fullCycle(barrier)
            _        <- ZIO.yieldNow.repeatN(10)
            runs1    <- slow.runs.get
            _        <- slow.finish.succeed(())
            res1     <- first._1.await
            tickets2 <- second._1.join.zip(second._2.join)
            runs2    <- slow.runs.get
            isBroken <- barrier.isBroken
          } yield assert(res1)(fails(isUnit)) &&
            assertTrue(runs1 == 1, tickets2 == ((1, 0)), runs2 == 2, !isBroken)
        },
        test("breaks at once when its last party is interrupted, and later cycles still wait") {
          for {
            slow      <- SlowFirstAction.make(ZIO.unit)
            barrier   <- CyclicBarrier.make(2, slow.action)
            first     <- fullCycle(barrier)
            _         <- slow.running.await
            second    <- fullCycle(barrier)
            _         <- second._2.interrupt
            res3      <- second._1.await
            isBroken1 <- barrier.isBroken
            _         <- barrier.reset
            third     <- fullCycle(barrier)
            _         <- ZIO.yieldNow.repeatN(10)
            runs1     <- slow.runs.get
            _         <- slow.finish.succeed(())
            tickets1  <- first._1.join.zip(first._2.join)
            tickets3  <- third._1.join.zip(third._2.join)
            runs2     <- slow.runs.get
            isBroken2 <- barrier.isBroken
          } yield assert(res3)(fails(isUnit)) &&
            assertTrue(
              isBroken1,
              runs1 == 1,
              tickets1 == ((1, 0)),
              tickets3 == ((1, 0)),
              runs2 == 2,
              !isBroken2
            )
        },
        test("breaks at once when its last party is interrupted, although the next cycle is full") {
          for {
            slow     <- SlowFirstAction.make(ZIO.unit)
            barrier  <- CyclicBarrier.make(2, slow.action)
            first    <- fullCycle(barrier)
            _        <- slow.running.await
            second   <- fullCycle(barrier)
            third    <- fullCycle(barrier)
            _        <- second._2.interrupt
            res3     <- second._1.await
            isBroken <- barrier.isBroken
            late     <- barrier.await.fork
            _        <- ZIO.yieldNow.repeatN(10)
            waiting  <- barrier.waiting
            _        <- slow.finish.succeed(())
            tickets1 <- first._1.join.zip(first._2.join)
            res5     <- third._1.await
            res6     <- third._2.await
            res7     <- late.await
            runs     <- slow.runs.get
          } yield assert(res3)(fails(isUnit)) &&
            assertTrue(isBroken, waiting == 0, tickets1 == ((1, 0)), runs == 1) &&
            assert(res5)(fails(isUnit)) &&
            assert(res6)(fails(isUnit)) &&
            assert(res7)(fails(isUnit))
        },
        test("still waits when the cycle in between was reset and interrupted") {
          for {
            slow     <- SlowFirstAction.make(ZIO.unit)
            barrier  <- CyclicBarrier.make(2, slow.action)
            first    <- fullCycle(barrier)
            _        <- slow.running.await
            second   <- fullCycle(barrier)
            _        <- barrier.reset
            third    <- fullCycle(barrier)
            _        <- second._2.interrupt
            res3     <- second._1.await
            _        <- ZIO.yieldNow.repeatN(10)
            runs1    <- slow.runs.get
            _        <- slow.finish.succeed(())
            tickets1 <- first._1.join.zip(first._2.join)
            tickets3 <- third._1.join.zip(third._2.join)
            isBroken <- barrier.isBroken
          } yield assert(res3)(fails(isUnit)) &&
            assertTrue(runs1 == 1, tickets1 == ((1, 0)), tickets3 == ((1, 0)), !isBroken)
        }
      ) @@ exceptJS(nonFlaky) @@ timeout(30.seconds),
      test("Never runs two actions at the same time") {
        for {
          active     <- Ref.make(0)
          overlapped <- Ref.make(false)
          action = active.updateAndGet(_ + 1).flatMap(n => overlapped.set(true).when(n > 1)) *>
                     ZIO.yieldNow *> active.update(_ - 1)
          barrier <- CyclicBarrier.make(2, action)
          _       <- ZIO.foreachParDiscard(1 to 100)(_ => barrier.await)
          result  <- overlapped.get
        } yield assertTrue(!result)
      } @@ exceptJS(nonFlaky) @@ timeout(30.seconds),
      test("Stays unbroken when a reset races with the interruption of a waiting party") {
        for {
          barrier  <- CyclicBarrier.make(2)
          f        <- barrier.await.fork
          _        <- barrier.waiting.repeatUntil(_ == 1)
          _        <- barrier.reset.zipPar(f.interrupt)
          isBroken <- barrier.isBroken
        } yield assertTrue(!isBroken)
      } @@ exceptJS(nonFlaky(1000)) @@ timeout(30.seconds),
      suite("is stable under high contention")(
        test("when fibers == parties") {
          final class Counter {
            private val ref = new AtomicInteger(0)

            def inc(n: Int): Unit = {
              val newN = ref.updateAndGet(_ + n)
              if (newN < -1 || newN > 1) throw new IllegalStateException(s"invalid ref state: $newN")
            }

            def get: Int = ref.get
          }

          def make1(cb: CyclicBarrier, ref: Counter)(n: Int) =
            cb.await.as(ref.inc(n)).repeatN(1000)

          for {
            ref <- ZIO.succeed(new Counter)
            cb  <- CyclicBarrier.make(2)
            make = make1(cb, ref)(_)
            _   <- ZIO.collectAllParDiscard(List(make(1), make(-1)))
            v    = ref.get
          } yield assertTrue(v == 0)
        },
        test("when fibers > parties") {
          val nFibers  = 20
          val nParties = 4
          for {
            cb <- CyclicBarrier.make(4)
            // We can't guarantee that the last n - 1 fibers will be completed
            latch <- CountdownLatch.make(nFibers - nParties + 1)
            f     <- ZIO.foreachParDiscard(1 to nFibers)(_ => cb.await.repeatN(500) *> latch.countDown).fork
            _     <- latch.await
            _     <- f.interrupt
          } yield assertCompletes
        }
      ) @@ jvm(nonFlaky) @@ timeout(30.seconds)
    ) @@ timed

}
