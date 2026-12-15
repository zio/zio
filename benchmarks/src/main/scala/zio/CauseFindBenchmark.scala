package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}

import java.util.concurrent.TimeUnit

@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class CauseFindBenchmark {
  @Param(Array("1", "100"))
  var defects: Int = _

  var cause: Cause[String] = _

  @Setup
  def setup(): Unit = {
    val error = new RuntimeException("boom")
    // The defects come first, so that `find` visits every node before it reaches the failure.
    cause = (1 to defects).foldLeft(Cause.empty: Cause[String])((c, _) => c ++ Cause.die(error)) ++ Cause.fail("e")
  }

  @Benchmark
  def failureOption(): Option[String] = cause.failureOption

  @Benchmark
  def isInterrupted(): Boolean = cause.isInterrupted
}
