package zio.stm

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio._

import java.util.concurrent.TimeUnit

/**
 * `withReadLock` and `withWriteLock` on a `TReentrantLock`: `ops` calls in a
 * row on one fiber, where every acquisition commits without waiting, and `ops`
 * calls on each of `fibers` fibers that compete for the write lock.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Measurement(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Fork(3)
class TReentrantLockWithLockBenchmark {

  @Param(Array("4"))
  var fibers: Int = _

  val ops: Int = 1000

  val lock: TReentrantLock = TReentrantLock.unsafe.make()(Unsafe.unsafe)

  @Benchmark
  def withReadLock(): Unit =
    unsafeRun(repeat(ops)(lock.withReadLock(ZIO.unit)))

  @Benchmark
  def withWriteLock(): Unit =
    unsafeRun(repeat(ops)(lock.withWriteLock(ZIO.unit)))

  @Benchmark
  def withWriteLockContended(): Unit =
    unsafeRun(ZIO.foreachParDiscard(1 to fibers)(_ => repeat(ops)(lock.withWriteLock(ZIO.unit))))
}
