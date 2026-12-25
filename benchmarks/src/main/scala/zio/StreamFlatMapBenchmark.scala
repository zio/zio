package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

/**
 * Runs one inner stream per element: `flatMap` pulls each of them through the
 * executor's `ConcatAll` path.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(3)
class StreamFlatMapBenchmark {

  val elements = 10000

  @Benchmark
  def flatMap(): Long =
    unsafeRun(ZStream.range(0, elements).flatMap(ZStream.succeed(_)).runCount)
}
