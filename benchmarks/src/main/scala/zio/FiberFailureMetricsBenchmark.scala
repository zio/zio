package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}

import java.util.concurrent.TimeUnit

/**
 * Forks fibers that fail, on a runtime with the runtime metrics enabled: each
 * failure is attributed to the fiber whose traces it carries. `failSingle`
 * fails with one `Fail` node; `failThenDie` with a `Then` of a `Fail` and the
 * `Die` of a finalizer.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1, timeUnit = TimeUnit.SECONDS)
@Fork(3)
class FiberFailureMetricsBenchmark {

  @Param(Array("100"))
  var fibers: Int = _

  private var runtime: Runtime.Scoped[Unit] = _

  private val boom = new RuntimeException("boom")

  @Setup(Level.Trial)
  def setup(): Unit =
    runtime = Unsafe.unsafe(implicit unsafe => Runtime.unsafe.fromLayer(Runtime.enableRuntimeMetrics))

  @TearDown(Level.Trial)
  def tearDown(): Unit =
    Unsafe.unsafe(implicit unsafe => runtime.unsafe.shutdown())

  @Benchmark
  def failSingle(): Unit =
    run(ZIO.fail("boom"))

  @Benchmark
  def failThenDie(): Unit =
    run(ZIO.fail("boom").ensuring(ZIO.die(boom)))

  private def run(failing: IO[String, Nothing]): Unit =
    Unsafe.unsafe { implicit unsafe =>
      runtime.unsafe.run(ZIO.foreachDiscard(1 to fibers)(_ => failing.fork.flatMap(_.await))).getOrThrowFiberFailure()
    }
}
