package zio.test.environment

import zio._
import zio.test.Assertion._
import zio.test.TestAspect.{nonFlaky, timeout, parallelN}
import zio.test.{Live, TestClock, ZIOBaseSpec, assert, assertCompletes}

import java.time.Instant
import java.util.concurrent.TimeUnit

object TestClockSpecJVM extends ZIOBaseSpec {

  /**
   * Moves the `TestClock` to `seconds`, one registered sleep at a time.
   *
   * The tasks of `asScheduledExecutorService` run on executor threads, which
   * the `TestClock` can't see: right after a sleep wakes, the task's next sleep
   * may not be registered yet, and a single `TestClock.adjust` can move past
   * it. Waiting for the next sleep to be registered before each step avoids
   * that race.
   */
  def advanceTo(seconds: Long): UIO[Unit] = {
    val end = Instant.ofEpochSecond(seconds)

    def nextSleep: UIO[Instant] =
      TestClock.sleeps.flatMap { sleeps =>
        if (sleeps.isEmpty) Live.live(ZIO.sleep(1.millis)) *> nextSleep
        else ZIO.succeed(sleeps.minBy(_.toEpochMilli))
      }

    nextSleep.flatMap { next =>
      if (next.isAfter(end)) TestClock.setTime(end)
      else TestClock.setTime(next) *> advanceTo(seconds)
    }
  }

  def spec =
    suite("TestClockSpecJVM")(
      suite("asScheduledExecutorService")(
        test("schedules tasks at fixed rate correctly") {
          for {
            runtime                 <- ZIO.runtime[Any]
            ref                     <- Ref.make[List[Long]](List.empty)
            clock                   <- ZIO.clock
            scheduler               <- ZIO.blocking(Clock.scheduler)
            scheduledExecutorService = scheduler.asScheduledExecutorService
            _ <- ZIO.succeed {
                   scheduledExecutorService.scheduleAtFixedRate(
                     new Runnable {
                       def run(): Unit =
                         Unsafe.unsafe { implicit unsafe =>
                           runtime.unsafe.run {
                             clock.sleep(2.seconds) *>
                               clock.currentTime(TimeUnit.SECONDS).flatMap(now => ref.update(now :: _))
                           }.getOrThrowFiberFailure()
                         }
                     },
                     3,
                     5,
                     TimeUnit.SECONDS
                   )
                 }
            _      <- advanceTo(25)
            values <- ref.get
          } yield assert(values.reverse)(equalTo(List(5L, 10L, 15L, 20L, 25L)))
        },
        test("does not allow tasks to pile up") {
          for {
            runtime                 <- ZIO.runtime[Any]
            ref                     <- Ref.make[List[Long]](List.empty)
            clock                   <- ZIO.clock
            scheduler               <- ZIO.blocking(Clock.scheduler)
            scheduledExecutorService = scheduler.asScheduledExecutorService
            _ <- ZIO.succeed {
                   scheduledExecutorService.scheduleAtFixedRate(
                     new Runnable {
                       def run(): Unit =
                         Unsafe.unsafe { implicit unsafe =>
                           runtime.unsafe.run {
                             clock.sleep(5.seconds) *>
                               clock.currentTime(TimeUnit.SECONDS).flatMap(now => ref.update(now :: _))
                           }.getOrThrowFiberFailure()
                         }
                     },
                     3,
                     2,
                     TimeUnit.SECONDS
                   )
                 }
            _      <- advanceTo(28)
            values <- ref.get
          } yield assert(values.reverse)(equalTo(List(8L, 13L, 18L, 23L, 28L)))
        },
        test("schedules tasks with fixed delay correctly") {
          for {
            runtime                 <- ZIO.runtime[Any]
            ref                     <- Ref.make[List[Long]](List.empty)
            clock                   <- ZIO.clock
            scheduler               <- ZIO.blocking(Clock.scheduler)
            scheduledExecutorService = scheduler.asScheduledExecutorService
            _ <- ZIO.succeed {
                   scheduledExecutorService.scheduleWithFixedDelay(
                     new Runnable {
                       def run(): Unit =
                         Unsafe.unsafe { implicit unsafe =>
                           runtime.unsafe.run {
                             clock.sleep(2.seconds) *>
                               clock.currentTime(TimeUnit.SECONDS).flatMap(now => ref.update(now :: _))
                           }.getOrThrowFiberFailure()
                         }
                     },
                     3,
                     5,
                     TimeUnit.SECONDS
                   )
                 }
            _      <- advanceTo(33)
            values <- ref.get
          } yield assert(values.reverse)(equalTo(List(5L, 12L, 19L, 26L, 33L)))
        },
        test("allows scheduled tasks to be interrupted") {
          for {
            runtime                 <- ZIO.runtime[Any]
            ref                     <- Ref.make[List[Long]](List.empty)
            clock                   <- ZIO.clock
            scheduler               <- ZIO.blocking(Clock.scheduler)
            scheduledExecutorService = scheduler.asScheduledExecutorService
            promise                 <- Promise.make[Nothing, Unit]
            future <- ZIO.succeed {
                        scheduledExecutorService.scheduleAtFixedRate(
                          new Runnable {
                            def run(): Unit =
                              Unsafe.unsafe { implicit unsafe =>
                                runtime.unsafe.run {
                                  (promise.succeed(()) *> clock.sleep(2.seconds) *>
                                    clock.currentTime(TimeUnit.SECONDS).flatMap(now => ref.update(now :: _)))
                                }.getOrThrowFiberFailure()
                              }
                          },
                          3,
                          5,
                          TimeUnit.SECONDS
                        )
                      }
            _      <- TestClock.adjust(3.seconds)
            _      <- promise.await
            _      <- TestClock.adjust(4.seconds)
            _      <- ZIO.succeed(future.cancel(false))
            _      <- TestClock.adjust(11.seconds)
            values <- ref.get
          } yield assert(values.reverse)(equalTo(List(5L)))
        }
      ),
      suite("adjust")(
        test("is thread safe") {
          (TestClock.adjust(1.second) &> TestClock.adjust(1.second)).as(assertCompletes)
        } @@ timeout(10.seconds)
      )
    ) @@ nonFlaky(10) @@ parallelN(2)
}
