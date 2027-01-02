package zio

import zio.Random.RandomLive
import zio.internal.{FiberRuntime, FiberScope}
import zio.metrics.Metric
import zio.test.TestAspect.{nonFlaky, timeout}
import zio.test._

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}

object FiberRuntimeSpec extends ZIOBaseSpec {
  private implicit val unsafe: Unsafe = Unsafe.unsafe

  def spec = suite("FiberRuntimeSpec")(
    suite("whileLoop")(
      test("auto-yields every 10280 operations when no other yielding is performed") {
        ZIO.suspendSucceed {
          val nIters       = 50000
          val nOpsPerYield = 1024 * 10
          val nOps         = new AtomicInteger(0)
          val latch        = Promise.unsafe.make[Nothing, Unit](FiberId.None)
          val supervisor   = new YieldTrackingSupervisor(latch, nOps)
          val f            = ZIO.whileLoop(nOps.getAndIncrement() < nIters)(Exit.unit)(_ => ())
          ZIO
            .withFiberRuntime[Any, Nothing, Unit] { (parentFib, status) =>
              val fiber = ZIO.unsafe.makeChildFiber(Trace.empty, f, parentFib, status.runtimeFlags, FiberScope.global)
              fiber.setFiberRef(FiberRef.currentSupervisor, supervisor)
              fiber.startConcurrently(f)
              latch.await
            }
            .as {
              val yieldedAt = supervisor.yieldedAt
              assertTrue(
                yieldedAt == List(
                  nIters + 1,
                  nOpsPerYield * 4 - 3,
                  nOpsPerYield * 3 - 2,
                  nOpsPerYield * 2 - 1,
                  nOpsPerYield
                )
              )
            }
        }
      },
      test("doesn't auto-yield when effect itself yields") {
        ZIO.suspendSucceed {
          val nIters     = 50000
          val nOps       = new AtomicInteger(0)
          val latch      = Promise.unsafe.make[Nothing, Unit](FiberId.None)
          val supervisor = new YieldTrackingSupervisor(latch, nOps)
          val f =
            ZIO.whileLoop(nOps.getAndIncrement() < nIters)(ZIO.when(nOps.get() % 10000 == 0)(ZIO.yieldNow))(_ => ())
          ZIO
            .withFiberRuntime[Any, Nothing, Unit] { (parentFib, status) =>
              val fiber = ZIO.unsafe.makeChildFiber(Trace.empty, f, parentFib, status.runtimeFlags, FiberScope.global)
              fiber.setFiberRef(FiberRef.currentSupervisor, supervisor)
              fiber.startConcurrently(f)
              latch.await
            }
            .as {
              val yieldedAt = supervisor.yieldedAt
              assertTrue(
                yieldedAt == List(nIters + 1, 50000, 40000, 30000, 20000, 10000)
              )
            }
        }
      }
    ),
    suite("observers")(
      test("removed on uncompleted fiber - bug #10181") {
        val observerCalled = Ref.unsafe.make(false)
        for {
          p     <- Promise.make[Nothing, Unit]
          fiber <- ZIO.never.interruptible.onInterrupt(_ => p.succeedUnit).fork.uninterruptible
          // Add an observer, then remove it while fiber is still running
          _ <- ZIO.succeed {
                 val obs: Exit[Nothing, Unit] => Unit = _ => observerCalled.unsafe.set(true)
                 fiber.unsafe.addObserver(obs)
                 fiber.unsafe.removeObserver(obs)
               }
          _      <- fiber.interruptAsFork(FiberId.None)
          _      <- p.await
          called <- observerCalled.get
        } yield assertTrue(!called)
      } @@ nonFlaky(100) @@ timeout(10.seconds),
      test("notified in the order they subscribed") {
        for {
          latch <- Promise.make[Nothing, Unit]
          done  <- Promise.make[Nothing, Unit]
          fiber <- latch.await.fork
          calls  = new ConcurrentLinkedQueue[Int]()
          // `unsafe.addObserver` goes through the fiber's inbox, so the four observers subscribe in this order before
          // the latch lets the fiber end. The last one completes `done`, so `calls` is complete when `done` is.
          _ <- ZIO.succeed {
                 (1 to 3).foreach { i =>
                   val record: Exit[Nothing, Unit] => Unit = { _ => calls.add(i); () }
                   fiber.unsafe.addObserver(record)
                 }
                 fiber.unsafe.addObserver(_ => done.unsafe.done(Exit.unit))
               }
          _ <- latch.succeedUnit
          _ <- done.await
        } yield assertTrue(Chunk.fromJavaIterable(calls) == Chunk(1, 2, 3))
      } @@ nonFlaky(100) @@ timeout(10.seconds),
      test("a single observer is notified once") {
        ZIO.withFiberRuntime[Any, Nothing, TestResult] { (parent, status) =>
          val effect = ZIO.succeed(42)
          val calls  = new ConcurrentLinkedQueue[Exit[Nothing, Int]]()
          val fiber  = ZIO.unsafe.makeChildFiber(Trace.empty, effect, parent, status.runtimeFlags, FiberScope.global)
          fiber.addObserver { exit => calls.add(exit); () }
          // `start` runs the fiber to its end on this thread, so every call has happened when it returns
          fiber.start(effect)
          ZIO.succeed(assertTrue(Chunk.fromJavaIterable(calls) == Chunk(Exit.succeed(42))))
        }
      }
    ),
    suite("defects that throw again")(
      test("fiber ends when an observer always throws") {
        for {
          latch    <- Promise.make[Nothing, Unit]
          notified <- Promise.make[Nothing, Exit[Nothing, Unit]]
          fiber    <- latch.await.fork
          _ <- ZIO.succeed {
                 fiber.unsafe.addObserver(_ => throw ObserverError)
                 fiber.unsafe.addObserver(exit => notified.unsafe.done(Exit.succeed(exit)))
               }
          _    <- latch.succeed(())
          exit <- notified.await
        } yield assertTrue(exit.causeOption.exists(_.defects == List(ObserverError)))
      } @@ timeout(10.seconds),
      test("fiber ends when its supervisor always throws") {
        ZIO.withFiberRuntime[Any, Nothing, TestResult] { (parentFib, status) =>
          val flags = RuntimeFlags.enable(status.runtimeFlags)(RuntimeFlag.OpSupervision)
          val f     = ZIO.yieldNow.as(1)
          val fiber = ZIO.unsafe.makeChildFiber(Trace.empty, f, parentFib, flags, FiberScope.global)
          fiber.setFiberRef(FiberRef.currentSupervisor, new ThrowingSupervisor)
          fiber.startConcurrently(f)
          fiber.await.map(exit => assertTrue(exit.causeOption.exists(_.defects == List(SupervisorError))))
        }
      } @@ timeout(10.seconds),
      test("fatal error while collecting the context of a failure is reported") {
        val fatal    = new OutOfMemoryError("fatal")
        val reported = new AtomicReference[Throwable]
        val annotations = new Map.WithDefault[String, String](Map.empty, identity) {
          override def isEmpty: Boolean = throw fatal
        }
        val io = FiberRef.currentReportFatal.locally { t =>
          reported.set(t)
          throw ReportedError
        }(FiberRef.currentLogAnnotations.locally(annotations)(ZIO.succeed(throw ObserverError)))

        ZIO.succeed {
          // Catches everything: a fatal error that escaped would end the test JVM
          val thrown =
            try {
              Runtime.default.unsafe.run(io)
              null
            } catch { case t: Throwable => t }
            finally FiberRuntime.catastrophicFailure.set(false)

          assertTrue(thrown eq ReportedError, reported.get eq fatal)
        }
      } @@ timeout(10.seconds)
    ),
    suite("async")(
      test("async callback after interruption is ignored") {
        ZIO.suspendSucceed {
          val executed = Ref.unsafe.make(0)
          val cb       = Ref.unsafe.make[Option[ZIO[Any, Nothing, Unit] => Unit]](None)
          val latch    = Promise.unsafe.make[Nothing, Unit](FiberId.None)
          val async = ZIO.async[Any, Nothing, Unit] { k =>
            cb.unsafe.set(Some(k))
            latch.unsafe.done(Exit.unit)
          }
          val increment = executed.update(_ + 1)
          for {
            fiber          <- async.fork
            _              <- latch.await
            exit           <- fiber.interrupt
            callback       <- cb.get.some
            state1         <- fiber.poll
            _              <- ZIO.succeed(callback(increment))
            state2         <- fiber.poll
            executedBefore <- executed.get
            _              <- ZIO.succeed(callback(increment))
            state3         <- fiber.poll
            executedAfter  <- executed.get
          } yield assertTrue(
            state1 == Some(exit),
            state2 == Some(exit),
            state3 == Some(exit),
            executedBefore == 0,
            executedAfter == 0,
            exit.isInterrupted
          )
        }
      } @@ TestAspect.nonFlaky(10)
    ),
    suite("runtime metrics")(
      test("Failures are counted once for the fiber that caused them and exits are not") {
        val nullErrors = ZIO.foreachParDiscard(1 to 2)(_ => ZIO.attempt(throw new NullPointerException))

        val customErrors =
          ZIO.foreachParDiscard(1 to 5)(_ => ZIO.fail("Custom application error"))

        val exitErrors =
          ZIO.foreachParDiscard(1 to 5)(_ => Exit.fail(new IllegalArgumentException("Foo")))

        (nullErrors <&> exitErrors <&> customErrors).uninterruptible
          .foldCauseZIO(
            _ =>
              Metric.runtime.fiberFailureCauses.value
                .map(_.occurrences)
                // NOTE: Fibers in foreachParDiscard register metrics at the very end of the fiber's life which might be after we check them
                // so we might need to retry until they are registered
                .repeatUntil { oc =>
                  oc.size >= 2 &&
                  oc.getOrElse("java.lang.String", 0L) >= 5L &&
                  oc.getOrElse("java.lang.NullPointerException", 0L) >= 2L
                }
                .map { oc =>
                  assertTrue(
                    oc.size == 2,
                    oc.get("java.lang.String").contains(5),
                    oc.get("java.lang.NullPointerException").contains(2)
                  )
                },
            _ => ZIO.succeed(assertNever("Effect did not fail"))
          )
          .provide(Runtime.enableRuntimeMetrics) @@
          // Need to tag them to extract metrics from this specific effect
          ZIOAspect.tagged("FiberRuntimeSpec" -> RandomLive.unsafe.nextString(20))
      } @@ nonFlaky(1000) @@ timeout(10.seconds),
      test("A defect is counted for the fiber that died, not for the one that joined it") {
        val fiber = ZIO.die(new IllegalStateException("boom")).fork.flatMap(_.join)
        val count = for {
          _ <- fiber.fork.flatMap(_.await)
          // The fiber can update its metrics after `await` returns
          causes <- Metric.runtime.fiberFailureCauses.value.map(_.occurrences).repeatUntil(_.nonEmpty)
        } yield assertTrue(causes == Map("java.lang.IllegalStateException" -> 1L))
        count.provide(Runtime.enableRuntimeMetrics) @@ ZIOAspect.tagged("FiberRuntimeSpec" -> "defect")
      } @@ timeout(10.seconds),
      test("A failure and the defect of its finalizer are both counted") {
        val fiber = ZIO.fail("error").ensuring(ZIO.die(new IllegalStateException("boom")))
        val count = for {
          _ <- fiber.fork.flatMap(_.await)
          // The fiber can update its metrics after `await` returns
          causes <- Metric.runtime.fiberFailureCauses.value.map(_.occurrences).repeatUntil(_.size == 2)
        } yield assertTrue(causes == Map("java.lang.String" -> 1L, "java.lang.IllegalStateException" -> 1L))
        count.provide(Runtime.enableRuntimeMetrics) @@ ZIOAspect.tagged("FiberRuntimeSpec" -> "failure and finalizer")
      } @@ timeout(10.seconds),
      test("The two sides of a parallel cause are both counted") {
        val fiber = ZIO.failCause(Cause.fail("error") && Cause.die(new IllegalStateException("boom")))
        val count = for {
          _ <- fiber.fork.flatMap(_.await)
          // The fiber can update its metrics after `await` returns
          causes <- Metric.runtime.fiberFailureCauses.value.map(_.occurrences).repeatUntil(_.size == 2)
        } yield assertTrue(causes == Map("java.lang.String" -> 1L, "java.lang.IllegalStateException" -> 1L))
        count.provide(Runtime.enableRuntimeMetrics) @@ ZIOAspect.tagged("FiberRuntimeSpec" -> "parallel cause")
      } @@ timeout(10.seconds),
      test("A fiber that interrupts itself is counted as failed") {
        val count = for {
          _ <- ZIO.interrupt.fork.flatMap(_.await)
          // The fiber can update its metrics after `await` returns
          failures <- Metric.runtime.fiberFailures.value.map(_.count).repeatUntil(_ > 0)
        } yield assertTrue(failures == 1.0)
        count.provide(Runtime.enableRuntimeMetrics) @@ ZIOAspect.tagged("FiberRuntimeSpec" -> "interruption")
      } @@ timeout(10.seconds)
    )
  )

