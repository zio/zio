package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

/**
 * Streams built from one effect, or around per-run state.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class StreamSingleEffectBenchmark {
  @Param(Array("1", "16", "4096"))
  var chunkSize: Int = _

  val elements = 100000

  @Benchmark
  def fromIteratorZIO(): Long =
    unsafeRun(ZStream.fromIteratorZIO(ZIO.succeed(Iterator.range(0, elements)), chunkSize).runCount)

  @Benchmark
  def whenZIO(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).whenZIO(ZIO.succeed(true)).runCount)

  @Benchmark
  def tapSink(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).tapSink(ZSink.drain).runCount)

  @Benchmark
  def drainFork(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).drainFork(ZStream.never).runCount)
}
