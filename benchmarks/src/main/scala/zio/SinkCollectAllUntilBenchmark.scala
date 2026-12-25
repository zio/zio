package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

/**
 * `transduce` with `ZSink.collectAllUntil` and `collectAllUntilZIO` over
 * 100,000 integers in chunks of 4,096, cut into groups of `groupSize`.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(3)
class SinkCollectAllUntilBenchmark {

  @Param(Array("10", "1000"))
  var groupSize: Int = _

  private val elements: Int = 100000

  private var stream: UStream[Int] = _

  @Setup(Level.Trial)
  def setup(): Unit =
    stream = ZStream.fromChunk(Chunk.fromIterable(0 until elements)).rechunk(4096)

  @Benchmark
  def collectAllUntil(): Long =
    unsafeRun(stream.transduce(ZSink.collectAllUntil[Int](_ % groupSize == groupSize - 1)).runCount)

  @Benchmark
  def collectAllUntilZIO(): Long =
    unsafeRun(
      stream
        .transduce(ZSink.collectAllUntilZIO[Any, Nothing, Int](i => Exit.succeed(i % groupSize == groupSize - 1)))
        .runCount
    )
}