  private object ObserverError   extends Exception
  private object SupervisorError extends Exception
  private object ReportedError   extends Exception

  /**
   * Lets the first operation through, so that the fiber has a stack frame when
   * the supervisor starts throwing.
   */
  private final class ThrowingSupervisor extends Supervisor[Unit] {
    private val nOps = new AtomicInteger(0)

    def value(implicit trace: Trace): UIO[Unit] = ZIO.unit

    def onStart[R, E, A](
      environment: ZEnvironment[R],
      effect: ZIO[R, E, A],
      parent: Option[Fiber.Runtime[Any, Any]],
      fiber: Fiber.Runtime[E, A]
    )(implicit unsafe: Unsafe): Unit = ()

    def onEnd[R, E, A](value: Exit[E, A], fiber: Fiber.Runtime[E, A])(implicit unsafe: Unsafe): Unit = ()

    override def onEffect[E, A](fiber: Fiber.Runtime[E, A], effect: ZIO[_, _, _])(implicit unsafe: Unsafe): Unit =
      if (nOps.getAndIncrement() > 0) throw SupervisorError
  }

  private final class YieldTrackingSupervisor(
    latch: Promise[Nothing, Unit],
    nOps: AtomicInteger
  ) extends Supervisor[Unit] {
    @volatile var yieldedAt           = List.empty[Int]
    @volatile private var onEndCalled = false

    def value(implicit trace: Trace): UIO[Unit] = ZIO.unit

    def onStart[R, E, A](
      environment: ZEnvironment[R],
      effect: ZIO[R, E, A],
      parent: Option[Fiber.Runtime[Any, Any]],
      fiber: Fiber.Runtime[E, A]
    )(implicit unsafe: Unsafe): Unit = ()

    override def onEnd[R, E, A](value: Exit[E, A], fiber: Fiber.Runtime[E, A])(implicit unsafe: Unsafe): Unit = {
      onEndCalled = true
      ()
    }

    override def onSuspend[E, A](fiber: Fiber.Runtime[E, A])(implicit unsafe: Unsafe): Unit = {
      yieldedAt ::= nOps.get()
      if (onEndCalled) latch.unsafe.done(Exit.unit) // onEnd gets called before onSuspend
      ()
    }
  }

}
