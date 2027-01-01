package zio

import zio.test.Assertion._
import zio.test.TestAspect._
import zio.test._

import java.lang.ref.WeakReference

object SemaphoreSpec extends ZIOBaseSpec {
  override def spec = suite("SemaphoreSpec")(
    test("withPermit automatically releases the permit if the effect is interrupted") {
      for {
        promise   <- Promise.make[Nothing, Unit]
        semaphore <- Semaphore.make(1)
        effect     = semaphore.withPermit(promise.succeed(()) *> ZIO.never)
        fiber     <- effect.fork
        _         <- promise.await
        _         <- fiber.interrupt
        permits   <- semaphore.available
      } yield assert(permits)(equalTo(1L))
    },
    test("withPermit acquire is interruptible") {
      for {
        semaphore <- Semaphore.make(1L)
        _         <- hold(semaphore, 1L)
        effect     = semaphore.withPermit(ZIO.unit)
        fiber     <- effect.fork
        _         <- fiber.interrupt
      } yield assertCompletes
    },
    test("withPermitsScoped releases same number of permits") {
      for {
        semaphore <- Semaphore.make(2L)
        _         <- ZIO.scoped(semaphore.withPermitsScoped(2))
        permits   <- semaphore.available
      } yield assertTrue(permits == 2L)
    },
    test("tryWithPermits acquires and releases same number of permits") {
      for {
        sem     <- Semaphore.make(3L)
        ans     <- sem.tryWithPermits(2L)(ZIO.unit)
        permits <- sem.available
      } yield assertTrue(permits == 3L && ans.isDefined)
    },
    test("tryWithPermits if 0 permits requested") {
      for {
        sem     <- Semaphore.make(3L)
        ans     <- sem.tryWithPermits(0L)(ZIO.succeed("I got executed"))
        permits <- sem.available
      } yield assertTrue(permits == 3L && ans.contains("I got executed"))
    },
    test("tryWithPermits returns None if no permits available") {
      for {
        sem     <- Semaphore.make(3L)
        ans     <- sem.tryWithPermits(4L)(ZIO.succeed("Shouldn't get executed"))
        permits <- sem.available
      } yield assertTrue(permits == 3L && ans.isEmpty)
    },
    test("tryWithPermit acquires and releases same number of permits") {
      for {
        sem     <- Semaphore.make(3L)
        ans     <- sem.tryWithPermit(ZIO.unit)
        permits <- sem.available
      } yield assertTrue(permits == 3L && ans.isDefined)
    },
    test("tryWithPermits fails if requested permits in negative number") {
      for {
        sem <- Semaphore.make(3L)
        ans <- sem.tryWithPermits(-1L)(ZIO.unit).exit
      } yield assert(ans)(dies(isSubtype[IllegalArgumentException](anything)))
    },
    test("tryWithPermits restores permits after failure") {
      for {
        sem     <- Semaphore.make(3L)
        failure  = ZIO.fail("exception")
        result  <- sem.tryWithPermits(2L)(failure).exit
        permits <- sem.available
      } yield assertTrue(
        permits == 3L,
        result.isFailure,
        result == Exit.fail("exception")
      )
    },
    suite("fairness")(
      test("a waiter that needs more permits than are free keeps later requests out") {
        for {
          sem       <- Semaphore.make(3L)
          holder    <- hold(sem, 2L)
          first     <- sem.withPermits(2L)(ZIO.unit).fork
          _         <- suspended(first)
          second    <- sem.withPermit(ZIO.unit).fork
          _         <- suspended(second)
          available <- sem.available
          tried     <- sem.tryWithPermit(ZIO.unit)
          awaiting  <- sem.awaiting
          _         <- holder.release
          _         <- first.join *> second.join
          after     <- sem.available
        } yield assertTrue(available == 0L, tried.isEmpty, awaiting == 2L, after == 3L)
      }
    ),
    suite("interruption")(
      test("interrupting a waiter gives back the permits it was waiting for") {
        for {
          sem      <- Semaphore.make(3L)
          holder   <- hold(sem, 2L)
          waiter   <- sem.withPermits(2L)(ZIO.unit).fork
          _        <- suspended(waiter)
          exit     <- waiter.interrupt
          during   <- sem.available
          awaiting <- sem.awaiting
          _        <- holder.release
          after    <- sem.available
        } yield assertTrue(exit.isInterrupted, during == 1L, awaiting == 0L, after == 3L)
      },
      test("interrupting the first waiter lets the next one in") {
        for {
          sem    <- Semaphore.make(3L)
          holder <- hold(sem, 2L)
          first  <- sem.withPermits(2L)(ZIO.unit).fork
          _      <- suspended(first)
          second <- sem.withPermit(ZIO.unit).fork
          _      <- suspended(second)
          _      <- first.interrupt
          _      <- second.join
          _      <- holder.release
          after  <- sem.available
        } yield assertTrue(after == 3L)
      },
      test("a waiter interrupted as it gets its permits gives them back") {
        for {
          sem    <- Semaphore.make(1L)
          holder <- hold(sem, 1L)
          ran    <- Ref.make(false)
          // Interrupts the waiter when it resumes, which is when it has been given the permit.
          supervisor = new InterruptOnSecondResume
          waiter    <- sem.withPermit(ran.set(true)).fork.supervised(supervisor)
          _         <- suspended(waiter)
          _         <- holder.release
          exit      <- waiter.await
          ranZIO    <- ran.get
          after     <- sem.available
          awaiting  <- sem.awaiting
        } yield assertTrue(exit.isInterrupted, !ranZIO, after == 1L, awaiting == 0L)
      },
      test("a waiter gives its permits back once when its effect fails, dies or is interrupted") {
        for {
          sem         <- Semaphore.make(3L)
          holder      <- hold(sem, 2L)
          started     <- Promise.make[Nothing, Unit]
          failing     <- sem.withPermits(2L)(ZIO.fail("error")).fork
          _           <- suspended(failing)
          dying       <- sem.withPermits(2L)(ZIO.dieMessage("defect")).fork
          _           <- suspended(dying)
          interrupted <- sem.withPermits(2L)(started.succeed(()) *> ZIO.never).fork
          _           <- suspended(interrupted)
          _           <- holder.release
          failed      <- failing.await
          died        <- dying.await
          _           <- started.await
          during      <- sem.available
          exit        <- interrupted.interrupt
          after       <- sem.available
        } yield assertTrue(
          failed == Exit.fail("error"),
          died.causeOption.exists(_.isDie),
          during == 1L,
          exit.isInterrupted,
          after == 3L
        )
      },
      test("no permit is lost when waiters are interrupted at random") {
        for {
          sem     <- Semaphore.make(3L)
          fibers  <- ZIO.foreach(1 to 30)(i => sem.withPermits((i % 3 + 1).toLong)(ZIO.yieldNow).fork)
          _       <- ZIO.foreachParDiscard(fibers.zipWithIndex.filter(_._2 % 2 == 0))(_._1.interrupt)
          _       <- ZIO.foreachDiscard(fibers)(_.await)
          after   <- sem.available
          waiting <- sem.awaiting
        } yield assertTrue(after == 3L, waiting == 0L)
      }
    ),
    test("a fiber that starts to wait while the permit is released is woken") {
      for {
        sem   <- Semaphore.make(1L)
        _     <- ZIO.foreachParDiscard(1 to 3)(_ => sem.withPermit(ZIO.unit).repeatN(3000))
        after <- sem.available
      } yield assertTrue(after == 1L)
    } @@ timeout(10.seconds),
    test("no more permits are held at the same time than the semaphore has") {
      for {
        sem     <- Semaphore.make(3L)
        held    <- Ref.make(0L)
        maxHeld <- Ref.make(0L)
        _ <- ZIO.foreachParDiscard(1 to 40) { i =>
               val n = (i % 3 + 1).toLong
               sem.withPermits(n) {
                 held.updateAndGet(_ + n).flatMap(now => maxHeld.update(_ max now)) *>
                   ZIO.yieldNow *> held.update(_ - n)
               }
             }
        most  <- maxHeld.get
        after <- sem.available
      } yield assertTrue(most <= 3L, after == 3L)
    },
    suite("edge cases")(
      test("with a negative number of permits, available returns it and withPermit dies") {
        for {
          sem       <- Semaphore.make(-1L)
          available <- sem.available
          exit      <- sem.withPermit(ZIO.unit).exit
          after     <- sem.available
        } yield assert(exit)(dies(isSubtype[IllegalArgumentException](anything))) &&
          assertTrue(available == -1L, after == -1L)
      },
      test("withPermits dies when asked for more permits than the semaphore was made with") {
        for {
          sem   <- Semaphore.make(2L)
          exit  <- sem.withPermits(3L)(ZIO.unit).exit
          after <- sem.available
        } yield assert(exit)(
          dies(hasMessage(equalTo("`3` permits requested from a semaphore made with `2`.")))
        ) && assertTrue(after == 2L)
      },
      test("withPermitsScoped dies when asked for more permits than the semaphore was made with") {
        for {
          sem   <- Semaphore.make(2L)
          exit  <- ZIO.scoped(sem.withPermitsScoped(3L)).exit
          after <- sem.available
        } yield assert(exit)(
          dies(hasMessage(equalTo("`3` permits requested from a semaphore made with `2`.")))
        ) && assertTrue(after == 2L)
      },
      test("withPermit dies when the semaphore was made without any permit") {
        for {
          sem  <- Semaphore.make(0L)
          exit <- sem.withPermit(ZIO.unit).exit
        } yield assert(exit)(dies(hasMessage(equalTo("`1` permits requested from a semaphore made with `0`."))))
      },
      test("asking for more permits than the semaphore was made with doesn't block the other fibers") {
        for {
          sem        <- Semaphore.make(2L)
          impossible <- sem.withPermits(3L)(ZIO.unit).fork
          _          <- impossible.status.repeatUntil(status => status.isDone || status.isSuspended)
          result     <- sem.withPermit(ZIO.succeed(1))
        } yield assertTrue(result == 1)
      },
      test("tryWithPermits returns None when asked for more permits than the semaphore was made with") {
        for {
          sem    <- Semaphore.make(2L)
          result <- sem.tryWithPermits(3L)(ZIO.unit)
          after  <- sem.available
        } yield assertTrue(result.isEmpty, after == 2L)
      },
      test("Long.MaxValue permits can be held, waited for and released") {
        for {
          sem    <- Semaphore.make(Long.MaxValue)
          holder <- hold(sem, Long.MaxValue)
          waiter <- sem.withPermits(Long.MaxValue)(sem.available).fork
          _      <- suspended(waiter)
          _      <- holder.release
          inside <- waiter.join
          after  <- sem.available
        } yield assertTrue(inside == 0L, after == Long.MaxValue)
      },
      test("withPermits(0) runs without waiting when no permit is free") {
        for {
          sem    <- Semaphore.make(0L)
          result <- sem.withPermits(0L)(ZIO.succeed(1))
          scoped <- ZIO.scoped(sem.withPermitsScoped(0L).as(2))
        } yield assertTrue(result == 1, scoped == 2)
      },
      test("withPermits and withPermitsScoped die when asked for a negative number of permits") {
        for {
          sem    <- Semaphore.make(3L)
          plain  <- sem.withPermits(-1L)(ZIO.unit).exit
          scoped <- ZIO.scoped(sem.withPermitsScoped(-1L)).exit
          after  <- sem.available
        } yield assert(plain)(dies(hasMessage(equalTo("Unexpected negative `-1` permits requested.")))) &&
          assert(scoped)(dies(hasMessage(equalTo("Unexpected negative `-1` permits requested.")))) &&
          assertTrue(after == 3L)
      },
      test("withPermitsScoped waits, can be interrupted, and releases when the scope closes") {
        for {
          sem     <- Semaphore.make(1L)
          holder  <- hold(sem, 1L)
          waiter  <- ZIO.scoped(sem.withPermitsScoped(1L)).fork
          _       <- suspended(waiter)
          exit    <- waiter.interrupt
          _       <- holder.release
          inScope <- ZIO.scoped(sem.withPermitScoped *> sem.available)
          after   <- sem.available
        } yield assertTrue(exit.isInterrupted, inScope == 0L, after == 1L)
      },
      test("withPermitsScoped that waited for its permits releases them when the scope closes") {
        for {
          sem      <- Semaphore.make(1L)
          holder   <- hold(sem, 1L)
          acquired <- Promise.make[Nothing, Unit]
          close    <- Promise.make[Nothing, Unit]
          waiter   <- ZIO.scoped(sem.withPermitsScoped(1L) *> acquired.succeed(()) *> close.await).fork
          _        <- suspended(waiter)
          _        <- holder.release
          _        <- acquired.await
          inScope  <- sem.available
          _        <- close.succeed(()) *> waiter.join
          after    <- sem.available
        } yield assertTrue(inScope == 0L, after == 1L)
      },
      test("a fiber that stops waiting in withPermitsScoped lets the next ones in while its scope is open") {
        for {
          sem         <- Semaphore.make(1L)
          holder      <- hold(sem, 1L)
          scope       <- Scope.make
          stopped     <- scope.extend[Any](sem.withPermitScoped).fork
          _           <- suspended(stopped)
          behind      <- sem.withPermit(ZIO.unit).fork
          _           <- suspended(behind)
          _           <- stopped.interrupt
          waiting     <- sem.awaiting
          _           <- holder.release *> behind.join
          beforeClose <- sem.available
          _           <- scope.close(Exit.unit)
          afterClose  <- sem.available
        } yield assertTrue(waiting == 1L, beforeClose == 1L, afterClose == 1L)
      } @@ timeout(10.seconds),
      test("a fiber interrupted in withPermitsScoped as it gets its permits gives them back once") {
        for {
          sem     <- Semaphore.make(1L)
          holder  <- hold(sem, 1L)
          scope   <- Scope.make
          waiter  <- scope.extend[Any](sem.withPermitScoped).fork
          _       <- suspended(waiter)
          _       <- holder.release <&> waiter.interrupt
          _       <- scope.close(Exit.unit)
          after   <- sem.available
          waiting <- sem.awaiting
        } yield assertTrue(after == 1L, waiting == 0L)
      } @@ exceptJS(nonFlaky(2000)) @@ timeout(30.seconds),
      test("a fiber that times out in withPermitsScoped stops waiting while its scope is open") {
        ZIO.scoped {
          for {
            sem     <- Semaphore.make(1L)
            _       <- hold(sem, 1L)
            result  <- Live.live(sem.withPermitScoped.timeout(1.milli))
            waiting <- sem.awaiting
          } yield assertTrue(result.isEmpty, waiting == 0L)
        }
      } @@ timeout(10.seconds),
      test("closing the scope of a fiber that waits in withPermitsScoped interrupts it, and only it") {
        for {
          sem       <- Semaphore.make(3L)
          holder    <- hold(sem, 2L)
          scope     <- Scope.make
          waiter    <- scope.extend[Any](sem.withPermitsScoped(2L)).fork
          _         <- suspended(waiter)
          behind    <- sem.withPermits(3L)(ZIO.succeed("ran")).fork
          _         <- suspended(behind)
          _         <- scope.close(Exit.unit)
          exit      <- waiter.await
          waiting   <- sem.awaiting
          _         <- holder.release
          behindRan <- behind.join
          after     <- sem.available
        } yield assertTrue(exit.isInterrupted, waiting == 1L, behindRan == "ran", after == 3L)
      } @@ timeout(10.seconds),
      test("closing the scope of withPermitsScoped as its fiber starts to wait never leaves it waiting") {
        for {
          sem    <- Semaphore.make(1L)
          holder <- hold(sem, 1L)
          scope  <- Scope.make
          waiter <- scope.extend[Any](sem.withPermitsScoped(1L)).fork
          _      <- scope.close(Exit.unit)
          exit   <- waiter.await
          _      <- holder.release
          after  <- sem.available
        } yield assertTrue(exit.isInterrupted, after == 1L)
      } @@ timeout(10.seconds),
      test("closing the scope of a waiting fiber while a release wakes it and others loses no permit or fiber") {
        for {
          sem     <- Semaphore.make(3L)
          holder  <- hold(sem, 3L)
          scope   <- Scope.make
          waiter  <- scope.extend[Any](sem.withPermitScoped).fork
          _       <- suspended(waiter)
          behind  <- ZIO.foreach(1 to 2)(_ => sem.withPermit(ZIO.unit).fork.tap(suspended))
          closing <- scope.close(Exit.unit).fork
          _       <- holder.release
          _       <- closing.join *> waiter.await *> ZIO.foreachDiscard(behind)(_.join)
          after   <- sem.available
        } yield assertTrue(after == 3L)
      } @@ exceptJS(nonFlaky(2000)) @@ timeout(30.seconds),
      test("closing the scope of a waiting fiber while a release wakes 20 others before it loses no permit or fiber") {
        for {
          sem     <- Semaphore.make(21L)
          holder  <- hold(sem, 21L)
          before  <- ZIO.foreach(1 to 20)(_ => sem.withPermit(ZIO.unit).fork.tap(suspended))
          scope   <- Scope.make
          waiter  <- scope.extend[Any](sem.withPermitScoped).fork
          _       <- suspended(waiter)
          closing <- scope.close(Exit.unit).fork
          _       <- holder.release
          _       <- closing.join *> waiter.await *> ZIO.foreachDiscard(before)(_.join)
          after   <- sem.available
        } yield assertTrue(after == 21L)
      } @@ timeout(30.seconds),
      test("interrupting the second waiting fiber gives no permit to the first one") {
        for {
          sem       <- Semaphore.make(1L)
          holder    <- hold(sem, 1L)
          first     <- sem.withPermit(ZIO.unit).fork
          _         <- suspended(first)
          second    <- sem.withPermit(ZIO.unit).fork
          _         <- suspended(second)
          _         <- second.interrupt
          waiting   <- sem.awaiting
          available <- sem.available
          _         <- holder.release *> first.join
          after     <- sem.available
        } yield assertTrue(waiting == 1L, available == 0L, after == 1L)
      } @@ timeout(10.seconds)
    ),
    test("awaiting returns the count of waiting fibers") {
      for {
        semaphore    <- Semaphore.make(1)
        promise      <- Promise.make[Nothing, Unit]
        _            <- ZIO.foreachDiscard(1 to 11)(_ => semaphore.withPermit(promise.await).fork)
        waitingStart <- semaphore.awaiting.repeatUntil(_ == 10)
        _            <- promise.succeed(())
        waitingEnd   <- semaphore.awaiting.repeatUntil(_ == 0)
      } yield assertTrue(waitingStart == 10, waitingEnd == 0)
    } @@ timeout(10.seconds)
  ) @@ exceptJS(nonFlaky) + memorySuite

