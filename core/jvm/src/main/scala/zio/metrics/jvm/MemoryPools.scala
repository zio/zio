package zio.metrics.jvm

import zio._
import zio.metrics._

import java.lang.management.{ManagementFactory, MemoryPoolMXBean, MemoryUsage}
import scala.jdk.CollectionConverters._

/**
 * The polling metrics of JVM memory (`MemoryMXBean` and `MemoryPoolMXBean`).
 * `MemoryPools.liveV2` uses the names of the Prometheus Java client 1.0. Each
 * one is a gauge.
 *
 * @param memoryBytesUsed
 *   `jvm_memory_used_bytes`: the used bytes of the heap and of the non-heap
 *   memory, tagged with `area` (`heap` or `nonheap`)
 * @param memoryBytesCommitted
 *   `jvm_memory_committed_bytes`: the committed bytes of each memory area
 * @param memoryBytesMax
 *   `jvm_memory_max_bytes`: the maximum bytes of each memory area
 * @param memoryBytesInit
 *   `jvm_memory_init_bytes`: the initial bytes of each memory area
 * @param poolBytesUsed
 *   `jvm_memory_pool_used_bytes`: the used bytes of each memory pool, tagged
 *   with `pool`, together with `jvm_memory_pool_collection_used_bytes`, the
 *   used bytes after the last collection (0 when the pool reports no collection
 *   usage)
 * @param poolBytesCommitted
 *   `jvm_memory_pool_committed_bytes`, together with
 *   `jvm_memory_pool_collection_committed_bytes`
 * @param poolBytesMax
 *   `jvm_memory_pool_max_bytes`, together with
 *   `jvm_memory_pool_collection_max_bytes`
 * @param poolBytesInit
 *   `jvm_memory_pool_init_bytes`, together with
 *   `jvm_memory_pool_collection_init_bytes`
 */
final case class MemoryPools(
  memoryBytesUsed: PollingMetric[Any, Throwable, Chunk[MetricState.Gauge]],
  memoryBytesCommitted: PollingMetric[Any, Throwable, Chunk[MetricState.Gauge]],
  memoryBytesMax: PollingMetric[Any, Throwable, Chunk[MetricState.Gauge]],
  memoryBytesInit: PollingMetric[Any, Throwable, Chunk[MetricState.Gauge]],
  poolBytesUsed: PollingMetric[Any, Throwable, Chunk[MetricState.Gauge]],
  poolBytesCommitted: PollingMetric[Any, Throwable, Chunk[MetricState.Gauge]],
  poolBytesMax: PollingMetric[Any, Throwable, Chunk[MetricState.Gauge]],
  poolBytesInit: PollingMetric[Any, Throwable, Chunk[MetricState.Gauge]]
)

/**
 * The layers that collect the memory metrics.
 */
object MemoryPools {
  sealed private trait Area { val label: String }
  private case object Heap    extends Area { override val label: String = "heap"    }
  private case object NonHeap extends Area { override val label: String = "nonheap" }

  private def pollingMemoryMetric(
    name: String,
    pollHeap: ZIO[Any, Throwable, Long],
    pollNonHeap: ZIO[Any, Throwable, Long]
  ): PollingMetric[Any, Throwable, Chunk[MetricState.Gauge]] =
    PollingMetric.collectAll(
      Seq(
        PollingMetric(
          Metric
            .gauge(name)
            .tagged("area", Heap.label)
            .contramap[Long](_.toDouble),
          pollHeap
        ),
        PollingMetric(
          Metric
            .gauge(name)
            .tagged("area", NonHeap.label)
            .contramap[Long](_.toDouble),
          pollNonHeap
        )
      )
    )

  private def pollingPoolMetric(
    poolBean: MemoryPoolMXBean,
    name: String,
    collectionName: String,
    getter: MemoryUsage => Long
  ): Seq[PollingMetric[Any, Throwable, MetricState.Gauge]] =
    Seq(
      PollingMetric(
        Metric
          .gauge(name)
          .tagged("pool", poolBean.getName)
          .contramap[Long](_.toDouble),
        ZIO.attempt {
          val usage = poolBean.getUsage
          if (usage ne null)
            getter(usage)
          else 0L
        }
      ),
      PollingMetric(
        Metric
          .gauge(collectionName)
          .tagged("pool", poolBean.getName)
          .contramap[Long](_.toDouble),
        ZIO.attempt {
          val usage = poolBean.getCollectionUsage
          if (usage ne null)
            getter(usage)
          else 0L
        }
      )
    )

