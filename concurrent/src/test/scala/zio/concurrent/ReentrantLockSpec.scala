package zio.concurrent

import zio.test.Assertion._
import zio.test.TestAspect._
import zio.test._
import zio._

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

object ReentrantLockSpec extends ZIOSpecDefault {
  val spec =
    suite("ReentrantLockSpec")(
      test("1 lock") {
        ZIO.scoped {
          for {
            lock  <- ReentrantLock.make()
            count <- lock.withLock.flatMap(ZIO.succeed(_))
          } yield assert(count)(equalTo(1))
        }
      },
      test("2 locks") {
        ZIO.scoped {
          for {
            lock <- ReentrantLock.make()
            count <-
              lock.withLock.flatMap(_ => lock.withLock.flatMap(ZIO.succeed(_)))
          } yield assert(count)(equalTo(2))
        }
      },
      test("2 locks from different fibers") {
        for {
          lock    <- ReentrantLock.make()
          mlatch  <- Promise.make[Nothing, Unit]
          wlatch  <- Promise.make[Nothing, Unit]
          _       <- ZIO.scoped(lock.withLock.flatMap(count => mlatch.succeed(()) as count)).fork
          _       <- mlatch.await
          reader2 <- ZIO.scoped(lock.withLock.flatMap(count => wlatch.succeed(()) as count)).fork
          _       <- wlatch.await
          count2  <- reader2.join
        } yield assert(count2)(equalTo(1))
      },
      test("lock and unlock keep count of reentrant acquisitions") {
        for {
          lock   <- ReentrantLock.make()
          _      <- lock.lock *> lock.lock
          twice  <- lock.holdCount
          _      <- lock.unlock
          once   <- lock.holdCount
          _      <- lock.unlock
          locked <- lock.locked
        } yield assert(twice)(equalTo(2)) && assert(once)(equalTo(1)) && assert(locked)(isFalse)
      },
      test("unlock by a fiber that does not hold the lock does nothing") {
        for {
          lock   <- ReentrantLock.make()
          _      <- lock.lock
          _      <- lock.unlock.fork.flatMap(_.join)
          count  <- lock.holdCount
          locked <- lock.locked
        } yield assert(count)(equalTo(1)) && assert(locked)(isTrue)
      },
      test("a waiting fiber gets the lock when it is released") {
        for {
          lock    <- ReentrantLock.make()
          _       <- lock.lock
          waiter  <- (lock.lock *> lock.isHeldByCurrentFiber).fork
          _       <- lock.queueLength.repeatUntil(_ == 1)
          _       <- lock.unlock
          holding <- waiter.join
        } yield assert(holding)(isTrue)
      },
      test("Cleans up interrupted waiters") {
        for {
          lock    <- ReentrantLock.make()
          mlatch  <- Promise.make[Nothing, Unit]
          latch1  <- CountdownLatch.make(2)
          wlatch  <- Promise.make[Nothing, Unit]
          wlatch2 <- Promise.make[Nothing, Unit]
          ref     <- Ref.make(0)
          _ <- ZIO
                 .scoped(
                   lock.withLock.flatMap(_ => mlatch.succeed(())) *> wlatch.await
                 )
                 .fork
          _ <- mlatch.await
          f1 <- (latch1.countDown *> ZIO.scoped(
                  lock.withLock.flatMap(_ => ref.update(_ + 10))
                )).fork
          _ <-
            (latch1.countDown *> ZIO.scoped(
              lock.withLock.flatMap(_ => ref.update(_ + 10) <* wlatch2.succeed(()))
            )).fork
          _        <- latch1.await
          _        <- Live.live(ZIO.sleep(10.milli))
          waiters1 <- lock.queueLength
          _        <- f1.interrupt
          _        <- wlatch.succeed(()) *> wlatch2.await
          waiters2 <- lock.queueLength
          cnt      <- ref.get
        } yield assert(waiters1)(equalTo(2)) && assert(waiters2)(equalTo(0)) && assert(cnt)(equalTo(10))
      } @@ flaky,
      test("a waiting fiber that is interrupted as it gets the lock does not keep it") {
        oneAtATime {
          for {
            lock   <- ReentrantLock.make()
            _      <- lock.lock
            waiter <- ZIO.uninterruptibleMask(restore => restore(lock.lock) *> lock.unlock).fork
            _      <- (ZIO.yieldNow *> lock.queueLength).repeatUntil(_ == 1)
            _      <- lock.unlock *> waiter.interrupt
            locked <- lock.locked
          } yield assertTrue(!locked)
        }
      },
      test("an interrupted fiber that called lock without a mask does not keep it") {
        oneAtATime {
          for {
            lock   <- ReentrantLock.make()
            _      <- lock.lock
            waiter <- (lock.lock *> ZIO.yieldNow.ensuring(lock.unlock)).fork
            _      <- (ZIO.yieldNow *> lock.queueLength).repeatUntil(_ == 1)
            _      <- lock.unlock *> waiter.interrupt
            locked <- lock.locked
          } yield assertTrue(!locked)
        }
      },
      test("a waiting fiber that is interrupted as it gets the lock passes it on") {
        oneAtATime {
          for {
            lock   <- ReentrantLock.make(fairness = true)
            _      <- lock.lock
            first  <- ZIO.uninterruptibleMask(restore => restore(lock.lock) *> lock.unlock).fork
            _      <- (ZIO.yieldNow *> lock.queueLength).repeatUntil(_ == 1)
            second <- lock.lock.fork
            _      <- (ZIO.yieldNow *> lock.queueLength).repeatUntil(_ == 2)
            _      <- lock.unlock *> first.interrupt
            owner  <- lock.owner
          } yield assertTrue(owner == Some(second.id))
        }
      },
      test("a fiber that is interrupted before it waits for the lock does not get it later") {
        def lockedAfter(step: Int): UIO[Boolean] =
          for {
            lock <- ReentrantLock.make()
            _    <- lock.lock
            waiter <- ZIO
                        .uninterruptibleMask(restore => restore(lock.lock) *> lock.unlock)
                        .withRuntimeFlags(RuntimeFlags.enable(RuntimeFlag.OpSupervision))
                        .fork
                        .supervised(new InterruptAtStep(step))
            _      <- waiter.status.repeatUntil(status => status.isSuspended || status.isDone)
            _      <- lock.unlock
            _      <- waiter.await
            locked <- lock.locked
          } yield locked
        ZIO.foreach((1 to 20).toList)(lockedAfter).map(locked => assertTrue(!locked.contains(true)))
      },
      test("Fairness assigns lock to fibers in order") {
        val f1 = (x: Int) => x * 2
        val f2 = (x: Int) => x - 10
        val f3 = (x: Int) => x / 4
        val f4 = (x: Int) => x + 100

        val f = f1.andThen(f2).andThen(f3).andThen(f4)

        for {
          lock  <- ReentrantLock.make(true)
          ref   <- Ref.make(1)
          p0    <- Promise.make[Nothing, Unit]
          _     <- ZIO.scoped(lock.withLock.flatMap(_ => p0.await)).fork
          p1    <- Promise.make[Nothing, Unit]
          f1    <- (p1.succeed(()) *> ZIO.scoped(lock.withLock.flatMap(_ => ref.update(f1)))).fork
          p2    <- Promise.make[Nothing, Unit]
          f2    <- (p1.await *> p2.succeed(()) *> ZIO.scoped(lock.withLock.flatMap(_ => ref.update(f2)))).fork
          p3    <- Promise.make[Nothing, Unit]
          f3    <- (p2.await *> p3.succeed(()) *> ZIO.scoped(lock.withLock.flatMap(_ => ref.update(f3)))).fork
          f4    <- (p3.await *> ZIO.scoped(lock.withLock.flatMap(_ => ref.update(f4)))).fork
          fibers = List(f1, f2, f3, f4)
          _     <- p0.succeed(())
          _     <- ZIO.foreachDiscard(fibers)(_.join)
          x     <- ref.get
        } yield assert(x)(equalTo(f(1)))
      } @@ flaky,
      test("Assigns lock to fibers randomly") {
        val f1 = (x: Int) => x * 2
        val f2 = (x: Int) => x - 10
        val f3 = (x: Int) => x / 4
        val f4 = (x: Int) => x + 100

        val f = f1.andThen(f2).andThen(f3).andThen(f4)

        val program =
          for {
            lock  <- ReentrantLock.make()
            ref   <- Ref.make(1)
            p0    <- Promise.make[Nothing, Unit]
            latch <- CountdownLatch.make(4)
            _     <- ZIO.scoped(lock.withLock.flatMap(_ => p0.await)).fork
            f1    <- (latch.countDown *> ZIO.scoped(lock.withLock.flatMap(_ => ref.update(f1)))).fork
            f2    <- (latch.countDown *> ZIO.scoped(lock.withLock.flatMap(_ => ref.update(f2)))).fork
            f3    <- (latch.countDown *> ZIO.scoped(lock.withLock.flatMap(_ => ref.update(f3)))).fork
            f4    <- (latch.countDown *> ZIO.scoped(lock.withLock.flatMap(_ => ref.update(f4)))).fork
            fibers = List(f1, f2, f3, f4)
            _     <- latch.await
            _     <- p0.succeed(())
            _     <- ZIO.foreachDiscard(fibers)(_.join)
            x     <- ref.get
          } yield x == f(1)

        for {
          results <- ZIO.collectAll(ZIO.replicate(100)(program))
        } yield assert(results.collect { case true => true }.size)(isLessThan(100))
      }
    )

