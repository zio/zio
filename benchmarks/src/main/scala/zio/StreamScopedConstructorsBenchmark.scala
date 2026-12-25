package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.io.ByteArrayInputStream
import java.util.concurrent.TimeUnit

/**
 * Stream constructors that take a scoped resource: every chunk they write goes
 * through the stream they build on it.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class StreamScopedConstructorsBenchmark {
  @Param(Array("1", "16", "4096"))
  var chunkSize: Int = _

  val elements = 100000

  var bytes: Array[Byte] = _

  var list: java.util.List[Integer] = _

  @Setup
  def setup(): Unit = {
    bytes = Array.fill[Byte](elements)(1)
    list = java.util.Arrays.asList(Array.tabulate[Integer](elements)(Integer.valueOf): _*)
  }

  @Benchmark
  def fromIteratorScoped(): Long =
    unsafeRun(ZStream.fromIteratorScoped(ZIO.succeed(Iterator.range(0, elements)), chunkSize).runCount)

  @Benchmark
  def fromJavaIteratorScoped(): Long =
    unsafeRun(ZStream.fromJavaIteratorScoped(ZIO.succeed(list.iterator()), chunkSize).runCount)

  @Benchmark
  def fromInputStreamScoped(): Long =
    unsafeRun(ZStream.fromInputStreamScoped(ZIO.succeed(new ByteArrayInputStream(bytes)), chunkSize).runCount)
}
