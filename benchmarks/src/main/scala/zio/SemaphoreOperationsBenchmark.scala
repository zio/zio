package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import org.openjdk.jmh.infra.Blackhole
import zio.BenchmarkUtil._

import java.util.concurrent.TimeUnit

/**
 * One fiber, so no fiber ever waits: what every `withPermit` pays when a permit
 * is free, as in `Ref.Synchronized` and in `mapZIOPar` when the workers keep
 * up.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Measurement(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Fork(3)
class SemaphoreUncontendedBenchmark {

  val ops: Int = 1000

  @Benchmark
  def withPermit(): Unit =
    unsafeRun(Semaphore.make(1L).flatMap(sem => repeat(ops)(sem.withPermit(ZIO.unit))))

  @Benchmark
  def withPermits(): Unit =
    unsafeRun(Semaphore.make(4L).flatMap(sem => repeat(ops)(sem.withPermits(3L)(ZIO.unit))))

  @Benchmark
  def tryWithPermit(): Unit =
    unsafeRun(Semaphore.make(1L).flatMap(sem => repeat(ops)(sem.tryWithPermit(ZIO.unit))))

  @Benchmark
  def withPermitScoped(): Unit =
    unsafeRun(Semaphore.make(1L).flatMap(sem => repeat(ops)(ZIO.scoped(sem.withPermitScoped))))

  @Benchmark
  def refSynchronizedUpdateZIO(): Unit =
    unsafeRun(Ref.Synchronized.make(0).flatMap(ref => repeat(ops)(ref.updateZIO(n => ZIO.succeed(n + 1)))))
}

/**
 * `fibers` fibers each run `withPermit` 1,000 times on a semaphore with
 * `permits` permits: with fewer permits than fibers, fibers wait.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Measurement(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Fork(3)
class SemaphoreContentionBenchmark {

  @Param(Array("4", "64"))
  var fibers: Int = _

  @Param(Array("1", "8"))
  var permits: Long = _

  val ops: Int = 1000

  @Benchmark
  def withPermit(): Unit =
    unsafeRun(
      Semaphore.make(permits).flatMap { sem =>
        ZIO.foreachParDiscard(1 to fibers)(_ => repeat(ops)(sem.withPermit(ZIO.unit)))
      }
    )

  /**
   * Each fiber yields while it holds the permit, so the others find none free
   * more often.
   */
  @Benchmark
  def withPermitYield(): Unit =
    unsafeRun(
      Semaphore.make(permits).flatMap { sem =>
        ZIO.foreachParDiscard(1 to fibers)(_ => repeat(ops)(sem.withPermit(ZIO.yieldNow)))
      }
    )

  /**
   * Half the fibers ask for one permit, the other half for all of them.
   */
  @Benchmark
  def withPermitsMixed(): Unit =
    unsafeRun(
      Semaphore.make(permits).flatMap { sem =>
        ZIO.foreachParDiscard(1 to fibers) { i =>
          val n = if (i % 2 == 0) 1L else permits
          repeat(ops)(sem.withPermits(n)(ZIO.unit))
        }
      }
    )
}

/**
 * As `SemaphoreContentionBenchmark.withPermit`, but each call builds its own
 * effect, as in `foreachPar(ids)(id => sem.withPermit(fetch(id)))`.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 4, timeUnit = TimeUnit.SECONDS, time = 1)
@Warmup(iterations = 8, timeUnit = TimeUnit.SECONDS, time = 1)
@Fork(3)
class SemaphorePerCallBenchmark {
  @Param(Array("1", "10", "64"))
  var fibers: Int = _

  @Param(Array("1", "8"))
  var permits: Long = _

  /**
   * CPU work done while holding the permit, in tokens of `consumeCPU`. With
   * none, several fibers mostly compete for the counter of the semaphore.
   */
  @Param(Array("0", "50"))
  var work: Long = _

  @Benchmark
  def withPermit(): Unit = {
    val body = if (work == 0L) ZIO.unit else ZIO.succeed(Blackhole.consumeCPU(work))
    unsafeRun(Semaphore.make(permits).flatMap(sem => ZIO.foreachParDiscard(1 to fibers)(_ => loop(sem, body, 1000))))
  }

  private def loop(sem: Semaphore, body: UIO[Unit], n: Int): UIO[Unit] =
    if (n <= 1) sem.withPermit(body)
    else sem.withPermit(body) *> loop(sem, body, n - 1)
}

/**
 * `waiters` fibers wait on a semaphore with no permit free, then are all
 * interrupted: each interruption takes its waiter out of the queue.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Measurement(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Fork(3)
class SemaphoreInterruptBenchmark {

  @Param(Array("100", "5000"))
  var waiters: Int = _

  @Benchmark
  def interruptWaiters(): Unit =
    unsafeRun(
      for {
        sem    <- Semaphore.make(0L)
        fibers <- ZIO.foreach(1 to waiters)(_ => sem.withPermit(ZIO.unit).fork)
        _      <- ZIO.foreachDiscard(fibers)(suspended)
        _      <- Fiber.interruptAll(fibers)
      } yield ()
    )

  /**
   * A fiber holds the only permit until all the waiters are queued, then the
   * permit goes from each waiter to the next, in the order they came.
   */
  @Benchmark
  def handOverToWaiters(): Unit =
    unsafeRun(
      for {
        sem     <- Semaphore.make(1L)
        held    <- Promise.make[Nothing, Unit]
        release <- Promise.make[Nothing, Unit]
        holder  <- sem.withPermit(held.succeed(()) *> release.await).fork
        _       <- held.await
        fibers  <- ZIO.foreach(1 to waiters)(_ => sem.withPermit(ZIO.unit).fork)
        _       <- ZIO.foreachDiscard(fibers)(suspended)
        _       <- release.succeed(())
        _       <- holder.join *> Fiber.joinAll(fibers)
      } yield ()
    )

  // Doesn't use `awaiting`: counting the waiters can take longer than what is measured here.
  private def suspended(fiber: Fiber.Runtime[Any, Any]): UIO[Unit] =
    fiber.status.repeatUntil(_.isSuspended).unit
}
