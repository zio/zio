package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(3)
class PipelineMapEitherChunkedBenchmark {

  @Param(Array("16", "4096"))
  var chunkSize: Int = _

  val elements = 100000

  val pipeline: ZPipeline[Any, String, Int, Int] = ZPipeline.mapEitherChunked((i: Int) => Right(i + 1))

  @Benchmark
  def mapEitherChunked(): Long =
    unsafeRun(ZStream.range(0, elements, chunkSize).via(pipeline).runCount)
}
