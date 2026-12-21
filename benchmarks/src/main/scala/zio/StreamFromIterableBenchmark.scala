package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

/**
 * Streams a collection of `size` elements with `ZStream.fromIterable`, in
 * chunks of at most `chunkSize` elements: a `Vector`, which knows its length,
 * and a `List`, which is read through its iterator. Run it with `-prof gc` to
 * see the bytes allocated per stream.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(3)
class StreamFromIterableBenchmark {
  @Param(Array("3", "100", "4096", "10000"))
  var size: Int = _

  @Param(Array("1", "16", "4096"))
  var chunkSize: Int = _

  var vector: Vector[Int] = _
  var list: List[Int]     = _

  @Setup
  def setup(): Unit = {
    vector = Vector.range(0, size)
    list = List.range(0, size)
  }

  @Benchmark
  def fromVector(): Long =
    unsafeRun(ZStream.fromIterable(vector, chunkSize).runCount)

  @Benchmark
  def fromList(): Long =
    unsafeRun(ZStream.fromIterable(list, chunkSize).runCount)
}
