package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.io.{InputStreamReader, Reader, StringReader}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.concurrent.TimeUnit

/**
 * Reads 100,000 characters with `ZStream.fromReader`, from a reader that is
 * always ready (`StringReader`), from one that is never ready, and from a
 * reader over a file.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(3)
class StreamFromReaderBenchmark {
  @Param(Array("1", "16", "4096"))
  var chunkSize: Int = _

  val text: String = "a" * 100000

  var file: Path = _

  @Setup(Level.Trial)
  def createFile(): Unit = {
    file = Files.createTempFile("zio-stream-from-reader", ".txt")
    Files.write(file, text.getBytes(StandardCharsets.UTF_8))
    ()
  }

  @TearDown(Level.Trial)
  def deleteFile(): Unit =
    Files.delete(file)

  @Benchmark
  def stringReader(): Long =
    unsafeRun(ZStream.fromReader(new StringReader(text), chunkSize).runCount)

  // Every read goes to the blocking pool, after a `ready()` call that returns
  // `false`.
  @Benchmark
  def neverReadyReader(): Long =
    unsafeRun(
      ZStream.fromReader(new StreamFromReaderBenchmark.NeverReadyReader(new StringReader(text)), chunkSize).runCount
    )

  // `fromReaderZIO` closes the reader at the end of each run.
  @Benchmark
  def fileReader(): Long =
    unsafeRun(
      ZStream
        .fromReaderZIO(
          ZIO.succeed(new InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8)),
          chunkSize
        )
        .runCount
    )
}

object StreamFromReaderBenchmark {

  // Doesn't override `ready()`, so it is never ready, whatever the reader it
  // wraps.
  final class NeverReadyReader(underlying: Reader) extends Reader {
    def read(buffer: Array[Char], offset: Int, length: Int): Int = underlying.read(buffer, offset, length)

    def close(): Unit = underlying.close()
  }
}
