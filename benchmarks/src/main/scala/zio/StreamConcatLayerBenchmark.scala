package zio

import org.openjdk.jmh.annotations._
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

@State(Scope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 4, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class StreamConcatLayerBenchmark {
  @Param(Array("1", "16"))
  var chunkSize: Int = _

  val elements = 100000

  @Benchmark
  def zipWithIndex(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).zipWithIndex.runCount)

  @Benchmark
  def fromIterator(): Long =
    unsafeRun(ZStream.fromIterator(Iterator.range(0, elements), chunkSize).runCount)

  @Benchmark
  def splitOnChunk(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).splitOnChunk(Chunk(7)).runCount)
}
