# JVM Metrics

> ZIO has built-in support for collecting JVM Metrics. The `zio.metrics.jvm` package is part of ZIO core on the JVM only, so these metrics are not available on Scala.js or Scala Native. The metrics follow the JVM metrics of the [Prometheus Java client](https://github.com/prometheus/client_java). `DefaultJvmMetrics.liveV2` and the deprecated `DefaultJvmMetrics.live` differ only in the names of the memory pool metrics: `liveV2` uses the names of client_java 1.0, and `live` those of client_java 0.16 (see the client_java [migration notes](https://github.com/prometheus/client_java/blob/main/docs/content/migration/simpleclient.md#jvm-metrics)).

There are eight categories of JVM metrics. Let's look at them one by one:

- Buffer Pools
    - `jvm_buffer_pool_used_bytes` — Used bytes of a given JVM buffer pool.
    - `jvm_buffer_pool_capacity_bytes` — Bytes capacity of a given JVM buffer pool.
    - `jvm_buffer_pool_used_buffers` — Used buffers of a given JVM buffer pool.
- Class Loading
    - `jvm_classes_loaded` — The number of classes that are currently loaded in the JVM
    - `jvm_classes_loaded_total` — The total number of classes that have been loaded since the JVM has started execution
    - `jvm_classes_unloaded_total` — The total number of classes that have been unloaded since the JVM has started
      execution
- Garbage Collector
    - `jvm_gc_collection_seconds_sum` — Time spent in a given JVM garbage collector in seconds.
    - `jvm_gc_collection_seconds_count` — Number of collections of a given JVM garbage collector.
- Memory Allocation
    - `jvm_memory_pool_allocated_bytes_total` — Total bytes allocated in a given JVM memory pool. Only updated after GC, not continuously.
- Memory Pools (the names of `MemoryPools.liveV2`, with the names of the deprecated `MemoryPools.live` in parentheses; a metric without a name in parentheses has the same name in both)
    - `jvm_memory_used_bytes` (`jvm_memory_bytes_used`) — Used bytes of a given JVM memory area.
    - `jvm_memory_committed_bytes` (`jvm_memory_bytes_committed`) — Committed (bytes) of a given JVM memory area.
    - `jvm_memory_max_bytes` (`jvm_memory_bytes_max`) — Max (bytes) of a given JVM memory area.
    - `jvm_memory_init_bytes` (`jvm_memory_bytes_init`) — Initial bytes of a given JVM memory area.
    - `jvm_memory_pool_used_bytes` (`jvm_memory_pool_bytes_used`) — Used bytes of a given JVM memory pool.
    - `jvm_memory_pool_committed_bytes` (`jvm_memory_pool_bytes_committed`) — Committed bytes of a given JVM memory pool.
    - `jvm_memory_pool_max_bytes` (`jvm_memory_pool_bytes_max`) — Max bytes of a given JVM memory pool.
    - `jvm_memory_pool_init_bytes` (`jvm_memory_pool_bytes_init`) — Initial bytes of a given JVM memory pool.
    - `jvm_memory_pool_collection_used_bytes` — Used bytes of a given JVM memory pool after the last collection (0 when the pool reports no collection usage).
    - `jvm_memory_pool_collection_committed_bytes` — Committed bytes of a given JVM memory pool after the last collection.
    - `jvm_memory_pool_collection_max_bytes` — Max bytes of a given JVM memory pool after the last collection.
    - `jvm_memory_pool_collection_init_bytes` — Initial bytes of a given JVM memory pool after the last collection.
    - `jvm_memory_objects_pending_finalization` — Number of objects that are pending finalization.
- Standard
    - `process_cpu_seconds_total` — Total user and system CPU time spent in seconds.
    - `process_start_time_seconds` — Start time of the process since unix epoch in seconds.
    - `process_open_fds` — Number of open file descriptors.
    - `process_max_fds` — Maximum number of open file descriptors.
    - `process_virtual_memory_bytes` — Virtual memory size in bytes.
    - `process_resident_memory_bytes` — Resident memory size in bytes.
- Thread
    - `jvm_threads_current` — Current thread count of a JVM.
    - `jvm_threads_daemon` — Daemon thread count of a JVM.
    - `jvm_threads_peak` — Peak thread count of a JVM.
    - `jvm_threads_started_total` — Started thread count of a JVM.
    - `jvm_threads_deadlocked` — Cycles of JVM-threads that are in deadlock waiting to acquire object monitors or ownable synchronizers.
    - `jvm_threads_deadlocked_monitor` — Cycles of JVM-threads that are in deadlock waiting to acquire object monitors.
    - `jvm_threads_state` — Current count of threads by state.
- Version Info
    - `jvm_info`
        - `version` — java.runtime.version 
        - `vendor` — java.vm.vendor
        - `runtime` — java.runtime.name

## Collecting Metrics

The JVM metrics are collected by layers, either provided to a ZIO application or started by a separate application that runs alongside it.

### Collecting Inside a ZIO Application

The JVM metrics are collected by the following ZIO services:
- BufferPools
- ClassLoading
- GarbageCollector
- MemoryAllocation
- MemoryPools
- Standard
- Thread
- VersionInfo

All of these services are available in the `zio.metrics.jvm` package. Each service has a layer in its companion object, such as `Thread.live` for `Thread`; for `MemoryPools` it is `MemoryPools.liveV2`, because `MemoryPools.live` is deprecated. `MemoryAllocation.live` and `VersionInfo.live` need no input. The other layers poll their metrics, so they need a `JvmMetricsSchedule`, for example `JvmMetricsSchedule.default`, and `BufferPools.live` provides a `Reloadable[BufferPools]` (see [Schedules](#schedules)).

To collect only the thread and garbage collector metrics on the default schedule:

```scala
import zio._
import zio.metrics.jvm.{GarbageCollector, JvmMetricsSchedule, Thread}

val threadAndGcMetrics: ZLayer[Any, Throwable, Thread with GarbageCollector] =
  JvmMetricsSchedule.default >>> (Thread.live ++ GarbageCollector.live)
```

To collect all of them at once, we provide the `DefaultJvmMetrics.liveV2` layer to our application. When the rest of the application does not use its services, `ZLayer#unit` replaces the layer's output with `Unit`, so `ZIO#provide` still builds the layer, for its side effect of starting the collection, and does not warn that it is unused. The following application serves all its metrics, the JVM metrics included, in the Prometheus format on `/metrics`:

```scala title="examples/jvm/src/main/scala/zio/examples/metrics/JvmMetricAppExample.scala" 
package zio.examples.metrics

import zio._
import zio.http._
import zio.metrics.connectors.prometheus.PrometheusPublisher
import zio.metrics.connectors.{MetricsConfig, prometheus}
import zio.metrics.jvm.DefaultJvmMetrics

object JvmMetricAppExample extends ZIOAppDefault {
  private val httpApp =
    Routes(
      Method.GET / "metrics" ->
        handler(ZIO.serviceWithZIO[PrometheusPublisher](_.get.map(Response.text)))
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
      ZLayer.succeed(MetricsConfig(5.seconds)),

      // Default JVM Metrics
      DefaultJvmMetrics.liveV2.unit
    )
}
```

### Collecting as a Sidecar to a ZIO Application

ZIO JVM metrics have built-in applications that collect the JVM metrics. They can be composed with other ZIO applications as a _sidecar_. By doing so, we are able to collect JVM metrics without modifying our main ZIO application. `DefaultJvmMetrics.appV2` is a `ZIOAppDefault` whose `bootstrap` layer is `DefaultJvmMetrics.liveV2` and whose `run` does nothing (the deprecated `DefaultJvmMetrics.app` uses `DefaultJvmMetrics.live`). [`ZIOApp#<>`](../../core/zioapp.md#composing-zio-applications) combines the bootstrap layers of two applications and runs the two applications in parallel, so the JVM metrics are collected while `MyApp` runs:

```scala
import zio._
import zio.metrics.jvm.DefaultJvmMetrics

object MyApp extends ZIOAppDefault {
  def run = Console.printLine("Running...") *> ZIO.sleep(1.minute)
}

object Main extends ZIOApp.Proxy(MyApp <> DefaultJvmMetrics.appV2)
```

## Schedules

A `JvmMetricsSchedule` holds the two schedules of the JVM metrics: `updateMetrics` drives the update of each polled metric, and `reloadDynamicMetrics` rebuilds the `BufferPools` layer, which reads the list of buffer pools again. `JvmMetricsSchedule.default` uses `Schedule.fixed(10.seconds)` for `updateMetrics`, so the first update of a polled metric happens 10 seconds after its layer starts, and `Schedule.fixed(1.minute)` for `reloadDynamicMetrics`. `MemoryAllocation` uses neither: it updates its counter after garbage collections. `VersionInfo` sets `jvm_info` once, when its layer is built.

The `DefaultJvmMetrics` object uses `JvmMetricsSchedule.default`. To use other schedules, we extend the `DefaultJvmMetrics` trait and override `DefaultJvmMetrics#jvmMetricsSchedule`; `MyJvmMetrics.liveV2` and `MyJvmMetrics.appV2` then use these schedules:

```scala
import zio._
import zio.metrics.jvm.{DefaultJvmMetrics, JvmMetricsSchedule}

object MyJvmMetrics extends DefaultJvmMetrics {
  override protected def jvmMetricsSchedule: ULayer[JvmMetricsSchedule] =
    ZLayer.succeed(JvmMetricsSchedule(Schedule.fixed(30.seconds), Schedule.fixed(5.minutes)))
}

val jvmMetrics: ZLayer[Any, Throwable, Unit] = MyJvmMetrics.liveV2.unit
```

`DefaultJvmMetrics#withMemoryPoolsLayer` builds the same set of layers with a memory pools layer of your choice: `DefaultJvmMetrics#liveV2` is `withMemoryPoolsLayer(MemoryPools.liveV2)`, and the deprecated `DefaultJvmMetrics#live` is `withMemoryPoolsLayer(MemoryPools.live)`.
