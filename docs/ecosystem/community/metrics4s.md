---
id: metrics4s
title: "metrics4s"
---

[metrics4s](https://oss.sendline.now/metrics4s/) is a typed metrics library for Scala 3 on the native Prometheus Java client. It has a ZIO module, `metrics4s-zio`, with metrics of the ZIO runtime itself.

## Introduction

Metrics are defined once as values, registered against a backend, and recorded through typed handles. The runtime and the backend are separate modules, each wired in through a `given` import.

Key features of metrics4s:
- **Compile-Time Checks** — Prometheus naming rules are checked by the compiler, the unit is part of the type, and labels come from enums or named tuples.
- **Every Series From the First Scrape** — Labelled metrics are created at zero for every known label value, so dashboards and alerts see them before the first event.
- **ZIO Runtime Metrics** — `ZioRuntimeMetrics.scoped` exports executor metrics and fiber counts, collected through a `Supervisor`.
- **Dashboards From Definitions** — `metrics4s-grafana` builds Grafana dashboards, Prometheus alert rules and documentation tables from the same definitions.
- **Testkit** — `metrics4s-testkit` gives each test its own registry, typed reads of the recorded values and a check that every metric is on a dashboard.

## Installation

In order to use this library, we need to add the following lines to our `build.sbt` file:

```scala
libraryDependencies ++= Seq(
  "now.sendline" %% "metrics4s-zio"        % "2.0.0",
  "now.sendline" %% "metrics4s-prometheus" % "2.0.0"
)
```

## Example

In the following example, we define a counter labelled by an enum and a histogram, serve them on `http://localhost:9090/metrics` together with JVM and ZIO runtime metrics, and record one item:

```scala
import zio.*
import io.prometheus.metrics.model.registry.PrometheusRegistry

import metrics4s.*
import metrics4s.prometheus.{PrometheusExporter, PrometheusMetrics}
import metrics4s.runtime.zio.ZioRuntimeMetrics

import metrics4s.runtime.zio.ZioInstances.given
import metrics4s.runtime.zio.syntax.given

enum Outcome derives LabelValue:
  case Ok, Skipped, Error

object Outcome:
  given Labels[Outcome] = Labels.single("outcome")

object ProcessorMetrics:
  val processed   = Counter("processor_items", "Processed items by outcome").labelled[Outcome]
  val processTime = Histogram.seconds("processor_process_seconds", "Processing of one item", Buckets.Normal)

object Main extends ZIOAppDefault:
  private val registry = PrometheusRegistry()

  given Metrics[Task] = PrometheusMetrics[Task](registry)

  def run =
    for
      _                        <- PrometheusExporter.allocated[Task](9090, registry).toScoped
      _                        <- PrometheusMetrics.jvm[Task](registry)
      _                        <- ZioRuntimeMetrics.scoped
      (processed, processTime) <- Metrics[Task].registerAll((ProcessorMetrics.processed, ProcessorMetrics.processTime))
      _                        <- processTime.timed(Console.printLine("first item"))
      _                        <- processed.inc(Outcome.Ok)
      _                        <- ZIO.never
    yield ()
```

The first scrape already shows `processor_items_total` for all three outcomes, the last two at zero.

For the full documentation, see the [metrics4s documentation](https://oss.sendline.now/metrics4s/).