  /**
   * A layer that polls the memory metrics with the metric names of the
   * Prometheus Java client 1.0 on the `updateMetrics` schedule of
   * [[JvmMetricsSchedule]]. It also polls the gauge
   * `jvm_memory_objects_pending_finalization`.
   */
  val liveV2: ZLayer[JvmMetricsSchedule, Throwable, MemoryPools] =
    ZLayer.scoped {
      for {
        memoryMXBean <- ZIO.attempt(ManagementFactory.getMemoryMXBean)
        poolMXBeans  <- ZIO.attempt(ManagementFactory.getMemoryPoolMXBeans.asScala.toList)

        objectsPendingFinalization = PollingMetric(
                                       Metric
                                         .gauge("jvm_memory_objects_pending_finalization")
                                         .contramap[Int](_.toDouble),
                                       ZIO.attempt(memoryMXBean.getObjectPendingFinalizationCount)
                                     )
        memoryUsedBytes = pollingMemoryMetric(
                            "jvm_memory_used_bytes",
                            ZIO.attempt(memoryMXBean.getHeapMemoryUsage.getUsed),
                            ZIO.attempt(memoryMXBean.getNonHeapMemoryUsage.getUsed)
                          )
        memoryCommittedBytes = pollingMemoryMetric(
                                 "jvm_memory_committed_bytes",
                                 ZIO.attempt(memoryMXBean.getHeapMemoryUsage.getCommitted),
                                 ZIO.attempt(memoryMXBean.getNonHeapMemoryUsage.getCommitted)
                               )
        memoryMaxBytes = pollingMemoryMetric(
                           "jvm_memory_max_bytes",
                           ZIO.attempt(memoryMXBean.getHeapMemoryUsage.getMax),
                           ZIO.attempt(memoryMXBean.getNonHeapMemoryUsage.getMax)
                         )
        memoryInitBytes = pollingMemoryMetric(
                            "jvm_memory_init_bytes",
                            ZIO.attempt(memoryMXBean.getHeapMemoryUsage.getInit),
                            ZIO.attempt(memoryMXBean.getNonHeapMemoryUsage.getInit)
                          )

        poolUsedBytes = PollingMetric.collectAll(poolMXBeans.flatMap { poolBean =>
                          pollingPoolMetric(
                            poolBean,
                            "jvm_memory_pool_used_bytes",
                            "jvm_memory_pool_collection_used_bytes",
                            _.getUsed
                          )
                        })
        poolCommittedBytes = PollingMetric.collectAll(poolMXBeans.flatMap { poolBean =>
                               pollingPoolMetric(
                                 poolBean,
                                 "jvm_memory_pool_committed_bytes",
                                 "jvm_memory_pool_collection_committed_bytes",
                                 _.getCommitted
                               )
                             })
        poolMaxBytes = PollingMetric.collectAll(poolMXBeans.flatMap { poolBean =>
                         pollingPoolMetric(
                           poolBean,
                           "jvm_memory_pool_max_bytes",
                           "jvm_memory_pool_collection_max_bytes",
                           _.getMax
                         )
                       })
        poolInitBytes = PollingMetric.collectAll(poolMXBeans.flatMap { poolBean =>
                          pollingPoolMetric(
                            poolBean,
                            "jvm_memory_pool_init_bytes",
                            "jvm_memory_pool_collection_init_bytes",
                            _.getInit
                          )
                        })

        schedule <- ZIO.service[JvmMetricsSchedule]
        _        <- objectsPendingFinalization.launch(schedule.updateMetrics)
        _        <- memoryUsedBytes.launch(schedule.updateMetrics)
        _        <- memoryCommittedBytes.launch(schedule.updateMetrics)
        _        <- memoryMaxBytes.launch(schedule.updateMetrics)
        _        <- memoryInitBytes.launch(schedule.updateMetrics)
        _        <- poolUsedBytes.launch(schedule.updateMetrics)
        _        <- poolCommittedBytes.launch(schedule.updateMetrics)
        _        <- poolMaxBytes.launch(schedule.updateMetrics)
        _        <- poolInitBytes.launch(schedule.updateMetrics)
      } yield MemoryPools(
        memoryUsedBytes,
        memoryCommittedBytes,
        memoryMaxBytes,
        memoryInitBytes,
        poolUsedBytes,
        poolCommittedBytes,
        poolMaxBytes,
        poolInitBytes
      )
    }
}
