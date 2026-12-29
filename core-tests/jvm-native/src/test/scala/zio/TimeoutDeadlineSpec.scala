package zio

import zio.test.TestAspect.{timeout, withLiveClock}
import zio.test._

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.{CountDownLatch, Delayed, Executors, ScheduledThreadPoolExecutor, TimeUnit}

object TimeoutDeadlineSpec extends ZIOBaseSpec {

  private val queue =
    Clock.globalScheduler.asScheduledExecutorService.asInstanceOf[ScheduledThreadPoolExecutor].getQueue

  /**
   * Other specs use the same scheduler, so each test looks for its own unusual
   * duration.
   */
  private def isPending(deadline: Duration): Boolean = {
    val tasks = queue.iterator
    var found = false
    while (tasks.hasNext) {
      val task = tasks.next().asInstanceOf[Delayed]
      if (task.getDelay(TimeUnit.DAYS) == deadline.toDays - 1) found = true
    }
    found
  }

  /** The caller may resume just before the deadline leaves the queue. */
  private def awaitCancelled(deadline: Duration): UIO[Any] =
    ZIO.succeed(isPending(deadline)).delay(1.milli).repeatWhile(identity)

  def spec =
    suite("TimeoutDeadlineSpec")(
      test("the deadline is cancelled when the effect completes") {
        val deadline = 7001.days
        for {
          pending <- (ZIO.yieldNow *> ZIO.succeed(isPending(deadline))).timeout(deadline)
          _       <- awaitCancelled(deadline)
        } yield assertTrue(pending.contains(true))
      },
      test("the deadline is cancelled when the caller is interrupted") {
        val deadline = 7003.days
        for {
          pending <- Promise.make[Nothing, Boolean]
          fiber   <- (ZIO.succeed(isPending(deadline)).intoPromise(pending) *> ZIO.never).timeout(deadline).fork
          before  <- pending.await
          _       <- fiber.interrupt
          _       <- awaitCancelled(deadline)
        } yield assertTrue(before)
      },
      test("the deadline is cancelled on another executor than the default one") {
        val completed   = 7007.days
        val interrupted = 7013.days
        ZIO.blocking {
          for {
            pending <- (ZIO.yieldNow *> ZIO.succeed(isPending(completed))).timeout(completed)
            _       <- awaitCancelled(completed)
            started <- Promise.make[Nothing, Boolean]
            fiber   <- (ZIO.succeed(isPending(interrupted)).intoPromise(started) *> ZIO.never).timeout(interrupted).fork
            before  <- started.await
            _       <- fiber.interrupt
            _       <- awaitCancelled(interrupted)
          } yield assertTrue(pending.contains(true), before)
        }
      },
      test("an effect that was ready to go on before its deadline has not timed out, even when no thread was free") {
        ZIO.scoped {
          for {
            threads <-
              ZIO.acquireRelease(ZIO.succeed(Executors.newSingleThreadExecutor()))(t => ZIO.succeed(t.shutdown()))
            executor = Executor.fromJavaExecutor(threads)
            started <- Promise.make[Nothing, Unit]
            ready   <- Promise.make[Nothing, Unit]
            fiber   <- (started.succeed(()) *> ready.await.as(1)).timeout(500.millis).onExecutor(executor).fork
            _       <- started.await
            // Makes the effect ready, then keeps the only thread until the deadline has elapsed.
            _      <- (ready.succeed(()) *> ZIO.succeed(Thread.sleep(700))).onExecutor(executor)
            result <- fiber.join
          } yield assertTrue(result.contains(1))
        }
      },
      test("an effect that ends after its deadline without suspending has timed out") {
        for {
          result <- ZIO.succeed(Thread.sleep(100)).timeout(10.millis)
        } yield assertTrue(result.isEmpty)
      },
      test("the deadline interrupts an effect that never suspends") {
        for {
          result <- ZIO.succeed(Thread.sleep(10)).forever.timeout(50.millis)
        } yield assertTrue(result.isEmpty)
      },
      test("the caller can be interrupted while the effect runs without suspending") {
        val steps = new AtomicInteger
        for {
          started <- Promise.make[Nothing, Unit]
          step     = ZIO.succeed { Thread.sleep(10); steps.incrementAndGet() }
          fiber   <- (started.succeed(()) *> step.forever).timeout(1.hour).fork
          _       <- started.await *> fiber.interrupt
        } yield assertTrue(steps.get < 100)
      },
      test("the effect runs even when the code that started the caller blocks its thread") {
        val done   = new CountDownLatch(1)
        val effect = ZIO.unit.timeout(1.hour) *> ZIO.succeed(done.countDown())
        for {
          completed <- ZIO.succeed {
                         Unsafe.unsafe(implicit unsafe => Runtime.default.unsafe.runOrFork(effect))
                         done.await(3, TimeUnit.SECONDS)
                       }
        } yield assertTrue(completed)
      }
    ) @@ withLiveClock @@ timeout(30.seconds)
}
