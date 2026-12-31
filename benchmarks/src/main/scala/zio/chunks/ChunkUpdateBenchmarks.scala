package zio.chunks

import org.openjdk.jmh.annotations._
import zio.Chunk

import java.util.concurrent.TimeUnit

@State(Scope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 3)
@Warmup(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 3)
@Fork(3)
class ChunkUpdateBenchmarks {

  @Param(Array("10000"))
  var size: Int = _

  var chunk: Chunk[Int]   = _
  var vector: Vector[Int] = _

  // A chunk with 16 updated elements: each read searches the updates before the underlying chunk
  var updatedChunk: Chunk[Int] = _

  @Setup(Level.Trial)
  def setup(): Unit = {
    chunk = Chunk.fill(size)(0)
    vector = Vector.fill(size)(0)
    updatedChunk = (0 until 16).foldLeft(chunk)((c, i) => c.updated(i * (size / 20), i))
  }

  @Benchmark
  def chunkUpdate(): Chunk[Int] = {
    var i       = 0
    var current = chunk

    while (i < size) {
      current = current.updated(i, i)
      i += 1
    }

    current
  }

  @Benchmark
  def chunkUpdatedApply(): Int = {
    var i   = 0
    var sum = 0

    while (i < size) {
      sum += updatedChunk(i)
      i += 1
    }

    sum
  }

  @Benchmark
  def vectorUpdate(): Vector[Int] = {
    var i       = 0
    var current = vector

    while (i < size) {
      current = current.updated(i, i)
      i += 1
    }

    current
  }
}
