package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.stream.ZStream

import java.util.concurrent.TimeUnit

@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 3)
@Warmup(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 3)
@Fork(3)
/**
 * This benchmark hands elements one at a time from a producer to a consumer
 * that calls `takeBetween(1, maxChunkSize)`, directly or through
 * `ZStream.fromQueue`. The producer offers the next element only once the
 * consumer has acknowledged the previous one, so every chunk holds one element
 * and the consumer usually finds the queue empty and waits in `take`. Whether
 * it waits depends on scheduling; the amount of work does not.
 */
class QueueTakeBetweenBenchmark {

  val totalSize = 1000

  // The queue never holds more than one element, so a larger `maxChunkSize` changes nothing
  @Param(Array("16"))
  var maxChunkSize: Int = _

  @Benchmark
  def takeBetween(): Int = {
    val io = for {
      data     <- Queue.bounded[Int](totalSize)
      acks     <- Queue.bounded[Unit](1)
      consumer <- repeat(totalSize)(data.takeBetween(1, maxChunkSize) *> acks.offer(())).fork
      _        <- repeat(totalSize)(data.offer(0) *> acks.take)
      _        <- consumer.join
    } yield 0

    unsafeRun(io)
  }

  @Benchmark
  def fromQueue(): Int = {
    val io = for {
      data <- Queue.bounded[Int](totalSize)
      acks <- Queue.bounded[Unit](1)
      consumer <- ZStream
                    .fromQueue(data, maxChunkSize)
                    .take(totalSize.toLong)
                    .runForeachChunk(_ => acks.offer(()))
                    .fork
      _ <- repeat(totalSize)(data.offer(0) *> acks.take)
      _ <- consumer.join
    } yield 0

    unsafeRun(io)
  }
}

/**
 * This benchmark calls `takeN(n)` on a queue that holds one element at most,
 * while a producer offers the elements one at a time: `takeBetween` takes the
 * first element it finds, then waits for the others one at a time.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 3)
@Warmup(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 3)
@Fork(3)
class QueueTakeNWaitingBenchmark {

  val totalSize = 1024

  @Param(Array("2", "16"))
  var n: Int = _

  @Benchmark
  def takeN(): Int = {
    val io = for {
      data     <- Queue.bounded[Int](1)
      consumer <- repeat(totalSize / n)(data.takeN(n)).fork
      _        <- repeat(totalSize)(data.offer(0))
      _        <- consumer.join
    } yield 0

    unsafeRun(io)
  }
}
