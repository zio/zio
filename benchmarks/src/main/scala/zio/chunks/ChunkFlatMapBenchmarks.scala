package zio.chunks

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio._

import java.util.concurrent.TimeUnit

@State(JScope.Thread)
@BenchmarkMode(Array(Mode.AverageTime))
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 10, time = 10)
@Measurement(iterations = 10, time = 10)
class ChunkFlatMapBenchmarks {
  @Param(Array("1000"))
  var size: Int = _

  var chunk: Chunk[Int] = _

  // The first chunk and every second one after it have the class tag of `Int`, and the others the one of a reference
  var mixedChunks: Chunk[Chunk[Int]] = _

  // The same with chunks of 10 elements. The ones with the class tag of `Int` are arrays of primitives.
  var mixedArrays: Chunk[Chunk[Int]] = _

  @Setup(Level.Trial)
  def setup(): Unit = {
    val array = (1 to size).toArray
    chunk = Chunk.fromArray(array)
    mixedChunks = chunk.map(n => if (n % 2 == 1) Chunk(n) else Chunk(n).map(_ + 0))
    mixedArrays = chunk.map { n =>
      val ints = Chunk.fromArray(Array.fill(10)(n))
      if (n % 2 == 1) ints else Chunk.fromArray(ints.toArray[Any]).asInstanceOf[Chunk[Int]]
    }
  }

  @Benchmark
  def flatMap(): Chunk[Int] = chunk.flatMap(n => Chunk(n + 2))

  @Benchmark
  def flattenMixedChunks(): Chunk[Int] = mixedChunks.flatten

  @Benchmark
  def flattenMixedArrays(): Chunk[Int] = mixedArrays.flatten
}
