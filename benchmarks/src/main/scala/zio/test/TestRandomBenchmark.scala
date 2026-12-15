package zio.test

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio._

import java.util.concurrent.TimeUnit

/**
 * Measures drawing values from `TestRandom` with nothing fed to it, the case of
 * every generator in a property test.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class TestRandomBenchmark {

  private val random: TestRandom.Test = TestRandom.unsafe.make(TestRandom.DefaultData)(Unsafe.unsafe)

  private var runtime: Runtime.Scoped[TestEnvironment] = _

  private val listOfInts: UIO[Option[List[Int]]] = Gen.listOfN(1000)(Gen.int).runHead(Trace.empty)

  @Setup
  def setup(): Unit =
    runtime = Unsafe.unsafe(implicit unsafe => Runtime.unsafe.fromLayer(testEnvironment)(Trace.empty, unsafe))

  @TearDown
  def tearDown(): Unit =
    Unsafe.unsafe(implicit unsafe => runtime.unsafe.shutdown())

  @Benchmark
  def nextInt1000(): Int = {
    val unsafeRandom = random.unsafe
    var sum          = 0
    var i            = 0
    while (i < 1000) {
      sum += unsafeRandom.nextInt()(Unsafe.unsafe)
      i += 1
    }
    sum
  }

  @Benchmark
  def genListOfN1000Ints(): Option[List[Int]] =
    Unsafe.unsafe(implicit unsafe => runtime.unsafe.run(listOfInts)(Trace.empty, unsafe).getOrThrowFiberFailure())
}
