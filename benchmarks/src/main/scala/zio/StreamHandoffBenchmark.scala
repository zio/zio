package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

/**
 * Streams whose operators hand elements between fibers, run with small chunks
 * so that the per-operation cost of the handoff shows.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(2)
class StreamHandoffBenchmark {
  @Param(Array("1", "16", "4096"))
  var chunkSize: Int = _

  val elements = 20000

  @Benchmark
  def buffer(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).buffer(16).runCount)

  @Benchmark
  def bufferChunks(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).bufferChunks(16).runCount)

  @Benchmark
  def bufferSliding(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).bufferSliding(elements).runCount)

  @Benchmark
  def groupedWithin(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).groupedWithin(64, 1.hour).runCount)

  @Benchmark
  def mapZIOPar(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).mapZIOPar(4)(ZIO.succeed(_)).runCount)

  @Benchmark
  def mapZIOParUnordered(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).mapZIOParUnordered(4)(ZIO.succeed(_)).runCount)

  @Benchmark
  def flatMapPar(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).flatMapPar(4)(ZStream.succeed(_)).runCount)
}
