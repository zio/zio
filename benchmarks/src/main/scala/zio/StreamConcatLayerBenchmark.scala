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
class StreamConcatLayerBenchmark {
  @Param(Array("1", "16", "4096"))
  var chunkSize: Int = _

  val elements = 100000

  @Benchmark
  def zipWithIndex(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).zipWithIndex.runCount)

  @Benchmark
  def fromIterator(): Long =
    unsafeRun(ZStream.fromIterator(Iterator.range(0, elements), chunkSize).runCount)

  @Benchmark
  def fromIteratorPerElement(): Long =
    unsafeRun(ZStream.range(0, elements / 10, chunkSize).flatMap(i => ZStream.fromIterator(Iterator(i, i))).runCount)

  val text: String = "a" * elements

  @Benchmark
  def fromReader(): Long =
    unsafeRun(ZStream.fromReader(new java.io.StringReader(text), chunkSize).runCount)

  @Benchmark
  def splitOnChunk(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).splitOnChunk(Chunk(7)).runCount)

  @Benchmark
  def timeout(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).timeout(1.hour).runCount)
}
