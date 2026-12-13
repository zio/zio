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
class StreamPerPullBenchmark {
  @Param(Array("1", "16", "4096"))
  var chunkSize: Int = _

  val elements = 100000

  var chunk: Chunk[Int] = _

  @Setup
  def setup(): Unit =
    chunk = Chunk.fill(chunkSize)(1)

  @Benchmark
  def repeatZIOChunk(): Long =
    unsafeRun(ZStream.repeatZIOChunk(ZIO.succeed(chunk)).take(elements.toLong).runCount)

  @Benchmark
  def fromIteratorZIO(): Long =
    unsafeRun(ZStream.fromIteratorZIO(ZIO.succeed(Iterator.range(0, elements)), chunkSize).runCount)

  @Benchmark
  def tapSink(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).tapSink(ZSink.drain).runCount)

  @Benchmark
  def whenZIO(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).whenZIO(ZIO.succeed(true)).runCount)

  @Benchmark
  def zip(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).zip(ZStream.range(0, elements, chunkSize)).runCount)
}

@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class StreamRepeatZIOBenchmark {
  val elements = 100000L

  @Benchmark
  def repeatZIO(): Long =
    unsafeRun(ZStream.repeatZIO(ZIO.succeed(1)).take(elements).runCount)

  @Benchmark
  def repeatZIOOption(): Long =
    unsafeRun(ZStream.repeatZIOOption(ZIO.succeed(1)).take(elements).runCount)
}
