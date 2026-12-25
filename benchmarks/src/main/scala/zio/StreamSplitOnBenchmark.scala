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

  // The length of each string element of the stream: the text is cut into strings of this many characters, which
  // `fromIterable` then puts in chunks of the default size.
  @Param(Array("16", "4096"))
  var stringLength: Int = _

  val lines: Int = 10000

  var text: ZStream[Any, Nothing, String] = _

  @Setup
  def setup(): Unit = {
    val content = (0 until lines).map(i => s"line number $i of the text").mkString("\n")
    text = ZStream.fromIterable(content.grouped(stringLength).toList)
  }

  @Benchmark
  def splitOn(): Long =
    unsafeRun(text.via(ZPipeline.splitOn("\n")).runCount)
}
