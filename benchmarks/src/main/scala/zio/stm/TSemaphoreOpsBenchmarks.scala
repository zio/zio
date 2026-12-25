package zio.stm

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio._

import java.util.concurrent.TimeUnit

@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 15, timeUnit = TimeUnit.SECONDS, time = 3)
@Warmup(iterations = 15, timeUnit = TimeUnit.SECONDS, time = 3)
@Fork(1)
class TSemaphoreOpsBenchmarks {
  import BenchmarkUtil.unsafeRun

  private var semaphore: TSemaphore = _

  // used to amortize the relative cost of unsafeRun
  // compared to benchmarked operations
  private val calls = List.fill(500)(false)

  @Setup(Level.Trial)
  def setup(): Unit =
    semaphore = unsafeRun(TSemaphore.makeCommit(1L))

  @Benchmark
  def withPermit(): Unit =
    unsafeRun(ZIO.foreachDiscard(calls)(_ => semaphore.withPermit(ZIO.unit)))

  @Benchmark
  def acquireRelease(): Unit =
    unsafeRun(ZIO.foreachDiscard(calls)(_ => (semaphore.acquire *> semaphore.release).commit))
}
