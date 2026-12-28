package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class StreamOperatorsBenchmark {

  @Param(Array("1", "16", "4096"))
  var chunkSize: Int = _

  val elements: Int = 100000

  var chunks: Vector[Chunk[Int]] = _

  @Setup(Level.Trial)
  def setup(): Unit =
    chunks = (0 until elements by chunkSize).map { start =>
      Chunk.fromIterable(start until math.min(start + chunkSize, elements))
    }.toVector

  private def source: ZStream[Any, Nothing, Int] =
    ZStream.range(0, elements, chunkSize)

  @Benchmark
  def mapConcatChunkZIO(): Long =
    unsafeRun(source.mapConcatChunkZIO(i => ZIO.succeed(Chunk(i, i))).runCount)

  @Benchmark
  def tap(): Long =
    unsafeRun(source.tap(_ => ZIO.unit).runCount)

  @Benchmark
  def pipelineTap(): Long =
    unsafeRun(source.via(ZPipeline.tap[Any, Nothing, Int](_ => ZIO.unit)).runCount)

  @Benchmark
  def changes(): Long =
    unsafeRun(source.map(_ / 4).changes.runCount)

  @Benchmark
  def changesDistinct(): Long =
    unsafeRun(source.changes.runCount)

  @Benchmark
  def changesWithZIO(): Long =
    unsafeRun(source.map(_ / 4).changesWithZIO((a, b) => ZIO.succeed(a == b)).runCount)

  @Benchmark
  def collectWhileZIO(): Long =
    unsafeRun(source.collectWhileZIO { case i if i >= 0 => ZIO.succeed(i) }.runCount)

  @Benchmark
  def collectZIO(): Long =
    unsafeRun(source.collectZIO { case i if i % 2 == 0 => ZIO.succeed(i) }.runCount)

  @Benchmark
  def fromChunks(): Long =
    unsafeRun(ZStream.fromChunks(chunks: _*).runCount)
}

@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class StreamUnfoldBenchmark {

  val elements: Int = 100000

  @Benchmark
  def iterate(): Long =
    unsafeRun(ZStream.iterate(0)(_ + 1).take(elements.toLong).runCount)

  @Benchmark
  def unfold(): Long =
    unsafeRun(ZStream.unfold(0)(i => if (i < elements) Some((i, i + 1)) else None).runCount)

  @Benchmark
  def paginate(): Long =
    unsafeRun(ZStream.paginate(0)(i => (i, if (i < elements - 1) Some(i + 1) else None)).runCount)

  @Benchmark
  def unfoldZIO(): Long =
    unsafeRun(ZStream.unfoldZIO(0)(i => ZIO.succeed(if (i < elements) Some((i, i + 1)) else None)).runCount)

  @Benchmark
  def paginateZIO(): Long =
    unsafeRun(
      ZStream.paginateZIO(0)(i => ZIO.succeed((i, if (i < elements - 1) Some(i + 1) else None))).runCount
    )
}
