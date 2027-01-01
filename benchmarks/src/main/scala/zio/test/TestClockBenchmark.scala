package zio.test

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil.repeat
import zio._

import java.util.concurrent.TimeUnit

/**
 * Measures reading the `TestClock` without adjusting it, as a test that only
 * reads the time does.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class TestClockBenchmark {

  private implicit val trace: Trace = Trace.empty

  private var runtime: Runtime.Scoped[TestEnvironment] = _

  private val nanoTimes: UIO[Long] = repeat(1000)(Clock.nanoTime)

  @Setup
  def setup(): Unit =
    Unsafe.unsafe(implicit unsafe => runtime = Runtime.unsafe.fromLayer(testEnvironment))

  @TearDown
  def tearDown(): Unit =
    Unsafe.unsafe(implicit unsafe => runtime.unsafe.shutdown())

  @Benchmark
  def clockNanoTime1000(): Long =
    Unsafe.unsafe(implicit unsafe => runtime.unsafe.run(nanoTimes).getOrThrowFiberFailure())
}
