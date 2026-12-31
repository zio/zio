# Introduction to ZIO Metrics

> ZIO's built-in metrics system for application observability with counter, gauge, histogram, summary, and frequency metric types.

In highly concurrent applications, things are interconnected, so maintaining such a setup to run smoothly and without application downtimes is very challenging. 

Imagine we have a complex infrastructure with lots of services. Services are replicated and distributed across our servers. So we have no insight into what is happening across our services at the level of errors, response latency, service uptime, etc. With ZIO Metrics, we can capture these different metrics and provide them to a _metric service_ for later investigation.

A metric is a named value, such as a count or a distribution, that the application updates as it runs. ZIO keeps the state of every metric in a registry shared by the whole application, keyed by the metric's type, name, description and tags, so two metrics created with the same key read and update the same state.

ZIO supports 5 types of Metrics:

* **[Counter](counter.md)** — The Counter is used for any value that increases over time like _request counts_.
* **[Gauge](gauge.md)** — The gauge is a single numerical value that can go up or down over time like _memory usage_.
* **[Histogram](histogram.md)** — The Histogram is used to track the distribution of a set of observed values across a set of buckets like _request latencies_.
* **[Summary](summary.md)** — The Summary represents a sliding window of a time series along with metrics for certain percentiles of the time series, referred to as quantiles like _request latencies_.
* **[Frequency](frequency.md)** — The Frequency is a metric that counts the number of occurrences of distinct string values.

All ZIO Metrics are defined in the form of ZIO Aspects that can be applied to effects without changing the signature of the effect it is applied to:

```scala
import zio._
import zio.metrics._

def memoryUsage: ZIO[Any, Nothing, Double] = {
  import java.lang.Runtime._
  ZIO
    .succeed(getRuntime.totalMemory() - getRuntime.freeMemory())
    .map(_ / (1024.0 * 1024.0)) @@ Metric.gauge("memory_usage")
}
```

## Metric Aspects

Applying a metric with `effect @@ metric` updates the metric with each success value of the effect; a failed effect leaves the metric unchanged. To update a metric from other outcomes of an effect, `Metric` offers these aspects:

| Aspect                                             | Updates the metric with                            | When it updates                                                                                    |
| -------------------------------------------------- | -------------------------------------------------- | -------------------------------------------------------------------------------------------------- |
| `Metric#trackSuccess`, `Metric#trackSuccessWith`   | the success value, or `f` applied to it            | each success                                                                                       |
| `Metric#trackError`, `Metric#trackErrorWith`       | the error value, or `f` applied to it              | each failure whose cause holds a typed error; a cause with only defects does not update the metric |
| `Metric#trackDefect`, `Metric#trackDefectWith`     | the defect `Throwable`, or `f` applied to it       | once for each defect in the cause                                                                  |
| `Metric#trackDuration`, `Metric#trackDurationWith` | the run time as a `Duration`, or `f` applied to it | each success; a failed run is not recorded                                                         |
| `Metric#trackAll`                                  | a constant value                                   | each success, failure, defect and self-interruption, but not an interruption by another fiber      |

For example, a frequency that counts the errors of a request handler and a [timer](histogram.md) that records its successful run times can both be applied to the same effect:

```scala
import zio._
import zio.metrics._

import java.time.temporal.ChronoUnit

val requestErrors  = Metric.frequency("request_errors")
val requestLatency = Metric.timer("request_latency", ChronoUnit.MILLIS)

def handle(path: String): IO[String, Int] =
  if (path.isEmpty) ZIO.fail("empty_path") else ZIO.succeed(200)

val handled: IO[String, Int] =
  handle("/users") @@ requestErrors.trackError @@ requestLatency.trackDuration
```

To update a metric outside an aspect, call `Metric#update`. For a gauge, `Metric#modify` adds the amount to the current value, where `Metric#update` replaces it; for the other metric types the two do the same. The [counter](counter.md) and [gauge](gauge.md) pages show shorter operators for these updates, such as `Metric.CounterSyntax#increment` and `Metric.GaugeSyntax#set`.

A metric also has combinators that derive a new metric from it: `Metric#contramap` changes the input type, `Metric#map` changes the state type, `Metric#fromConst` updates with a constant whatever the input, `Metric#tagged` adds [labels](metriclabel.md), and `Metric#zip` combines two metrics into one that takes a tuple. Every constructor also has an overload that takes a `description` after the `name`. The description is part of the metric key, so a metric with a description has a different state from a metric with the same name and none.

