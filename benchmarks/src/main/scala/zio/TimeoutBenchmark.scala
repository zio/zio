package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}

import java.util.concurrent.TimeUnit

@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
class TimeoutBenchmark {
  private val shortEffect = ZIO.foldLeft(0 until 32)(0)((sum, i) => ZIO.succeed(sum + i))

  @Benchmark
  def fastCompletion(): Int =
    BenchmarkUtil.unsafeRun(ZIO.succeed(42).timeoutTo(-1)(identity)(1.hour))

  @Benchmark
  def shortCompletion(): Int =
    BenchmarkUtil.unsafeRun(shortEffect.timeoutTo(-1)(identity)(1.hour))
}
