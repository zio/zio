package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.io.{ByteArrayInputStream, StringReader}
import java.nio.file.{Files, Path}
import java.util.concurrent.TimeUnit

/**
 * Streams that read from a resource they open, and release when they end.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class StreamResourceBenchmark {
  @Param(Array("16", "4096"))
  var chunkSize: Int = _

  val elements = 100000

  var bytes: Array[Byte] = _

  var text: String = _

  var file: Path = _

  @Setup
  def setup(): Unit = {
    bytes = Array.fill[Byte](elements)(1)
    text = "a" * elements
    file = Files.createTempFile("StreamResourceBenchmark", "fromPath")
    Files.write(file, bytes)
  }

  @TearDown
  def tearDown(): Unit =
    Files.delete(file)

  @Benchmark
  def fromPath(): Long =
    unsafeRun(ZStream.fromPath(file, chunkSize).runCount)

  @Benchmark
  def fromInputStreamZIO(): Long =
    unsafeRun(ZStream.fromInputStreamZIO(ZIO.succeed(new ByteArrayInputStream(bytes)), chunkSize).runCount)

  @Benchmark
  def fromReaderZIO(): Long =
    unsafeRun(ZStream.fromReaderZIO(ZIO.succeed(new StringReader(text)), chunkSize).runCount)
}
