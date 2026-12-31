package zio.metrics

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._
import zio.{Chunk, ZIO, durationInt}

import java.util.concurrent.TimeUnit

/**
 * Reads the state of every metric, as a metrics backend does each time it
 * polls.
 */
@State(JScope.Benchmark)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Measurement(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 3)
@Warmup(iterations = 5, timeUnit = TimeUnit.SECONDS, time = 3)
@Fork(value = 3)
class MetricSnapshotBenchmark {

  @Setup
  def setup(): Unit = {
    val boundaries = MetricKeyType.Histogram.Boundaries.linear(0.0, 10.0, 11)
    unsafeRun {
      ZIO.foreachDiscard(1 to 20) { i =>
        val histogram = Metric.histogram(s"histogram$i", boundaries)
        val frequency = Metric.frequency(s"frequency$i")
        val summary   = Metric.summary(s"summary$i", 1.hour, 100, 0.03, Chunk(0.5, 0.95, 0.99))

        Metric.counter(s"counter$i").increment *>
          Metric.gauge(s"gauge$i").set(i.toDouble) *>
          ZIO.foreachDiscard(1 to 100) { j =>
            histogram.update(j.toDouble) *> frequency.update(s"word${j % 10}") *> summary.update(j.toDouble)
          }
      }
    }
  }

  @Benchmark
  def snapshot(): Metrics =
    unsafeRun(ZIO.metrics)
}
