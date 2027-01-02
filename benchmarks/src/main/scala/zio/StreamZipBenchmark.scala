package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

/**
 * The operators built on `combineChunks`, which pull each side from a fiber of
 * its own.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class StreamZipBenchmark {
  @Param(Array("1", "16", "4096"))
  var chunkSize: Int = _

  val elements = 100000

  @Benchmark
  def zip(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).zip(ZStream.range(0, elements, chunkSize)).runCount)

  @Benchmark
  def zipAll(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).zipAll(ZStream.range(0, elements / 2, chunkSize))(0, 0).runCount)

  @Benchmark
  def mergeSorted(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).mergeSorted(ZStream.range(0, elements, chunkSize)).runCount)
}
