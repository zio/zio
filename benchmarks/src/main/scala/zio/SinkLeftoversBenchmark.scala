package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

/**
 * `transduce` with sinks that stop inside a chunk, over a single chunk of
 * 10,000 integers cut into groups of 10. Each group runs the sink again on what
 * is left of the chunk. `foreachWhile` reads the whole chunk in one pass.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(3)
class SinkLeftoversBenchmark {

  @Param(Array("array", "slice", "concatenated", "updated"))
  var kind: String = _

  private var stream: UStream[Int] = _

  @Setup(Level.Trial)
  def setup(): Unit = {
    val array = Chunk.fromArray(Array.range(0, 10000))
    val chunk =
      kind match {
        case "array"        => array
        case "slice"        => Chunk.fromArray(Array.range(-1, 10000)).drop(1)
        case "concatenated" => Chunk.fromIterator(array.grouped(7)).foldLeft(Chunk.empty[Int])(_ ++ _)
        case "updated"      => array.updated(5000, 5000)
      }
    stream = ZStream.fromChunk(chunk)
  }

  @Benchmark
  def collectAllUntil(): Long =
    unsafeRun(stream.transduce(ZSink.collectAllUntil[Int](_ % 10 == 9)).runCount)

  @Benchmark
  def collectAllUntilZIO(): Long =
    unsafeRun(stream.transduce(ZSink.collectAllUntilZIO((i: Int) => ZIO.succeed(i % 10 == 9))).runCount)

  @Benchmark
  def foreachWhile(): Unit =
    unsafeRun(stream.runForeachWhile(i => Exit.succeed(i >= 0)))

  @Benchmark
  def foldUntilZIO(): Long =
    unsafeRun(stream.transduce(ZSink.foldUntilZIO(0, 10L)((sum: Int, i: Int) => ZIO.succeed(sum + i))).runCount)
}
