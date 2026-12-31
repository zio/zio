package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._

import java.util.concurrent.TimeUnit

/**
 * `ZIO.partition` over a `List` and a `Chunk`, with every other element
 * failing, so both sides of the result are filled.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(3)
class PartitionBenchmark {

  @Param(Array("10", "1000"))
  var size: Int = _

  private var list: List[Int]   = _
  private var chunk: Chunk[Int] = _

  private val evenFails: Int => IO[Int, Int] = i => if (i % 2 == 0) Exit.fail(i) else Exit.succeed(i)

  @Setup(Level.Trial)
  def setup(): Unit = {
    list = List.range(0, size)
    chunk = Chunk.fromIterable(list)
  }

  @Benchmark
  def partitionList(): (Iterable[Int], Iterable[Int]) =
    unsafeRun(ZIO.partition(list)(evenFails))

  @Benchmark
  def partitionChunk(): (Iterable[Int], Iterable[Int]) =
    unsafeRun(ZIO.partition(chunk)(evenFails))
}
