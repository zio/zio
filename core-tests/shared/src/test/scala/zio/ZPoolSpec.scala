package zio

import zio.test.TestAspect._
import zio.test._

object ZPoolSpec extends ZIOBaseSpec {
  private def checkShutdownDuringFinalization(startFinalizer: ZPool[Nothing, Unit] => UIO[Any]): UIO[TestResult] =
    for {
      entered <- Promise.make[Nothing, Unit]
      resume  <- Promise.make[Nothing, Unit]
      scope   <- Scope.make
      item     = ZIO.acquireRelease(ZIO.unit)(_ => entered.succeed(()) *> resume.await)
      pool    <- scope.extend(ZPool.make(item, 0 to 1, 1.hour))
      _       <- startFinalizer(pool)
      _       <- entered.await
      closing <- scope.close(Exit.unit).forkDaemon
      // The last item is still counted, so shutdown must wait for its finalizer.
      status <- closing.status.repeatUntil(s => s.isSuspended || s.isDone)
      _      <- resume.succeed(())
      result <- Live.live(closing.await.timeout(5.seconds))
    } yield assertTrue(status.isSuspended, result.contains(Exit.unit))

  // Tells when it starts, then waits for `failing` to fail.
  private def failingAcquisition(started: Promise[Nothing, Unit], failing: Promise[Nothing, Unit]): IO[String, Unit] =
    started.succeed(()) *> failing.await *> ZIO.fail("error")

  private def checkShutdownAfterDefect(removeItem: ZPool[Nothing, Unit] => UIO[Any]): UIO[TestResult] =
    for {
      finalized <- Promise.make[Nothing, Unit]
      scope     <- Scope.make
      item       = ZIO.acquireRelease(ZIO.unit)(_ => finalized.succeed(()) *> ZIO.dieMessage("finalizer defect"))
      pool      <- scope.extend(ZPool.make(item, 0 to 1, 1.hour))
      _         <- removeItem(pool)
      _         <- finalized.await
      closing   <- scope.close(Exit.unit).forkDaemon
      result    <- Live.live(closing.await.timeout(5.seconds))
    } yield assertTrue(result.contains(Exit.unit))

