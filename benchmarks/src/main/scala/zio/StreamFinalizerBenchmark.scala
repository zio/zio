package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

/**
 * Runs many short inner streams that each add a finalizer, with and without a
 * `provideEnvironment` around them, to measure what running the finalizers
 * costs.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(3)
class StreamFinalizerBenchmark {

  val streams = 10000

  val environment: ZEnvironment[Int] = ZEnvironment(1)

  val finalizer: UIO[Any] = ZIO.succeed(())

  @Benchmark
  def ensuring(): Long =
    unsafeRun(ZStream.range(0, streams).flatMap(i => ZStream.succeed(i).ensuring(finalizer)).runCount)

  @Benchmark
  def ensuringInsideProvideEnvironment(): Long =
    unsafeRun(
      ZStream
        .range(0, streams)
        .flatMap(i => ZStream.succeed(i).ensuring(finalizer).provideEnvironment(environment))
        .runCount
    )
}
