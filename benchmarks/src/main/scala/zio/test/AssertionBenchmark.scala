package zio.test

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.test.Assertion.equalTo

import java.util.concurrent.TimeUnit

/**
 * Measures passing assertions, which build their trace and, before #11744, the
 * failure messages they never show.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class AssertionBenchmark {
  import AssertionBenchmark._

  private val list10a: List[Int]   = List.range(0, 10)
  private val list10b: List[Int]   = List.range(0, 10)
  private val list1000a: List[Int] = List.range(0, 1000)
  private val list1000b: List[Int] = List.range(0, 1000)

  private val items: List[Item]    = List.tabulate(100)(i => Item(i, s"item-$i", List(i, i + 1)))
  private val expected: List[Item] = List.tabulate(100)(i => Item(i, s"item-$i", List(i, i + 1)))

  private val a: A   = A(B(C(42)))
  private val e: Int = 42

  @Benchmark
  def assertTrueListEquals10(): Boolean =
    assertTrue(list10a == list10b).isSuccess

  @Benchmark
  def assertTrueListEquals1000(): Boolean =
    assertTrue(list1000a == list1000b).isSuccess

  @Benchmark
  def assertEqualToCaseClassList(): Boolean =
    assert(items)(equalTo(expected)).isSuccess

  @Benchmark
  def assertTrueNestedField(): Boolean =
    assertTrue(a.b.c.d == e).isSuccess
}

object AssertionBenchmark {
  final case class Item(id: Int, name: String, values: List[Int])
  final case class C(d: Int)
  final case class B(c: C)
  final case class A(b: B)
}
