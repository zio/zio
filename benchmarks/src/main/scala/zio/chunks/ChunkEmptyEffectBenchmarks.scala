package zio.chunks

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio._
import zio.BenchmarkUtil._

import java.util.concurrent.TimeUnit

/**
 * The effectful methods of an empty `Chunk`, which return an empty chunk
 * without running anything. Each operation calls them 1,000 times, so that
 * running the effect does not hide their cost.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class ChunkEmptyEffectBenchmarks {
  val calls = 1000

  val empty: Chunk[Int] = Chunk.empty

  val pf: PartialFunction[Int, UIO[Int]] = { case i => ZIO.succeed(i) }

  @Benchmark
  def collectZIO(): Unit =
    unsafeRun(ZIO.foreachDiscard(1 to calls)(_ => empty.collectZIO(pf)))

  @Benchmark
  def collectWhileZIO(): Unit =
    unsafeRun(ZIO.foreachDiscard(1 to calls)(_ => empty.collectWhileZIO(pf)))
}
