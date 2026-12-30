package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}

import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class ChunkAsStringBenchmark {
  @Param(Array("16", "4096"))
  var size: Int = _

  var bytes: Chunk[Byte]      = _
  var bytesSlice: Chunk[Byte] = _
  var chars: Chunk[Char]      = _

  @Setup
  def setup(): Unit = {
    val array = Array.fill(size + 2)('a'.toByte)
    bytes = Chunk.fromArray(array.take(size))
    bytesSlice = Chunk.fromArray(array).slice(1, size + 1)
    chars = Chunk.fromArray(Array.fill(size)('a'))
  }

  @Benchmark
  def bytesWithCharset(): String = bytes.asString(StandardCharsets.UTF_8)

  @Benchmark
  def bytesSliceWithCharset(): String = bytesSlice.asString(StandardCharsets.UTF_8)

  @Benchmark
  def charsAsString(): String = chars.asString
}
