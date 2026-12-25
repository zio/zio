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
class StreamSinkBenchmark {

  @Param(Array("1", "16", "4096"))
  var chunkSize: Int = _

  val elements: Int = 100000

  var stream: ZStream[Any, Nothing, Int] = _

  @Setup
  def setup(): Unit =
    stream = ZStream.fromIterable(0 until elements).rechunk(chunkSize)

  @Benchmark
  def runForeachWhile(): Unit =
    unsafeRun(stream.runForeachWhile(i => ZIO.succeed(i < elements)))

  @Benchmark
  def runForeachWhileExit(): Unit =
    unsafeRun(stream.runForeachWhile(i => Exit.succeed(i < elements)))

  @Benchmark
  def runFold(): Long =
    unsafeRun(stream.runFold(0L)(_ + _))

  @Benchmark
  def runFoldZIO(): Long =
    unsafeRun(stream.runFoldZIO(0L)((s, i) => ZIO.succeed(s + i)))

  @Benchmark
  def runFoldZIOExit(): Long =
    unsafeRun(stream.runFoldZIO(0L)((s, i) => Exit.succeed(s + i)))

  @Benchmark
  def runFoldWhileZIO(): Long =
    unsafeRun(stream.runFoldWhileZIO(0L)(_ < Long.MaxValue)((s, i) => ZIO.succeed(s + i)))

  @Benchmark
  def runFoldWhileZIOExit(): Long =
    unsafeRun(stream.runFoldWhileZIO(0L)(_ < Long.MaxValue)((s, i) => Exit.succeed(s + i)))

  @Benchmark
  def foldLeftZIO(): Long =
    unsafeRun(stream.run(ZSink.foldLeftZIO(0L)((s, i: Int) => ZIO.succeed(s + i))))

  @Benchmark
  def mapAccumZIO(): Option[Long] =
    unsafeRun(stream.mapAccumZIO(0L)((s, i) => ZIO.succeed((s + i, s + i))).runLast)

  @Benchmark
  def mapAccumZIOExit(): Option[Long] =
    unsafeRun(stream.mapAccumZIO(0L)((s, i) => Exit.succeed((s + i, s + i))).runLast)

  @Benchmark
  def scanZIO(): Option[Long] =
    unsafeRun(stream.scanZIO(0L)((s, i) => ZIO.succeed(s + i)).runLast)
}
