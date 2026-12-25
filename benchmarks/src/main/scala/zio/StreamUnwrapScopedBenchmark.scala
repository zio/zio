package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

/**
 * Streams built on `unwrapScoped`: every element they write goes through the
 * channel it creates.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class StreamUnwrapScopedBenchmark {
  @Param(Array("1", "16", "4096"))
  var chunkSize: Int = _

  val elements = 100000

  @Benchmark
  def unwrapScoped(): Long =
    unsafeRun(ZStream.unwrapScoped[Any](ZIO.succeed(ZStream.range(0, elements, chunkSize))).runCount)

  @Benchmark
  def buffer(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).buffer(16).runCount)

  @Benchmark
  def merge(): Long =
    unsafeRun(ZStream.range(0, elements / 2, chunkSize).merge(ZStream.range(0, elements / 2, chunkSize)).runCount)

  @Benchmark
  def provideLayer(): Long =
    unsafeRun(
      ZStream
        .range(0, elements, chunkSize)
        .mapZIO(i => ZIO.serviceWith[Int](_ + i))
        .provideLayer(ZLayer.succeed(1))
        .runCount
    )
}
