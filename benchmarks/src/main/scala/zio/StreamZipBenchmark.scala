package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 4, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class StreamZipBenchmark {
  @Param(Array("1", "16", "4096"))
  var chunkSize: Int = _

  val elements = 10000

  @Benchmark
  def interleave(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).interleave(ZStream.range(0, elements, chunkSize)).runCount)

  @Benchmark
  def zip(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).zip(ZStream.range(0, elements, chunkSize)).runCount)
}
