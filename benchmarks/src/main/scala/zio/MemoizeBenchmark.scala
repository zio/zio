package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil.unsafeRun

import java.util.concurrent.TimeUnit

@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Warmup(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Fork(2)
class MemoizeBenchmark {

  private val calls: Int = 1000

  private var memoized: Int => UIO[Int] = _

  @Setup(Level.Trial)
  def setup(): Unit =
    memoized = unsafeRun(ZIO.memoize((n: Int) => ZIO.succeed(n)).tap(f => f(1)))

  /** Calls a memoized function whose result is already known. */
  @Benchmark
  def cachedCalls(): Int =
    unsafeRun(memoized(1).repeatN(calls - 1))

  /** Calls a memoized function for the first time with each argument. */
  @Benchmark
  def firstCalls(): Unit =
    unsafeRun(ZIO.memoize((n: Int) => ZIO.succeed(n)).flatMap(f => ZIO.foreachDiscard(1 to calls)(f)))
}