  // Not in the suite above, which runs each test 100 times: this one calls the garbage collector.
  def memorySuite = suite("SemaphoreSpec memory")(
    test("a fiber that stopped waiting in withPermitScoped can be collected while its scope is open") {
      for {
        sem   <- Semaphore.make(1L)
        _     <- hold(sem, 1L)
        scope <- Scope.make
        weakRef <- scope.extend[Any](sem.withPermitScoped).fork.flatMap { waiter =>
                     suspended(waiter) *> waiter.interrupt.as(new WeakReference(waiter))
                   }
        _ <-
          (ZIO.succeed(java.lang.System.gc()) *> Live.live(ZIO.sleep(100.millis))).repeatUntil(_ => weakRef.get == null)
        _ <- scope.close(Exit.unit)
      } yield assertCompletes
    } @@ timeout(10.seconds) @@ jvmOnly
  )

  final case class Holder(release: UIO[Unit])

  // Holds `n` permits of `sem` on another fiber until `release` runs.
  def hold(sem: Semaphore, n: Long): UIO[Holder] =
    for {
      held    <- Promise.make[Nothing, Unit]
      release <- Promise.make[Nothing, Unit]
      fiber   <- sem.withPermits(n)(held.succeed(()) *> release.await).fork
      _       <- held.await
    } yield Holder(release.succeed(()) *> fiber.join)

