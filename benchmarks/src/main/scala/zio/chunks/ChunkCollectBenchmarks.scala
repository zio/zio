package zio.chunks

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio._

import java.util.concurrent.TimeUnit

@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 4, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(3)
class ChunkCollectBenchmarks {
  @Param(Array("1", "16", "4096"))
  var size: Int = _

  var chunk: Chunk[Int] = _

  @Setup(Level.Trial)
  def setup(): Unit =
    chunk = Chunk.fromArray(Array.range(0, size))

  private val definedAtEven: PartialFunction[Int, UIO[Int]] = { case i if i % 2 == 0 => ZIO.succeed(i) }

  private val definedAtEvenExit: PartialFunction[Int, UIO[Int]] = { case i if i % 2 == 0 => Exit.succeed(i) }

  private val definedNowhere: PartialFunction[Int, UIO[Int]] = { case i if i < 0 => ZIO.succeed(i) }

  private val definedEverywhere: PartialFunction[Int, UIO[Int]] = { case i => ZIO.succeed(i) }

  @Benchmark
  def collectZIOHalf(): Chunk[Int] =
    BenchmarkUtil.unsafeRun(chunk.collectZIO(definedAtEven))

  @Benchmark
  def collectZIOHalfExit(): Chunk[Int] =
    BenchmarkUtil.unsafeRun(chunk.collectZIO(definedAtEvenExit))

  @Benchmark
  def collectZIONone(): Chunk[Int] =
    BenchmarkUtil.unsafeRun(chunk.collectZIO(definedNowhere))

  @Benchmark
  def collectZIOAll(): Chunk[Int] =
    BenchmarkUtil.unsafeRun(chunk.collectZIO(definedEverywhere))

  @Benchmark
  def collectWhileZIOAll(): Chunk[Int] =
    BenchmarkUtil.unsafeRun(chunk.collectWhileZIO(definedEverywhere))

  @Benchmark
  def collectWhileZIONone(): Chunk[Int] =
    BenchmarkUtil.unsafeRun(chunk.collectWhileZIO(definedNowhere))
}
