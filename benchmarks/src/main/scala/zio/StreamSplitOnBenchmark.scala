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
class StreamSplitOnBenchmark {

  @Param(Array("16", "4096"))
  var chunkSize: Int = _

  val lines: Int = 10000

  val totalBytes: Int = 1024 * 1024

  var text: ZStream[Any, Nothing, String] = _

  var bytes: ZStream[Any, Nothing, Byte] = _

  @Setup
  def setup(): Unit = {
    val content = (0 until lines).map(i => s"line number $i of the text").mkString("\n")
    text = ZStream.fromIterable(content.grouped(chunkSize).toList)

    // Chunks built with `Chunk.fromArray`, as read from a file or a socket.
    val array = Array.tabulate[Byte](totalBytes)(_.toByte)
    bytes = ZStream.fromChunks(array.grouped(chunkSize).map(Chunk.fromArray).toList: _*)
  }

  @Benchmark
  def splitOn(): Long =
    unsafeRun(text.via(ZPipeline.splitOn("\n")).runCount)

  @Benchmark
  def toInputStream(): Long =
    unsafeRun(ZIO.scoped {
      bytes.toInputStream.flatMap { is =>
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
