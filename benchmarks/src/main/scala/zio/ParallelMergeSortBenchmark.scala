package zio

import org.openjdk.jmh.annotations.{
  Benchmark,
  BenchmarkMode,
  Fork,
  Level,
  Measurement,
  Mode,
  OutputTimeUnit,
  Param,
  Scope => JScope,
  Setup,
  State,
  Warmup
}

import java.lang.{System => JSystem}
import java.util.concurrent.TimeUnit
import scala.collection.Iterable

@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Fork(1)
@Measurement(iterations = 2, timeUnit = TimeUnit.SECONDS, time = 5)
@Warmup(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 5)
class ParallelMergeSortBenchmark {

  @Param(Array("10000"))
  var size: Int = _

  @Param(Array("128"))
  var samples: Int = _

  @Param(Array("4096"))
  var parThreshold: Int = _

  private var sortInput: List[Vector[Int]] = _

  @Setup(Level.Iteration)
  def setup(): Unit =
    sortInput = 1
      .to(samples)
      .map(_ => scala.util.Random.shuffle(1.to(size).toVector))
      .toList

  @Benchmark
  def zioSort(): Unit = benchMergeSort(BenchmarkUtil)

  @Benchmark
  def scalaCollectionSort(): Unit = {
    val sortOutput = sortInput.map(_.sorted)
    sortInput.zip(sortOutput).foreach { inOut =>
      if (!isSorted(inOut._2)) throw new AssertionError(notSortedMessage(inOut))
    }
  }

  private def benchMergeSort(runtime: Runtime[Any]): Unit =
    Unsafe.unsafe { implicit unsafe =>
      runtime.unsafe.run {
        for {
          sortOutput <- ZIO.foreach(sortInput)(mergeSort)
          _          <- ZIO.foreach(sortInput.zip(sortOutput))(verifySorted)
        } yield ()
      }.getOrThrowFiberFailure()
    }

  private def verifySorted(inOut: (Iterable[Int], Iterable[Int])): IO[AssertionError, Unit] =
    BenchmarkUtil.verify(isSorted(inOut._2))(notSortedMessage(inOut))

  private def isSorted(is: Iterable[Int]): Boolean =
    is.toArray.sliding(2).forall {
      case Array(i1, i2) => i1 <= i2
      case _             => true
    }

  private def notSortedMessage(inOut: (Iterable[Int], Iterable[Int])): String =
    s"Not sorted: ${inOut._2} <-- ${inOut._1}"

  private def mergeSort(is: Iterable[Int]): UIO[Iterable[Int]] =
    for {
      array <- ZIO.succeed(is.toArray)
      buf   <- ZIO.succeed(new Array[Int](array.length / 2))
      _     <- mergeSortInPlace(array, buf, 0, array.length)
    } yield array

  private def mergeSortInPlace(is: Array[Int], buf: Array[Int], start: Int, end: Int): UIO[Unit] = {
    val len = end - start
    if (len < 2) ZIO.unit
    else if (len == 2) {
      if (is(start) <= is(start + 1)) ZIO.unit
      else ZIO.succeed(swap(is, start, start + 1))
    } else {
      val middle    = start + len / 2
      val leftSort  = mergeSortInPlace(is, buf, start, middle)
      val rightSort = mergeSortInPlace(is, buf, middle, end)

      val sortParts =
        if (len >= parThreshold) leftSort.zipParLeft(rightSort)
        else leftSort.zipLeft(rightSort)

      sortParts *> mergeInPlace(is, buf, start, middle, end)
    }
  }

  private def mergeInPlace(is: Array[Int], buf: Array[Int], start: Int, middle: Int, end: Int): UIO[Unit] =
    ZIO.succeed {
      var i  = start / 2
      val ie = i + middle - start
      var j  = middle
      var k  = start
      JSystem.arraycopy(is, start, buf, i, middle - start)

      while (i < ie && j < end) {
        val (a, b) = (buf(i), is(j))
        if (a < b) {
          is(k) = a
          i += 1
        } else {
          is(k) = b
          j += 1
        }

        k += 1
      }

      if (i < ie) {
        JSystem.arraycopy(buf, i, is, k, ie - i)
      }
    }

  private def swap(is: Array[Int], i: Int, j: Int): Unit = {
    val tmp = is(i)
    is(i) = is(j)
    is(j) = tmp
  }
}
