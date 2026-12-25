package zio

import zio.test.TestAspect.{timeout, withLiveClock}
import zio.test._

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.{Delayed, ScheduledThreadPoolExecutor, TimeUnit}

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
      }
    ) @@ withLiveClock @@ timeout(30.seconds)
}
