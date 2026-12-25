package zio.metrics

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.{Duration, ZIO}

import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit

@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 3)
@Warmup(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 3)
@Fork(value = 3)
class MetricBenchmarks {

  @Benchmark
  def exponentialStatic(): Unit = {
    val metric = Metric.histogram("exponential", MetricKeyType.Histogram.Boundaries.exponential(1.0, 2.0, 64))
    unsafeRun(ZIO.foreachDiscard(1 to 100000)(i => metric.update(i.toDouble)))
  }

  @Benchmark
  def exponentialDynamic(): Unit =
    unsafeRun {
      ZIO.foreachDiscard(1 to 100000) { i =>
        Metric.histogram("exponential", MetricKeyType.Histogram.Boundaries.exponential(1.0, 2.0, 64)).update(i.toDouble)
      }
    }

  private val counter       = Metric.counter("counter")
  private val taggedCounter = Metric.counter("tagged_counter").tagged("key", "value")
  private val timer         = Metric.timer("timer", ChronoUnit.MILLIS)
  private val duration      = Duration.fromMillis(42)

  @Benchmark
  def counterIncrement(): Unit =
    unsafeRun(ZIO.foreachDiscard(1 to 100000)(_ => counter.increment))

  @Benchmark
  def taggedCounterIncrement(): Unit =
    unsafeRun(ZIO.foreachDiscard(1 to 100000)(_ => taggedCounter.increment))

  @Benchmark
  def taggedCounterIncrementInTaggedRegion(): Unit =
    unsafeRun(ZIO.tagged("region", "value")(ZIO.foreachDiscard(1 to 100000)(_ => taggedCounter.increment)))

  @Benchmark
  def timerUpdate(): Unit =
    unsafeRun(ZIO.foreachDiscard(1 to 100000)(_ => timer.update(duration)))
}
