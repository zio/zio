package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

/**
 * Flattens 1,000 streams of two elements each, built with `ZStream.apply`
 * (varargs) and with `ZStream.fromIterable` of a `List`. Run it with `-prof gc`
 * to see the bytes allocated per inner stream.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(3)
class StreamFlatMapSmallStreamsBenchmark {
  val count = 1000

  @Benchmark
  def varargs(): Long =
    unsafeRun(ZStream.range(0, count).flatMap(i => ZStream(i, i)).runCount)

  @Benchmark
  def fromList(): Long =
    unsafeRun(ZStream.range(0, count).flatMap(i => ZStream.fromIterable(List(i, i))).runCount)

  @Benchmark
  def fromIterator(): Long =
    unsafeRun(ZStream.range(0, count).flatMap(i => ZStream.fromIterator(Iterator(i, i))).runCount)
}