## Reading Metrics

`Metric#value` reads the current state of one metric, and `ZIO.metrics` takes a snapshot of every metric in the application. `Metrics#prettyPrint` renders a snapshot as text with one line per metric, sorted by name, and `Metrics#dump` prints that text to the console:

```scala
import zio._
import zio.metrics._

import java.io.IOException

val requests = Metric.counter("requests")

val program: ZIO[Any, IOException, Unit] =
  for {
    _        <- ZIO.succeed(2L) @@ requests
    state    <- requests.value
    _        <- Console.printLine(s"requests: ${state.count}")
    snapshot <- ZIO.metrics
    _        <- snapshot.dump
  } yield ()
```

The state that `Metric#value` returns depends on the metric type:

| Metric type | State                   | Fields                                                                                                                    |
| ----------- | ----------------------- | ------------------------------------------------------------------------------------------------------------------------- |
| Counter     | `MetricState.Counter`   | `count: Double`                                                                                                           |
| Gauge       | `MetricState.Gauge`     | `value: Double`                                                                                                           |
| Histogram   | `MetricState.Histogram` | `buckets: Chunk[(Double, Long)]`, `count: Long`, `min: Double`, `max: Double`, `sum: Double`                              |
| Summary     | `MetricState.Summary`   | `error: Double`, `quantiles: Chunk[(Double, Option[Double])]`, `count: Long`, `min: Double`, `max: Double`, `sum: Double` |
| Frequency   | `MetricState.Frequency` | `occurrences: Map[String, Long]`                                                                                          |

Each metric is identified by a `MetricKey`, which combines its name, its type (a `MetricKeyType`, which also holds settings such as the boundaries of a histogram), its tags and its description. Two metrics with the same name but a different type, tags, description or boundaries have different keys, so they keep separate states. A snapshot from `ZIO.metrics` holds a set of `MetricPair`s, each a `MetricPair#metricKey` together with the `MetricPair#metricState` of that key. To export metrics to a system that ZIO has no backend for, we read the pairs and match on the state:

```scala
import zio._
import zio.metrics._

val counterLines: UIO[List[String]] =
  ZIO.metrics.map { snapshot =>
    snapshot.metrics.toList.flatMap { pair =>
      pair.metricState match {
        case MetricState.Counter(count) =>
          List(s"${pair.metricKey.name}${pair.metricKey.tags.mkString("{", ",", "}")} $count")
        case _ =>
          Nil
      }
    }
  }
```

`MetricKey.counter`, `MetricKey.gauge`, `MetricKey.histogram`, `MetricKey.summary` and `MetricKey.frequency` build keys directly, and `Metric.fromMetricKey` turns a key into a metric. `MetricKey#tagged` returns a key with more tags.

## Runtime Metrics

The ZIO runtime can record metrics about the fibers it runs. They are defined in `Metric.runtime`:

| Metric                              | Name                       | Type      | Records                                                                                                            |
| ----------------------------------- | -------------------------- | --------- | ------------------------------------------------------------------------------------------------------------------ |
| `Metric.runtime.fibersStarted`      | `zio_fiber_started`        | counter   | the fibers started                                                                                                 |
| `Metric.runtime.fiberSuccesses`     | `zio_fiber_successes`      | counter   | the fibers that end with a success                                                                                 |
| `Metric.runtime.fiberFailures`      | `zio_fiber_failures`       | counter   | the fibers that end in failure                                                                                     |
| `Metric.runtime.fiberFailureCauses` | `zio_fiber_failure_causes` | frequency | the class names of the failures and defects of the fibers that end in failure                                      |
| `Metric.runtime.fiberForkLocations` | `zio_fiber_fork_locations` | frequency | the source location where each fiber was forked                                                                    |
| `Metric.runtime.fiberLifetimes`     | `zio_fiber_lifetimes`      | histogram | the lifetime of each fiber that ends, in seconds, in buckets from 0.001 doubling to 524.288 plus `Double.MaxValue` |

The runtime updates these metrics only while the `RuntimeFlag.RuntimeMetrics` flag is on, and it is off by default, so without it they stay at zero. The `Runtime.enableRuntimeMetrics` layer turns the flag on; in a `ZIOAppDefault`, we provide it as the `bootstrap` layer:

