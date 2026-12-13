package zio.test

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil.repeat
import zio._

import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Measures the services of the test environment as a test uses them: reading
 * the `TestClock` without adjusting it, running effects with `live`, and
 * printing to the `TestConsole`, silent or echoing to the live console.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 2)
@Measurement(iterations = 6, time = 2)
@Fork(1)
class TestServicesBenchmark {
  import TestServicesBenchmark._

  private implicit val trace: Trace = Trace.empty

  private var runtime: Runtime.Scoped[TestEnvironment]      = _
  private var quietRuntime: Runtime.Scoped[TestEnvironment] = _

  private val nanoTimes: UIO[Long]                    = repeat(1000)(Clock.nanoTime)
  private val lives: UIO[Unit]                        = repeat(1000)(Live.live(ZIO.unit))
  private val printLines: IO[IOException, Unit]       = repeat(1000)(Console.printLine("x"))
  private val silentPrintLines: IO[IOException, Unit] = TestConsole.clearOutput *> TestConsole.silent(printLines)
  private val debugPrintLines: IO[IOException, Unit]  = TestConsole.clearOutput *> TestConsole.debug(printLines)

  @Setup
  def setup(): Unit =
    Unsafe.unsafe { implicit unsafe =>
      runtime = Runtime.unsafe.fromLayer(testEnvironment)
      quietRuntime = Runtime.unsafe.fromLayer(
        ZLayer.succeedEnvironment(
          ZEnvironment[Clock, Console, System, Random](
            Clock.ClockLive,
            QuietConsole,
            System.SystemLive,
            Random.RandomLive
          )
        ) >>> TestEnvironment.live
      )
    }

  @TearDown
  def tearDown(): Unit =
    Unsafe.unsafe { implicit unsafe =>
      runtime.unsafe.shutdown()
      quietRuntime.unsafe.shutdown()
    }

  @Benchmark
  def clockNanoTime1000(): Long =
    run(runtime)(nanoTimes)

  @Benchmark
  def live1000(): Unit =
    run(runtime)(lives)

  @Benchmark
  def consolePrintLineSilent1000(): Unit =
    run(runtime)(silentPrintLines)

  @Benchmark
  def consolePrintLineDebug1000(): Unit =
    run(quietRuntime)(debugPrintLines)

  private def run[E, A](runtime: Runtime.Scoped[TestEnvironment])(zio: IO[E, A]): A =
    Unsafe.unsafe { implicit unsafe =>
      // Every printed line is also recorded as an annotation of the test; drop
      // them so that they do not pile up across invocations.
      runtime.environment.get[Annotations].asInstanceOf[Annotations.Test].ref.unsafe.set(TestAnnotationMap.empty)
      runtime.unsafe.run(zio).getOrThrowFiberFailure()
    }
}

object TestServicesBenchmark {

  /**
   * A live console that drops what it is given, so that the debug benchmark
   * measures the test console rather than the terminal.
   */
  object QuietConsole extends Console {
    def print(line: => Any)(implicit trace: Trace): IO[IOException, Unit]          = ZIO.unit
    def printError(line: => Any)(implicit trace: Trace): IO[IOException, Unit]     = ZIO.unit
    def printLine(line: => Any)(implicit trace: Trace): IO[IOException, Unit]      = ZIO.unit
    def printLineError(line: => Any)(implicit trace: Trace): IO[IOException, Unit] = ZIO.unit
    def readLine(implicit trace: Trace): IO[IOException, String] =
      ZIO.fail(new IOException("There is no input"))
  }
}
