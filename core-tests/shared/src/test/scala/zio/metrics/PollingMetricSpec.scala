package zio.metrics

import zio._
import zio.test._
import TestAspect._
import java.util.concurrent.TimeUnit

object PollingMetricSpec extends ZIOBaseSpec {

  def spec = suite("PollingMetricSpec")(
    test("`launch` should be interruptible.") {

      for {
        name           <- Clock.currentTime(TimeUnit.NANOSECONDS).map(ns => s"gauge-$ns")
        (gauge, metric) = makePollingGauge(name, 1.0)
        f0             <- metric.launch(Schedule.forever.delayed(_ => 250.millis))
        _              <- f0.interrupt
        state          <- gauge.value
      } yield assertTrue(state.value == 0.0)

    } @@ flaky,
    test("`launch` should update the  internal metric using the provided Schedule.") {

      for {
        name           <- Clock.currentTime(TimeUnit.NANOSECONDS).map(ns => s"gauge-$ns")
        (gauge, metric) = makePollingGauge(name, 1.0)
        f0             <- metric.launch(Schedule.once)
        _              <- f0.join
        state          <- gauge.value
      } yield assertTrue(state.value == 1.0)

    },
    test("collectAll should generate a metric that polls all the provided metrics") {
      val gaugeIncrement1 = 1.0
      val gaugeIncrement2 = 2.0
      val pollingCount    = 2
      for {
        name1            <- Clock.currentTime(TimeUnit.NANOSECONDS).map(ns => s"gauge1-$ns")
        name2            <- Clock.currentTime(TimeUnit.NANOSECONDS).map(ns => s"gauge2-$ns")
        (gauge1, metric1) = makePollingGauge(name1, gaugeIncrement1)
        (gauge2, metric2) = makePollingGauge(name2, gaugeIncrement2)
        metric            = PollingMetric.collectAll(Seq(metric1, metric2))
        f0               <- metric.launch(Schedule.recurs(pollingCount))
        _                <- f0.join
        state1           <- gauge1.value
        state2           <- gauge2.value
      } yield assertTrue(
        state1.value == gaugeIncrement1 * pollingCount && state2.value == gaugeIncrement2 * pollingCount
      )
    },
    test("the metric of collectAll modifies all the provided metrics") {
      val first   = PollingMetric(Metric.gauge("modified1"), ZIO.succeed(1.0))
      val second  = PollingMetric(Metric.gauge("modified2"), ZIO.succeed(2.0))
      val polling = PollingMetric.collectAll(Chunk(first, second))
      for {
        values <- polling.poll
        _      <- polling.metric.modify(values)
        _      <- polling.metric.modify(values)
        state1 <- Metric.gauge("modified1").value
        state2 <- Metric.gauge("modified2").value
      } yield assertTrue(state1.value == 2.0, state2.value == 4.0)
    },
    test("the metric of collectAll adds its tags to all the provided metrics") {
      val gauges  = Chunk(Metric.gauge("collected1").tagged("key", "first"), Metric.gauge("collected2"))
      val polling = gauges.map(PollingMetric(_, ZIO.succeed(1.0)))
      val metric  = PollingMetric.collectAll(polling).metric.tagged("key", "last")
      for {
        states   <- metric.value
        snapshot <- ZIO.metrics
        tags      = snapshot.metrics.map(_.metricKey).filter(_.name.startsWith("collected")).map(k => k.name -> k.tags)
      } yield assertTrue(
        states.size == 2,
        tags == Set("collected1", "collected2").map(name => name -> Set(MetricLabel("key", "last")))
      )
    }
  ) @@ withLiveClock

  private def makePollingGauge(name: String, increment: Double) = {
    val gauge = Metric.gauge(name)

    def metric = PollingMetric(
      gauge,
      gauge.value.map(_.value + increment)
    )

    (gauge, metric)
  }
}
