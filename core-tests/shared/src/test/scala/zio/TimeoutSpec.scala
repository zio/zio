package zio

import zio.internal.ExecutionMetrics
import zio.test.TestAspect.{exceptJS, nonFlaky, withLiveClock}
import zio.test._

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}

object TimeoutSpec extends ZIOBaseSpec {

  def spec =
    suite("TimeoutSpec")(
      suite("live clock")(
        test("the effect runs in one child fiber, which has ended when the caller is interrupted") {
          val supervisor = new StartedFibers
          for {
            started <- Promise.make[Nothing, Unit]
            fiber   <- (started.succeed(()) *> ZIO.never).timeout(1.hour).supervised(supervisor).fork
            _       <- started.await *> fiber.interrupt
          } yield assertTrue(supervisor.started.get == 1, supervisor.running.isEmpty)
        },
        test("a failure or a defect of the effect is the result") {
          val defect = new RuntimeException("defect")
          for {
            failed <- ZIO.fail("failure").timeout(1.hour).exit
            died   <- ZIO.die(defect).timeout(1.hour).exit
          } yield assertTrue(failed == Exit.fail("failure"), died.causeOption.flatMap(_.dieOption).contains(defect))
        },
        test("an exception thrown by the function applied to the result is a defect") {
          val defect = new RuntimeException("defect")
          for {
            exit <- ZIO.succeed(1).timeoutTo(0)(_ => throw defect)(1.hour).exit
          } yield assertTrue(exit.causeOption.flatMap(_.dieOption).contains(defect))
        },
        test("an exception thrown by the duration is a defect") {
          val defect = new RuntimeException("defect")
          for {
            exit <- ZIO.never.timeout(throw defect).exit
          } yield assertTrue(exit.causeOption.flatMap(_.dieOption).contains(defect))
        },
        test("the duration is evaluated once") {
          val evaluations = new AtomicInteger
          for {
            _ <- ZIO.yieldNow.timeout { evaluations.incrementAndGet(); 1.hour }
          } yield assertTrue(evaluations.get == 1)
        },
        test("the caller is what interrupts the effect when the deadline elapses") {
          for {
            caller       <- ZIO.fiberId
            interruptors <- Promise.make[Nothing, Set[FiberId]]
            result       <- ZIO.never.onInterrupt(ids => interruptors.succeed(ids)).timeout(10.millis)
            ids          <- interruptors.await
          } yield assertTrue(result.isEmpty, ids == Set[FiberId](caller))
        },
        test("the finalizers of the effect have run, and their FiberRef changes are kept, when the deadline elapses") {
          for {
            ref    <- FiberRef.make(0)
            result <- ZIO.never.onInterrupt(ZIO.sleep(20.millis) *> ref.set(1)).timeout(10.millis)
            value  <- ref.get
          } yield assertTrue(result.isEmpty, value == 1)
        },
        test("the FiberRef changes of the effect are kept when it completes before the deadline") {
          for {
            ref    <- FiberRef.make(0)
            result <- ref.set(1).as("done").timeout(1.hour)
            value  <- ref.get
          } yield assertTrue(result.contains("done"), value == 1)
        },
        test("the deadline does nothing when it elapses after the effect has completed") {
          val executor = new CountingExecutor
          for {
            _     <- ZIO.unit.timeout(50.millis).onExecutor(executor)
            before = executor.submitted.get
            _     <- ZIO.sleep(100.millis)
          } yield assertTrue(before > 0, executor.submitted.get == before)
        },
        test("a fiber forked by the effect is a child of the caller, so it outlives the effect") {
          for {
            forked <- ZIO.never.fork.timeout(1.hour).someOrFailException
            exit   <- forked.poll
            _      <- forked.interrupt
          } yield assertTrue(exit.isEmpty)
        },
        test("an uninterruptible effect runs to its end even when the deadline elapses at once") {
          val runs = new AtomicInteger
          for {
            _ <- ZIO.uninterruptible(ZIO.succeed(runs.incrementAndGet()).timeout(1.nano)).repeatN(99)
          } yield assertTrue(runs.get == 100)
        },
        test("an uninterruptible effect that succeeds after its deadline has timed out") {
          for {
            result <- ZIO.uninterruptible(ZIO.sleep(50.millis).timeout(10.millis))
          } yield assertTrue(result.isEmpty)
        },
        test("a zero or negative duration doesn't start the effect") {
          val runs = new AtomicInteger
          for {
            _     <- ZIO.succeed(runs.incrementAndGet()).timeout(Duration.Zero).repeatN(99)
            zero   = runs.getAndSet(0)
            _     <- ZIO.succeed(runs.incrementAndGet()).timeout((-1).second).repeatN(99)
            never <- ZIO.never.timeout(Duration.Zero)
          } yield assertTrue(zero == 0, runs.get == 0, never.isEmpty)
        },
        test("a zero duration doesn't fork a fiber") {
          val supervisor = new StartedFibers
          for {
            result <- ZIO.succeed(1).timeout(Duration.Zero).supervised(supervisor)
          } yield assertTrue(result.isEmpty, supervisor.started.get == 0)
        },
        test("with a zero duration in an uninterruptible region, the fallback is evaluated after the effect") {
          val ended = new AtomicBoolean(false)
          for {
            result <- (ZIO.yieldNow *> ZIO.succeed(ended.set(true)))
                        .timeoutTo(ended.get)(_ => false)(Duration.Zero)
                        .uninterruptible
          } yield assertTrue(result)
        },
        test("with a zero duration in an uninterruptible region, the fibers that the effect forks stay alive") {
          for {
            forked <- Promise.make[Nothing, Fiber[Nothing, Nothing]]
            _      <- ZIO.never.interruptible.fork.flatMap(forked.succeed(_)).timeout(Duration.Zero).uninterruptible
            fiber  <- forked.await
            exit   <- fiber.poll
            _      <- fiber.interrupt
          } yield assertTrue(exit.isEmpty)
        },
        test("deeply nested timeouts are stack safe") {
          val nested = (0 until 10000).foldLeft[UIO[Any]](ZIO.unit)((effect, _) => effect.timeout(1.hour))
          nested.as(assertCompletes)
        },
        test("the caller's finalizer can release the finalizer of the effect") {
          for {
            started  <- Promise.make[Nothing, Unit]
            released <- Promise.make[Nothing, Unit]
            fiber <- (started.succeed(()) *> ZIO.never)
                       .onInterrupt(released.await)
                       .timeout(1.hour)
                       .ensuring(released.succeed(()))
                       .fork
            _ <- started.await *> fiber.interrupt
          } yield assertCompletes
        },
        test("a deadline that elapses as the effect completes or as the caller is interrupted leaves no fiber") {
          val supervisor = new StartedFibers
          for {
            fiber <- ZIO.sleep(100.micros).timeout(100.micros).supervised(supervisor).fork
            _     <- ZIO.sleep(100.micros) *> fiber.interrupt
          } yield assertTrue(supervisor.running.isEmpty)
        } @@ exceptJS(nonFlaky(1000))
      ) @@ withLiveClock,
      suite("other clocks")(
        test("TestClock triggers the deadline") {
          for {
            fiber  <- ZIO.never.timeout(10.seconds).fork
            _      <- TestClock.adjust(9.seconds)
            early  <- fiber.poll
            _      <- TestClock.adjust(1.second)
            result <- fiber.join
          } yield assertTrue(early.isEmpty, result.isEmpty)
        },
        test("the deadline uses `sleep` of a custom clock, not its `scheduler`") {
          for {
            slept  <- Promise.make[Nothing, Duration]
            clock   = new ClockWithSleep(duration => slept.succeed(duration).unit)
            result <- ZIO.withClock(clock)(ZIO.never.timeout(1.hour))
            value  <- slept.await
          } yield assertTrue(result.isEmpty, value == 1.hour)
        }
      )
    )

