package zio.internal

import zio.{Chunk, Duration}

import zio.stacktracer.TracingImplicits.disableAutoTrace

import java.time.Instant

package object metrics {

  private[zio] val metricRegistry: ConcurrentMetricRegistry =
    new ConcurrentMetricRegistry

  private[metrics] val DoubleOrdering: Ordering[Double] =
    (l, r) => java.lang.Double.compare(l, r)

  /**
   * Whether `instant` is at most `maxAge` before `now`, and not after it. It is
   * `Duration.fromInterval(instant, now)` compared with zero and `maxAge`,
   * without creating the `Duration`.
   */
  private[zio] def isWithinMaxAge(instant: Instant, now: Instant, maxAge: Duration): Boolean = {
    val nanos      = now.getNano - instant.getNano
    val borrow     = if (nanos < 0) 1 else 0
    val ageSeconds = now.getEpochSecond - instant.getEpochSecond - borrow
    val ageNanos   = nanos + borrow * 1000000000
    val maxSeconds = maxAge.getSeconds

    ageSeconds >= 0 && (ageSeconds < maxSeconds || (ageSeconds == maxSeconds && ageNanos <= maxAge.getNano))
  }

  private[zio] def calculateQuantiles(
    sortedQuantiles: Chunk[Double],
    sortedSamples: Chunk[Double]
  ): Chunk[(Double, Option[Double])] = {
    val length = sortedSamples.length
    if (length == 0) sortedQuantiles.map((_, None))
    else {
      sortedQuantiles.map { quantile =>
        if (quantile <= 0.0) (quantile, Some(sortedSamples(0)))
        else if (quantile >= 1.0) (quantile, Some(sortedSamples(length - 1)))
        else {
          val index = math.ceil(quantile * length).toInt - 1
          val value = sortedSamples(index)
          (quantile, Some(value))
        }
      }
    }
  }
}
