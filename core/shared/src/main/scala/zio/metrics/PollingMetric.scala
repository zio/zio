/*
 * Copyright 2022-2024 John A. De Goes and the ZIO Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package zio.metrics

import zio._

/**
 * A `PollingMetric[R, E, Out]` is a combination of a metric and an effect that
 * polls for updates to the metric. The poll effect needs an `R`, can fail with
 * an `E`, and produces values of type `In`; the metric's state has type `Out`.
 *
 * {{{
 * import zio._
 *
 * def queueSize(queue: Queue[Int]): PollingMetric[Any, Nothing, MetricState.Gauge] =
 *   PollingMetric(Metric.gauge("queue_size").contramap[Int](_.toDouble), queue.size)
 *
 * val program: ZIO[Scope, Nothing, Unit] =
 *   for {
 *     queue <- Queue.unbounded[Int]
 *     _     <- queueSize(queue).launch(Schedule.fixed(5.seconds))
 *     _     <- queue.offerAll(List(1, 2, 3))
 *   } yield ()
 * }}}
 */
trait PollingMetric[-R, +E, +Out] { self =>

  /**
   * The type of the underlying primitive metric.
   */
  type Type

  /**
   * The type of the values that `poll` produces and that update the metric.
   */
  type In

  /**
   * Create a new `PollingMetric` that will poll on the blocking thread pool,
   * using `ZIO.blocking`.
   */
  final def blocking: PollingMetric.Full[Type, In, R, E, Out] =
    new PollingMetric[R, E, Out] {
      type Type = self.Type
      type In   = self.In

      def metric = self.metric

      def poll(implicit trace: Trace) = ZIO.blocking(self.poll)
    }

  /**
   * The metric that this `PollingMetric` polls to update.
   */
  def metric: Metric[Type, In, Out]

  /**
   * Returns an effect that will launch the polling metric in a background
   * fiber, using the specified schedule. Each recurrence polls and updates the
   * metric; the first poll happens after the first delay of the schedule. The
   * fiber is interrupted when the scope closes, ends with the output of the
   * schedule when the schedule is done, and fails with the error of the first
   * poll that fails.
   */
  final def launch[R1 <: R, B](schedule: Schedule[R1, Any, B])(implicit
    trace: Trace
  ): ZIO[R1 with Scope, Nothing, Fiber[E, B]] =
    (pollAndUpdate *> metric.value).scheduleFork(schedule)

  /**
   * An effect that polls a value that may be fed to the metric.
   */
  def poll(implicit trace: Trace): ZIO[R, E, In]

  /**
   * An effect that polls for a value and uses the value to update the metric.
   */
  final def pollAndUpdate(implicit trace: Trace): ZIO[R, E, Unit] =
    poll.flatMap(metric.update(_))

  /**
   * Returns a new polling metric whose poll function will be retried with the
   * specified retry policy.
   */
  final def retry[R1 <: R, E1 >: E](
    policy: Schedule[R1, E1, Any]
  ): PollingMetric.Full[Type, In, R1, E1, Out] =
    new PollingMetric[R1, E1, Out] {
      type Type = self.Type
      type In   = self.In

      def metric = self.metric

      def poll(implicit trace: Trace) = self.poll.retry(policy)
    }

  /**
   * Zips this polling metric with the specified polling metric.
   */
  final def zip[R1 <: R, E1 >: E, Out2](that: PollingMetric[R1, E1, Out2])(implicit
    z1: Zippable[self.Type, that.Type],
    z2: Zippable[Out, Out2]
  ): PollingMetric.Full[z1.Out, (self.In, that.In), R1, E1, z2.Out] =
    new PollingMetric[R1, E1, z2.Out] {
      type Type = z1.Out
      type In   = (self.In, that.In)

      def metric: Metric[z1.Out, In, z2.Out] =
        self.metric.zip(that.metric)

      def poll(implicit trace: Trace): ZIO[R1, E1, In] =
        self.poll.zip(that.poll)
    }
}

/**
 * Constructors for [[PollingMetric]] values.
 */
object PollingMetric {

  /**
   * A `PollingMetric` whose `Type` and `In` type members are known.
   */
  type Full[Type0, In0, -R, +E, +Out] =
    PollingMetric[R, E, Out] { type Type = Type0; type In = In0 }

  /**
   * Constructs a new polling metric from a metric and poll effect.
   */
  def apply[Type0, In0, R, E, Out](
    metric0: Metric[Type0, In0, Out],
    poll0: ZIO[R, E, In0]
  ): PollingMetric[R, E, Out] { type Type = Type0; type In = In0 } =
    new PollingMetric[R, E, Out] {
      type Type = Type0
      type In   = In0

      def metric: Metric[Type, In, Out] = metric0

      def poll(implicit trace: Trace): ZIO[R, E, In] = poll0
    }

  /**
   * Collects all of the polling metrics into a single polling metric, which
   * polls for, updates, and produces the outputs of all individual metrics.
   */
  def collectAll[R, E, Out](
    in0: Iterable[PollingMetric[R, E, Out]]
  ): PollingMetric[R, E, Chunk[Out]] =
    new PollingMetric[R, E, Chunk[Out]] {
      val ins = Chunk.fromIterable(in0)
      type Type = Chunk[Any]
      type In   = Chunk[Any]

      def metric: Metric[Type, In, Chunk[Out]] =
        collectMetrics(ins.map(_.metric.asInstanceOf[Metric[Any, Any, Out]]))

      def poll(implicit trace: Trace): ZIO[R, E, In] = ZIO.foreach(ins)(_.poll)
    }

  private def collectMetrics[Out](
    metrics: Chunk[Metric[Any, Any, Out]]
  ): Metric[Chunk[Any], Chunk[Any], Chunk[Out]] =
    new Metric[Chunk[Any], Chunk[Any], Chunk[Out]] {
      val keyType: Chunk[Any] = Chunk[Any](())

      override def tagged(extraTags: Set[MetricLabel]): Metric[Chunk[Any], Chunk[Any], Chunk[Out]] =
        collectMetrics(metrics.map(_.tagged(extraTags)))

      override private[zio] val unsafe: UnsafeAPI =
        new UnsafeAPI {
          override def update(in: Chunk[Any], extraTags: Set[MetricLabel])(implicit unsafe: Unsafe): Unit =
            metrics.zip(in).foreach { case (metric, input) => metric.unsafe.update(input, extraTags) }

          override def value(extraTags: Set[MetricLabel])(implicit unsafe: Unsafe): Chunk[Out] =
            metrics.map(_.unsafe.value(extraTags))

          override def modify(in: Chunk[Any], extraTags: Set[MetricLabel])(implicit unsafe: Unsafe): Unit =
            metrics.zip(in).foreach { case (metric, input) => metric.unsafe.modify(input, extraTags) }
        }
    }
}