  def spec =
    suite("ZPoolSpec") {
      test("preallocates pool items") {
        for {
          count <- Ref.make(0)
          get    = ZIO.acquireRelease(count.updateAndGet(_ + 1))(_ => count.update(_ - 1))
          _     <- ZPool.make(get, 10)
          _     <- count.get.repeatUntil(_ == 10)
          value <- count.get
        } yield assertTrue(value == 10)
      } @@ exceptJS(nonFlaky) +
        test("cleans up items when shut down") {
          for {
            count <- Ref.make(0)
            get    = ZIO.acquireRelease(count.updateAndGet(_ + 1))(_ => count.update(_ - 1))
            scope <- Scope.make
            _     <- scope.extend(ZPool.make(get, 10))
            _     <- count.get.repeatUntil(_ == 10)
            _     <- scope.close(Exit.succeed(()))
            value <- count.get
          } yield assertTrue(value == 0)
        } @@ exceptJS(nonFlaky) +
        test("acquire one item") {
          for {
            count <- Ref.make(0)
            get    = ZIO.acquireRelease(count.updateAndGet(_ + 1))(_ => count.update(_ - 1))
            pool  <- ZPool.make(get, 10)
            _     <- count.get.repeatUntil(_ == 10)
            item  <- ZIO.scoped(pool.get)
          } yield assertTrue(item == 1)
        } @@ exceptJS(nonFlaky) +
        test("reports failures via get") {
          for {
            count  <- Ref.make(0)
            get     = ZIO.acquireRelease(count.updateAndGet(_ + 1).flatMap(ZIO.fail(_)))(_ => count.update(_ - 1))
            pool   <- ZPool.make[Scope, Int, Any](get, 10)
            _      <- count.get.repeatUntil(_ == 10)
            values <- ZIO.collectAll(List.fill(9)(pool.get.flip))
          } yield assertTrue(values == List(1, 2, 3, 4, 5, 6, 7, 8, 9))
        } @@ exceptJS(nonFlaky) +
        test("blocks when item not available") {
          for {
            count  <- Ref.make(0)
            get     = ZIO.acquireRelease(count.updateAndGet(_ + 1))(_ => count.update(_ - 1))
            pool   <- ZPool.make(get, 10)
            _      <- count.get.repeatUntil(_ == 10)
            _      <- ZIO.collectAll(List.fill(10)(pool.get))
            result <- Live.live(ZIO.scoped(pool.get).disconnect.timeout(1.millis))
          } yield assertTrue(result == None)
        } @@ exceptJS(nonFlaky) +
        test("reuse released items") {
          for {
            count  <- Ref.make(0)
            get     = ZIO.acquireRelease(count.updateAndGet(_ + 1))(_ => count.update(_ - 1))
            pool   <- ZPool.make(get, 10)
            _      <- ZIO.scoped(pool.get).repeatN(99)
            result <- count.get
          } yield assertTrue(result == 10)
        } @@ exceptJS(nonFlaky) +
        test("invalidate item") {
          for {
            count  <- Ref.make(0)
            get     = ZIO.acquireRelease(count.updateAndGet(_ + 1))(_ => count.update(_ - 1))
            pool   <- ZPool.make(get, 10)
            _      <- count.get.repeatUntil(_ == 10)
            _      <- pool.invalidate(1)
            result <- ZIO.scoped(pool.get)
            value  <- count.get
          } yield assertTrue(result == 2 && value == 10)
        } @@ exceptJS(nonFlaky) +
        test("reallocate invalidated item on concurrent demand and maxed out pool size") {
          ZIO.scoped {
            for {
              allocated      <- Ref.make(0)
              finalized      <- Ref.make(0)
              get             = ZIO.acquireRelease(allocated.updateAndGet(_ + 1))(_ => finalized.update(_ + 1))
              pool           <- ZPool.make(get, 0 to 1, Duration.fromSeconds(100))
              getZIO          = ZIO.scoped(pool.get.flatMap(pool.invalidate))
              _              <- Live.live(ZIO.foreachPar(0 to 9)(_ => getZIO).disconnect.timeout(1.second))
              allocatedCount <- allocated.get
              finalizedCount <- finalized.get
            } yield assertTrue(allocatedCount == 10 && finalizedCount == 10)
          }
        } @@ exceptJS(nonFlaky) +
        test("invalidate all items in pool and check that pool.get doesn't hang forever") {
          for {
            allocated      <- Ref.make(0)
            finalized      <- Ref.make(0)
            get             = ZIO.acquireRelease(allocated.updateAndGet(_ + 1))(_ => finalized.update(_ + 1))
            pool           <- ZPool.make(get, 2)
            _              <- allocated.get.repeatUntil(_ == 2)
            _              <- pool.invalidate(1)
            _              <- pool.invalidate(2)
            result         <- ZIO.scoped(pool.get)
            allocatedCount <- allocated.get
            finalizedCount <- finalized.get
          } yield assertTrue(result == 3 && allocatedCount == 4 && finalizedCount == 2)
        } @@ exceptJS(nonFlaky) +
        test("retry on failed acquire should not exhaust pool") {
          for {
            pool  <- ZPool.make(ZIO.fail(new Exception("err")).as(1), 0 to 1, Duration.Infinity)
            error <- Live.live(ZIO.scoped(pool.get.retryN(5)).timeoutFail(new Exception("timeout"))(1.second).flip)
          } yield assertTrue(error.getMessage == "err")
        } @@ exceptJS(nonFlaky) +
        test("a waiting get does not inherit an interruption in a pool with minimum zero") {
          for {
            started <- Promise.make[Nothing, Unit]
            count   <- Ref.make(0)
            create = count.updateAndGet(_ + 1).flatMap {
                       case 1 => started.succeed(()) *> ZIO.never
                       case n => ZIO.succeed(n)
                     }
            pool   <- ZPool.make(create, 0 to 1, Duration.Infinity)
            first  <- ZIO.scoped(pool.get).fork
            _      <- started.await
            waiter <- ZIO.scoped(pool.get).fork
            _      <- waiter.status.repeatUntil(_.isSuspended)
            _      <- first.interrupt
            item   <- Live.live(waiter.join.timeout(5.seconds))
          } yield assertTrue(item.contains(2))
        } @@ exceptJS(nonFlaky) +
        test("concurrent gets do not retry a creator that interrupts itself") {
          for {
            count <- Ref.make(0)
            // A retry gets a value so the test fails instead of looping forever.
            create = count.updateAndGet(_ + 1).flatMap { n =>
                       if (n <= 16) ZIO.yieldNow *> ZIO.interrupt else ZIO.succeed(n)
                     }
            pool    <- ZPool.make(create, 0 to 3, Duration.Infinity)
            results <- ZIO.foreachPar(1 to 16)(_ => ZIO.scoped(pool.get).exit)
            total   <- count.get
          } yield assertTrue(results.forall(_.isInterrupted), total == 16)
        } @@ exceptJS(nonFlaky) +
        test("a waiting get completes when the acquisition it waits for fails") {
          for {
            failing <- Promise.make[Nothing, Unit]
            started <- Promise.make[Nothing, Unit]
            create   = failingAcquisition(started, failing)
            pool    <- ZPool.make(create, 0 to 1, Duration.Infinity)
            first   <- ZIO.scoped(pool.get).exit.fork
            _       <- started.await
            second  <- ZIO.scoped(pool.get).exit.fork
            _       <- second.status.repeatUntil(_.isSuspended)
            _       <- failing.succeed(())
            exits   <- Live.live((first.join <*> second.join).timeout(5.seconds))
          } yield assertTrue(exits.contains((Exit.fail("error"), Exit.fail("error"))))
        } @@ exceptJS(nonFlaky) +
        test("shutdown completes when an acquisition fails while a get waits") {
          for {
            failing <- Promise.make[Nothing, Unit]
            started <- Promise.make[Nothing, Unit]
            scope   <- Scope.make
            create   = failingAcquisition(started, failing)
            pool    <- scope.extend[Any](ZPool.make(create, 0 to 1, Duration.Infinity))
            first   <- ZIO.scoped(pool.get).exit.fork
            _       <- started.await
            second  <- ZIO.scoped(pool.get).exit.fork
            _       <- second.status.repeatUntil(_.isSuspended)
            close   <- scope.close(Exit.unit).fork
            _       <- close.status.repeatUntil(_.isSuspended)
            _       <- failing.succeed(())
            closed  <- Live.live(close.join.timeout(5.seconds))
            exits   <- Live.live((first.join <*> second.join).timeout(5.seconds))
          } yield assertTrue(closed.isDefined, exits.isDefined)
        } @@ exceptJS(nonFlaky) +
        test("compositional retry") {
          def cond(i: Int) = if (i <= 10) ZIO.fail(i) else ZIO.succeed(i)

          for {
            count  <- Ref.make(0)
            get     = ZIO.acquireRelease(count.updateAndGet(_ + 1).flatMap(cond(_)))(_ => count.update(_ - 1))
            pool   <- ZPool.make(get, 10)
            _      <- count.get.repeatUntil(_ == 10)
            result <- ZIO.scoped(pool.get).eventually
          } yield assertTrue(result == 11)
        } @@ exceptJS(nonFlaky) +
        test("max pool size") {
          for {
            promise <- Promise.make[Nothing, Unit]
            count   <- Ref.make(0)
            get      = ZIO.acquireRelease(count.updateAndGet(_ + 1))(_ => count.update(_ - 1))
            pool    <- ZPool.make(get, 10 to 15, 60.seconds)
            _       <- ZIO.scoped(pool.get.flatMap(_ => promise.await)).fork.repeatN(14)
            _       <- count.get.repeatUntil(_ == 15)
            _       <- promise.succeed(())
            max     <- count.get
            _       <- TestClock.adjust(60.seconds)
            min     <- count.get
          } yield assertTrue(min == 10 && max == 15)
        } @@ exceptJS(nonFlaky(10)) +
        test("shutdown completes when the last invalidated item finishes finalizing") {
          checkShutdownDuringFinalization { pool =>
            ZIO.scoped(pool.get.flatMap(pool.invalidate)).fork
          }
        } +
        test("shutdown completes when the last expired item finishes finalizing") {
          checkShutdownDuringFinalization { pool =>
            ZIO.scoped(pool.get) *> TestClock.adjust(1.hour)
          }
        } +
        test("shutdown completes when the finalizer of an invalidated item dies") {
          checkShutdownAfterDefect { pool =>
            ZIO.scoped(pool.get.flatMap(pool.invalidate)).exit
          }
        } +
        test("shutdown completes when the finalizer of an expired item dies") {
          checkShutdownAfterDefect { pool =>
            ZIO.scoped(pool.get) *> TestClock.adjust(1.hour)
          }
        } +
        test("idle items keep expiring after the finalizer of an expired item fails") {
          checkAll(Gen.fromIterable(List(ZIO.dieMessage("finalizer defect"), ZIO.interrupt))) { failure =>
            for {
              alive  <- Ref.make(0)
              first  <- Ref.make(true)
              release = alive.update(_ - 1) *> failure.whenZIO(first.getAndSet(false))
              pool   <- ZPool.make(ZIO.acquireRelease(alive.update(_ + 1))(_ => release), 0 to 4, 1.hour)
              _      <- ZIO.scoped(pool.get.repeatN(3))
              before <- alive.get
              _      <- TestClock.adjust(1.hour)
              left   <- Live.live(alive.get.repeatUntil(_ == 0).timeout(5.seconds))
            } yield assertTrue(before == 4, left.contains(0))
          }
        } +
        test("get completes when it starts while an expired item is being finalized") {
          for {
            entered <- Promise.make[Nothing, Unit]
            resume  <- Promise.make[Nothing, Unit]
            count   <- Ref.make(0)
            item     = ZIO.acquireRelease(count.updateAndGet(_ + 1))(_ => entered.succeed(()) *> resume.await)
            pool    <- ZPool.make(item, 0 to 1, 1.hour)
            _       <- ZIO.scoped(pool.get)
            _       <- TestClock.adjust(1.hour)
            _       <- entered.await
            waiting <- ZIO.scoped(pool.get).forkDaemon
            _       <- waiting.status.repeatUntil(_.isSuspended)
            _       <- resume.succeed(())
            result  <- Live.live(waiting.join.timeout(5.seconds))
          } yield assertTrue(result.isDefined)
        } @@ exceptJS(nonFlaky) +
        test("shutdown robustness") {
          for {
            count <- Ref.make(0)
            get    = ZIO.acquireRelease(count.updateAndGet(_ + 1))(_ => count.update(_ - 1))
            scope <- Scope.make
            pool  <- scope.extend(ZPool.make(get, 10))
            _     <- ZIO.scoped(pool.get).fork.repeatN(99)
            _     <- scope.close(Exit.succeed(()))
            _     <- count.get.repeatUntil(_ == 0)
          } yield assertCompletes
        } @@ exceptJS(nonFlaky) +
        test("get is interruptible") {
          for {
            count <- Ref.make(0)
            get    = ZIO.acquireRelease(count.updateAndGet(_ + 1))(_ => count.update(_ - 1))
            pool  <- ZPool.make(get, 10)
            _     <- pool.get.repeatN(9)
            fiber <- pool.get.fork
            _     <- fiber.interrupt
          } yield assertCompletes
        } @@ exceptJS(nonFlaky) +
        test("get that times out does not keep an item that is returned later") {
          for {
            pool     <- ZPool.make(ZIO.unit, 1)
            holder   <- Scope.make
            _        <- holder.extend(pool.get)
            timedOut <- Live.live(pool.get.timeout(20.millis))
            _        <- holder.close(Exit.unit)
            // The scope of the `get` that timed out is still open here.
            next <- Live.live(ZIO.scoped(pool.get).timeout(5.seconds))
          } yield assertTrue(timedOut.isEmpty, next.isDefined)
        } @@ exceptJS(nonFlaky(10)) +
        test("interrupted get does not keep an item whose creation completes later") {
          for {
            creating <- Promise.make[Nothing, Unit]
            created  <- Promise.make[Nothing, Unit]
            pool     <- ZPool.make((creating.succeed(()) *> created.await).uninterruptible, 0 to 1, 1.hour)
            getter   <- pool.get.fork
            _        <- creating.await
            _        <- getter.interrupt
            _        <- created.succeed(())
            // The scope of the interrupted `get` is still open here.
            next <- Live.live(ZIO.scoped(pool.get).timeout(5.seconds))
          } yield assertTrue(next.isDefined)
        } @@ exceptJS(nonFlaky(10)) +
        test("make in uninterruptible region") {
          for {
            _ <- ZIO.scoped(ZPool.make(ZIO.unit, 10 to 15, 60.seconds).uninterruptible)
          } yield assertCompletes
        } @@ exceptJS(nonFlaky) +
        test("make preserves interruptibility") {
          val get = ZIO.checkInterruptible(status => ZIO.succeed(status.isInterruptible))
          for {
            pool          <- ZPool.make(get, 10 to 15, 60.seconds)
            _             <- pool.get.repeatN(9)
            interruptible <- pool.get
          } yield assertTrue(interruptible)
        } @@ exceptJS(nonFlaky) +
        test("doesn't leak resources when acquisition is interrupted") {
          for {
            latch     <- Promise.make[Nothing, Unit]
            latch2    <- Promise.make[Nothing, Unit]
            incCounter = ZIO.acquireRelease(ZIO.unit)(_ => latch2.succeed(()))
            pool      <- ZPool.make(incCounter <* latch.succeed(()) <* ZIO.never, 0 to 100, Duration.Infinity)
            f         <- ZIO.scoped(pool.get).fork
            _         <- latch.await
            _         <- f.interrupt
            _         <- latch2.await
          } yield assertCompletes
        } @@ withLiveClock @@ exceptJS(nonFlaky(1000)) +
        test("doesn't leak resources when acquisition failed") {
          for {
            latch     <- Promise.make[Nothing, Unit]
            incCounter = ZIO.acquireRelease(ZIO.unit)(_ => latch.succeed(()))
            pool      <- ZPool.make(incCounter <* ZIO.fail("oh no"), 0 to 100, Duration.Infinity)
            _         <- ZIO.scoped(pool.get).ignore
            _         <- latch.await
          } yield assertCompletes
        } @@ withLiveClock @@ exceptJS(nonFlaky(1000)) +
        test("doesn't leak resources when initialization is interrupted") {
          for {
            latch     <- Promise.make[Nothing, Unit]
            latch2    <- Promise.make[Nothing, Unit]
            incCounter = ZIO.acquireRelease(ZIO.unit)(_ => latch2.succeed(()))
            f         <- ZIO.scoped(ZPool.make(incCounter <* latch.succeed(()) <* ZIO.never, 10)).forkDaemon
            _         <- latch.await
            _         <- f.interrupt
            _         <- latch2.await
          } yield assertCompletes
        } @@ exceptJS(nonFlaky(1000)) +
        test("doesn't leak resources when initialization failed") {
          for {
            latch     <- Promise.make[Nothing, Unit]
            incCounter = ZIO.acquireRelease(ZIO.unit)(_ => latch.succeed(()))
            _         <- ZIO.scoped(ZPool.make(incCounter <* ZIO.fail("oh no"), 10))
            _         <- latch.await
          } yield assertCompletes
        } @@ exceptJS(nonFlaky(1000)) +
        test("shutdown releases every item when the finalizer of one of them dies") {
          def close(inUse: Boolean) =
            for {
              alive  <- Ref.make(0)
              first  <- Ref.make(true)
              release = alive.update(_ - 1) *> ZIO.dieMessage("finalizer defect").whenZIO(first.getAndSet(false))
              owner  <- Scope.make
              user   <- Scope.make
              pool   <- owner.extend[Any](ZPool.make(ZIO.acquireRelease(alive.update(_ + 1))(_ => release), 4))
              _      <- user.extend[Any](pool.get.repeatN(3))
              _      <- user.close(Exit.unit).unless(inUse)
              close  <- owner.close(Exit.unit).forkDaemon
              _      <- (close.status.repeatUntil(_.isSuspended) *> user.close(Exit.unit).exit).when(inUse)
              closed <- Live.live(close.await.timeout(5.seconds))
              left   <- alive.get
            } yield (closed.isDefined, left)
          for {
            idle  <- close(inUse = false)
            inUse <- close(inUse = true)
          } yield assertTrue(idle == ((true, 0)), inUse == ((true, 0)))
        } +
        test("shutdown waits for the items in use when the finalizer of an idle item dies") {
          for {
            first  <- Ref.make(true)
            release = ZIO.dieMessage("finalizer defect").whenZIO(first.getAndSet(false))
            owner  <- Scope.make
            user   <- Scope.make
            pool   <- owner.extend[Any](ZPool.make(ZIO.acquireRelease(ZIO.unit)(_ => release), 2))
            _      <- user.extend[Any](pool.get)
            close  <- owner.close(Exit.unit).fork
            early  <- Live.live(close.await.timeout(100.millis))
            _      <- user.close(Exit.unit)
            closed <- Live.live(close.await.timeout(5.seconds))
          } yield assertTrue(early.isEmpty, closed.exists(_.isFailure))
        } +
        test("an interruption ends the wait of shutdown for an item in use") {
          for {
            owner <- Scope.make
            user  <- Scope.make
            pool  <- owner.extend[Any](ZPool.make(ZIO.unit, 1))
            _     <- user.extend[Any](pool.get)
            close <- owner.close(Exit.unit).fork
            _     <- close.status.repeatUntil(_.isSuspended)
            _     <- close.interruptFork
            ended <- Live.live(close.await.timeout(5.seconds))
            _     <- user.close(Exit.unit)
          } yield assertTrue(ended.isDefined)
        } +
        test("shutdown stops the background fiber when a finalizer dies") {
          for {
            fibers <- Supervisor.track(true)
            owner  <- Scope.make
            item    = ZIO.acquireRelease(ZIO.unit)(_ => ZIO.dieMessage("finalizer defect"))
            _      <- owner.extend[Any](ZPool.make(item, 1 to 2, 1.hour)).supervised(fibers)
            _      <- owner.close(Exit.unit).exit
            alive  <- fibers.value.map(_.filter(_.isAlive()))
          } yield assertTrue(alive.isEmpty)
        } +
        test("shutdown does not replace an item whose finalizer is still running") {
          def close(expire: Boolean) =
            for {
              entered <- Promise.make[Nothing, Unit]
              resume  <- Promise.make[Nothing, Unit]
              closing <- Ref.make(false)
              late    <- Ref.make(0)
              scope   <- Scope.make
              acquire  = late.update(_ + 1).whenZIO(closing.get)
              item     = ZIO.acquireRelease(acquire)(_ => entered.succeed(()) *> resume.await)
              pool    <- scope.extend[Any](if (expire) ZPool.make(item, 1 to 2, 1.hour) else ZPool.make(item, 1))
              use      = if (expire) pool.get *> pool.get else pool.get.flatMap(pool.invalidate(_))
              _       <- (ZIO.scoped(use) *> TestClock.adjust(1.hour).when(expire)).forkDaemon
              _       <- entered.await
              _       <- closing.set(true)
              close   <- scope.close(Exit.unit).forkDaemon
              _       <- close.status.repeatUntil(_.isSuspended)
              _       <- resume.succeed(())
              closed  <- Live.live(close.await.timeout(5.seconds))
              count   <- late.get
            } yield (closed.isDefined, count)
          for {
            invalidated <- close(expire = false)
            expired     <- close(expire = true)
          } yield assertTrue(invalidated == ((true, 0)), expired == ((true, 0)))
        } +
        test("calling invalidate with items not in the pool doesn't cause memory leaks") {
          for {
            pool <- ZPool.make(ZIO.succeed(Array.empty[Int]), 1)
            _    <- ZIO.foreachDiscard(1 to 1000)(_ => pool.invalidate(Array.ofDim[Int](10000000)))
          } yield assertCompletes
        } @@ jvmOnly
    }.provideLayer(Scope.default) @@ timeout(30.seconds)
}