  /**
   * Runs the fibers of `zio` one at a time, so that a fiber which is resumed
   * and then interrupted can't run in between.
   */
  private def oneAtATime[R, E, A](zio: ZIO[R, E, A]): ZIO[R, E, A] =
    ZIO.executor.flatMap { executor =>
      ZIO.onExecutor(Executor.fromJavaExecutor(new OneAtATime(executor.asJava)))(zio)
    }

  // Interrupts a fiber right before its effect number `step`, unless the fiber has waited before.
  private final class InterruptAtStep(step: Int) extends Supervisor[Unit] {
    private var steps  = 0
    private var waited = false

    def value(implicit trace: Trace): UIO[Unit] = ZIO.unit

    def onStart[R, E, A](
      environment: ZEnvironment[R],
      effect: ZIO[R, E, A],
      parent: Option[Fiber.Runtime[Any, Any]],
      fiber: Fiber.Runtime[E, A]
    )(implicit unsafe: Unsafe): Unit = ()

    def onEnd[R, E, A](value: Exit[E, A], fiber: Fiber.Runtime[E, A])(implicit unsafe: Unsafe): Unit = ()

    override def onEffect[E, A](fiber: Fiber.Runtime[E, A], effect: ZIO[_, _, _])(implicit unsafe: Unsafe): Unit = {
      steps += 1
      if (steps == step && !waited)
        fiber.asInstanceOf[zio.internal.FiberRuntime[E, A]].tellInterrupt(Cause.interrupt(FiberId.None))
      if (effect.isInstanceOf[ZIO.Async[_, _, _]]) waited = true
    }
  }

  private final class OneAtATime(executor: java.util.concurrent.Executor) extends java.util.concurrent.Executor {
    private val tasks   = new ConcurrentLinkedQueue[Runnable]
    private val running = new AtomicBoolean(false)

    override def execute(task: Runnable): Unit = {
      tasks.add(task)
      runNext()
    }

    private def runNext(): Unit =
      if (!tasks.isEmpty && running.compareAndSet(false, true))
        executor.execute { () =>
          try tasks.poll().run()
          finally {
            running.set(false)
            runNext()
          }
        }
  }
}
