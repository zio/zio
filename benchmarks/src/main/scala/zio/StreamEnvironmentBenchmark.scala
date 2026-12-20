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
class StreamEnvironmentBenchmark {
  @Param(Array("1", "16", "4096"))
  var chunkSize: Int = _

  val elements = 100000

  val environment: ZEnvironment[Int] = ZEnvironment(1)

  @Benchmark
  def environmentWithStream(): Long =
    unsafeRun(
      ZStream
        .environmentWithStream[Int](_ => ZStream.range(0, elements, chunkSize))
        .provideEnvironment(environment)
        .runCount
    )

  @Benchmark
  def serviceWithStream(): Long =
    unsafeRun(
      ZStream
        .serviceWithStream[Int](_ => ZStream.range(0, elements, chunkSize))
        .provideEnvironment(environment)
        .runCount
    )

  @Benchmark
  def updateService(): Long = {
    val stream: ZStream[Int, Nothing, Int] = ZStream.range(0, elements, chunkSize).updateService[Int](_ + 1)
    unsafeRun(stream.provideEnvironment(environment).runCount)
  }
}
