package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._

import java.util.concurrent.TimeUnit

@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class ScheduleBenchmark {

  private val recurs      = Schedule.recurs(10000)
  private val spaced      = Schedule.spaced(Duration.Zero) && Schedule.recurs(10000)
  private val exponential = Schedule.exponential(Duration.Zero) && Schedule.recurs(10000)

  @Benchmark
  def repeatRecurs(): Long =
    unsafeRun(ZIO.unit.repeat(recurs))

  @Benchmark
  def repeatSpacedRecurs(): (Long, Long) =
    unsafeRun(ZIO.unit.repeat(spaced))

  @Benchmark
  def retryRecurs(): Either[Unit, Unit] =
    unsafeRun(ZIO.fail(()).retry(recurs).either)

  @Benchmark
  def repeatExponentialRecurs(): (Duration, Long) =
    unsafeRun(ZIO.unit.repeat(exponential))
}
