package zio.stm

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil.unsafeRun

import java.util.concurrent.TimeUnit

/**
 * Transactions that run `orElse` many times on a few `TRef`s, with a left side
 * that succeeds, fails or retries.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Warmup(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Fork(3)
class STMOrElseBenchmark {

  private final val Size = 100

  private val ref1 = TRef.unsafeMake(0)
  private val ref2 = TRef.unsafeMake(0)

  private val right = ref2.get

  private def repeated(left: STM[Any, Int]): USTM[Unit] =
    ref1.get *> STM.loopDiscard(0)(_ < Size, _ + 1)(_ => left orElse right)

  private val succeeds = repeated(ref1.get)
  private val fails    = repeated(ref1.get *> STM.fail("left"))
  private val retries  = repeated(ref1.get *> STM.retry)

  @Benchmark
  def leftSucceeds(): Unit = unsafeRun(succeeds.commit)

  @Benchmark
  def leftFails(): Unit = unsafeRun(fails.commit)

  @Benchmark
  def leftRetries(): Unit = unsafeRun(retries.commit)
}
