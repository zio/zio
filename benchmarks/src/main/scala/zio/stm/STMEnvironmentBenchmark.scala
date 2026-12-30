package zio.stm

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil.unsafeRun
import zio.ZEnvironment

import java.util.concurrent.TimeUnit

/**
 * A transaction that provides an environment to a small effect many times.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Warmup(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 1)
@Fork(3)
class STMEnvironmentBenchmark {

  private final val Size = 100

  private val ref      = TRef.unsafeMake(0)
  private val provided = ref.get.provideEnvironment(ZEnvironment.empty)
  private val stm      = STM.loopDiscard(0)(_ < Size, _ + 1)(_ => provided)

  @Benchmark
  def provideEnvironment(): Unit = unsafeRun(stm.commit)
}
