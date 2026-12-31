package zio.chunks

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio._

import java.util.concurrent.TimeUnit

/**
 * Wraps an existing array in a chunk: each call builds only the array chunk, so
 * the benchmark measures what building one costs.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
class ChunkFromArrayBenchmarks {

  private val bytes: Array[Byte]     = Array.fill(16)(1.toByte)
  private val ints: Array[Int]       = Array.fill(16)(1)
  private val strings: Array[String] = Array.fill(16)("a")

  @Benchmark
  def fromByteArray(): Chunk[Byte] =
    Chunk.fromArray(bytes)

  @Benchmark
  def fromIntArray(): Chunk[Int] =
    Chunk.fromArray(ints)

  @Benchmark
  def fromStringArray(): Chunk[String] =
    Chunk.fromArray(strings)
}
