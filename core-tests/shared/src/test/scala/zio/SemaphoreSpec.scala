package zio

import zio.test.Assertion._
import zio.test.TestAspect._
import zio.test._

import java.lang.ref.WeakReference

object SemaphoreSpec extends ZIOBaseSpec {
  override def spec = suite("SemaphoreSpec")(
    suite("fair")((common(Semaphore.make(_)) ++ fairOnly): _*),
    suite("unfair")((common(Semaphore.makeUnfair(_)) ++ unfairOnly): _*)
  ) @@ exceptJS(nonFlaky) + memorySuite

  /** Tests that hold for both the fair and the unfair semaphore. */
  private def common(make: Long => UIO[Semaphore]): List[Spec[Any, Any]] = List(
    test("withPermit automatically releases the permit if the effect is interrupted") {
      for {
        promise   <- Promise.make[Nothing, Unit]
        semaphore <- make(1)
        effect     = semaphore.withPermit(promise.succeed(()) *> ZIO.never)
        fiber     <- effect.fork
        _         <- promise.await
        _         <- fiber.interrupt
        permits   <- semaphore.available
      } yield assert(permits)(equalTo(1L))
    },
    test("withPermit acquire is interruptible") {
      for {
        semaphore <- make(0L)
        effect     = semaphore.withPermit(ZIO.unit)
        fiber     <- effect.fork
        _         <- fiber.interrupt
      } yield assertCompletes
    },
    test("withPermitsScoped releases same number of permits") {
      for {
        semaphore <- make(2L)
        _         <- ZIO.scoped(semaphore.withPermitsScoped(2))
        permits   <- semaphore.available
      } yield assertTrue(permits == 2L)
    },
    test("tryWithPermits acquires and releases same number of permits") {
      for {
        sem     <- make(3L)
        ans     <- sem.tryWithPermits(2L)(ZIO.unit)
        permits <- sem.available
      } yield assertTrue(permits == 3L && ans.isDefined)
    },
    test("tryWithPermits if 0 permits requested") {
      for {
        sem     <- make(3L)
        ans     <- sem.tryWithPermits(0L)(ZIO.succeed("I got executed"))
        permits <- sem.available
      } yield assertTrue(permits == 3L && ans.contains("I got executed"))
    },
    test("tryWithPermits returns None if no permits available") {
      for {
        sem     <- make(3L)
        ans     <- sem.tryWithPermits(4L)(ZIO.succeed("Shouldn't get executed"))
        permits <- sem.available
      } yield assertTrue(permits == 3L && ans.isEmpty)
    },
    test("tryWithPermit acquires and releases same number of permits") {
      for {
        sem     <- make(3L)
        ans     <- sem.tryWithPermit(ZIO.unit)
        permits <- sem.available
      } yield assertTrue(permits == 3L && ans.isDefined)
    },
    test("tryWithPermits fails if requested permits in negative number") {
      for {
        sem <- make(3L)
        ans <- sem.tryWithPermits(-1L)(ZIO.unit).exit
      } yield assert(ans)(dies(isSubtype[IllegalArgumentException](anything)))
    },
    test("tryWithPermits restores permits after failure") {
      for {
        sem     <- make(3L)
        failure  = ZIO.fail("exception")
        result  <- sem.tryWithPermits(2L)(failure).exit
        permits <- sem.available
      } yield assertTrue(
        permits == 3L,
        result.isFailure,
        result == Exit.fail("exception")
      )
    },
    suite("interruption")(
      test("interrupting a waiter gives back the permits it was waiting for") {
        for {
          sem      <- make(3L)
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
      test("a waiter interrupted as it gets its permits gives them back") {
        for {
          sem    <- make(1L)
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
          sem         <- make(3L)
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
          sem     <- make(3L)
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
        sem   <- make(1L)
        _     <- ZIO.foreachParDiscard(1 to 3)(_ => sem.withPermit(ZIO.unit).repeatN(3000))
        after <- sem.available
      } yield assertTrue(after == 1L)
    } @@ timeout(10.seconds),
    test("no more permits are held at the same time than the semaphore has") {
      for {
        sem     <- make(3L)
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
      test("with a negative number of permits, available returns it and withPermit waits") {
        for {
          sem       <- make(-1L)
          available <- sem.available
          tried     <- sem.tryWithPermit(ZIO.unit)
          waiter    <- sem.withPermit(ZIO.unit).fork
          _         <- suspended(waiter)
          exit      <- waiter.interrupt
          after     <- sem.available
          awaiting  <- sem.awaiting
        } yield assertTrue(available == -1L, tried.isEmpty, exit.isInterrupted, after == -1L, awaiting == 0L)
      },
      test("Long.MaxValue permits can be held, waited for and released") {
        for {
          sem    <- make(Long.MaxValue)
          holder <- hold(sem, Long.MaxValue)
          waiter <- sem.withPermits(Long.MaxValue)(sem.available).fork
          _      <- suspended(waiter)
          behind <- sem.withPermit(ZIO.unit).fork
          _      <- suspended(behind)
          _      <- holder.release
          inside <- waiter.join
          _      <- behind.join
          after  <- sem.available
        } yield assertTrue(inside == 0L, after == Long.MaxValue)
      },
      test("withPermits(0) runs without waiting when no permit is free") {
        for {
          sem    <- make(0L)
          result <- sem.withPermits(0L)(ZIO.succeed(1))
          scoped <- ZIO.scoped(sem.withPermitsScoped(0L).as(2))
        } yield assertTrue(result == 1, scoped == 2)
      },
      test("withPermits and withPermitsScoped die when asked for a negative number of permits") {
        for {
          sem    <- make(3L)
          plain  <- sem.withPermits(-1L)(ZIO.unit).exit
          scoped <- ZIO.scoped(sem.withPermitsScoped(-1L)).exit
          after  <- sem.available
        } yield assert(plain)(dies(isSubtype[IllegalArgumentException](anything))) &&
          assert(scoped)(dies(isSubtype[IllegalArgumentException](anything))) &&
          assertTrue(after == 3L)
      },
      test("withPermitsScoped waits, can be interrupted, and releases when the scope closes") {
        for {
          sem     <- make(1L)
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
          sem      <- make(1L)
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
          sem         <- make(1L)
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
          sem     <- make(1L)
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
            sem     <- make(0L)
            result  <- Live.live(sem.withPermitScoped.timeout(1.milli))
            waiting <- sem.awaiting
          } yield assertTrue(result.isEmpty, waiting == 0L)
        }
      } @@ timeout(10.seconds),
      test("closing the scope of a fiber that waits in withPermitsScoped interrupts it, and only it") {
        for {
          sem       <- make(3L)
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
          sem    <- make(1L)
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
          sem     <- make(3L)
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
          sem     <- make(21L)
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
          sem       <- make(1L)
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
        semaphore    <- make(1)
        promise      <- Promise.make[Nothing, Unit]
        _            <- ZIO.foreachDiscard(1 to 11)(_ => semaphore.withPermit(promise.await).fork)
        waitingStart <- semaphore.awaiting.repeatUntil(_ == 10)
        _            <- promise.succeed(())
        waitingEnd   <- semaphore.awaiting.repeatUntil(_ == 0)
      } yield assertTrue(waitingStart == 10, waitingEnd == 0)
    } @@ timeout(10.seconds),
    test("withPermit provides mutual exclusion under contention") {
      val active    = new java.util.concurrent.atomic.AtomicInteger(0)
      val violation = new java.util.concurrent.atomic.AtomicInteger(0)
      val body = ZIO.succeed {
        if (active.incrementAndGet() > 1) violation.incrementAndGet()
        active.decrementAndGet()
      }
      for {
        sem   <- make(1L)
        _     <- ZIO.foreachParDiscard(1 to 10)(_ => sem.withPermit(body).repeatN(999))
        after <- sem.available
      } yield assertTrue(violation.get == 0, after == 1L)
    } @@ timeout(30.seconds),
    test("interrupting the head waiter lets later waiters proceed") {
      for {
        sem    <- make(2L)
        gate   <- Promise.make[Nothing, Unit]
        holder <- sem.withPermits(2L)(gate.await).fork
        _      <- sem.available.repeatUntil(_ == 0L)
        big    <- sem.withPermits(2L)(ZIO.unit).fork
        _      <- sem.awaiting.repeatUntil(_ == 1L)
        small  <- sem.withPermit(ZIO.unit).fork
        _      <- sem.awaiting.repeatUntil(_ == 2L)
        _      <- big.interrupt
        _      <- gate.succeed(())
        _      <- holder.join
        _      <- small.join
        after  <- sem.available
      } yield assertTrue(after == 2L)
    } @@ timeout(10.seconds),
    test("interrupting waiters in the middle and at the back of the queue keeps the rest queued") {
      for {
        sem    <- make(1L)
        gate   <- Promise.make[Nothing, Unit]
        ran    <- Ref.make(Set.empty[Int])
        holder <- sem.withPermit(gate.await).fork
        _      <- sem.available.repeatUntil(_ == 0L)
        fibers <- ZIO.foreach(1 to 5) { i =>
                    sem.withPermit(ran.update(_ + i)).fork <* sem.awaiting.repeatUntil(_ == i.toLong)
                  }
        _        <- fibers(1).interrupt *> fibers(3).interrupt *> fibers(4).interrupt
        awaiting <- sem.awaiting
        _        <- gate.succeed(())
        _        <- holder.join
        _        <- fibers(0).join *> fibers(2).join
        result   <- ran.get
        after    <- sem.available
      } yield assertTrue(awaiting == 2L, result == Set(1, 3), after == 1L)
    } @@ timeout(10.seconds),
    // In the next two tests each waiter's body needs the other waiter to be
    // running, so they finish only if the released permits wake both.
    test("a multi-permit release wakes every waiter it can satisfy") {
      for {
        sem    <- make(2L)
        gate   <- Promise.make[Nothing, Unit]
        ranA   <- Promise.make[Nothing, Unit]
        ranB   <- Promise.make[Nothing, Unit]
        holder <- sem.withPermits(2L)(gate.await).fork
        _      <- sem.available.repeatUntil(_ == 0L)
        a      <- sem.withPermit(ranA.succeed(()) *> ranB.await).fork
        _      <- sem.awaiting.repeatUntil(_ == 1L)
        b      <- sem.withPermit(ranB.succeed(()) *> ranA.await).fork
        _      <- sem.awaiting.repeatUntil(_ == 2L)
        _      <- gate.succeed(())
        _      <- holder.join *> a.join *> b.join
        after  <- sem.available
      } yield assertTrue(after == 2L)
    } @@ timeout(10.seconds),
    test("simultaneous releases wake every waiter they can satisfy") {
      for {
        sem     <- make(2L)
        gate    <- Promise.make[Nothing, Unit]
        ranA    <- Promise.make[Nothing, Unit]
        ranB    <- Promise.make[Nothing, Unit]
        holders <- ZIO.foreach(1 to 2)(_ => sem.withPermit(gate.await).fork)
        _       <- sem.available.repeatUntil(_ == 0L)
        a       <- sem.withPermit(ranA.succeed(()) *> ranB.await).fork
        _       <- sem.awaiting.repeatUntil(_ == 1L)
        b       <- sem.withPermit(ranB.succeed(()) *> ranA.await).fork
        _       <- sem.awaiting.repeatUntil(_ == 2L)
        _       <- gate.succeed(())
        _       <- ZIO.foreachDiscard(holders)(_.join) *> a.join *> b.join
        after   <- sem.available
      } yield assertTrue(after == 2L)
    } @@ timeout(10.seconds),
    test("closing a scoped waiter's scope interrupts it in the name of the fiber that closed it") {
      for {
        sem    <- make(0L)
        scope  <- Scope.make
        waiter <- scope.extend[Any](sem.withPermitScoped).fork
        // Before the fiber has suspended, its finalizer may not be in the scope yet.
        _      <- waiter.status.repeatUntil(_.isSuspended)
        closer <- scope.close(Exit.unit).fork
        exit   <- waiter.await
      } yield assertTrue(exit.causeOption.exists(_.interruptors == Set[FiberId](closer.id)))
    } @@ timeout(10.seconds),
    test("a scoped waiter whose scope closes as it is woken can only be interrupted by the fiber that closed it") {
      def round: UIO[Boolean] =
        for {
          sem    <- make(1L)
          gate   <- Promise.make[Nothing, Unit]
          scope  <- Scope.make
          holder <- sem.withPermit(gate.await).fork
          _      <- sem.available.repeatUntil(_ == 0L)
          waiter <- scope.extend[Any](sem.withPermitScoped).fork
          _      <- waiter.status.repeatUntil(_.isSuspended)
          closer <- (gate.await *> scope.close(Exit.unit)).fork
          _      <- gate.succeed(())
          exit   <- waiter.await
          _      <- holder.join *> closer.join
        } yield exit.causeOption.forall(_.interruptors == Set[FiberId](closer.id))
      ZIO.foreach(1 to 20)(_ => round).map(results => assertTrue(!results.contains(false)))
    } @@ timeout(30.seconds),
    test("one withPermits value can be run by many fibers at once and many times") {
      val active    = new java.util.concurrent.atomic.AtomicInteger(0)
      val violation = new java.util.concurrent.atomic.AtomicInteger(0)
      val runs      = new java.util.concurrent.atomic.AtomicInteger(0)
      val body = ZIO.suspendSucceed {
        if (active.addAndGet(2) > 4) violation.incrementAndGet()
        active.addAndGet(-2)
        // Every third run fails, to go through both ways to release.
        if (runs.incrementAndGet() % 3 == 0) ZIO.fail("failed") else ZIO.unit
      }
      for {
        sem   <- make(5L)
        shared = sem.withPermits(2L)(body).ignore
        _     <- ZIO.foreachParDiscard(1 to 8)(_ => shared.repeatN(249))
        after <- sem.available
      } yield assertTrue(violation.get == 0, runs.get == 2000, after == 5L)
    } @@ timeout(30.seconds),
    // The next tests pin what the run loop does with the null that the
    // continuations of `withPermits` return: it passes on what it had.
    test("withPermits passes on the value of its effect, whatever kind of effect that is") {
      val value = new Object
      val bodies = List[UIO[AnyRef]](
        Exit.succeed(value),
        ZIO.succeed(value),
        ZIO.unit.flatMap(_ => ZIO.succeed(value)),
        ZIO.unit.flatMap(_ => Exit.succeed(value)),
        ZIO.succeed(1).map(_ => value),
        ZIO.fail("failed").catchAll(_ => ZIO.succeed(value)),
        ZIO.yieldNow.as(value),
        ZIO.async[Any, Nothing, AnyRef](_(Exit.succeed(value))),
        ZIO.uninterruptible(ZIO.succeed(value))
      )
      def check(use: UIO[AnyRef]): UIO[Boolean] =
        for {
          alone    <- use
          mapped   <- use.map(a => (a, 1))
          followed <- use.flatMap(a => ZIO.succeed((a, 2)))
          folded   <- use.foldCauseZIO(_ => ZIO.none, a => ZIO.some(a))
          masked   <- use.uninterruptible
          forked   <- use.fork.flatMap(_.join)
          looped   <- ZIO.foreach(List(1, 2))(_ => use)
        } yield (alone eq value) && (mapped._1 eq value) && (followed._1 eq value) && folded.exists(_ eq value) &&
          (masked eq value) && (forked eq value) && looped.forall(_ eq value)
      for {
        sem    <- make(3L)
        once   <- ZIO.foreach(bodies)(body => check(sem.withPermits(2L)(body)))
        nested <- ZIO.foreach(bodies)(body => check(sem.withPermit(sem.withPermit(body))))
        nulls  <- sem.withPermit(ZIO.succeed[AnyRef](null)).map(_ eq null)
        after  <- sem.available
      } yield assertTrue(!once.contains(false), !nested.contains(false), nulls, after == 3L)
    } @@ timeout(30.seconds),
    test("withPermits passes on the cause of its effect") {
      val defect = new RuntimeException("defect")
      val both   = Cause.Both(Cause.fail("left"), Cause.die(defect))
      for {
        sem         <- make(2L)
        failed      <- sem.withPermit(ZIO.fail("failed")).exit
        died        <- sem.withPermit(ZIO.die(defect)).exit
        thrown      <- sem.withPermit(ZIO.succeed[Int](throw defect)).exit
        mixed       <- sem.withPermit(ZIO.failCause(both)).exit
        nested      <- sem.withPermit(sem.withPermit(ZIO.fail("failed"))).exit
        masked      <- sem.withPermit(ZIO.fail("failed")).uninterruptible.exit
        caught      <- sem.withPermit(ZIO.fail("failed")).catchAll(e => ZIO.succeed(e))
        interrupted <- sem.withPermit(ZIO.interrupt).exit
        after       <- sem.available
      } yield assertTrue(
        failed.causeOption.exists(_.failures == List("failed")),
        died.causeOption.exists(_.defects == List(defect)),
        thrown.causeOption.exists(_.defects == List(defect)),
        mixed.causeOption.exists(c => c.failures == List("left") && c.defects == List(defect)),
        nested.causeOption.exists(_.failures == List("failed")),
        masked.causeOption.exists(_.failures == List("failed")),
        caught == "failed",
        interrupted.causeOption.exists(_.isInterruptedOnly),
        after == 2L
      )
    } @@ timeout(30.seconds),
    test("withPermits passes on the value or the cause after it had to wait") {
      def afterWaiting[E, A](sem: Semaphore, use: IO[E, A]): UIO[Exit[E, A]] =
        for {
          gate   <- Promise.make[Nothing, Unit]
          holder <- sem.withPermit(gate.await).fork
          _      <- sem.available.repeatUntil(_ == 0L)
          fiber  <- use.fork
          _      <- sem.awaiting.repeatUntil(_ == 1L)
          _      <- gate.succeed(())
          exit   <- fiber.await
          _      <- holder.join
        } yield exit
      for {
        sem       <- make(1L)
        succeeded <- afterWaiting(sem, sem.withPermit(ZIO.succeed(42)).map(_ + 1))
        failed    <- afterWaiting(sem, sem.withPermit(ZIO.fail("failed")))
        after     <- sem.available
      } yield assertTrue(
        succeeded == Exit.succeed(43),
        failed.causeOption.exists(_.failures == List("failed")),
        after == 1L
      )
    } @@ timeout(30.seconds),
    stressTest(make, 1L, 8),
    stressTest(make, 3L, 8),
    stressTest(make, 1L, 32),
    test("tryWithPermit succeeds whenever a permit is free and nobody is queued") {
      // One permit is always spare: two permits, and only `contender` ever
      // holds one once the holders have finished.
      def round(sem: Semaphore): UIO[Boolean] =
        for {
          gate      <- Promise.make[Nothing, Unit]
          holders   <- ZIO.foreach(1 to 2)(_ => sem.withPermit(gate.await).fork)
          _         <- sem.available.repeatUntil(_ == 0L)
          contender <- sem.withPermit(ZIO.unit).fork
          _         <- gate.succeed(())
          _         <- ZIO.foreachDiscard(holders)(_.join)
          tried     <- sem.tryWithPermit(ZIO.unit)
          _         <- contender.join
        } yield tried.isDefined
      for {
        sem     <- make(2L)
        results <- ZIO.foreach(1 to 200)(_ => round(sem))
      } yield assertTrue(!results.contains(false))
    } @@ timeout(60.seconds)
  )

  /** Behaviour that only the fair semaphore has. */
  private def fairOnly: List[Spec[Any, Any]] = List(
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
      },
      test("a request for more permits than the semaphore has keeps later requests out") {
        for {
          sem    <- Semaphore.make(2L)
          first  <- sem.withPermits(3L)(ZIO.unit).fork
          _      <- suspended(first)
          second <- sem.withPermit(ZIO.unit).fork
          _      <- suspended(second)
          _      <- first.interrupt
          _      <- second.join
          after  <- sem.available
        } yield assertTrue(after == 2L)
      }
    ),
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
    test("closing a scope interrupts a waiter that was granted its permit but has not been resumed yet") {
      // One release grants two waiters. Resuming the first one hands its fiber
      // to `executor`, which closes the scope of the second one at that moment.
      for {
        runtime  <- ZIO.runtime[Any]
        delegate <- ZIO.executor
        onSubmit <- ZIO.succeed(new java.util.concurrent.atomic.AtomicReference[() => Unit](null))
        executor = new Executor {
                     override def metrics(implicit unsafe: Unsafe): Option[_root_.zio.internal.ExecutionMetrics] = None
                     override def submit(runnable: Runnable)(implicit unsafe: Unsafe): Boolean = {
                       val action = onSubmit.getAndSet(null)
                       if (action ne null) action()
                       delegate.submit(runnable)
                     }
                   }
        sem    <- Semaphore.make(2L)
        gate   <- Promise.make[Nothing, Unit]
        scope  <- Scope.make
        holder <- sem.withPermits(2L)(gate.await).fork
        _      <- sem.available.repeatUntil(_ == 0L)
        first  <- sem.withPermit(ZIO.unit).onExecutor(executor).fork
        _      <- sem.awaiting.repeatUntil(_ == 1L) *> first.status.repeatUntil(_.isSuspended)
        second <- scope.extend[Any](sem.withPermitScoped).fork
        _      <- sem.awaiting.repeatUntil(_ == 2L) *> second.status.repeatUntil(_.isSuspended)
        closer <- Promise.make[Nothing, FiberId]
        close   = scope.close(Exit.unit) *> ZIO.fiberIdWith(closer.succeed(_))
        _ <- ZIO.succeed(onSubmit.set { () =>
               Unsafe.unsafe(implicit unsafe => runtime.unsafe.run(close).getOrThrowFiberFailure()); ()
             })
        _    <- gate.succeed(())
        _    <- holder.join *> first.join
        exit <- second.await
        id   <- closer.await
        left <- sem.awaiting
        free <- sem.available.repeatUntil(_ == 2L)
      } yield assertTrue(exit.causeOption.exists(_.interruptors == Set[FiberId](id)), left == 0L, free == 2L)
    } @@ timeout(10.seconds),
    test("waiting fibers are granted permits in FIFO order") {
      for {
        sem    <- Semaphore.make(1L)
        gate   <- Promise.make[Nothing, Unit]
        order  <- Ref.make(List.empty[Int])
        holder <- sem.withPermit(gate.await).fork
        _      <- sem.available.repeatUntil(_ == 0L)
        fibers <- ZIO.foreach(1 to 5) { i =>
                    sem.withPermit(order.update(i :: _)).fork <* sem.awaiting.repeatUntil(_ == i.toLong)
                  }
        _      <- gate.succeed(())
        _      <- holder.join
        _      <- ZIO.foreachDiscard(fibers)(_.join)
        result <- order.get
      } yield assertTrue(result.reverse == List(1, 2, 3, 4, 5))
    } @@ timeout(10.seconds),
    test("interrupting every other waiter keeps the rest in FIFO order") {
      for {
        sem    <- Semaphore.make(1L)
        gate   <- Promise.make[Nothing, Unit]
        order  <- Ref.make(List.empty[Int])
        holder <- sem.withPermit(gate.await).fork
        _      <- sem.available.repeatUntil(_ == 0L)
        fibers <- ZIO.foreach(1 to 100) { i =>
                    sem.withPermit(order.update(i :: _)).fork <* sem.awaiting.repeatUntil(_ == i.toLong)
                  }
        _        <- ZIO.foreachDiscard(fibers.indices.filter(_ % 2 == 1))(i => fibers(i).interrupt)
        awaiting <- sem.awaiting
        _        <- gate.succeed(())
        _        <- holder.join
        _        <- ZIO.foreachDiscard(fibers.indices.filter(_ % 2 == 0))(i => fibers(i).join)
        result   <- order.get
        after    <- sem.available
        left     <- sem.awaiting
      } yield assertTrue(awaiting == 50L, result.reverse == (1 to 100 by 2).toList, after == 1L, left == 0L)
    } @@ timeout(10.seconds)
  )

  /** Behaviour that only the unfair semaphore has. */
  private def unfairOnly: List[Spec[Any, Any]] = List(
    test("tryWithPermit takes a free permit even while another fiber is queued") {
      for {
        sem    <- Semaphore.makeUnfair(2L)
        gate   <- Promise.make[Nothing, Unit]
        holder <- sem.withPermit(gate.await).fork
        _      <- sem.available.repeatUntil(_ == 1L)
        big    <- sem.withPermits(2L)(ZIO.unit).fork
        _      <- sem.awaiting.repeatUntil(_ == 1L)
        tried  <- sem.tryWithPermit(ZIO.succeed("ran"))
        _      <- gate.succeed(())
        _      <- holder.join *> big.join
        after  <- sem.available
      } yield assertTrue(tried == Some("ran"), after == 2L)
    } @@ timeout(10.seconds),
    test("interrupting a woken waiter before it retries passes the wakeup on") {
      // The interrupt can reach `first` just before the release wakes it, so
      // that `first` is the retrier by the time it cleans up. Its wakeup must
      // then go to `second`, or `second` waits forever with the permit free.
      // Nothing forces that interleaving, so the race runs many times.
      def round: UIO[Long] =
        for {
          sem    <- Semaphore.makeUnfair(1L)
          gate   <- Promise.make[Nothing, Unit]
          holder <- sem.withPermit(gate.await).fork
          _      <- sem.available.repeatUntil(_ == 0L)
          first  <- sem.withPermit(ZIO.unit).fork
          _      <- sem.awaiting.repeatUntil(_ == 1L)
          second <- sem.withPermit(ZIO.unit).fork
          _      <- sem.awaiting.repeatUntil(_ == 2L)
          _      <- gate.succeed(()) <&> first.interrupt
          _      <- holder.join *> second.join
          after  <- sem.available
        } yield after
      ZIO.foreach(1 to 20)(_ => round).map(afters => assertTrue(afters.forall(_ == 1L)))
    } @@ timeout(30.seconds),
    test("available counts the free permits while a fiber is queued") {
      for {
        sem    <- Semaphore.makeUnfair(2L)
        gate   <- Promise.make[Nothing, Unit]
        holder <- sem.withPermit(gate.await).fork
        _      <- sem.available.repeatUntil(_ == 1L)
        waiter <- sem.withPermits(2L)(ZIO.unit).fork
        _      <- sem.awaiting.repeatUntil(_ == 1L)
        during <- sem.available
        _      <- gate.succeed(())
        _      <- holder.join *> waiter.join
        after  <- sem.available
      } yield assertTrue(during == 1L, after == 2L)
    } @@ timeout(10.seconds),
    test("a queued small request is not stuck behind a large one when permits are free") {
      for {
        sem   <- Semaphore.makeUnfair(3L)
        gateA <- Promise.make[Nothing, Unit]
        gateB <- Promise.make[Nothing, Unit]
        ran   <- Promise.make[Nothing, Unit]
        two   <- sem.withPermits(2L)(gateA.await).fork
        one   <- sem.withPermit(gateB.await).fork
        _     <- sem.available.repeatUntil(_ == 0L)
        big   <- sem.withPermits(3L)(ZIO.unit).fork
        _     <- sem.awaiting.repeatUntil(_ == 1L)
        small <- sem.withPermit(ran.succeed(())).fork
        _     <- sem.awaiting.repeatUntil(_ == 2L)
        _     <- gateB.succeed(())
        _     <- ran.await
        _     <- gateA.succeed(())
        _     <- two.join *> one.join *> big.join *> small.join
        after <- sem.available
      } yield assertTrue(after == 3L)
    } @@ timeout(10.seconds),
    test("a small request that queues after a release satisfied nobody is still woken") {
      for {
        sem   <- Semaphore.makeUnfair(3L)
        gateA <- Promise.make[Nothing, Unit]
        gateB <- Promise.make[Nothing, Unit]
        gateC <- Promise.make[Nothing, Unit]
        ran   <- Promise.make[Nothing, Unit]
        two   <- sem.withPermits(2L)(gateA.await).fork
        one   <- sem.withPermit(gateB.await).fork
        _     <- sem.available.repeatUntil(_ == 0L)
        big   <- sem.withPermits(3L)(ZIO.unit).fork
        _     <- sem.awaiting.repeatUntil(_ == 1L)
        // One permit comes back and satisfies nobody: only `big` is queued.
        _ <- gateB.succeed(()) *> one.join
        // It is taken again, so the next small request has to queue.
        again <- sem.withPermit(gateC.await).fork
        _     <- sem.available.repeatUntil(_ == 0L)
        small <- sem.withPermit(ran.succeed(())).fork
        _     <- sem.awaiting.repeatUntil(_ == 2L)
        _     <- gateC.succeed(())
        _     <- ran.await
        _     <- gateA.succeed(())
        _     <- two.join *> again.join *> big.join *> small.join
        after <- sem.available
      } yield assertTrue(after == 3L)
    } @@ timeout(10.seconds)
  )

  // Not in the suite above, which runs each test 100 times: these call the garbage collector.
  def memorySuite = suite("SemaphoreSpec memory")(
    collected("fair", Semaphore.make(_)),
    collected("unfair", Semaphore.makeUnfair(_))
  )

  private def collected(name: String, make: Long => UIO[Semaphore]): Spec[Any, Any] =
    test(s"$name: a fiber that stopped waiting in withPermitScoped can be collected while its scope is open") {
      for {
        sem   <- make(0L)
        scope <- Scope.make
        weakRef <- scope.extend[Any](sem.withPermitScoped).fork.flatMap { waiter =>
                     suspended(waiter) *> waiter.interrupt.as(new WeakReference(waiter))
                   }
        _ <-
          (ZIO.succeed(java.lang.System.gc()) *> Live.live(ZIO.sleep(100.millis))).repeatUntil(_ => weakRef.get == null)
        _ <- scope.close(Exit.unit)
      } yield assertCompletes
    } @@ timeout(10.seconds) @@ jvmOnly

  /**
   * More fibers keep the queue longer, so that waiters are removed from its
   * middle and an unfair waiter that lost its retry is cancelled.
   */
  private def stressTest(make: Long => UIO[Semaphore], total: Long, fibers: Int): Spec[Any, Any] =
    test(
      s"random operations and interruptions conserve permits ($total permit${if (total == 1L) "" else "s"}, $fibers fibers)"
    ) {
      val active    = new java.util.concurrent.atomic.AtomicLong(0L)
      val violation = new java.util.concurrent.atomic.AtomicInteger(0)
      def body(k: Long, yields: Int): UIO[Unit] =
        ZIO.acquireReleaseWith(ZIO.succeed(active.addAndGet(k)))(_ => ZIO.succeed(active.addAndGet(-k))) { held =>
          ZIO.succeed(if (held > total) { violation.incrementAndGet(); () }) *> ZIO.yieldNow.repeatN(yields)
        }
      // Interrupts `zio` after a few yields, wherever it happens to be by then.
      def cut[A](zio: UIO[A], after: Int): UIO[Any] =
        zio.fork.flatMap(fiber => ZIO.yieldNow.repeatN(after) *> fiber.interrupt)
      def step(sem: Semaphore, random: scala.util.Random): UIO[Any] = {
        val k      = 1L + random.nextInt(total.toInt)
        val yields = random.nextInt(3)
        val after  = random.nextInt(4)
        random.nextInt(8) match {
          case 0 => sem.withPermits(k)(body(k, yields))
          case 1 => cut(sem.withPermits(k)(body(k, yields)), after)
          case 2 => sem.tryWithPermits(k)(body(k, yields))
          case 3 => ZIO.scoped(sem.withPermitsScoped(k) *> body(k, yields))
          case 4 => cut(ZIO.scoped(sem.withPermitsScoped(k) *> body(k, yields)), after)
          case 5 => cut(sem.tryWithPermits(k)(body(k, yields)), after)
          case 6 =>
            // Another fiber closes the scope wherever the acquisition is by
            // then. The acquisition must end, by acquiring or by being
            // interrupted, rather than hang. No body runs: once the scope is
            // closed the permits are gone while it would still be running.
            Scope.make.flatMap { scope =>
              scope.extend[Any](sem.withPermitsScoped(k)).fork.flatMap { fiber =>
                ZIO.yieldNow.repeatN(after) *> scope.close(Exit.unit) *> fiber.await
              }
            }
          case _ =>
            // A scope that outlives the wait: the waiter is abandoned first and
            // its scope closed later.
            Scope.make.flatMap { scope =>
              cut(scope.extend[Any](sem.withPermitsScoped(k)), after) *>
                ZIO.yieldNow.repeatN(yields) *> scope.close(Exit.unit)
            }
        }
      }
      for {
        sem <- make(total)
        _ <- ZIO.foreachParDiscard(1 to fibers) { i =>
               val random = new scala.util.Random(i.toLong)
               ZIO.suspendSucceed(step(sem, random)).repeatN(149)
             }
        after    <- sem.available
        awaiting <- sem.awaiting
      } yield assertTrue(violation.get == 0, active.get == 0L, after == total, awaiting == 0L)
    } @@ timeout(60.seconds)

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
