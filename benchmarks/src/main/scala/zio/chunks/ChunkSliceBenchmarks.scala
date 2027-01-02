package zio.chunks

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio._

import java.util.concurrent.TimeUnit

/**
 * Cuts a chunk of `size` integers into slices of `sliceSize`, and reads each
 * slice once with its iterator: directly, or through `ChunkBuilder#++=`.
 *
 * In `builderAddAllNested`, each slice is a slice of another slice.
 *
 * In `mixedIterator`, the slices come in turn from arrays of three classes and
 * from a vector, as in an application where the same code reads many kinds of
 * chunks. The JIT compiler can't remove the loop that skips elements there.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.AverageTime))
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
class ChunkSliceBenchmarks {
  @Param(Array("4096"))
  var size: Int = _

  @Param(Array("10", "1000"))
  var sliceSize: Int = _

  var arraySlices: Array[Chunk[Int]]  = _
  var vectorSlices: Array[Chunk[Int]] = _
  var nestedSlices: Array[Chunk[Int]] = _
  var mixedSlices: Array[Chunk[Any]]  = _

  @Setup(Level.Trial)
  def setup(): Unit = {
    val array  = Chunk.fromArray((1 to size).toArray)
    val vector = Chunk.fromIterable((1 to size).toVector)
    val starts = (0 until size by sliceSize).toArray
    val mixed = Array[Chunk[Any]](
      array,
      Chunk.fromArray((1 to size).map(_.toLong).toArray),
      Chunk.fromArray((1 to size).map(_.toString).toArray),
      vector
    )
    arraySlices = starts.map(start => array.drop(start).take(sliceSize))
    nestedSlices = starts.map(start => array.drop(1).slice(start, start + sliceSize))
    vectorSlices = starts.map(start => vector.drop(start).take(sliceSize))
    mixedSlices = starts.zipWithIndex.map { case (start, i) => mixed(i % 4).drop(start).take(sliceSize) }
  }

  @Benchmark
  def arrayIterator(): Int = sumWithIterator(arraySlices)

  @Benchmark
  def vectorIterator(): Int = sumWithIterator(vectorSlices)

  @Benchmark
  def mixedIterator(): Int = {
    var sum = 0
    var i   = 0
    while (i < mixedSlices.length) {
      val iterator = mixedSlices(i).iterator
      while (iterator.hasNext) sum += iterator.next().hashCode
      i += 1
    }
    sum
  }

  @Benchmark
  def builderAddAll(): Chunk[Int] = addAll(arraySlices)

  @Benchmark
  def builderAddAllNested(): Chunk[Int] = addAll(nestedSlices)

  private def addAll(slices: Array[Chunk[Int]]): Chunk[Int] = {
    val builder = ChunkBuilder.make[Int](size)
    var i       = 0
    while (i < slices.length) {
      builder ++= slices(i)
      i += 1
    }
    builder.result()
  }

  private def sumWithIterator(slices: Array[Chunk[Int]]): Int = {
    var sum = 0
    var i   = 0
    while (i < slices.length) {
      val iterator = slices(i).iterator
      while (iterator.hasNext) sum += iterator.next()
      i += 1
    }
    sum
  }
}