  // Waits until `fiber` is suspended, waiting for permits.
  def suspended(fiber: Fiber.Runtime[Any, Any]): UIO[Unit] =
    fiber.status.repeatUntil(_.isSuspended).unit

  // Sends an interrupt signal to a fiber when it resumes for the second time: the first is when it starts, the
  // second when it is woken up after waiting.
  final class InterruptOnSecondResume extends Supervisor[Unit] {
    private val resumes = new java.util.concurrent.ConcurrentHashMap[FiberId, java.lang.Integer]()

    def value(implicit trace: Trace): UIO[Unit] = ZIO.unit

    def onStart[R, E, A](
      environment: ZEnvironment[R],
      effect: ZIO[R, E, A],
      parent: Option[Fiber.Runtime[Any, Any]],
      fiber: Fiber.Runtime[E, A]
    )(implicit unsafe: Unsafe): Unit = ()

    def onEnd[R, E, A](value: Exit[E, A], fiber: Fiber.Runtime[E, A])(implicit unsafe: Unsafe): Unit = ()

    override def onResume[E, A](fiber: Fiber.Runtime[E, A])(implicit unsafe: Unsafe): Unit = {
      val count = resumes.merge(fiber.id, 1, (a: java.lang.Integer, b: java.lang.Integer) => a + b)
      if (count == 2)
        fiber.asInstanceOf[zio.internal.FiberRuntime[E, A]].tellInterrupt(Cause.interrupt(FiberId.None))
    }
  }
}
