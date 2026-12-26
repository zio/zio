package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

/**
 * Operators that write each element of a chunk with `ZChannel.writeChunk`:
 * `flattenChunks` on every upstream chunk, and `mapZIOPar` on every chunk of
 * results. 100,000 elements, in upstream chunks of 1, 2, 16 and 4,096 elements.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class StreamWriteChunkBenchmark {
  @Param(Array("1", "2", "16", "4096"))
  var chunkSize: Int = _

  val elements = 100000

  @Benchmark
  def flattenChunks(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).map(Chunk.single(_)).flattenChunks.runCount)

  @Benchmark
  def mapZIOPar(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).mapZIOPar(4)(ZIO.succeed(_)).runCount)
}
