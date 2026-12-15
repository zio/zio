package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 4, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class StreamScanBenchmark {
  @Param(Array("1", "16", "4096"))
  var chunkSize: Int = _

  val elements = 100000

  @Benchmark
  def pipelineMapAccum(): Long =
    unsafeRun(
      ZStream.range(0, elements, chunkSize).via(ZPipeline.mapAccum(0L)((s: Long, i: Int) => (s + i, s))).runCount
    )

  @Benchmark
  def pipelineZipWithIndex(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).via(ZPipeline.zipWithIndex[Int]).runCount)

  @Benchmark
  def scan(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).scan(0L)(_ + _).runCount)

  @Benchmark
  def scanReduce(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).scanReduce(_ + _).runCount)

  @Benchmark
  def zipWithNext(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).zipWithNext.runCount)

  @Benchmark
  def zipWithPreviousAndNext(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).zipWithPreviousAndNext.runCount)

  @Benchmark
  def runLast(): Option[Int] =
    unsafeRun(ZStream.range(0, elements, chunkSize).runLast)
}
