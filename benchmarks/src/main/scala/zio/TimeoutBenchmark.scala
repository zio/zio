package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil.unsafeRun
import zio.stream.ZStream

import java.util.concurrent.TimeUnit

@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Fork(3)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@OperationsPerInvocation(TimeoutBenchmark.Timeouts)
class TimeoutBenchmark {
  import TimeoutBenchmark.Timeouts

  /**
   * Whether an earlier deadline is pending. Without one, each new deadline is
   * the first of the timer's queue, which wakes up the timer's thread.
   */
  @Param(Array("true", "false"))
  var otherDeadline: Boolean = _

  private var cancelOtherDeadline: Scheduler.CancelToken = _

  @Setup
  def setup(): Unit =
    if (otherDeadline) cancelOtherDeadline = Clock.globalScheduler.schedule(() => (), 30.minutes)(Unsafe)

  @TearDown
  def tearDown(): Unit =
    if (otherDeadline) { cancelOtherDeadline(); () }

  private val work = ZIO.foldLeft(0 until 100)(0)((sum, i) => ZIO.succeed(sum + i))

  private def repeated(effect: UIO[Any]): UIO[Unit] =
    ZIO.foreachDiscard(0 until Timeouts)(_ => effect)

  /** The cost of the loop and of the effect, without a timeout. */
  @Benchmark
  def noTimeout(): Unit =
    unsafeRun(repeated(ZIO.succeed(1)))

  @Benchmark
  def immediate(): Unit =
    unsafeRun(repeated(ZIO.succeed(1).timeout(1.hour)))

  /** The effect suspends once before it completes. */
  @Benchmark
  def suspending(): Unit =
    unsafeRun(repeated(ZIO.yieldNow.timeout(1.hour)))

  @Benchmark
  def working(): Unit =
    unsafeRun(repeated(work.timeout(1.hour)))

  /** The deadline fires and the effect is interrupted. */
  @Benchmark
  def elapsing(): Unit =
    unsafeRun(repeated(ZIO.never.timeout(1.micro)))

  @Benchmark
  def concurrent(): Unit =
    unsafeRun(ZIO.foreachParDiscard(0 until Timeouts)(_ => ZIO.yieldNow.timeout(1.hour)))

  /** `ZStream#timeout` runs each pull with a timeout. */
  @Benchmark
  def streamPulls(): Unit =
    unsafeRun(ZStream.range(0, Timeouts, 1).timeout(1.hour).runDrain)
}

object TimeoutBenchmark {
  final val Timeouts = 1000
}