  /**
   * Tracks the fibers started, not the caller, which may end while it has this
   * supervisor.
   */
  private final class StartedFibers extends Supervisor[Unit] {
    val started = new AtomicInteger
    val running = ConcurrentHashMap.newKeySet[FiberId]()

    def value(implicit trace: Trace): UIO[Unit] = ZIO.unit

    def onStart[R, E, A](
      environment: ZEnvironment[R],
      effect: ZIO[R, E, A],
      parent: Option[Fiber.Runtime[Any, Any]],
      fiber: Fiber.Runtime[E, A]
    )(implicit unsafe: Unsafe): Unit = {
      started.incrementAndGet()
      running.add(fiber.id)
      ()
    }

    def onEnd[R, E, A](value: Exit[E, A], fiber: Fiber.Runtime[E, A])(implicit unsafe: Unsafe): Unit = {
      running.remove(fiber.id)
      ()
    }
  }

  /** Counts its tasks. A deadline that elapses submits one. */
  private final class CountingExecutor extends Executor {
    val submitted = new AtomicInteger

    def metrics(implicit unsafe: Unsafe): Option[ExecutionMetrics] = None

    def submit(runnable: Runnable)(implicit unsafe: Unsafe): Boolean = {
      submitted.incrementAndGet()
      Runtime.defaultExecutor.submit(runnable)
    }
  }

  private final class ClockWithSleep(onSleep: Duration => UIO[Unit]) extends Clock {
    import java.time.temporal.ChronoUnit
    import java.time.{Instant, LocalDateTime, OffsetDateTime}
    import java.util.concurrent.TimeUnit

    private val live = Clock.ClockLive

    def currentTime(unit: => TimeUnit)(implicit trace: Trace): UIO[Long] = live.currentTime(unit)
    def currentTime(unit: => ChronoUnit)(implicit trace: Trace, d: DummyImplicit): UIO[Long] =
      live.currentTime(unit)
    def currentDateTime(implicit trace: Trace): UIO[OffsetDateTime]    = live.currentDateTime
    def instant(implicit trace: Trace): UIO[Instant]                   = live.instant
    def javaClock(implicit trace: Trace): UIO[java.time.Clock]         = live.javaClock
    def localDateTime(implicit trace: Trace): UIO[LocalDateTime]       = live.localDateTime
    def nanoTime(implicit trace: Trace): UIO[Long]                     = live.nanoTime
    def scheduler(implicit trace: Trace): UIO[Scheduler]               = live.scheduler
    def sleep(duration: => Duration)(implicit trace: Trace): UIO[Unit] = onSleep(duration)
  }
}
