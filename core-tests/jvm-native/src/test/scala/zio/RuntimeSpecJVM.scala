package zio

import zio.test._

import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import scala.concurrent.{Await, ExecutionContext}
import scala.concurrent.duration.SECONDS

object RuntimeSpecJVM extends ZIOBaseSpec {
  def spec =
    suite("RuntimeSpecJVM")(
      test("Runtime.unsafe.run doesn't deadlock when run within a fiber") {
        val rtm                     = Runtime.default.unsafe
        implicit val unsafe: Unsafe = Unsafe.unsafe
        val promise                 = Promise.unsafe.make[Nothing, Unit](FiberId.None)
        val effects                 = List.fill(50)(ZIO.succeed(rtm.run(ZIO.yieldNow *> promise.await)))

        for {
          f <- ZIO.collectAllPar(effects).forkDaemon
          _ <- ZIO.yieldNow
          _ <- promise.succeed(())
          _ <- f.join
        } yield assertCompletes
      } @@ TestAspect.timeout(5.seconds) @@ TestAspect.nonFlaky,
      test("ZScheduler supports scala.concurrent.blocking and scala.concurrent.Await") {
        val promise = scala.concurrent.Promise[Unit]()
        val latch   = new CountDownLatch(50)
        val effects = List.fill(50)(ZIO.succeed {
          latch.countDown()
          // Await uses `blocking` underneath
          Await.result(promise.future, scala.concurrent.duration.Duration(5, SECONDS))
        })

        for {
          f <- ZIO.collectAllPar(effects).forkDaemon
          _ <- ZIO.attemptBlocking(latch.await())
          _ <- ZIO.succeed(promise.trySuccess(()))
          _ <- f.join
        } yield assertCompletes
      } @@ TestAspect.timeout(15.seconds) @@ TestAspect.nonFlaky,
      test("ZScheduler supports scala.concurrent.blocking") {
        val promise = scala.concurrent.Promise[Unit]()
        val latch   = new CountDownLatch(50)
        val effects = List.fill(50)(ZIO.succeed {
          scala.concurrent.blocking {
            latch.countDown()
            latch.await()
            while (!promise.isCompleted) {
              Thread.sleep(0L, 10)
            }
          }
        })

        for {
          f <- ZIO.collectAllPar(effects).forkDaemon
          _ <- ZIO.attemptBlocking(latch.await())
          _ <- ZIO.succeed(promise.trySuccess(()))
          _ <- f.join
        } yield assertCompletes
      } @@ TestAspect.timeout(15.seconds) @@ TestAspect.nonFlaky,
      test("Runtime.unsafe.runOrFork continues after a yield when the calling code blocks its thread") {
        val done   = new CountDownLatch(1)
        val effect = ZIO.yieldNow *> ZIO.succeed(done.countDown())
        for {
          completed <- ZIO.succeed {
                         Unsafe.unsafe(implicit unsafe => Runtime.default.unsafe.runOrFork(effect))
                         done.await(3, TimeUnit.SECONDS)
                       }
        } yield assertTrue(completed)
      },
      test("Runtime.unsafe.runOrFork continues a long effect when the calling code blocks its thread") {
        val done   = new CountDownLatch(1)
        val effect = ZIO.unit.repeatN(100000) *> ZIO.succeed(done.countDown())
        for {
          completed <- ZIO.succeed {
                         Unsafe.unsafe(implicit unsafe => Runtime.default.unsafe.runOrFork(effect))
                         done.await(3, TimeUnit.SECONDS)
                       }
        } yield assertTrue(completed)
      },
      test(
        "Runtime.unsafe.runOrFork interrupts a fiber whose finalizer uses timeout when the calling code blocks its thread"
      ) {
        val done = new CountDownLatch(1)
        for {
          fiber <- ZIO.never.onInterrupt(ZIO.unit.timeout(1.hour)).fork
          _     <- fiber.status.repeatUntil(_.isSuspended)
          effect = fiber.interrupt *> ZIO.succeed(done.countDown())
          completed <- ZIO.succeed {
                         Unsafe.unsafe(implicit unsafe => Runtime.default.unsafe.runOrFork(effect))
                         done.await(30, TimeUnit.SECONDS)
                       }
        } yield assertTrue(completed)
      } @@ TestAspect.withLiveClock,
      test(
        "Runtime.unsafe.runOrFork interrupts a fiber whose finalizer yields when the calling code blocks its thread"
      ) {
        val done = new CountDownLatch(1)
        for {
          fiber <- ZIO.never.onInterrupt(ZIO.yieldNow).fork
          _     <- fiber.status.repeatUntil(_.isSuspended)
          effect = fiber.interrupt *> ZIO.succeed(done.countDown())
          completed <- ZIO.succeed {
                         Unsafe.unsafe(implicit unsafe => Runtime.default.unsafe.runOrFork(effect))
                         done.await(30, TimeUnit.SECONDS)
                       }
        } yield assertTrue(completed)
      } @@ TestAspect.withLiveClock,
      test(
        "Runtime.unsafe.runOrFork interrupts a fiber of another scheduler when the calling code blocks its thread"
      ) {
        val done     = new CountDownLatch(1)
        val executor = Unsafe.unsafe(implicit unsafe => Executor.makeDefault(autoBlocking = false))
        for {
          fiber <- ZIO.never.onInterrupt(ZIO.yieldNow).onExecutor(executor).fork
          _     <- fiber.status.repeatUntil(_.isSuspended)
          effect = fiber.interrupt *> ZIO.succeed(done.countDown())
          completed <- ZIO.succeed {
                         Unsafe.unsafe(implicit unsafe => Runtime.default.unsafe.runOrFork(effect))
                         done.await(30, TimeUnit.SECONDS)
                       }
        } yield assertTrue(completed)
      } @@ TestAspect.withLiveClock,
      test("Runtime.unsafe.runOrFork returns the result of an interruption when no finalizer yields") {
        for {
          fiber  <- ZIO.never.fork
          _      <- fiber.status.repeatUntil(_.isSuspended)
          result <- ZIO.succeed(Unsafe.unsafe(implicit unsafe => Runtime.default.unsafe.runOrFork(fiber.interrupt)))
        } yield assertTrue(result.isRight)
      } @@ TestAspect.withLiveClock,
      test("Runtime.unsafe.runOrFork lets another thread run the next task of this thread, only once") {
        val runs = new AtomicInteger(0)
        val ran  = new CountDownLatch(1)
        val task = new Runnable {
          def run(): Unit = {
            runs.incrementAndGet()
            ran.countDown()
          }
        }
        for {
          completed <- ZIO.succeed {
                         Unsafe.unsafe { implicit unsafe =>
                           Runtime.defaultExecutor.submitAndYield(task)
                           Runtime.default.unsafe.runOrFork(ZIO.unit)
                         }
                         ran.await(30, TimeUnit.SECONDS)
                       }
          _ <- ZIO.sleep(100.millis)
        } yield assertTrue(completed, runs.get == 1)
      } @@ TestAspect.withLiveClock,
      test(
        "Fiber#interrupt runs a finalizer to its end when the interrupting fiber is interrupted and blocks its thread"
      ) {
        val done = new CountDownLatch(1)
        for {
          interrupter <- Promise.make[Nothing, Fiber[Nothing, Any]]
          completed   <- Promise.make[Nothing, Boolean]
          finalizer =
            interrupter.await.flatMap(_.interruptFork) *> ZIO.unit.timeout(1.hour) *> ZIO.succeed(done.countDown())
          fiber        <- ZIO.never.onInterrupt(finalizer).fork
          _            <- fiber.status.repeatUntil(_.isSuspended)
          block         = ZIO.succeed(done.await(30, TimeUnit.SECONDS)).flatMap(completed.succeed(_))
          interrupting <- (interrupter.await *> fiber.interrupt).onInterrupt(block).fork
          _            <- interrupter.succeed(interrupting)
          result       <- completed.await
        } yield assertTrue(result)
      } @@ TestAspect.withLiveClock,
      test(
        "Fiber#interrupt resumes the caller of a timeout whose effect runs on an executor that uses the calling thread"
      ) {
        val done = new CountDownLatch(1)
        val sameThread = Executor.fromExecutionContext(new ExecutionContext {
          def execute(task: Runnable): Unit             = task.run()
          def reportFailure(throwable: Throwable): Unit = throw throwable
        })
        for {
          fiber     <- ZIO.never.onExecutor(sameThread).timeout(1.hour).onExit(_ => ZIO.succeed(done.countDown())).fork
          children  <- fiber.children.repeatUntil(_.nonEmpty)
          child      = children.head
          _         <- child.status.repeatUntil(_.isSuspended)
          _         <- fiber.status.repeatUntil(_.isSuspended)
          _         <- child.interrupt
          completed <- ZIO.succeed(done.await(30, TimeUnit.SECONDS))
        } yield assertTrue(completed)
      } @@ TestAspect.withLiveClock,
      test("Fiber#interrupt resumes the caller of a timeout when the interrupting fiber then blocks its thread") {
        val done = new CountDownLatch(1)
        for {
          fiber     <- ZIO.never.timeout(1.hour).onExit(_ => ZIO.succeed(done.countDown())).fork
          children  <- fiber.children.repeatUntil(_.nonEmpty)
          child      = children.head
          _         <- child.status.repeatUntil(_.isSuspended)
          _         <- fiber.status.repeatUntil(_.isSuspended)
          _         <- child.interrupt
          completed <- ZIO.succeed(done.await(30, TimeUnit.SECONDS))
        } yield assertTrue(completed)
      } @@ TestAspect.withLiveClock,
      test("Runtime.unsafe.run passes host thread's interruption to fork and waits for fork interruption to finish") {
        val rtm                     = Runtime.default.unsafe
        implicit val unsafe: Unsafe = Unsafe.unsafe
        val started                 = Promise.unsafe.make[Nothing, Unit](FiberId.None)
        val interrupted             = Promise.unsafe.make[Nothing, Unit](FiberId.None)
        val proceedInterrupt        = Promise.unsafe.make[Nothing, Unit](FiberId.None)
        val threadExited            = Promise.unsafe.make[Nothing, Unit](FiberId.None)
        val effect =
          ZIO.uninterruptibleMask(restore =>
            ZIO.yieldNow *> started.succeed(())
              *> restore(ZIO.never).onInterrupt {
                interrupted.succeed(()) *>
                  proceedInterrupt.await
              }
          )
        val threadWasBlockedUntilFinalizationDone = new AtomicReference[Boolean]()

        val thread = new Thread(() =>
          try {
            val _ = rtm.run(effect)
          } finally {
            threadWasBlockedUntilFinalizationDone.set(proceedInterrupt.unsafe.isDone)
            threadExited.unsafe.succeed(())
            ()
          }
        )
        thread.setUncaughtExceptionHandler((_, _) => ())

        for {
          _ <- ZIO.attempt(thread.start())
          _ <- started.await
          _ <- ZIO.attempt(thread.interrupt())
          _ <- interrupted.await
          _ <- proceedInterrupt.succeed(())
          _ <- threadExited.await
          r <- ZIO.succeed(threadWasBlockedUntilFinalizationDone.get())
        } yield assertTrue(r)
      } @@ TestAspect.timeout(10.seconds) @@ TestAspect.nonFlaky(5)
    ) @@ TestAspect.sequential
}
