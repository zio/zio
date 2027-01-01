package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream._

import java.util.concurrent.TimeUnit

@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class StreamToInputStreamBenchmark {

  @Param(Array("16", "4096"))
  var chunkSize: Int = _

  val totalSize: Int = 1024 * 1024

  var arrayChunks: ZStream[Any, Nothing, Byte] = _

  var sliceChunks: ZStream[Any, Nothing, Byte] = _

  var charChunks: ZStream[Any, Nothing, Char] = _

  @Setup
  def setup(): Unit = {
    // Chunks built with `Chunk.fromArray`, as read from a file or a socket.
    val bytes = Array.tabulate[Byte](totalSize)(_.toByte)
    arrayChunks = ZStream.fromChunks(bytes.grouped(chunkSize).map(Chunk.fromArray).toList: _*)

    // Slices of one array chunk, as `take` and `drop` return them.
    val whole = Chunk.fromArray(bytes)
    sliceChunks = ZStream.fromChunks((0 until totalSize by chunkSize).map(i => whole.slice(i, i + chunkSize)): _*)

    val chars = Array.tabulate[Char](totalSize)(i => ('a' + i % 26).toChar)
    charChunks = ZStream.fromChunks(chars.grouped(chunkSize).map(Chunk.fromArray).toList: _*)
  }

  @Benchmark
  def toInputStream(): Long =
    readAll(arrayChunks)

  @Benchmark
  def toInputStreamSlices(): Long =
    readAll(sliceChunks)

  @Benchmark
  def toReader(): Long =
    unsafeRun(ZIO.scoped {
      charChunks.toReader.flatMap { reader =>
        ZIO.succeed {
          val buffer = new Array[Char](8192)
          var total  = 0L
          var n      = reader.read(buffer)
          while (n != -1) {
            total += n
            n = reader.read(buffer)
          }
          total
        }
      }
    })

  private def readAll(stream: ZStream[Any, Nothing, Byte]): Long =
    unsafeRun(ZIO.scoped {
      stream.toInputStream.flatMap { is =>
        ZIO.succeed {
          val buffer = new Array[Byte](8192)
          var total  = 0L
          var n      = is.read(buffer)
          while (n != -1) {
            total += n
            n = is.read(buffer)
          }
          total
        }
      }
    })
}