```scala
import zio._
import zio.metrics._

object RuntimeMetricsApp extends ZIOAppDefault {
  override val bootstrap: ZLayer[ZIOAppArgs, Any, Any] = Runtime.enableRuntimeMetrics

  val run =
    for {
      _       <- ZIO.foreachParDiscard(1 to 10)(_ => ZIO.sleep(10.millis))
      started <- Metric.runtime.fibersStarted.value
      _       <- Console.printLine(s"Fibers started: ${started.count}")
    } yield ()
}
```

## Polling Metrics

Some values are not the result of an effect we run, such as the size of a queue or the memory in use; we read them at regular intervals instead. A `PollingMetric` pairs a metric with an effect that reads such a value. `PollingMetric#launch` starts a background fiber that, on the given schedule, runs the effect and updates the metric with its result. The first poll happens after the first delay of the schedule, and the fiber is interrupted when the scope closes:

```scala
import zio._
import zio.metrics._

def queueSize(queue: Queue[Int]): PollingMetric[Any, Nothing, MetricState.Gauge] =
  PollingMetric(Metric.gauge("queue_size").contramap[Int](_.toDouble), queue.size)

val program: ZIO[Scope, Nothing, Unit] =
  for {
    queue <- Queue.unbounded[Int]
    _     <- queueSize(queue).launch(Schedule.fixed(5.seconds))
    _     <- queue.offerAll(List(1, 2, 3))
  } yield ()
```

`PollingMetric#pollAndUpdate` polls and updates once, `PollingMetric#retry` retries a failed poll with a schedule, `PollingMetric#blocking` polls on the blocking thread pool, and `PollingMetric#zip` and `PollingMetric.collectAll` combine several polling metrics into one. The [JVM metrics](jvm.md) are built on `PollingMetric`.

## Metric Backends

After adding metrics into our application, whenever we want we can capture snapshots of all metrics recorded by our application, by any of the metric backends supported by [ZIO Metrics Connectors](https://github.com/zio/zio-metrics-connectors) project.

Here is an example of adding a Prometheus connector to our application:

```scala title="examples/jvm/src/main/scala/zio/examples/metrics/MetricAppExample.scala" 
package zio.examples.metrics

import zio._
import zio.http._
import zio.metrics.Metric
import zio.metrics.connectors.prometheus.PrometheusPublisher
import zio.metrics.connectors.{MetricsConfig, prometheus}

object MetricAppExample extends ZIOAppDefault {
  def memoryUsage: ZIO[Any, Nothing, Double] = {
    import java.lang.Runtime._
    ZIO
      .succeed(getRuntime.totalMemory() - getRuntime.freeMemory())
      .map(_ / (1024.0 * 1024.0)) @@ Metric.gauge("memory_usage")
  }

  private val httpApp =
    Routes(
      Method.GET / "metrics" ->
        handler(ZIO.serviceWithZIO[PrometheusPublisher](_.get.map(Response.text))),
      Method.GET / "foo" -> handler {
        for {
          _    <- memoryUsage
          time <- Clock.currentDateTime
        } yield Response.text(s"$time\t/foo API called")
      }
    )

  override def run = Server
    .serve(httpApp)
    .provide(
      // ZIO Http default server layer, default port: 8080
      Server.default,
      // The prometheus reporting layer
      prometheus.prometheusLayer,
      prometheus.publisherLayer,
      // Interval for polling metrics
      ZLayer.succeed(MetricsConfig(5.seconds))
    )
}
```

To run this example we need to add the following lines to our `build.sbt` file:

```scala
libraryDependencies ++= Seq(
  "dev.zio" %% "zio-metrics-connectors"            % "2.5.8",
  "dev.zio" %% "zio-metrics-connectors-prometheus" % "2.5.8",
  "dev.zio" %% "zio-http"                          % "3.4.0"
)
```

[ZIO Metrics Connectors](https://zio.dev/zio-metrics-connectors) supports the following backends:

- [Prometheus](https://prometheus.io/)
- [Datadog](https://www.datadoghq.com/)
- [New Relic](https://newrelic.com/)
- [StatsD](https://github.com/statsd/statsd)
- [Micrometer](https://micrometer.io/)
