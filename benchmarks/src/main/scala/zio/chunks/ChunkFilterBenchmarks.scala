package zio.chunks

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio._

import java.util.concurrent.TimeUnit

/**
 * `Chunk#filter` on an array of `Int`s (a primitive chunk), an array of
 * `String`s and a chunk built by concatenation, with a predicate that keeps
 * every element, every element but the last, half of them or none.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
class ChunkFilterBenchmarks {
  @Param(Array("16", "1000"))
  var size: Int = _

  var ints: Chunk[Int]       = _
  var strings: Chunk[String] = _
  var concat: Chunk[Int]     = _

  @Setup(Level.Trial)
  def setup(): Unit = {
    ints = Chunk.fromArray(Array.tabulate(size)(identity))
    strings = Chunk.fromArray(Array.tabulate(size)(_.toString))
    concat = Chunk.fromArray(Array.tabulate(size / 2)(identity)) ++ Chunk.fromArray(Array.tabulate(size / 2)(identity))
  }

  @Benchmark
  def intsKeepAll(): Chunk[Int] = ints.filter(_ >= 0)

  @Benchmark
  def intsKeepHalf(): Chunk[Int] = ints.filter(_ % 2 == 0)

  @Benchmark
  def intsKeepAllButLast(): Chunk[Int] = ints.filter(_ < size - 1)

  @Benchmark
  def intsKeepNone(): Chunk[Int] = ints.filter(_ < 0)

  @Benchmark
  def stringsKeepAll(): Chunk[String] = strings.filter(_ ne null)

  @Benchmark
  def stringsKeepHalf(): Chunk[String] = strings.filter(_.length % 2 == 0)

  @Benchmark
  def concatKeepAll(): Chunk[Int] = concat.filter(_ >= 0)
}
