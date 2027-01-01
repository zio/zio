package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

/**
 * Per-chunk costs of the channel engine: each benchmark runs one cheap stage
 * over the same elements, so that the time goes to moving chunks between stages
 * rather than to the stage's own work.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(3)
class StreamEngineBenchmark {

  @Param(Array("1", "16", "4096"))
  var chunkSize: Int = _

  val elements: Int = 100000

  var stream: ZStream[Any, Nothing, Int] = _

  @Setup
  def setup(): Unit =
    stream = ZStream.range(0, elements, chunkSize)

  @Benchmark
  def map(): Long =
    unsafeRun(stream.map(_ + 1).runCount)

  @Benchmark
  def filter(): Long =
    unsafeRun(stream.filter(_ >= 0).runCount)

  @Benchmark
  def mapChunksZIO(): Long =
    unsafeRun(stream.mapChunksZIO(ZIO.succeed(_)).runCount)

  @Benchmark
  def mapZIO(): Long =
    unsafeRun(stream.mapZIO(ZIO.succeed(_)).runCount)

  @Benchmark
  def viaPipelines(): Long =
    unsafeRun(stream.via(ZPipeline.map[Int, Int](_ + 1) >>> ZPipeline.filter[Int](_ >= 0)).runCount)

  @Benchmark
  def runForeach(): Unit =
    unsafeRun(stream.runForeach(_ => ZIO.unit))

  @Benchmark
  def runForeachChunk(): Unit =
    unsafeRun(stream.runForeachChunk(_ => ZIO.unit))

  @Benchmark
  def runCount(): Long =
    unsafeRun(stream.runCount)

  @Benchmark
  def runCollect(): Chunk[Int] =
    unsafeRun(stream.runCollect)
}
