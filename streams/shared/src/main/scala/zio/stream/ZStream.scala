/*
 * Copyright 2018-2024 John A. De Goes and the ZIO Contributors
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

package zio.stream

import zio._
import zio.internal.{NoValue, SingleThreadedRingBuffer, UniqueKey}
import zio.metrics.MetricLabel
import zio.stacktracer.TracingImplicits.disableAutoTrace
import zio.stm._
import zio.stream.ZStream.{DebounceState, HandoffSignal, zipChunks}
import zio.stream.internal.{ZInputStream, ZReader}

import java.io.{IOException, InputStream}
import scala.collection.mutable
import scala.reflect.ClassTag

/**
 * A `ZStream[R, E, A]` describes a program that, when run, emits zero or more
 * values of type `A`, needs an environment of type `R`, and may fail with an
 * error of type `E`. A stream is lazy: creating it runs nothing. It is
 * pull-based: the consumer pulls values, and the stream produces them in chunks
 * (`Chunk[A]`), so most operators process a whole chunk at a time.
 *
 * Run a stream with `run` and a [[ZSink]], or with one of the shortcuts such as
 * `runCollect`, `runForeach` or `runDrain`. Each of them returns a [[ZIO]]
 * effect.
 *
 * {{{
 * import zio._
 *
 * val numbers: ZStream[Any, Nothing, Int] = ZStream.range(1, 11)
 *
 * val evenSquares: ZStream[Any, Nothing, Int] =
 *   numbers.filter(_ % 2 == 0).map(n => n * n)
 *
 * val collected: ZIO[Any, Nothing, Chunk[Int]] = evenSquares.runCollect
 * // Chunk(4, 16, 36, 64, 100)
 *
 * val total: ZIO[Any, Nothing, Int] = evenSquares.run(ZSink.sum[Int])
 * // 220
 * }}}
 *
 * @see
 *   [[https://zio.dev/reference/stream/zstream/ ZStream]]
 */
final class ZStream[-R, +E, +A] private (val channel: ZChannel[R, Any, Any, Any, E, Chunk[A], Any]) { self =>

  import ZStream.HaltStrategy

  /**
   * Returns a new ZStream that applies the specified aspect to this ZStream.
   * Aspects are "transformers" that modify the behavior of their input in some
   * well-defined way (for example, adding a timeout).
   */
  def @@[LowerR <: UpperR, UpperR <: R, LowerE >: E, UpperE >: LowerE, LowerA >: A, UpperA >: LowerA](
    aspect: => ZStreamAspect[LowerR, UpperR, LowerE, UpperE, LowerA, UpperA]
  )(implicit trace: Trace): ZStream[UpperR, LowerE, LowerA] =
    ZStream.suspend(aspect(self))

  /**
   * Cartesian product: pairs every element of this stream with every element of
   * `that`, running `that` once per element of this stream. Symbolic alias for
   * [[ZStream#cross]].
   */
  def <*>[R1 <: R, E1 >: E, A2](that: => ZStream[R1, E1, A2])(implicit
    zippable: Zippable[A, A2],
    trace: Trace
  ): ZStream[R1, E1, zippable.Out] =
    self cross that

  /**
   * Cartesian product that keeps only the elements of this stream. Symbolic
   * alias for [[ZStream#crossLeft]].
   */
  def <*[R1 <: R, E1 >: E, A2](that: => ZStream[R1, E1, A2])(implicit trace: Trace): ZStream[R1, E1, A] =
    self crossLeft that

  /**
   * Cartesian product that keeps only the elements of `that`. Symbolic alias
   * for [[ZStream#crossRight]].
   */
  def *>[R1 <: R, E1 >: E, A2](that: => ZStream[R1, E1, A2])(implicit trace: Trace): ZStream[R1, E1, A2] =
    self crossRight that

  /**
   * Zips this stream with `that` point-wise, pairing their elements by
   * position. Symbolic alias for [[ZStream#zip]].
   */
  def <&>[R1 <: R, E1 >: E, A2](that: => ZStream[R1, E1, A2])(implicit
    zippable: Zippable[A, A2],
    trace: Trace
  ): ZStream[R1, E1, zippable.Out] =
    self zip that

  /**
   * Zips this stream with `that` point-wise and keeps only the elements of this
   * stream. Symbolic alias for [[ZStream#zipLeft]].
   */
  def <&[R1 <: R, E1 >: E, A2](that: => ZStream[R1, E1, A2])(implicit trace: Trace): ZStream[R1, E1, A] =
    self zipLeft that

  /**
   * Zips this stream with `that` point-wise and keeps only the elements of
   * `that`. Symbolic alias for [[ZStream#zipRight]].
   */
  def &>[R1 <: R, E1 >: E, A2](that: => ZStream[R1, E1, A2])(implicit trace: Trace): ZStream[R1, E1, A2] =
    self zipRight that

  /**
   * Pipes this stream through the pipeline and returns the transformed stream.
   * Symbolic alias for [[ZStream#via]].
   */
  def >>>[R1 <: R, E1 >: E, B](pipeline: => ZPipeline[R1, E1, A, B])(implicit
    trace: Trace
  ): ZStream[R1, E1, B] =
    via(pipeline)

  /**
   * Runs this stream into the sink and returns the sink's result. Symbolic
   * alias for [[[zio.stream.ZStream!.run[R1<:R,E1>:E,B]*]]].
   */
  def >>>[R1 <: R, E1 >: E, A2 >: A, Z](sink: => ZSink[R1, E1, A2, Any, Z])(implicit
    trace: Trace
  ): ZIO[R1, E1, Z] =
    self.run(sink)

  /**
   * Concatenates two streams: emits the elements of this stream, then the
   * elements of `that`. Symbolic alias for [[ZStream#concat]].
   */
  def ++[R1 <: R, E1 >: E, A1 >: A](that: => ZStream[R1, E1, A1])(implicit trace: Trace): ZStream[R1, E1, A1] =
    self concat that

  /**
   * Falls back to `that` when this stream fails with a typed error, keeping the
   * elements emitted before the failure. Symbolic alias for [[ZStream#orElse]].
   */
  def <>[R1 <: R, E2, A1 >: A](
    that: => ZStream[R1, E2, A1]
  )(implicit ev: CanFail[E], trace: Trace): ZStream[R1, E2, A1] =
    self orElse that

  /**
   * Turns the typed `Throwable` error of this stream into a defect, so the
   * stream dies instead of failing. A symbolic alias for `orDie`.
   */
  def !(implicit ev1: E <:< Throwable, ev2: CanFail[E], trace: Trace): ZStream[R, Nothing, A] =
    self.orDie

  /**
   * Returns a stream that emits the values inside the `Right` elements and
   * fails with the value of the first `Left` element.
   */
  def absolve[R1 <: R, E1, A1](implicit
    ev: ZStream[R, E, A] <:< ZStream[R1, E1, Either[E1, A1]],
    trace: Trace
  ): ZStream[R1, E1, A1] =
    ZStream.absolve(ev(self))

  /**
   * Aggregates elements of this stream using the provided sink for as long as
   * the downstream operators on the stream are busy, and emits each result of
   * the sink.
   *
   * This operator runs this stream and the sink on fibers of their own, while
   * the downstream operators run on the fiber that pulls from the result.
   * Whenever the downstream is busy processing a result, the sink keeps
   * consuming elements until it completes; a sink result is emitted once the
   * sink has consumed at least one element.
   *
   * {{{
   * import zio._
   *
   * val batches: ZStream[Any, Nothing, Chunk[Int]] =
   *   ZStream.range(1, 101).aggregateAsync(ZSink.collectAllN[Int](10))
   * // each element is a chunk of at most 10 consecutive numbers
   * }}}
   *
   * Any sink can be used here, but see [[ZSink.foldWeightedZIO]] and
   * [[ZSink.foldUntilZIO]] for sinks that cover the common use cases.
   */
  def aggregateAsync[R1 <: R, E1 >: E, A1 >: A, B](
    sink: => ZSink[R1, E1, A1, A1, B]
  )(implicit trace: Trace): ZStream[R1, E1, B] =
    aggregateAsyncWithin(sink, Schedule.forever)

  /**
   * Like `aggregateAsyncWithinEither`, but emits only the results of the sink
   * and drops the outputs of the schedule.
   *
   * @param sink
   *   used for the aggregation
   * @param schedule
   *   decides when to end the current aggregation even if the sink has not
   *   completed; its input is the last result of the sink
   * @return
   *   `ZStream[R1, E1, B]`
   */
  def aggregateAsyncWithin[R1 <: R, E1 >: E, A1 >: A, B](
    sink: => ZSink[R1, E1, A1, A1, B],
    schedule: => Schedule[R1, Option[B], Any]
  )(implicit trace: Trace): ZStream[R1, E1, B] =
    aggregateAsyncWithinEither(sink, schedule).collectRight

  /**
   * Aggregates elements using the provided sink until it completes, or until
   * the delay signalled by the schedule has passed.
   *
   * This operator runs this stream, the sink and the schedule on fibers of
   * their own, while the downstream operators run on the fiber that pulls from
   * the result. Each result of the sink is emitted as `Right(b)`. When the
   * schedule completes a recurrence before the sink completes, the current
   * aggregation ends, and the schedule's output is emitted as `Left(c)` right
   * after the `Right` of the aggregation it ended; which aggregation that is
   * depends on timing.
   *
   * The schedule receives the last result of the sink (`None` before the first
   * one) to decide the delay before the next aggregation ends.
   *
   * @param sink
   *   used for the aggregation
   * @param schedule
   *   decides when to end the current aggregation even if the sink has not
   *   completed
   * @return
   *   `ZStream[R1, E1, Either[C, B]]`
   */
  def aggregateAsyncWithinEither[R1 <: R, E1 >: E, A1 >: A, B, C](
    sink: => ZSink[R1, E1, A1, A1, B],
    schedule: => Schedule[R1, Option[B], C]
  )(implicit trace: Trace): ZStream[R1, E1, Either[C, B]] = {
    type HandoffSignal = ZStream.HandoffSignal[E1, A]
    import ZStream.HandoffSignal._
    type SinkEndReason = ZStream.SinkEndReason
    import ZStream.SinkEndReason._

    val layer =
      ZStream.Handoff.make[HandoffSignal] <*>
        Ref.make[SinkEndReason](ScheduleEnd) <*>
        Ref.make(Chunk[A1]()) <*>
        schedule.driver <*>
        Ref.make(false) <*>
        Ref.make(false)

    ZStream.unwrap {
      layer.map { case (handoff, sinkEndReason, sinkLeftovers, scheduleDriver, consumed, endAfterEmit) =>
        lazy val handoffProducer: ZChannel[Any, E1, Chunk[A], Any, Nothing, Nothing, Any] =
          ZChannel.readWithCause(
            (in: Chunk[A]) =>
              if (in.nonEmpty) ZChannel.fromZIO(handoff.offer(Emit(in))) *> handoffProducer
              else handoffProducer,
            (cause: Cause[E1]) => ZChannel.fromZIO(handoff.offer(Halt(cause))),
            (_: Any) => ZChannel.fromZIO(handoff.offer(End(UpstreamEnd)))
          )

        lazy val handoffConsumer: ZChannel[Any, Any, Any, Any, E1, Chunk[A1], Unit] =
          ZChannel.unwrap {
            sinkLeftovers.getAndSet(Chunk.empty).flatMap { leftovers =>
              if (leftovers.nonEmpty) {
                consumed.set(true) *> ZIO.succeed(ZChannel.write(leftovers) *> handoffConsumer)
              } else
                handoff.take.map {
                  case Emit(chunk) =>
                    ZChannel.fromZIO(consumed.set(true)) *>
                      ZChannel.write(chunk) *>
                      ZChannel.fromZIO(endAfterEmit.get).flatMap {
                        case false => handoffConsumer
                        case true  => ZChannel.unit
                      }
                  case Halt(cause) => ZChannel.refailCause(cause)
                  case End(ScheduleEnd) =>
                    ZChannel.unwrap {
                      consumed.get.map { p =>
                        if (p) ZChannel.fromZIO(sinkEndReason.set(ScheduleEnd) *> endAfterEmit.set(true))
                        else
                          ZChannel
                            .fromZIO(sinkEndReason.set(ScheduleEnd) *> endAfterEmit.set(true)) *> handoffConsumer
                      }
                    }
                  case End(reason) => ZChannel.fromZIO(sinkEndReason.set(reason) *> endAfterEmit.set(true))
                }
            }
          }

        def timeout(lastB: Option[B]): ZIO[R1, None.type, C] =
          scheduleDriver.next(lastB)

        def scheduledAggregator(
          sinkFiber: Fiber.Runtime[E1, (Chunk[Chunk[A1]], B)],
          scheduleFiber: Fiber.Runtime[None.type, C],
          scope: Scope
        ): ZChannel[R1, Any, Any, Any, E1, Chunk[Either[C, B]], Any] = {

          val forkSink =
            consumed.set(false) *> endAfterEmit
              .set(false) *> (handoffConsumer pipeToOrFail sink.channel).collectElements.run.forkIn(scope)

          def handleSide(leftovers: Chunk[Chunk[A1]], b: B, c: Option[C]) =
            ZChannel.unwrap(
              sinkLeftovers.set(leftovers.flatten) *>
                sinkEndReason.get.map {
                  case ScheduleEnd =>
                    ZChannel.unwrap {
                      for {
                        consumed      <- consumed.get
                        sinkFiber     <- forkSink
                        scheduleFiber <- timeout(Some(b)).forkIn(scope)
                        toWrite        = c.fold[Chunk[Either[C, B]]](Chunk.single(Right(b)))(c => Chunk(Right(b), Left(c)))
                      } yield
                        if (consumed)
                          ZChannel
                            .write(toWrite) *> scheduledAggregator(sinkFiber, scheduleFiber, scope)
                        else scheduledAggregator(sinkFiber, scheduleFiber, scope)
                    }
                  case UpstreamEnd =>
                    ZChannel.unwrap {
                      consumed.get.map { p =>
                        if (p) ZChannel.write(Chunk.single(Right(b)))
                        else ZChannel.unit
                      }
                    }
                }
            )

          ZChannel.unwrap {
            sinkFiber.join.raceWith(scheduleFiber.join)(
              (sinkExit, _) =>
                scheduleFiber.interrupt *>
                  sinkExit.map { case (leftovers, b) => handleSide(leftovers, b, None) },
              (scheduleExit, _) =>
                scheduleExit
                  .foldCauseZIO(
                    _.failureOrCause match {
                      case Left(_) =>
                        handoff.offer(End(ScheduleEnd)).forkDaemon *> sinkFiber.join.map { case (leftovers, b) =>
                          handleSide(leftovers, b, None)
                        }
                      case Right(cause) =>
                        handoff.offer(Halt(cause)).forkDaemon *> sinkFiber.join.map { case (leftovers, b) =>
                          handleSide(leftovers, b, None)
                        }
                    },
                    c =>
                      handoff.offer(End(ScheduleEnd)).forkDaemon *>
                        sinkFiber.join.map { case (leftovers, b) =>
                          handleSide(leftovers, b, Some(c))
                        }
                  )
            )
          }
        }

        ZStream.unwrapScopedWith { scope =>
          for {
            _             <- (self.channel >>> handoffProducer).run.forkIn(scope)
            sinkFiber     <- (handoffConsumer pipeToOrFail sink.channel).collectElements.run.forkIn(scope)
            scheduleFiber <- timeout(None).forkIn(scope)
          } yield new ZStream(scheduledAggregator(sinkFiber, scheduleFiber, scope))
        }
      }
    }
  }

  /**
   * Maps the success values of this stream to the specified constant value.
   */
  def as[A2](A2: => A2)(implicit trace: Trace): ZStream[R, E, A2] =
    map(_ => A2)

  /**
   * Fans out this stream into `n` streams that each emit the same elements as
   * this stream. This stream starts running in the background as soon as the
   * returned effect runs, and advances at most `maximumLag` chunks ahead of the
   * slowest of the `n` streams, so each of them must be consumed. With a
   * `maximumLag` below 1 the effect dies.
   *
   * {{{
   * import zio._
   *
   * val sums: ZIO[Any, Nothing, (Int, Int)] =
   *   ZIO.scoped {
   *     ZStream.range(1, 6).broadcast(2, 8).flatMap { streams =>
   *       streams(0).runSum.zipPar(streams(1).map(_ * 10).runSum)
   *     }
   *   }
   * // (15, 150)
   * }}}
   */
  def broadcast(n: => Int, maximumLag: => Int)(implicit
    trace: Trace
  ): ZIO[R with Scope, Nothing, Chunk[ZStream[Any, E, A]]] =
    self
      .broadcastedQueues(n, maximumLag)
      .map(_.map(ZStream.fromQueueWithShutdown(_).flattenTake))

  /**
   * Returns a scoped effect that yields a stream subscribed to a broadcast of
   * this stream. The yielded stream emits the same elements as this stream, and
   * the broadcast buffers up to `maximumLag` chunks.
   */
  def broadcastDynamic(
    maximumLag: => Int
  )(implicit trace: Trace): ZIO[R with Scope, Nothing, ZStream[Any, E, A]] =
    self
      .broadcastedQueuesDynamic(maximumLag)
      .flatMap(_.map(ZStream.fromQueueWithShutdown(_).flattenTake))

  /**
   * Converts the stream to a scoped chunk of `n` queues. Every chunk is
   * replicated to every queue as a [[Take]], with the slowest queue being
   * allowed to buffer `maximumLag` chunks before the driver is back pressured.
   *
   * Queues can unsubscribe from upstream by shutting down.
   */
  def broadcastedQueues(
    n: => Int,
    maximumLag: => Int
  )(implicit trace: Trace): ZIO[R with Scope, Nothing, Chunk[Dequeue[Take[E, A]]]] =
    for {
      hub    <- ZIO.acquireRelease(Hub.bounded[Take[E, A]](maximumLag))(_.shutdown)
      queues <- ZIO.collectAll(Chunk.fill(n)(hub.subscribe))
      _      <- self.runIntoHubScoped(hub).forkScoped
    } yield queues

  /**
   * Returns an effect that subscribes a new queue each time it runs. Every
   * chunk is replicated to every subscribed queue as a [[Take]], with the
   * slowest queue being allowed to buffer `maximumLag` chunks before the driver
   * is back pressured. A queue receives only the chunks published after it
   * subscribed.
   *
   * Queues can unsubscribe from upstream by shutting down.
   */
  def broadcastedQueuesDynamic(
    maximumLag: => Int
  )(implicit trace: Trace): ZIO[R with Scope, Nothing, ZIO[R with Scope, Nothing, Dequeue[Take[E, A]]]] =
    for {
      hub <- ZIO.acquireRelease(Hub.bounded[Take[E, A]](maximumLag))(_.shutdown)
      subscriber = for {
                     queue <- hub.subscribe
                     _     <- ZIO.whenZIO(hub.isEmpty)(self.runIntoHubScoped(hub).forkScoped)
                   } yield queue
    } yield subscriber

  /**
   * Allows a faster producer to progress independently of a slower consumer by
   * buffering up to `capacity` elements in a bounded queue. The result emits
   * the same elements in the same order, one element per chunk; this stream
   * runs on a fiber of its own and is back pressured when the queue is full.
   * `capacity` must be at least 1: with 0 or a negative value the stream dies.
   *
   * @note
   *   This combinator destroys the chunking structure.
   * @note
   *   Prefer capacities that are powers of 2 for better performance.
   */
  def buffer(capacity: => Int)(implicit trace: Trace): ZStream[R, E, A] = {
    val queue = self.toQueueOfElements(capacity)
    new ZStream(
      ZChannel.unwrapScoped[R] {
        queue.map { queue =>
          lazy val process: ZChannel[Any, Any, Any, Any, E, Chunk[A], Unit] =
            ZChannel.fromZIO {
              queue.take
            }.flatMap { (exit: Exit[Option[E], A]) =>
              exit.foldExit(
                Cause
                  .flipCauseOption(_)
                  .fold[ZChannel[Any, Any, Any, Any, E, Chunk[A], Unit]](ZChannel.unit)(ZChannel.refailCause),
                value => ZChannel.write(Chunk.single(value)) *> process
              )
            }

          process
        }
      }
    )
  }

  /**
   * Allows a faster producer to progress independently of a slower consumer by
   * buffering up to `capacity` chunks in a bounded queue. The chunks are kept
   * as they are, and this stream is back pressured when the queue is full.
   * `capacity` must be at least 1.
   *
   * @note
   *   Prefer capacities that are powers of 2 for better performance.
   */
  def bufferChunks(capacity: => Int)(implicit trace: Trace): ZStream[R, E, A] = {
    val queue = self.toQueue(capacity)
    new ZStream(
      ZChannel.unwrapScoped[R] {
        queue.map { queue =>
          lazy val process: ZChannel[Any, Any, Any, Any, E, Chunk[A], Unit] =
            ZChannel.fromZIO {
              queue.take
            }.flatMap { (take: Take[E, A]) =>
              take.fold(
                ZChannel.unit,
                error => ZChannel.refailCause(error),
                value => ZChannel.write(value) *> process
              )
            }

          process
        }
      }
    )
  }

  /**
   * Allows a faster producer to progress independently of a slower consumer by
   * buffering up to `capacity` chunks in a dropping queue: when the queue is
   * full, new chunks are dropped and the producer does not wait. `capacity`
   * must be at least 1.
   *
   * @note
   *   Prefer capacities that are powers of 2 for better performance.
   */
  def bufferChunksDropping(capacity: => Int)(implicit trace: Trace): ZStream[R, E, A] = {
    val queue =
      ZIO.acquireRelease(Queue.dropping[(Take[E, A], Promise[Nothing, Unit])](capacity))(_.shutdown)
    new ZStream(bufferSignal[R, E, A](queue, self.channel))
  }

  /**
   * Allows a faster producer to progress independently of a slower consumer by
   * buffering up to `capacity` chunks in a sliding queue: when the queue is
   * full, the oldest buffered chunk is dropped to make room for the new one.
   * `capacity` must be at least 1.
   *
   * @note
   *   Prefer capacities that are powers of 2 for better performance.
   */
  def bufferChunksSliding(capacity: => Int)(implicit trace: Trace): ZStream[R, E, A] = {
    val queue =
      ZIO.acquireRelease(Queue.sliding[(Take[E, A], Promise[Nothing, Unit])](capacity))(_.shutdown)
    new ZStream(bufferSignal[R, E, A](queue, self.channel))
  }

  /**
   * Allows a faster producer to progress independently of a slower consumer by
   * buffering up to `capacity` elements in a dropping queue: when the queue is
   * full, new elements are dropped. `capacity` must be at least 1.
   *
   * @note
   *   This combinator destroys the chunking structure.
   * @note
   *   Prefer capacities that are powers of 2 for better performance.
   */
  def bufferDropping(capacity: => Int)(implicit trace: Trace): ZStream[R, E, A] = {
    val queue =
      ZIO.acquireRelease(Queue.dropping[(Take[E, A], Promise[Nothing, Unit])](capacity))(_.shutdown)
    new ZStream(bufferSignal[R, E, A](queue, self.rechunk(1).channel))
  }

  /**
   * Allows a faster producer to progress independently of a slower consumer by
   * buffering up to `capacity` elements in a sliding queue: when the queue is
   * full, the oldest buffered element is dropped to make room for the new one.
   * `capacity` must be at least 1.
   *
   * @note
   *   This combinator destroys the chunking structure.
   * @note
   *   Prefer capacities that are powers of 2 for better performance.
   */
  def bufferSliding(capacity: => Int)(implicit trace: Trace): ZStream[R, E, A] = {
    val queue =
      ZIO.acquireRelease(Queue.sliding[(Take[E, A], Promise[Nothing, Unit])](capacity))(_.shutdown)
    new ZStream(bufferSignal[R, E, A](queue, self.rechunk(1).channel))
  }

  private def bufferSignal[R1 <: R, E1 >: E, A1 >: A](
    scoped: => ZIO[Scope, Nothing, Queue[(Take[E1, A1], Promise[Nothing, Unit])]],
    channel: => ZChannel[R1, Any, Any, Any, E1, Chunk[A1], Any]
  )(implicit trace: Trace): ZChannel[R1, Any, Any, Any, E1, Chunk[A1], Unit] = {
    def producer(
      queue: Queue[(Take[E1, A1], Promise[Nothing, Unit])],
      ref: Ref[Promise[Nothing, Unit]]
    ): ZChannel[R1, E1, Chunk[A1], Any, Nothing, Nothing, Any] = {
      def terminate(take: Take[E1, A1]): ZChannel[R1, E1, Chunk[A1], Any, Nothing, Nothing, Any] =
        ZChannel.fromZIO {
          for {
            latch <- ref.get
            _     <- latch.await
            p     <- Promise.make[Nothing, Unit]
            _     <- queue.offer((take, p))
            _     <- ref.set(p)
            _     <- p.await
          } yield ()
        }

      ZChannel.readWithCause[R1, E1, Chunk[A1], Any, Nothing, Nothing, Any](
        in =>
          ZChannel.fromZIO {
            for {
              p     <- Promise.make[Nothing, Unit]
              added <- queue.offer((Take.chunk(in), p))
              _     <- ref.set(p).when(added)
            } yield ()
          } *> producer(queue, ref),
        err => terminate(Take.failCause(err)),
        _ => terminate(Take.end)
      )
    }

    def consumer(
      queue: Queue[(Take[E1, A1], Promise[Nothing, Unit])]
    ): ZChannel[R1, Any, Any, Any, E1, Chunk[A1], Unit] = {
      lazy val process: ZChannel[Any, Any, Any, Any, E1, Chunk[A1], Unit] =
        ZChannel.fromZIO(queue.take).flatMap { case (take, promise) =>
          ZChannel.fromZIO(promise.succeedUnit) *>
            take.fold(
              ZChannel.unit,
              error => ZChannel.refailCause(error),
              value => ZChannel.write(value) *> process
            )
        }

      process
    }

    ZChannel.unwrapScoped[R1] {
      for {
        queue <- scoped
        start <- Promise.make[Nothing, Unit]
        _     <- start.succeedUnit
        ref   <- Ref.make(start)
        _     <- (channel >>> producer(queue, ref)).runScoped.forkScoped
      } yield consumer(queue)
    }
  }

  /**
   * Allows a faster producer to progress independently of a slower consumer by
   * buffering chunks into an unbounded queue.
   */
  def bufferUnbounded(implicit trace: Trace): ZStream[R, E, A] = {
    val queue = self.toQueueUnbounded
    new ZStream(
      ZChannel.unwrapScoped[R] {
        queue.map { queue =>
          lazy val process: ZChannel[Any, Any, Any, Any, E, Chunk[A], Unit] =
            ZChannel.fromZIO {
              queue.take
            }.flatMap { (take: Take[E, A]) =>
              take.fold(
                ZChannel.unit,
                error => ZChannel.refailCause(error),
                value => ZChannel.write(value) *> process
              )
            }

          process
        }
      }
    )
  }

  /**
   * Switches over to the stream produced by the provided function in case this
   * one fails with a typed error. Elements emitted before the failure are kept.
   * Defects and interruption are not caught. When the cause holds both a typed
   * error and a defect (which `ZIO.fail(e) <&> ZIO.die(t)` can produce), `f`
   * receives the typed error and the defect is discarded.
   *
   * {{{
   * val recovered: ZStream[Any, Nothing, Int] =
   *   (ZStream(1, 2) ++ ZStream.fail("boom") ++ ZStream(3))
   *     .catchAll(_ => ZStream(-1))
   * // runCollect gives Chunk(1, 2, -1)
   * }}}
   */
  def catchAll[R1 <: R, E2, A1 >: A](
    f: E => ZStream[R1, E2, A1]
  )(implicit ev: CanFail[E], trace: Trace): ZStream[R1, E2, A1] =
    catchAllCause(_.failureOrCause.fold(f, ZStream.failCause(_)))

  /**
   * Switches over to the stream produced by the provided function in case this
   * one fails. The function receives the full cause, so it also sees defects
   * and interruption that happen inside the stream (for example
   * `ZIO.interrupt`). It does not run when the fiber that runs the stream is
   * interrupted from outside.
   */
  def catchAllCause[R1 <: R, E2, A1 >: A](f: Cause[E] => ZStream[R1, E2, A1])(implicit
    trace: Trace
  ): ZStream[R1, E2, A1] =
    new ZStream(channel.catchAllCause(f(_).channel))

  /**
   * Switches over to the stream produced by the provided partial function in
   * case this one fails with a typed error for which `pf` is defined. Other
   * errors, defects and interruption are passed on unchanged.
   */
  def catchSome[R1 <: R, E1 >: E, A1 >: A](pf: PartialFunction[E, ZStream[R1, E1, A1]])(implicit
    trace: Trace
  ): ZStream[R1, E1, A1] =
    catchAll(pf.applyOrElse[E, ZStream[R1, E1, A1]](_, ZStream.fail(_)))

  /**
   * Switches over to the stream produced by the provided partial function in
   * case this one fails with a cause for which `pf` is defined; other causes
   * are passed on unchanged. Like `catchAllCause`, it sees defects and
   * interruption that happen inside the stream, but does not run when the fiber
   * that runs the stream is interrupted from outside.
   */
  def catchSomeCause[R1 <: R, E1 >: E, A1 >: A](
    pf: PartialFunction[Cause[E], ZStream[R1, E1, A1]]
  )(implicit trace: Trace): ZStream[R1, E1, A1] =
    catchAllCause(pf.applyOrElse[Cause[E], ZStream[R1, E1, A1]](_, ZStream.failCause(_)))

  /**
   * Returns a new stream that only emits elements that are not equal to the
   * previous element, using natural equality to determine whether two elements
   * are equal.
   */
  def changes(implicit trace: Trace): ZStream[R, E, A] =
    changesWith(_ == _)

  /**
   * Returns a new stream that only emits elements that are not equal to the
   * previous element, using the specified function to determine whether two
   * elements are equal. Each element is compared with the element just before
   * it in this stream, whether that one was emitted or not. For example, with
   * `(a, b) => (b - a).abs <= 1`, the stream `1, 2, 3, 10` gives `1, 10`.
   */
  def changesWith(f: (A, A) => Boolean)(implicit trace: Trace): ZStream[R, E, A] =
    self >>> ZPipeline.changesWith(f)

  /**
   * Returns a new stream that only emits elements that are not equal to the
   * previous element, using the specified effectual function to determine
   * whether two elements are equal. Each element is compared with the element
   * just before it in this stream, whether that one was emitted or not.
   */
  def changesWithZIO[R1 <: R, E1 >: E](
    f: (A, A) => ZIO[R1, E1, Boolean]
  )(implicit trace: Trace): ZStream[R1, E1, A] =
    self >>> ZPipeline.changesWithZIO(f)

  /**
   * Exposes the underlying chunks of the stream as a stream of chunks of
   * elements.
   */
  def chunks(implicit trace: Trace): ZStream[R, E, Chunk[A]] =
    mapChunks(Chunk.single)

  /**
   * Performs the specified stream transformation with the chunk structure of
   * the stream exposed.
   */
  def chunksWith[R1, E1, A1](f: ZStream[R, E, Chunk[A]] => ZStream[R1, E1, Chunk[A1]])(implicit
    trace: Trace
  ): ZStream[R1, E1, A1] =
    f(self.chunks).flattenChunks

  /**
   * Performs a filter and map in a single step.
   */
  def collect[B](f: PartialFunction[A, B])(implicit trace: Trace): ZStream[R, E, B] =
    mapChunks(_.collect(f))

  /**
   * Emits the values inside the `Left` elements and drops the `Right` elements.
   */
  def collectLeft[L1, A1](implicit ev: A <:< Either[L1, A1], trace: Trace): ZStream[R, E, L1] =
    self.asInstanceOf[ZStream[R, E, Either[L1, A1]]] >>> ZPipeline.collectLeft

  /**
   * Emits the values inside the `Some` elements and drops the `None` elements.
   */
  def collectSome[A1](implicit ev: A <:< Option[A1], trace: Trace): ZStream[R, E, A1] =
    self.asInstanceOf[ZStream[R, E, Option[A1]]] >>> ZPipeline.collectSome[E, A1]

  /**
   * Emits the values inside the `Exit.Success` elements and drops the
   * `Exit.Failure` elements.
   */
  def collectSuccess[L1, A1](implicit ev: A <:< Exit[L1, A1], trace: Trace): ZStream[R, E, A1] =
    self.asInstanceOf[ZStream[R, E, Exit[L1, A1]]] >>> ZPipeline.collectSuccess

  /**
   * Emits the values inside the `Right` elements and drops the `Left` elements.
   */
  def collectRight[L1, A1](implicit ev: A <:< Either[L1, A1], trace: Trace): ZStream[R, E, A1] =
    self.asInstanceOf[ZStream[R, E, Either[L1, A1]]] >>> ZPipeline.collectRight

  /**
   * Delays the emission of values by holding new values for a set duration. If
   * no new values arrive during that time the value is emitted, however if a
   * new value is received during the holding period the previous value is
   * discarded and the process is repeated with the new value. Elements that
   * arrive in the same chunk count as one burst: only the last element of each
   * chunk is held.
   *
   * This operator is useful if you have a stream of "bursty" events which
   * eventually settle down and you only need the final event of the burst.
   *
   * @example
   *   A search engine may only want to initiate a search after a user has
   *   paused typing so as to not prematurely recommend results.
   */
  def debounce(d: => Duration)(implicit trace: Trace): ZStream[R, E, A] = {
    import DebounceState._
    import HandoffSignal._

    ZStream.unwrapScopedWith { scope =>
      for {
        d       <- ZIO.succeed(d)
        handoff <- ZStream.Handoff.make[HandoffSignal[E, A]]
      } yield {
        def enqueue(last: Chunk[A]) =
          for {
            f <- Clock.sleep(d).as(last).forkIn(scope)
          } yield consumer(Previous(f))

        lazy val producer: ZChannel[R, E, Chunk[A], Any, E, Nothing, Any] =
          ZChannel.readWithCause(
            (in: Chunk[A]) =>
              in.lastOption.fold(producer) { last =>
                ZChannel.fromZIO(handoff.offer(Emit(Chunk.single(last)))) *> producer
              },
            (cause: Cause[E]) => ZChannel.fromZIO(handoff.offer(Halt(cause))),
            (_: Any) => ZChannel.fromZIO(handoff.offer(End(ZStream.SinkEndReason.UpstreamEnd)))
          )

        def consumer(state: DebounceState[E, A]): ZChannel[R, Any, Any, Any, E, Chunk[A], Any] =
          ZChannel.unwrap(
            state match {
              case NotStarted =>
                handoff.take.map {
                  case HandoffSignal.Emit(last)  => ZChannel.unwrap(enqueue(last))
                  case HandoffSignal.Halt(error) => ZChannel.refailCause(error)
                  case HandoffSignal.End(_)      => ZChannel.unit
                }
              case Current(fiber) =>
                fiber.join.map {
                  case HandoffSignal.Emit(last)  => ZChannel.unwrap(enqueue(last))
                  case HandoffSignal.Halt(error) => ZChannel.refailCause(error)
                  case HandoffSignal.End(_)      => ZChannel.unit
                }
              case Previous(fiber) =>
                handoff.take.forkIn(scope).flatMap { handoffFib =>
                  fiber.join
                    .raceWith[R, E, E, HandoffSignal[E, A], ZChannel[
                      R,
                      Any,
                      Any,
                      Any,
                      E,
                      Chunk[A],
                      Any
                    ]](
                      handoffFib.join
                    )(
                      {
                        case (Exit.Success(a), current) =>
                          current.interrupt *> ZIO.succeed(ZChannel.write(a) *> consumer(Current(handoffFib)))
                        case (Exit.Failure(cause), current) =>
                          current.interrupt as ZChannel.refailCause(cause)
                      },
                      {
                        case (Exit.Success(Emit(last)), previous) =>
                          previous.interrupt *> enqueue(last)
                        case (Exit.Success(Halt(cause)), previous) =>
                          previous.interrupt as ZChannel.refailCause(cause)
                        case (Exit.Success(End(_)), previous) =>
                          previous.join.map(ZChannel.write(_))
                        case (Exit.Failure(cause), previous) =>
                          previous.interrupt as ZChannel.refailCause(cause)
                      }
                    )
                }
            }
          )

        ZStream.scopedWith(scope => (self.channel >>> producer).runIn(scope).forkIn(scope)) *>
          new ZStream(consumer(NotStarted))
      }
    }
  }

  /**
   * Taps the stream, printing each emitted value with `ZIO.debug`, and the
   * cause when the stream fails. The elements are unchanged.
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def debug(implicit trace: Trace): ZStream[R, E, A] =
    self
      .tap(a => ZIO.debug(a))
      .tapErrorCause(e => ZIO.debug(s"<FAIL>: $e"))

  /**
   * Taps the stream, printing each emitted value with `ZIO.debug`, and the
   * cause when the stream fails. Prefixes the output with the given label. The
   * elements are unchanged.
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def debug(label: String)(implicit trace: Trace): ZStream[R, E, A] =
    self
      .tap(a => ZIO.debug(s"$label: $a"))
      .tapErrorCause(e => ZIO.debug(s"<FAIL> $label: $e"))

  /**
   * Groups runs of adjacent elements that have the same key, computed by `f`,
   * and emits each key with its group. When this stream fails, the group in
   * progress is emitted before the failure.
   */
  def groupAdjacentBy[K](
    f: A => K
  )(implicit trace: Trace): ZStream[R, E, (K, NonEmptyChunk[A])] =
    self >>> ZPipeline.groupAdjacentBy(f)

  /**
   * Performs an effectful filter and map in a single step: runs the effect
   * returned by `pf` for the elements where `pf` is defined, emits its result,
   * and skips the other elements.
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def collectZIO[R1 <: R, E1 >: E, A1](pf: PartialFunction[A, ZIO[R1, E1, A1]])(implicit
    trace: Trace
  ): ZStream[R1, E1, A1] = {

    lazy val read: ZChannel[R1, E, Chunk[A], Any, E1, Chunk[A1], Any] =
      ZChannel.readWithCause(
        elem => loop(elem.chunkIterator, 0),
        err => ZChannel.refailCause(err),
        done => ZChannel.succeed(done)
      )

    def loop(chunkIterator: Chunk.ChunkIterator[A], index: Int): ZChannel[R1, E, Chunk[A], Any, E1, Chunk[A1], Any] =
      if (chunkIterator.hasNextAt(index))
        ZChannel.unwrap {
          // `result` is the effect of the first element that `pf` is defined at, or `NoValue` until then.
          var result: Any = NoValue
          var next        = index
          // Takes `result` as a parameter: reading the `var` from here would box it.
          def isNoMatch(value: Any): Boolean = value.asInstanceOf[AnyRef] eq NoValue
          while (isNoMatch(result) && chunkIterator.hasNextAt(next)) {
            result = pf.applyOrElse[A, Any](chunkIterator.nextAt(next), ZStream.noValueFn)
            next += 1
          }
          if (isNoMatch(result)) Exit.succeed(read)
          else {
            val index1 = next
            result
              .asInstanceOf[ZIO[R1, E1, A1]]
              .map(a1 => ZChannel.write(Chunk.single(a1)) *> loop(chunkIterator, index1))
          }
        }
      else read

    new ZStream(self.channel >>> loop(Chunk.ChunkIterator.empty, 0))
  }

  /**
   * Transforms the elements of the stream for as long as the specified partial
   * function is defined, and ends the stream at the first element for which it
   * is not.
   */
  def collectWhile[A1](pf: PartialFunction[A, A1])(implicit trace: Trace): ZStream[R, E, A1] =
    self >>> ZPipeline.collectWhile(pf)

  /**
   * Emits the values inside the `Left` elements and ends the stream at the
   * first `Right`.
   */
  def collectWhileLeft[L1, A1](implicit ev: A <:< Either[L1, A1], trace: Trace): ZStream[R, E, L1] = {
    val _ = ev
    self.asInstanceOf[ZStream[R, E, Either[L1, A1]]].collectWhile { case Left(a) => a }
  }

  /**
   * Emits the values inside the `Some` elements and ends the stream at the
   * first `None`.
   */
  def collectWhileSome[A1](implicit ev: A <:< Option[A1], trace: Trace): ZStream[R, E, A1] = {
    val _ = ev
    self.asInstanceOf[ZStream[R, E, Option[A1]]].collectWhile { case Some(a) => a }
  }

  /**
   * Emits the values inside the `Right` elements and ends the stream at the
   * first `Left`.
   */
  def collectWhileRight[L1, A1](implicit ev: A <:< Either[L1, A1], trace: Trace): ZStream[R, E, A1] = {
    val _ = ev
    self.asInstanceOf[ZStream[R, E, Either[L1, A1]]].collectWhile { case Right(a) => a }
  }

  /**
   * Emits the values inside the `Exit.Success` elements and ends the stream at
   * the first `Exit.Failure`.
   */
  def collectWhileSuccess[L1, A1](implicit ev: A <:< Exit[L1, A1], trace: Trace): ZStream[R, E, A1] = {
    val _ = ev
    self.asInstanceOf[ZStream[R, E, Exit[L1, A1]]].collectWhile { case Exit.Success(a) => a }
  }

  /**
   * Effectfully transforms the elements of the stream for as long as the
   * specified partial function is defined, and ends the stream at the first
   * element for which it is not.
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def collectWhileZIO[R1 <: R, E1 >: E, A1](
    pf: PartialFunction[A, ZIO[R1, E1, A1]]
  )(implicit trace: Trace): ZStream[R1, E1, A1] =
    self >>> ZPipeline.collectWhileZIO(pf)

  /**
   * Combines the elements from this stream and the specified stream by
   * repeatedly applying the function `f` to extract an element using both sides
   * and conceptually "offer" it to the destination stream. `f` can maintain
   * some internal state to control the combining process, with the initial
   * state being specified by `s`.
   *
   * Each side runs on a fiber of its own. The two pull effects passed to `f`
   * each produce the next element of their side, fail with `Some(e)` when that
   * side fails, and fail with `None` when it has ended; pulling an ended side
   * again fails with `None` again. The result ends when `f` returns a failure
   * with `None`.
   *
   * Where possible, prefer [[ZStream#combineChunks]] for a more efficient
   * implementation.
   */
  def combine[R1 <: R, E1 >: E, S, A2, A3](that: => ZStream[R1, E1, A2])(s: => S)(
    f: (S, ZIO[R, Option[E], A], ZIO[R1, Option[E1], A2]) => ZIO[R1, Nothing, Exit[Option[E1], (A3, S)]]
  )(implicit trace: Trace): ZStream[R1, E1, A3] = {
    // `interruptible` because the consumer answers these waits, and may no longer do it once the stream has ended. Each
    // producer runs on its own fiber, so the end of the stream can interrupt them, also in an uninterruptible region.
    def producer[Err, Elem](
      handoff: ZStream.Handoff[Exit[Option[Err], Elem]],
      latch: ZStream.Handoff[Unit]
    ): ZChannel[R1, Err, Elem, Any, Nothing, Nothing, Any] =
      ZChannel.fromZIO(latch.take.interruptible) *>
        ZChannel.readWithCause[R1, Err, Elem, Any, Nothing, Nothing, Any](
          value => ZChannel.fromZIO(handoff.offer(Exit.succeed(value)).interruptible) *> producer(handoff, latch),
          cause => ZChannel.fromZIO(handoff.offer(Exit.failCause(cause.map(Some(_)))).interruptible),
          _ => ZChannel.fromZIO(handoff.offer(Exit.failNone).interruptible) *> producer(handoff, latch)
        )

    new ZStream(
      ZChannel.unwrapScopedWith { scope =>
        for {
          left   <- ZStream.Handoff.make[Exit[Option[E], A]]
          right  <- ZStream.Handoff.make[Exit[Option[E1], A2]]
          latchL <- ZStream.Handoff.make[Unit]
          latchR <- ZStream.Handoff.make[Unit]
          // Runs once both producers have ended: another fiber may still wait for them.
          _        <- scope.addFinalizer(left.shutdown *> right.shutdown *> latchL.shutdown *> latchR.shutdown)
          _        <- (self.channel.concatMap(ZChannel.writeChunk(_)) >>> producer(left, latchL)).runIn(scope).forkIn(scope)
          _        <- (that.channel.concatMap(ZChannel.writeChunk(_)) >>> producer(right, latchR)).runIn(scope).forkIn(scope)
          pullLeft  = latchL.offer(()) *> left.take.unexit
          pullRight = latchR.offer(()) *> right.take.unexit
        } yield ZStream.unfoldZIO(s)(s => f(s, pullLeft, pullRight).unexit.unsome).channel
      }
    )
  }

  /**
   * Combines the chunks from this stream and the specified stream by repeatedly
   * applying the function `f` to extract a chunk using both sides and
   * conceptually "offer" it to the destination stream. `f` can maintain some
   * internal state to control the combining process, with the initial state
   * being specified by `s`.
   *
   * Each side runs on a fiber of its own. The two pull effects passed to `f`
   * each produce the next chunk of their side, fail with `Some(e)` when that
   * side fails, and fail with `None` when it has ended. The result ends when
   * `f` returns a failure with `None`.
   */
  def combineChunks[R1 <: R, E1 >: E, S, A2, A3](that: => ZStream[R1, E1, A2])(s: => S)(
    f: (
      S,
      ZIO[R, Option[E], Chunk[A]],
      ZIO[R1, Option[E1], Chunk[A2]]
    ) => ZIO[R1, Nothing, Exit[Option[E1], (Chunk[A3], S)]]
  )(implicit trace: Trace): ZStream[R1, E1, A3] = {
    // `interruptible` because the consumer answers these waits, and may no longer do it once the stream has ended. Each
    // producer runs on its own fiber, so the end of the stream can interrupt them, also in an uninterruptible region.
    def producer[Err, Elem](
      handoff: ZStream.Handoff[Take[Err, Elem]],
      latch: ZStream.Handoff[Unit]
    ): ZChannel[R1, Err, Chunk[Elem], Any, Nothing, Nothing, Any] =
      ZChannel.fromZIO(latch.take.interruptible) *>
        ZChannel.readWithCause[R1, Err, Chunk[Elem], Any, Nothing, Nothing, Any](
          chunk => ZChannel.fromZIO(handoff.offer(Take.chunk(chunk)).interruptible) *> producer(handoff, latch),
          cause => ZChannel.fromZIO(handoff.offer(Take.failCause(cause)).interruptible),
          _ => ZChannel.fromZIO(handoff.offer(Take.end).interruptible)
        )

    new ZStream(
      ZChannel.unwrapScopedWith { scope =>
        for {
          left   <- ZStream.Handoff.make[Take[E, A]]
          right  <- ZStream.Handoff.make[Take[E1, A2]]
          latchL <- ZStream.Handoff.make[Unit]
          latchR <- ZStream.Handoff.make[Unit]
          // Runs once both producers have ended: another fiber may still wait for them.
          _        <- scope.addFinalizer(left.shutdown *> right.shutdown *> latchL.shutdown *> latchR.shutdown)
          _        <- (self.channel >>> producer(left, latchL)).runIn(scope).forkIn(scope)
          _        <- (that.channel >>> producer(right, latchR)).runIn(scope).forkIn(scope)
          pullLeft  = latchL.offer(()) *> left.take.flatMap(_.exit)
          pullRight = latchR.offer(()) *> right.take.flatMap(_.exit)
        } yield ZStream.unfoldChunkZIO(s)(s => f(s, pullLeft, pullRight).unexit.unsome).channel
      }
    )
  }

  /**
   * Concatenates the specified stream with this stream, resulting in a stream
   * that emits the elements from this stream and then the elements from the
   * specified stream. The specified stream starts only after this one ends; if
   * this stream fails, the result fails and the specified stream does not run.
   */
  def concat[R1 <: R, E1 >: E, A1 >: A](that: => ZStream[R1, E1, A1])(implicit
    trace: Trace
  ): ZStream[R1, E1, A1] =
    new ZStream(channel *> that.channel)

  /**
   * Composes this stream with the specified stream to create a cartesian
   * product of elements. The `that` stream runs again for every element of this
   * stream, so `ZStream(1, 2).cross(ZStream("a", "b"))` emits `(1,a)`, `(1,b)`,
   * `(2,a)`, `(2,b)`.
   *
   * See also [[ZStream#zip]] and [[ZStream#<&>]] for the more common point-wise
   * variant.
   */
  def cross[R1 <: R, E1 >: E, B](that: => ZStream[R1, E1, B])(implicit
    zippable: Zippable[A, B],
    trace: Trace
  ): ZStream[R1, E1, zippable.Out] =
    crossWith(that)((a, b) => zippable.zip(a, b))

  /**
   * Composes this stream with the specified stream to create a cartesian
   * product of elements, but keeps only elements from this stream. The `that`
   * stream runs again for every element of this stream, and each element of
   * this stream is repeated once per element of `that`.
   *
   * See also [[ZStream#zip]] and [[ZStream#<&>]] for the more common point-wise
   * variant.
   */
  def crossLeft[R1 <: R, E1 >: E, B](that: => ZStream[R1, E1, B])(implicit
    trace: Trace
  ): ZStream[R1, E1, A] =
    crossWith(that)((a, _) => a)

  /**
   * Composes this stream with the specified stream to create a cartesian
   * product of elements, but keeps only elements from the other stream. The
   * `that` stream runs again for every element of this stream.
   *
   * See also [[ZStream#zip]] and [[ZStream#<&>]] for the more common point-wise
   * variant.
   */
  def crossRight[R1 <: R, E1 >: E, B](that: => ZStream[R1, E1, B])(implicit trace: Trace): ZStream[R1, E1, B] =
    self.flatMap(_ => that)

  /**
   * Composes this stream with the specified stream to create a cartesian
   * product of elements with a specified function. The `that` stream runs again
   * for every element of this stream.
   *
   * See also [[ZStream#zip]] and [[ZStream#<&>]] for the more common point-wise
   * variant.
   */
  def crossWith[R1 <: R, E1 >: E, A2, C](that: => ZStream[R1, E1, A2])(f: (A, A2) => C)(implicit
    trace: Trace
  ): ZStream[R1, E1, C] =
    self.flatMap(l => that.map(r => f(l, r)))

  /**
   * A version of `ZStream#broadcast` that distributes the elements of this
   * stream to `n` queues, each holding up to `maximumLag` elements. For each
   * element, `decide` returns a predicate over the queue indices (`0` until
   * `n`, in the order of the returned list), and the element is offered to
   * every queue whose index satisfies it. Each queue ends with
   * `Exit.fail(None)` when this stream ends, or with the failure of this
   * stream.
   */
  def distributedWith[E1 >: E](
    n: => Int,
    maximumLag: => Int,
    decide: A => UIO[Int => Boolean]
  )(implicit trace: Trace): ZIO[R with Scope, Nothing, List[Dequeue[Exit[Option[E1], A]]]] =
    Promise.make[Nothing, A => UIO[UniqueKey => Boolean]].flatMap { prom =>
      distributedWithDynamic(maximumLag, (a: A) => prom.await.flatMap(_(a)), ZIO.unitZIOFn).flatMap { next =>
        ZIO.collectAll {
          Range(0, n).map(id => next.map { case (key, queue) => ((key -> id), queue) })
        }.flatMap { entries =>
          val (mappings, queues) =
            entries.foldRight((Map.empty[UniqueKey, Int], List.empty[Dequeue[Exit[Option[E1], A]]])) {
              case ((mapping, queue), (mappings, queues)) =>
                (mappings + mapping, queue :: queues)
            }
          prom.succeed((a: A) => decide(a).map(f => (key: UniqueKey) => f(mappings(key)))).as(queues)
        }
      }
    }

  /**
   * A version of `ZStream#distributedWith` that returns an effect that creates
   * a new queue, of capacity `maximumLag`, each time it runs and yields it with
   * its key; `decide` receives each element and returns a predicate over these
   * keys. You can also provide a function, `done`, that is executed after the
   * final events are enqueued in all queues. Queues created after this stream
   * has ended receive only the final event. Shutdown of the queues is handled
   * by the driver. Downstream users can also shutdown queues manually. In this
   * case the driver will continue but no longer backpressure on them.
   */
  def distributedWithDynamic(
    maximumLag: => Int,
    decide: A => UIO[UniqueKey => Boolean],
    done: Exit[Option[E], Nothing] => UIO[Any] = ZIO.unitZIOFn
  )(implicit trace: Trace): ZIO[R with Scope, Nothing, UIO[(UniqueKey, Dequeue[Exit[Option[E], A]])]] =
    for {
      queuesRef <- ZIO.acquireReleaseExit(Ref.make[Map[UniqueKey, Queue[Exit[Option[E], A]]]](Map()))((map, exit) =>
                     map.get.flatMap(qs => ZIO.foreach(qs.values)(_.shutdown))
                   )
      add <- {
        val offer = (a: A) =>
          for {
            shouldProcess <- decide(a)
            queues        <- queuesRef.get
            _ <- ZIO
                   .foldLeft(queues)(List[UniqueKey]()) { case (acc, (id, queue)) =>
                     if (shouldProcess(id)) {
                       queue
                         .offer(Exit.succeed(a))
                         .foldCauseZIO(
                           {
                             // we ignore all downstream queues that were shut down and remove them later
                             case c if c.isInterrupted => ZIO.succeed(id :: acc)
                             case c                    => Exit.failCause(c)
                           },
                           _ => ZIO.succeed(acc)
                         )
                     } else ZIO.succeed(acc)
                   }
                   .flatMap(ids => if (ids.nonEmpty) queuesRef.update(_ -- ids) else ZIO.unit)
          } yield ()

        for {
          queuesLock <- Semaphore.make(1)
          newQueue <- Ref
                        .make[UIO[(UniqueKey, Queue[Exit[Option[E], A]])]] {
                          for {
                            queue <- Queue.bounded[Exit[Option[E], A]](maximumLag)
                            id     = UniqueKey()
                            _     <- queuesRef.update(_.updated(id, queue))
                          } yield (id, queue)
                        }
          finalize = (endTake: Exit[Option[E], Nothing]) =>
                       // we need to make sure that no queues are currently being added
                       queuesLock.withPermit {
                         for {
                           // all newly created queues should end immediately
                           _ <- newQueue.set {
                                  for {
                                    queue <- Queue.bounded[Exit[Option[E], A]](1)
                                    _     <- queue.offer(endTake)
                                    id     = UniqueKey()
                                    _     <- queuesRef.update(_.updated(id, queue))
                                  } yield (id, queue)
                                }
                           queues <- queuesRef.get.map(_.values)
                           _ <- ZIO.foreach(queues) { queue =>
                                  queue.offer(endTake).catchSomeCause {
                                    case c if c.isInterrupted => ZIO.unit
                                  }
                                }
                           _ <- done(endTake)
                         } yield ()
                       }
          _ <- self
                 .runForeachScoped(offer)
                 .foldCauseZIO(
                   cause => finalize(Exit.failCause(cause.map(Some(_)))),
                   _ => finalize(Exit.failNone)
                 )
                 .forkScoped
        } yield queuesLock.withPermit(newQueue.get.flatten)
      }
    } yield add

  /**
   * Converts this stream to a stream that executes its effects but emits no
   * elements. Useful for sequencing effects using streams:
   *
   * {{{
   * import zio._
   *
   * val program: ZIO[Any, java.io.IOException, Unit] =
   *   (ZStream(1, 2, 3).tap(i => Console.printLine(i)) ++
   *     ZStream.fromZIO(Console.printLine("Done!")).drain ++
   *     ZStream(4, 5, 6).tap(i => Console.printLine(i))).run(ZSink.drain)
   * // prints 1, 2, 3, Done!, 4, 5, 6 on separate lines
   * }}}
   */
  def drain(implicit trace: Trace): ZStream[R, E, Nothing] =
    new ZStream(channel.drain)

  /**
   * Drains the provided stream in the background for as long as this stream is
   * running. If this stream ends before `other`, `other` is interrupted. If
   * `other` fails, this stream is interrupted and fails with that error. If
   * `other` ends first, this stream continues unchanged.
   */
  def drainFork[R1 <: R, E1 >: E](
    other: => ZStream[R1, E1, Any]
  )(implicit trace: Trace): ZStream[R1, E1, A] =
    ZStream.suspend {
      // `Promise.make` would record the fiber that runs the stream, which is also the fiber that waits on `bgDied`.
      val bgDied = Promise.unsafe.make[E1, Nothing](FiberId.None)(Unsafe.unsafe)
      ZStream
        .scopedWith(scope => other.channel.drain.runIn(scope).catchAllCause(bgDied.failCause(_)).forkIn(scope)) *>
        self.interruptWhen(bgDied)
    }

  /**
   * Returns a stream without the first `n` elements of this stream. With `n` of
   * 0 or less, every element is kept.
   */
  def drop(n: => Int)(implicit trace: Trace): ZStream[R, E, A] =
    self >>> ZPipeline.drop(n)

  /**
   * Drops the last specified number of elements from this stream. With `n` of 0
   * or less, every element is kept.
   *
   * @note
   *   This combinator keeps `n` elements in memory. Be careful with big
   *   numbers.
   */
  def dropRight(n: => Int)(implicit trace: Trace): ZStream[R, E, A] =
    self >>> ZPipeline.dropRight(n)

  /**
   * Drops elements of the stream for as long as the specified predicate
   * evaluates to `true`, then emits the first element for which it is `false`
   * and every element after it.
   */
  def dropWhile(f: A => Boolean)(implicit trace: Trace): ZStream[R, E, A] =
    self >>> ZPipeline.dropWhile(f)

  /**
   * Drops elements of the stream until the specified predicate evaluates to
   * `true`, and drops that first matching element too: `ZStream(1, 2, 3, 4, 5)`
   * with `dropUntil(_ == 3)` gives `4, 5`.
   */
  def dropUntil(pred: A => Boolean)(implicit trace: Trace): ZStream[R, E, A] =
    self >>> ZPipeline.dropUntil(pred)

  /**
   * Drops elements of the stream for as long as the specified predicate
   * produces an effect that evaluates to `true`.
   *
   * @see
   *   [[dropWhile]]
   */
  def dropWhileZIO[R1 <: R, E1 >: E](f: A => ZIO[R1, E1, Boolean])(implicit
    trace: Trace
  ): ZStream[R1, E1, A] =
    self >>> ZPipeline.dropWhileZIO(f)

  /**
   * Returns a stream whose failures and successes have been lifted into an
   * `Either`. The resulting stream cannot fail, because the failures have been
   * exposed as part of the `Either` success case.
   *
   * @note
   *   the stream will end as soon as the first error occurs.
   */
  def either(implicit ev: CanFail[E], trace: Trace): ZStream[R, Nothing, Either[E, A]] =
    self.map(Right(_)).catchAll(e => ZStream(Left(e)))

  /**
   * Executes the provided finalizer after this stream's finalizers run, whether
   * the stream ends, fails or is interrupted.
   */
  def ensuring[R1 <: R](fin: => ZIO[R1, Nothing, Any])(implicit trace: Trace): ZStream[R1, E, A] =
    new ZStream(channel.ensuring(fin))

  /**
   * Executes the provided finalizer after this stream's finalizers run, passing
   * it the exit value of the stream (for example the failure when the stream
   * fails).
   */
  def ensuringWith[R1 <: R](fin: Exit[Any, Any] => ZIO[R1, Nothing, Any])(implicit trace: Trace): ZStream[R1, E, A] =
    new ZStream(channel.ensuringWith(fin))

  /**
   * Filters the elements emitted by this stream using the provided function,
   * keeping the elements for which it returns `true` in their original order.
   */
  def filter(f: A => Boolean)(implicit trace: Trace): ZStream[R, E, A] =
    mapChunks(_.filter(f))

  /**
   * Finds the first element emitted by this stream that satisfies the provided
   * predicate: the result emits that element and ends, or ends empty when no
   * element satisfies it.
   */
  def find(f: A => Boolean)(implicit trace: Trace): ZStream[R, E, A] = {
    lazy val loop: ZChannel[R, E, Chunk[A], Any, E, Chunk[A], Any] =
      ZChannel.readWithCause(
        (in: Chunk[A]) => in.find(f).fold(loop)(i => ZChannel.write(Chunk.single(i))),
        (e: Cause[E]) => ZChannel.refailCause(e),
        ZChannel.unitChannelFn
      )

    new ZStream(self.channel >>> loop)
  }

  /**
   * Finds the first element emitted by this stream that satisfies the provided
   * effectful predicate: the result emits that element and ends, or ends empty
   * when no element satisfies it.
   */
  def findZIO[R1 <: R, E1 >: E, S](
    f: A => ZIO[R1, E1, Boolean]
  )(implicit trace: Trace): ZStream[R1, E1, A] = {
    lazy val loop: ZChannel[R1, E, Chunk[A], Any, E1, Chunk[A], Any] =
      ZChannel.readWithCause(
        (in: Chunk[A]) => ZChannel.unwrap(in.findZIO(f).map(_.fold(loop)(i => ZChannel.write(Chunk.single(i))))),
        (e: Cause[E]) => ZChannel.refailCause(e),
        ZChannel.unitChannelFn
      )

    new ZStream(self.channel >>> loop)
  }

  /**
   * Consumes all elements of the stream, passing them to the specified
   * callback.
   */
  def foreach[R1 <: R, E1 >: E](f: A => ZIO[R1, E1, Any])(implicit trace: Trace): ZIO[R1, E1, Unit] =
    runForeach(f)

  /**
   * Repeats this stream forever: each time it ends, it runs again from the
   * start. A failure of the stream fails the result; a downstream operator such
   * as `take` can end it.
   */
  def forever(implicit trace: Trace): ZStream[R, E, A] =
    new ZStream(channel.repeated)

  /**
   * Effectfully filters the elements emitted by this stream, keeping the
   * elements for which `f` succeeds with `true`.
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def filterZIO[R1 <: R, E1 >: E](f: A => ZIO[R1, E1, Boolean])(implicit trace: Trace): ZStream[R1, E1, A] = {

    def loop(chunkIterator: Chunk.ChunkIterator[A], index: Int): ZChannel[R1, E, Chunk[A], Any, E1, Chunk[A], Any] =
      if (chunkIterator.hasNextAt(index))
        ZChannel.unwrap {
          val a = chunkIterator.nextAt(index)
          f(a).map { b =>
            if (b) ZChannel.write(Chunk.single(a)) *> loop(chunkIterator, index + 1)
            else loop(chunkIterator, index + 1)
          }
        }
      else
        ZChannel.readWithCause(
          elem => loop(elem.chunkIterator, 0),
          err => ZChannel.refailCause(err),
          done => ZChannel.succeed(done)
        )

    new ZStream(self.channel >>> loop(Chunk.ChunkIterator.empty, 0))
  }

  /**
   * Filters this stream by the specified predicate, removing the elements for
   * which the predicate evaluates to true.
   */
  def filterNot(pred: A => Boolean)(implicit trace: Trace): ZStream[R, E, A] = filter(a => !pred(a))

  /**
   * Returns a stream made of the concatenation in strict order of all the
   * streams produced by passing each element of this stream to `f`. Each inner
   * stream runs to its end before the next one starts.
   *
   * {{{
   * val labelled: ZStream[Any, Nothing, String] =
   *   ZStream(1, 2).flatMap(n => ZStream("a", "b").map(s => s + n))
   * // runCollect gives Chunk(a1, b1, a2, b2)
   * }}}
   */
  def flatMap[R1 <: R, E1 >: E, B](f: A => ZStream[R1, E1, B])(implicit
    trace: Trace
  ): ZStream[R1, E1, B] =
    new ZStream(
      channel.concatMap { as =>
        if (as.isEmpty) ZChannel.unit
        else {
          val it    = as.chunkIterator
          val first = it.nextAt(0)
          var acc   = ZChannel.suspend(f(first).channel)
          var index = 1
          while (it.hasNextAt(index)) {
            val a = it.nextAt(index)
            index += 1
            acc = acc *> f(a).channel
          }
          acc
        }
      }
    )

  /**
   * Maps each element of this stream to another stream and returns the
   * non-deterministic merge of those streams, executing up to `n` inner streams
   * concurrently. Up to `bufferSize` chunks of the produced streams may be
   * buffered in memory by this operator. When an inner stream fails, the other
   * running inner streams are interrupted and the result fails.
   */
  def flatMapPar[R1 <: R, E1 >: E, B](n: => Int, bufferSize: => Int = 16)(
    f: A => ZStream[R1, E1, B]
  )(implicit trace: Trace): ZStream[R1, E1, B] =
    new ZStream[R1, E1, B](
      channel.concatMap(ZChannel.writeChunk(_)).mergeMap[R1, Any, Any, Any, E1, Chunk[B]](n, bufferSize) {
        f(_).channel
      }
    )

  /**
   * Maps each element of this stream to another stream and returns the
   * non-deterministic merge of those streams, executing up to `n` inner streams
   * concurrently. When a new stream is created from an element of the source
   * stream after `n` streams have been started, the oldest started stream is
   * interrupted if it is still running. With `n` of 1, only the stream of the
   * latest element keeps running. Up to `bufferSize` chunks of the produced
   * streams may be buffered in memory by this operator.
   */
  def flatMapParSwitch[R1 <: R, E1 >: E, B](n: => Int, bufferSize: => Int = 16)(
    f: A => ZStream[R1, E1, B]
  )(implicit trace: Trace): ZStream[R1, E1, B] =
    new ZStream[R1, E1, B](
      channel
        .concatMap(ZChannel.writeChunk(_))
        .mergeMap[R1, Any, Any, Any, E1, Chunk[B]](n, bufferSize, ZChannel.MergeStrategy.BufferSliding) {
          f(_).channel
        }
    )

  /**
   * Flattens this stream-of-streams into a stream made of the concatenation in
   * strict order of all the streams.
   */
  def flatten[R1 <: R, E1 >: E, A1](implicit ev: A <:< ZStream[R1, E1, A1], trace: Trace): ZStream[R1, E1, A1] =
    flatMap(ev(_))

  /**
   * Submerges the chunks carried by this stream into the stream's structure,
   * while still preserving them: each carried chunk becomes one chunk of the
   * result.
   */
  def flattenChunks[A1](implicit ev: A <:< Chunk[A1], trace: Trace): ZStream[R, E, A1] = {

    lazy val flatten: ZChannel[Any, E, Chunk[Chunk[A1]], Any, E, Chunk[A1], Any] =
      ZChannel.readWithCause(
        chunks => ZChannel.writeChunk(chunks) *> flatten,
        cause => ZChannel.refailCause(cause),
        ZChannel.unitChannelFn
      )

    new ZStream(self.asInstanceOf[ZStream[R, E, Chunk[A1]]].channel >>> flatten)
  }

  /**
   * Flattens [[Exit]] values. `Exit.Failure` values translate to stream
   * failures while `Exit.Success` values translate to stream elements. Elements
   * after the first `Exit.Failure` are not emitted.
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def flattenExit[E1 >: E, A1](implicit ev: A <:< Exit[E1, A1], trace: Trace): ZStream[R, E1, A1] =
    mapZIO(ev(_))

  /**
   * Unwraps [[Exit]] values that also signify end-of-stream by failing with
   * `None`: `Exit.Success` values become elements, an `Exit` that fails with
   * `None` ends the stream, and one that fails with `Some(e)` fails it with
   * `e`.
   *
   * {{{
   * import zio._
   *
   * val exits: ZStream[Any, Nothing, Exit[Option[String], Int]] =
   *   ZStream(Exit.succeed(1), Exit.fail(None), Exit.succeed(2))
   *
   * val ints: ZStream[Any, String, Int] = exits.flattenExitOption
   * // runCollect gives Chunk(1)
   * }}}
   *
   * For `Exit[E, A]` values that do not signal end-of-stream, prefer
   * `flattenExit`.
   */
  def flattenExitOption[E1 >: E, A1](implicit
    ev: A <:< Exit[Option[E1], A1],
    trace: Trace
  ): ZStream[R, E1, A1] = {
    def processChunk(
      chunk: Chunk[Exit[Option[E1], A1]],
      cont: ZChannel[R, E, Chunk[Exit[Option[E1], A1]], Any, E1, Chunk[A1], Any]
    ): ZChannel[R, E, Chunk[Exit[Option[E1], A1]], Any, E1, Chunk[A1], Any] = {
      val (toEmit, rest) = chunk.splitWhere(!_.isSuccess)
      val next = rest.headOption match {
        case Some(Exit.Success(_)) => ZChannel.unit
        case Some(Exit.Failure(cause)) =>
          Cause.flipCauseOption(cause) match {
            case Some(cause) => ZChannel.refailCause(cause)
            case None        => ZChannel.unit
          }
        case None => cont
      }
      ZChannel.write(toEmit.collect { case Exit.Success(a) => a }) *> next
    }

    lazy val process: ZChannel[R, E, Chunk[Exit[Option[E1], A1]], Any, E1, Chunk[A1], Any] =
      ZChannel.readWithCause[R, E, Chunk[Exit[Option[E1], A1]], Any, E1, Chunk[A1], Any](
        chunk => processChunk(chunk, process),
        cause => ZChannel.refailCause(cause),
        ZChannel.unitChannelFn
      )

    new ZStream(channel.asInstanceOf[ZChannel[R, Any, Any, Any, E, Chunk[Exit[Option[E1], A1]], Any]] >>> process)
  }

  /**
   * Submerges the iterables carried by this stream into the stream's structure,
   * while still preserving them: each carried iterable becomes one chunk of the
   * result.
   */
  def flattenIterables[A1](implicit ev: A <:< Iterable[A1], trace: Trace): ZStream[R, E, A1] =
    map(a => Chunk.fromIterable(ev(a))).flattenChunks

  /**
   * Flattens a stream of streams into a stream by executing a non-deterministic
   * concurrent merge. Up to `n` streams may be consumed in parallel and up to
   * `outputBuffer` chunks may be buffered by this operator.
   */
  def flattenPar[R1 <: R, E1 >: E, A1](n: => Int, outputBuffer: => Int = 16)(implicit
    ev: A <:< ZStream[R1, E1, A1],
    trace: Trace
  ): ZStream[R1, E1, A1] =
    flatMapPar[R1, E1, A1](n, outputBuffer)(ev(_))

  /**
   * Like [[flattenPar]], but executes all streams concurrently.
   */
  def flattenParUnbounded[R1 <: R, E1 >: E, A1](
    outputBuffer: => Int = 16
  )(implicit ev: A <:< ZStream[R1, E1, A1], trace: Trace): ZStream[R1, E1, A1] =
    flattenPar[R1, E1, A1](Int.MaxValue, outputBuffer)

  /**
   * Flattens a stream of [[Take]] values: emits the chunk of each successful
   * `Take`, ends the stream at the first `Take.end`, and fails with the cause
   * of the first failed `Take`.
   */
  def flattenTake[E1 >: E, A1](implicit ev: A <:< Take[E1, A1], trace: Trace): ZStream[R, E1, A1] =
    self.asInstanceOf[ZStream[R, E, Take[E1, A1]]] >>> ZPipeline.flattenTake

  /**
   * Runs each effect carried by this stream in order and emits its result. The
   * stream fails at the first effect that fails.
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def flattenZIO[R1 <: R, E1 >: E, A1](implicit ev: A <:< ZIO[R1, E1, A1], trace: Trace): ZStream[R1, E1, A1] =
    mapZIO(ev)

  /**
   * A version of `groupByKey` in which the effect `f` computes both the key and
   * the value of each element, and the groups carry the values. Up to `buffer`
   * values may be buffered in each group stream before the producer is back
   * pressured.
   *
   * {{{
   * import zio._
   *
   * val tagged: ZStream[Any, Nothing, (Boolean, Int)] =
   *   ZStream(1, 2, 3, 4, 5)
   *     .groupBy(i => ZIO.succeed((i % 2 == 0, i * 10))) {
   *       case (even, values) => values.map(v => (even, v))
   *     }
   * // emits (false,10), (true,20), (false,30), (true,40), (false,50)
   * // in an order that can vary between the groups
   * }}}
   */
  def groupBy[R1 <: R, E1 >: E, K, V](
    f: A => ZIO[R1, E1, (K, V)],
    buffer: => Int = 16
  ): ZStream.GroupBy[R1, E1, K, V] =
    new ZStream.GroupBy[R1, E1, K, V] {
      def grouped(implicit trace: Trace): ZStream[R1, E1, (K, Dequeue[Take[E1, V]])] =
        ZStream.unwrapScoped[R1] {
          for {
            decider <- Promise.make[Nothing, (K, V) => UIO[UniqueKey => Boolean]]
            out <-
              ZIO.acquireRelease(Queue.bounded[Exit[Option[E1], (K, Dequeue[Take[E1, V]])]](buffer))(_.shutdown)
            ref <- Ref.make[Map[K, UniqueKey]](Map())
            add <- self
                     .mapZIO(f)
                     .distributedWithDynamic(
                       buffer,
                       (kv: (K, V)) => decider.await.flatMap(_.tupled(kv)),
                       out.offer
                     )
            _ <- decider.succeed { case (k, _) =>
                   ref.get.map(_.get(k)).flatMap {
                     case Some(idx) => ZIO.succeed(_ == idx)
                     case None =>
                       add.flatMap { case (idx, q) =>
                         (ref.update(_.updated(k, idx)) *>
                           out.offer(
                             Exit.succeed(
                               k -> ZStream.mapDequeue(q)(exit =>
                                 Take(exit.mapExit { case (_, value) => Chunk.single(value) })
                               )
                             )
                           )).as(_ == idx)
                       }
                   }
                 }
          } yield ZStream.fromQueueWithShutdown(out).flattenExitOption
        }
    }

  /**
   * Partition a stream using a function and process each stream individually.
   * This returns a data structure that can be used to further filter down which
   * groups shall be processed.
   *
   * After calling apply on the GroupBy object, the remaining groups will be
   * processed in parallel and the resulting streams merged in a
   * nondeterministic fashion.
   *
   * Up to `buffer` chunks may be buffered in any group stream before the
   * producer is backpressured. Take care to consume from all streams in order
   * to prevent deadlocks.
   *
   * Example: Collect the first 2 words for every starting letter from a stream
   * of words.
   * {{{
   * import zio._
   *
   * val firstTwo: ZIO[Any, Nothing, Chunk[(Char, String)]] =
   *   ZStream
   *     .fromIterable(List("hello", "world", "hi", "holla"))
   *     .groupByKey(_.head) { case (k, s) => s.take(2).map((k, _)) }
   *     .runCollect
   * // (h,hello), (h,hi) and (w,world), in an order that can vary between
   * // the groups
   * }}}
   */
  def groupByKey[K](
    f: A => K,
    buffer: => Int = 16
  ): ZStream.GroupBy[R, E, K, A] =
    new ZStream.GroupBy[R, E, K, A] {
      def grouped(implicit trace: Trace): ZStream[R, E, (K, Dequeue[Take[E, A]])] = {

        def groupByKey(
          map: mutable.Map[K, Queue[Take[E, A]]],
          outerQueue: Queue[Take[E, (K, Queue[Take[E, A]])]]
        ): ZChannel[R, E, Chunk[A], Any, E, Any, Any] =
          ZChannel.readWithCause(
            in =>
              ZChannel.fromZIO {
                ZIO.foreachDiscard(ZStream.groupBy(in)(f)) { case (key, values) =>
                  map.get(key) match {
                    case Some(innerQueue) =>
                      innerQueue.offer(Take.chunk(values)).catchSomeCause {
                        case cause if cause.isInterruptedOnly => ZIO.unit
                      }
                    case None =>
                      Queue.bounded[Take[E, A]](buffer).flatMap { innerQueue =>
                        ZIO.succeed(map += key -> innerQueue) *>
                          outerQueue.offer(Take.single(key -> innerQueue)) *>
                          innerQueue.offer(Take.chunk(values)).catchSomeCause {
                            case cause if cause.isInterruptedOnly => ZIO.unit
                          }
                      }
                  }
                }
              } *> groupByKey(map, outerQueue),
            e => ZChannel.fromZIO(outerQueue.offer(Take.failCause(e))),
            _ =>
              ZChannel.fromZIO {
                ZIO.foreachDiscard(map) { case (_, innerQueue) =>
                  innerQueue.offer(Take.end).catchSomeCause { case cause if cause.isInterruptedOnly => ZIO.unit }
                } *> outerQueue.offer(Take.end)
              }
          )

        ZStream.unwrapScopedWith { scope =>
          for {
            map   <- ZIO.succeed(mutable.Map.empty[K, Queue[Take[E, A]]])
            queue <- Queue.unbounded[Take[E, (K, Queue[Take[E, A]])]]
            _     <- scope.addFinalizer(queue.shutdown)
            _     <- (self.channel >>> groupByKey(map, queue)).drain.runIn(scope).forkIn(scope)
          } yield ZStream.fromQueueWithShutdown(queue).flattenTake
        }
      }
    }

  /**
   * Partitions the stream into chunks of `chunkSize` elements; the last chunk
   * holds the remaining elements and can be smaller.
   *
   * {{{
   * import zio._
   *
   * val batches: ZStream[Any, Nothing, Chunk[Int]] =
   *   ZStream.range(1, 8).grouped(3)
   * // runCollect gives Chunk(Chunk(1, 2, 3), Chunk(4, 5, 6), Chunk(7))
   * }}}
   *
   * @param chunkSize
   *   size of the chunk
   */
  def grouped(chunkSize: => Int)(implicit trace: Trace): ZStream[R, E, Chunk[A]] =
    self >>> ZPipeline.grouped(chunkSize)

  /**
   * Partitions the stream with the specified chunkSize or until the specified
   * duration has passed, whichever is satisfied first.
   */
  def groupedWithin(chunkSize: => Int, within: => Duration)(implicit
    trace: Trace
  ): ZStream[R, E, Chunk[A]] =
    aggregateAsyncWithin(ZSink.collectAllN[A](chunkSize), Schedule.spaced(within))

  /**
   * Halts the evaluation of this stream when the provided IO completes. The
   * given IO will be forked as part of the returned stream, and its success
   * will be discarded. The completion is checked before each chunk is pulled.
   *
   * An element in the process of being pulled will not be interrupted when the
   * IO completes. See `interruptWhen` for this behavior.
   *
   * If the IO completes with a failure, the stream fails with that failure.
   */
  def haltWhen[R1 <: R, E1 >: E](io: ZIO[R1, E1, Any])(implicit trace: Trace): ZStream[R1, E1, A] = {
    def writer(fiber: Fiber[E1, Any]): ZChannel[R1, E1, Chunk[A], Any, E1, Chunk[A], Unit] =
      ZChannel.unwrap {
        fiber.poll.map {
          case None =>
            ZChannel.readWith[R1, E1, Chunk[A], Any, E1, Chunk[A], Unit](
              in => ZChannel.write(in) *> writer(fiber),
              err => ZChannel.fail(err),
              ZChannel.unitChannelFn
            )

          case Some(exit) =>
            exit.foldExit(ZChannel.refailCause, ZChannel.unitChannelFn)
        }
      }

    new ZStream(
      ZChannel.unwrapScopedWith { scope =>
        io.forkIn(scope).map { fiber =>
          self.channel >>> writer(fiber)
        }
      }
    )
  }

  /**
   * Specialized version of haltWhen which halts the evaluation of this stream
   * after the given duration.
   *
   * An element in the process of being pulled will not be interrupted when the
   * given duration completes. See `interruptAfter` for this behavior.
   */
  def haltAfter(duration: => Duration)(implicit trace: Trace): ZStream[R, E, A] =
    haltWhen(Clock.sleep(duration))

  /**
   * Halts the evaluation of this stream when the provided promise resolves. The
   * promise is checked before each chunk is pulled, and an element in the
   * process of being pulled is not interrupted.
   *
   * If the promise completes with a failure, the stream fails with that
   * failure; if it dies, the stream dies.
   */
  def haltWhen[E1 >: E](p: Promise[E1, _])(implicit trace: Trace): ZStream[R, E1, A] = {
    lazy val writer: ZChannel[R, E1, Chunk[A], Any, E1, Chunk[A], Unit] =
      ZChannel.unwrap {
        p.poll.map {
          case None =>
            ZChannel.readWith[R, E1, Chunk[A], Any, E1, Chunk[A], Unit](
              in => ZChannel.write(in) *> writer,
              err => ZChannel.fail(err),
              ZChannel.unitChannelFn
            )

          case Some(io) =>
            ZChannel.unwrap(io.fold(ZChannel.fail(_), ZChannel.unitChannelFn))
        }
      }

    new ZStream(self.channel >>> writer)
  }

  /**
   * Interleaves this stream and the specified stream deterministically by
   * alternating pulling values from this stream and the specified stream. When
   * one stream is exhausted all remaining values in the other stream will be
   * pulled.
   */
  def interleave[R1 <: R, E1 >: E, A1 >: A](that: => ZStream[R1, E1, A1])(implicit
    trace: Trace
  ): ZStream[R1, E1, A1] =
    self.interleaveWith(that)(ZStream(true, false).forever)

  /**
   * Combines this stream and the specified stream deterministically using the
   * stream of boolean values `b` to control which stream to pull from next.
   * `true` indicates to pull from this stream and `false` indicates to pull
   * from the specified stream. Only consumes as many elements as requested by
   * `b`, and ends when `b` ends or when both streams are exhausted. If either
   * this stream or the specified stream are exhausted further requests for
   * values from that stream will be ignored.
   *
   * {{{
   * val mixed: ZStream[Any, Nothing, Int] =
   *   ZStream(1, 2, 3).interleaveWith(ZStream(10, 20))(
   *     ZStream(true, false, true, false, false, true)
   *   )
   * // runCollect gives Chunk(1, 10, 2, 20, 3)
   * }}}
   */
  def interleaveWith[R1 <: R, E1 >: E, A1 >: A](
    that: => ZStream[R1, E1, A1]
  )(b: => ZStream[R1, E1, Boolean])(implicit trace: Trace): ZStream[R1, E1, A1] = {
    // `interruptible` because the consumer answers these waits, and may no longer do it once the stream has ended. Each
    // producer runs on its own fiber, so the end of the stream can interrupt them, also in an uninterruptible region.
    def producer(handoff: ZStream.Handoff[Take[E1, A1]]): ZChannel[R1, E1, A1, Any, Nothing, Nothing, Unit] =
      ZChannel.readWithCause[R1, E1, A1, Any, Nothing, Nothing, Unit](
        value => ZChannel.fromZIO(handoff.offer(Take.single(value)).interruptible) *> producer(handoff),
        cause => ZChannel.fromZIO(handoff.offer(Take.failCause(cause)).interruptible),
        _ => ZChannel.fromZIO(handoff.offer(Take.end).interruptible)
      )

    new ZStream(
      ZChannel.unwrapScopedWith { scope =>
        for {
          left  <- ZStream.Handoff.make[Take[E1, A1]]
          right <- ZStream.Handoff.make[Take[E1, A1]]
          // Runs once both producers have ended: another fiber may still wait for them.
          _ <- scope.addFinalizer(left.shutdown *> right.shutdown)
          _ <- (self.channel.concatMap(ZChannel.writeChunk(_)) >>> producer(left)).runIn(scope).forkIn(scope)
          _ <- (that.channel.concatMap(ZChannel.writeChunk(_)) >>> producer(right)).runIn(scope).forkIn(scope)
        } yield {
          def process(leftDone: Boolean, rightDone: Boolean): ZChannel[R1, E1, Boolean, Any, E1, Chunk[A1], Unit] =
            ZChannel.readWithCause[R1, E1, Boolean, Any, E1, Chunk[A1], Unit](
              bool =>
                (bool, leftDone, rightDone) match {
                  case (true, false, _) =>
                    ZChannel.fromZIO(left.take).flatMap { take =>
                      take.fold(
                        if (rightDone) ZChannel.unit else process(true, rightDone),
                        cause => ZChannel.refailCause(cause),
                        chunk => ZChannel.write(chunk) *> process(leftDone, rightDone)
                      )
                    }
                  case (false, _, false) =>
                    ZChannel.fromZIO(right.take).flatMap { take =>
                      take.fold(
                        if (leftDone) ZChannel.unit else process(leftDone, true),
                        cause => ZChannel.refailCause(cause),
                        chunk => ZChannel.write(chunk) *> process(leftDone, rightDone)
                      )
                    }
                  case _ =>
                    process(leftDone, rightDone)
                },
              cause => ZChannel.refailCause(cause),
              ZChannel.unitChannelFn
            )

          b.channel.concatMap(ZChannel.writeChunk(_)) >>> process(false, false)
        }
      }
    )
  }

  /**
   * Intersperses the stream with the provided element, similar to
   * <code>List.mkString</code>: `ZStream(1, 2, 3).intersperse(0)` emits `1, 0,
   * 2, 0, 3`.
   */
  def intersperse[A1 >: A](middle: => A1)(implicit trace: Trace): ZStream[R, E, A1] =
    self >>> ZPipeline.intersperse(middle)

  /**
   * Intersperses `middle` between the elements and also adds `start` before
   * them and `end` after them. An empty stream gives `start, end`.
   */
  def intersperse[A1 >: A](start: => A1, middle: => A1, end: => A1)(implicit
    trace: Trace
  ): ZStream[R, E, A1] =
    self >>> ZPipeline.intersperse(start, middle, end)

  /**
   * Interrupts the evaluation of this stream when the provided IO completes.
   * The given IO will be forked as part of this stream, and its success will be
   * discarded: the returned stream then ends. This combinator will also
   * interrupt any in-progress element being pulled from upstream.
   *
   * If the IO completes with a failure before the stream completes, the
   * returned stream fails with that failure.
   */
  def interruptWhen[R1 <: R, E1 >: E](io: ZIO[R1, E1, Any])(implicit trace: Trace): ZStream[R1, E1, A] =
    new ZStream(channel.interruptWhen(io))

  /**
   * Interrupts the evaluation of this stream when the provided promise
   * resolves; the returned stream then ends. This combinator will also
   * interrupt any in-progress element being pulled from upstream.
   *
   * If the promise completes with a failure, the stream fails with that
   * failure.
   */
  def interruptWhen[E1 >: E](p: Promise[E1, _])(implicit trace: Trace): ZStream[R, E1, A] =
    new ZStream(channel.interruptWhen(p.asInstanceOf[Promise[E1, Any]]))

  /**
   * Specialized version of interruptWhen which interrupts the evaluation of
   * this stream after the given duration.
   */
  def interruptAfter(duration: => Duration)(implicit trace: Trace): ZStream[R, E, A] =
    interruptWhen(Clock.sleep(duration))

  /**
   * Runs the stream and returns a combined string resulting from concatenating
   * the `toString` of each of the values from the stream.
   */
  def mkString(implicit trace: Trace): ZIO[R, E, String] =
    run(ZSink.mkString)

  /**
   * Runs the stream and returns a combined string resulting from concatenating
   * each of the values from the stream beginning with `before` interspersed
   * with `middle` and ending with `after`. An empty stream gives `before +
   * after`.
   */
  def mkString(before: => String, middle: => String, after: => String)(implicit
    trace: Trace
  ): ZIO[R, E, String] =
    intersperse(before, middle, after).mkString

  /**
   * Transforms the elements of this stream using the supplied function. The
   * result has the same chunks as this stream, with each element mapped:
   * `ZStream(1, 2, 3).map(_ * 2)` emits `2, 4, 6`.
   */
  def map[B](f: A => B)(implicit trace: Trace): ZStream[R, E, B] =
    new ZStream(channel.mapOut(_.map(f)))

  /**
   * Statefully maps over the elements of this stream to produce new elements.
   */
  def mapAccum[S, A1](s: => S)(f: (S, A) => (S, A1))(implicit trace: Trace): ZStream[R, E, A1] = {
    def accumulator(currS: S): ZChannel[Any, E, Chunk[A], Any, E, Chunk[A1], Unit] =
      ZChannel.readWithCause(
        (in: Chunk[A]) => {
          val (nextS, a1s) = in.mapAccum(currS)(f)
          ZChannel.write(a1s) *> accumulator(nextS)
        },
        (err: Cause[E]) => ZChannel.refailCause(err),
        ZChannel.unitChannelFn
      )

    // `>>>` evaluates its argument, and so `s`, once per run
    new ZStream(self.channel >>> accumulator(s))
  }

  /**
   * Statefully and effectfully maps over the elements of this stream to produce
   * new elements. When `f` fails, the outputs already computed for the current
   * chunk are emitted before the failure.
   */
  def mapAccumZIO[R1 <: R, E1 >: E, S, A1](
    s: => S
  )(f: (S, A) => ZIO[R1, E1, (S, A1)])(implicit trace: Trace): ZStream[R1, E1, A1] =
    self >>> ZPipeline.mapAccumZIO(s)(f)

  /**
   * Returns a stream whose failure and success channels have been mapped by the
   * specified pair of functions, `f` and `g`.
   */
  def mapBoth[E1, A1](f: E => E1, g: A => A1)(implicit ev: CanFail[E], trace: Trace): ZStream[R, E1, A1] =
    mapError(f).map(g)

  /**
   * Transforms the chunks emitted by this stream.
   */
  def mapChunks[A2](f: Chunk[A] => Chunk[A2])(implicit trace: Trace): ZStream[R, E, A2] =
    new ZStream(channel.mapOut(f))

  /**
   * Effectfully transforms the chunks emitted by this stream.
   */
  def mapChunksZIO[R1 <: R, E1 >: E, A2](f: Chunk[A] => ZIO[R1, E1, Chunk[A2]])(implicit
    trace: Trace
  ): ZStream[R1, E1, A2] =
    new ZStream(channel.mapOutZIO(f))

  /**
   * Maps each element to an iterable, and flattens the iterables into the
   * output of this stream.
   */
  def mapConcat[A2](f: A => Iterable[A2])(implicit trace: Trace): ZStream[R, E, A2] =
    mapConcatChunk(a => Chunk.fromIterable(f(a)))

  /**
   * Maps each element to a chunk, and flattens the chunks into the output of
   * this stream.
   */
  def mapConcatChunk[A2](f: A => Chunk[A2])(implicit trace: Trace): ZStream[R, E, A2] =
    mapChunks(_.flatMap(f))

  /**
   * Effectfully maps each element to a chunk, and flattens the chunks into the
   * output of this stream.
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def mapConcatChunkZIO[R1 <: R, E1 >: E, A2](f: A => ZIO[R1, E1, Chunk[A2]])(implicit
    trace: Trace
  ): ZStream[R1, E1, A2] = {

    def loop(chunkIterator: Chunk.ChunkIterator[A], index: Int): ZChannel[R1, E, Chunk[A], Any, E1, Chunk[A2], Any] =
      if (chunkIterator.hasNextAt(index))
        ZChannel.unwrap {
          val a = chunkIterator.nextAt(index)
          f(a).map { as =>
            ZChannel.write(as) *> loop(chunkIterator, index + 1)
          }
        }
      else
        ZChannel.readWithCause(
          elem => loop(elem.chunkIterator, 0),
          err => ZChannel.refailCause(err),
          done => ZChannel.succeed(done)
        )

    new ZStream(self.channel >>> loop(Chunk.ChunkIterator.empty, 0))
  }

  /**
   * Effectfully maps each element to an iterable, and flattens the iterables
   * into the output of this stream.
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def mapConcatZIO[R1 <: R, E1 >: E, A2](f: A => ZIO[R1, E1, Iterable[A2]])(implicit
    trace: Trace
  ): ZStream[R1, E1, A2] =
    mapConcatChunkZIO(a => f(a).map(Chunk.fromIterable(_)))

  /**
   * Transforms the errors emitted by this stream using `f`.
   */
  def mapError[E2](f: E => E2)(implicit trace: Trace): ZStream[R, E2, A] =
    new ZStream(self.channel.mapError(f))

  /**
   * Transforms the full causes of failures emitted by this stream.
   */
  def mapErrorCause[E2](f: Cause[E] => Cause[E2])(implicit trace: Trace): ZStream[R, E2, A] =
    new ZStream(self.channel.mapErrorCause(f))

  /**
   * Transforms the errors emitted by this stream using the effectful function
   * `f`.
   */
  def mapErrorZIO[R1 <: R, E2](f: E => URIO[R1, E2])(implicit trace: Trace): ZStream[R1, E2, A] =
    new ZStream(self.channel.mapErrorZIO(f))

  /**
   * Maps over elements of the stream with the specified effectful function.
   *
   * @note
   *   This combinator destroys the chunking structure.
   * @see
   *   [[mapZIOChunked]] for a version that preserves the chunking structure
   */
  def mapZIO[R1 <: R, E1 >: E, A1](f: A => ZIO[R1, E1, A1])(implicit trace: Trace): ZStream[R1, E1, A1] = {

    def loop(chunkIterator: Chunk.ChunkIterator[A], index: Int): ZChannel[R1, E, Chunk[A], Any, E1, Chunk[A1], Any] =
      if (chunkIterator.hasNextAt(index))
        ZChannel.unwrap {
          val a = chunkIterator.nextAt(index)
          f(a).map { a1 =>
            ZChannel.write(Chunk.single(a1)) *> loop(chunkIterator, index + 1)
          }
        }
      else
        ZChannel.readWithCause(
          elem => loop(elem.chunkIterator, 0),
          err => ZChannel.refailCause(err),
          done => ZChannel.succeed(done)
        )

    new ZStream(self.channel >>> loop(Chunk.ChunkIterator.empty, 0))
  }

  /**
   * Maps over elements of the stream with the specified effectful function,
   * keeping the chunking structure.
   *
   * Unlike `mapZIO` processing is done chunk by chunk. This means that
   * `mapZIOChunked` provides weaker guarantees than `mapZIO`. While
   * `stream.mapZIO(f).mapZIO(g)` is guaranteed to be equivalent to
   * `stream.mapZIO(x => f(x).flatMap(g))`, the same is not true for
   * `mapZIOChunked`. For example, `mapZIO` guarantees that the first element of
   * a stream will first be processed with `f` and then `g` before the second
   * element is processed with `f`. `mapZIOChunked` may process the first two
   * elements with `f` and only then move on to process the first element with
   * `g`.
   */
  def mapZIOChunked[R1 <: R, E1 >: E, A1](f: A => ZIO[R1, E1, A1])(implicit trace: Trace): ZStream[R1, E1, A1] =
    self >>> ZPipeline.mapZIOChunked(f)

  /**
   * Maps over elements of the stream with the specified effectful function,
   * executing up to `n` invocations of `f` concurrently. Transformed elements
   * will be emitted in the original order.
   *
   * While `n` invocations of `f` run, the next input element is already pulled,
   * and waits. To run an effect only for the elements that `f` can process
   * right away, call it in `f`, not before this operator.
   *
   * {{{
   * import zio._
   *
   * val lengths: ZStream[Any, Nothing, Int] =
   *   ZStream("zio", "streams", "scala")
   *     .mapZIOPar(2)(s => ZIO.succeed(s.length))
   * // runCollect gives Chunk(3, 7, 5)
   * }}}
   *
   * @note
   *   This combinator destroys the chunking structure.
   * @param n
   *   The maximum number of elements to map in parallel. Uses a default
   *   `bufferSize` of 16, so the internal buffer holds up to `n + 16` in-flight
   *   elements (unbounded when `n + 16 > 65536`), meaning a very large `n` with
   *   a slow consumer will read ahead through the stream.
   */
  def mapZIOPar[R1 <: R, E1 >: E, A2](n: => Int)(f: A => ZIO[R1, E1, A2])(implicit
    trace: Trace
  ): ZStream[R1, E1, A2] =
    mapZIOPar[R1, E1, A2](n, 16)(f)

  /**
   * Maps over elements of the stream with the specified effectful function,
   * executing up to `n` invocations of `f` concurrently. Transformed elements
   * will be emitted in the original order.
   *
   * While `n` invocations of `f` run, the next input element is already pulled,
   * and waits. To run an effect only for the elements that `f` can process
   * right away, call it in `f`, not before this operator.
   *
   * @param n
   *   The maximum number of elements to map in parallel. The internal buffer
   *   holds up to `n + bufferSize` in-flight elements (unbounded when `n +
   *   bufferSize > 65536`), so a very large `n` with a slow consumer will read
   *   ahead through the stream.
   * @param bufferSize
   *   Number of completed elements that can be buffered downstream in addition
   *   to the `n` elements being mapped concurrently (queue capacity `n +
   *   bufferSize`, or unbounded when `n + bufferSize > 65536`). Values less
   *   than 1 are treated as 1.
   * @note
   *   This combinator destroys the chunking structure.
   */
  def mapZIOPar[R1 <: R, E1 >: E, A2](n: => Int, bufferSize: Int = 16)(f: A => ZIO[R1, E1, A2])(implicit
    trace: Trace
  ): ZStream[R1, E1, A2] =
    self >>> ZPipeline.mapZIOPar(n, bufferSize)(f)

  /**
   * Maps over elements of the stream with the specified effectful function,
   * partitioned by `keyBy` executing invocations of `f` concurrently. The
   * number of concurrent invocations of `f` is determined by the number of
   * different outputs of type `K`. Up to `buffer` chunks may be buffered per
   * partition. Transformed elements may be reordered but the order within a
   * partition is maintained.
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def mapZIOParByKey[R1 <: R, E1 >: E, A2, K](
    keyBy: A => K,
    buffer: => Int = 16
  )(f: A => ZIO[R1, E1, A2])(implicit trace: Trace): ZStream[R1, E1, A2] =
    groupByKey(keyBy, buffer).apply { case (_, s) => s.mapZIO(f) }

  /**
   * Maps over elements of the stream with the specified effectful function,
   * executing up to `n` invocations of `f` concurrently. The element order is
   * not enforced by this combinator, and elements may be reordered.
   *
   * While `n` invocations of `f` run, the next input element is already pulled,
   * and waits. To run an effect only for the elements that `f` can process
   * right away, call it in `f`, not before this operator.
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def mapZIOParUnordered[R1 <: R, E1 >: E, A2](n: => Int)(f: A => ZIO[R1, E1, A2])(implicit
    trace: Trace
  ): ZStream[R1, E1, A2] =
    mapZIOParUnordered[R1, E1, A2](n, 16)(f)

  /**
   * Maps over elements of the stream with the specified effectful function,
   * executing up to `n` invocations of `f` concurrently. The element order is
   * not enforced by this combinator, and elements may be reordered.
   *
   * While `n` invocations of `f` run, the next input element is already pulled,
   * and waits. To run an effect only for the elements that `f` can process
   * right away, call it in `f`, not before this operator.
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def mapZIOParUnordered[R1 <: R, E1 >: E, A2](n: => Int, bufferSize: => Int = 16)(f: A => ZIO[R1, E1, A2])(implicit
    trace: Trace
  ): ZStream[R1, E1, A2] =
    self >>> ZPipeline.mapZIOParUnordered(n, bufferSize)(f)

  /**
   * Merges this stream and the specified stream together. Both streams run
   * concurrently, and the result emits each chunk as soon as either side
   * produces it, so the order between the two sides depends on timing.
   *
   * With the default `HaltStrategy.Both`, the result ends when both streams
   * have ended. `HaltStrategy.Left`, `HaltStrategy.Right` and
   * `HaltStrategy.Either` end it when the left stream, the right stream or
   * either stream ends. If either stream fails, the result fails with that
   * error and the other stream is interrupted.
   */
  def merge[R1 <: R, E1 >: E, A1 >: A](
    that: => ZStream[R1, E1, A1],
    strategy: => HaltStrategy = HaltStrategy.Both
  )(implicit trace: Trace): ZStream[R1, E1, A1] = {
    import HaltStrategy.{Either, Left, Right}

    def handler(terminate: Boolean)(exit: Exit[E1, Any]): ZChannel.MergeDecision[R1, E1, Any, E1, Any] =
      if (terminate || !exit.isSuccess) ZChannel.MergeDecision.done(exit)
      else ZChannel.MergeDecision.await(ZIO.identityFn)

    new ZStream(
      ZChannel.succeed(strategy).flatMap { strategy =>
        self.channel
          .mergeWith(that.channel)(
            handler(strategy == Either || strategy == Left),
            handler(strategy == Either || strategy == Right)
          )
      }
    )
  }

  /**
   * Merges this stream and the specified stream together. The result ends as
   * soon as either stream ends.
   */
  def mergeHaltEither[R1 <: R, E1 >: E, A1 >: A](that: => ZStream[R1, E1, A1])(implicit
    trace: Trace
  ): ZStream[R1, E1, A1] =
    self.merge[R1, E1, A1](that, HaltStrategy.Either)

  /**
   * Merges this stream and the specified stream together. The result ends as
   * soon as this stream ends, and the other stream is then interrupted.
   */
  def mergeHaltLeft[R1 <: R, E1 >: E, A1 >: A](that: => ZStream[R1, E1, A1])(implicit
    trace: Trace
  ): ZStream[R1, E1, A1] =
    self.merge[R1, E1, A1](that, HaltStrategy.Left)

  /**
   * Merges this stream and the specified stream together. The result ends as
   * soon as the specified stream ends, and this stream is then interrupted.
   */
  def mergeHaltRight[R1 <: R, E1 >: E, A1 >: A](that: => ZStream[R1, E1, A1])(implicit
    trace: Trace
  ): ZStream[R1, E1, A1] =
    self.merge[R1, E1, A1](that, HaltStrategy.Right)

  /**
   * Merges this stream and the specified stream together, emitting the elements
   * of this stream as `Left` and those of the specified stream as `Right`. The
   * result ends when both streams have ended.
   */
  def mergeEither[R1 <: R, E1 >: E, A2](that: => ZStream[R1, E1, A2])(implicit
    trace: Trace
  ): ZStream[R1, E1, Either[A, A2]] =
    self.mergeWith(that)(Left(_), Right(_))

  /**
   * Merges this stream and the specified stream together, discarding the values
   * from the right stream. The right stream still runs for its effects.
   */
  def mergeLeft[R1 <: R, E1 >: E, A2](
    that: => ZStream[R1, E1, A2],
    strategy: HaltStrategy = HaltStrategy.Both
  )(implicit
    trace: Trace
  ): ZStream[R1, E1, A] =
    self.merge(that.drain, strategy)

  /**
   * Merges this stream and the specified stream together, discarding the values
   * from the left stream. The left stream still runs for its effects.
   */
  def mergeRight[R1 <: R, E1 >: E, A2](
    that: => ZStream[R1, E1, A2],
    strategy: HaltStrategy = HaltStrategy.Both
  )(implicit
    trace: Trace
  ): ZStream[R1, E1, A2] =
    self.drain.merge(that, strategy)

  /**
   * Merges this stream that is sorted and the specified stream that is sorted
   * to produce a new stream that is sorted. When two elements compare as equal,
   * the element of this stream comes first.
   */
  def mergeSorted[R1 <: R, E1 >: E, A1 >: A](
    that: => ZStream[R1, E1, A1]
  )(implicit ord: Ordering[A1], trace: Trace): ZStream[R1, E1, A1] = {
    sealed trait State
    case object DrainLeft                            extends State
    case object DrainRight                           extends State
    case object PullBoth                             extends State
    final case class PullLeft(rightChunk: Chunk[A1]) extends State
    final case class PullRight(leftChunk: Chunk[A1]) extends State

    def pull(
      state: State,
      pullLeft: ZIO[R, Option[E], Chunk[A1]],
      pullRight: ZIO[R1, Option[E1], Chunk[A1]]
    ): ZIO[R1, Nothing, Exit[Option[E1], (Chunk[A1], State)]] =
      state match {
        case DrainLeft =>
          pullLeft.fold(
            e => Exit.fail(e),
            leftChunk => Exit.succeed(leftChunk -> DrainLeft)
          )
        case DrainRight =>
          pullRight.fold(
            e => Exit.fail(e),
            rightChunk => Exit.succeed(rightChunk -> DrainRight)
          )
        case PullBoth =>
          pullLeft.unsome
            .zipPar(pullRight.unsome)
            .foldZIO(
              e => ZIO.succeed(Exit.fail(Some(e))),
              {
                case (Some(leftChunk), Some(rightChunk)) =>
                  if (leftChunk.isEmpty && rightChunk.isEmpty) pull(PullBoth, pullLeft, pullRight)
                  else if (leftChunk.isEmpty) pull(PullLeft(rightChunk), pullLeft, pullRight)
                  else if (rightChunk.isEmpty) pull(PullRight(leftChunk), pullLeft, pullRight)
                  else ZIO.succeed(Exit.succeed(mergeSortedChunk(leftChunk, rightChunk)))
                case (Some(leftChunk), None) =>
                  if (leftChunk.isEmpty) pull(DrainLeft, pullLeft, pullRight)
                  else ZIO.succeed(Exit.succeed(leftChunk -> DrainLeft))
                case (None, Some(rightChunk)) =>
                  if (rightChunk.isEmpty) pull(DrainRight, pullLeft, pullRight)
                  else
                    ZIO.succeed(Exit.succeed(rightChunk -> DrainRight))
                case (None, None) => ZIO.succeed(Exit.fail(None))
              }
            )
        case PullLeft(rightChunk) =>
          pullLeft.foldZIO(
            {
              case Some(e) => ZIO.succeed(Exit.fail(Some(e)))
              case None =>
                ZIO.succeed(Exit.succeed(rightChunk -> DrainRight))
            },
            leftChunk =>
              if (leftChunk.isEmpty) pull(PullLeft(rightChunk), pullLeft, pullRight)
              else ZIO.succeed(Exit.succeed(mergeSortedChunk(leftChunk, rightChunk)))
          )
        case PullRight(leftChunk) =>
          pullRight.foldZIO(
            {
              case Some(e) => ZIO.succeed(Exit.fail(Some(e)))
              case None    => ZIO.succeed(Exit.succeed(leftChunk -> DrainLeft))
            },
            rightChunk =>
              if (rightChunk.isEmpty) pull(PullRight(leftChunk), pullLeft, pullRight)
              else ZIO.succeed(Exit.succeed(mergeSortedChunk(leftChunk, rightChunk)))
          )
      }

    def mergeSortedChunk(
      leftChunk: Chunk[A1],
      rightChunk: Chunk[A1]
    ): (Chunk[A1], State) = {
      val builder       = ChunkBuilder.make[A1]()
      var state         = null.asInstanceOf[State]
      val leftIterator  = leftChunk.iterator
      val rightIterator = rightChunk.iterator
      var left          = leftIterator.next()
      var right         = rightIterator.next()
      var loop          = true
      while (loop) {
        val compare = ord.compare(left, right)
        if (compare == 0) {
          builder += left
          builder += right
          if (leftIterator.hasNext && rightIterator.hasNext) {
            left = leftIterator.next()
            right = rightIterator.next()
          } else if (leftIterator.hasNext) {
            state = PullRight(Chunk.fromIterator(leftIterator))
            loop = false
          } else if (rightIterator.hasNext) {
            state = PullLeft(Chunk.fromIterator(rightIterator))
            loop = false
          } else {
            state = PullBoth
            loop = false
          }
        } else if (compare < 0) {
          builder += left
          if (leftIterator.hasNext) {
            left = leftIterator.next()
          } else {
            val rightBuilder = ChunkBuilder.make[A1]()
            rightBuilder += right
            rightBuilder ++= rightIterator
            state = PullLeft(rightBuilder.result())
            loop = false
          }
        } else {
          builder += right
          if (rightIterator.hasNext) {
            right = rightIterator.next()
          } else {
            val leftBuilder = ChunkBuilder.make[A1]()
            leftBuilder += left
            leftBuilder ++= leftIterator
            state = PullRight(leftBuilder.result())
            loop = false
          }
        }
      }
      (builder.result(), state)
    }

    self.combineChunks[R1, E1, State, A1, A1](that)(PullBoth)(pull)
  }

  /**
   * Merges this stream and the specified stream together to a common element
   * type with the specified mapping functions. Both streams run concurrently,
   * so the order between the two sides depends on timing.
   *
   * With the default `HaltStrategy.Both`, the result ends when both streams
   * have ended; `strategy` can end it when the left, the right or either stream
   * ends. If either stream fails, the result fails with that error.
   *
   * {{{
   * val numbers: ZStream[Any, Nothing, Int]  = ZStream(1, 2)
   * val words: ZStream[Any, Nothing, String] = ZStream("three")
   *
   * val merged: ZStream[Any, Nothing, String] =
   *   numbers.mergeWith(words)(_.toString, identity)
   * // emits "1", "2" and "three", in an order that depends on timing
   * }}}
   */
  def mergeWith[R1 <: R, E1 >: E, A2, A3](
    that: => ZStream[R1, E1, A2],
    strategy: => HaltStrategy = HaltStrategy.Both
  )(l: A => A3, r: A2 => A3)(implicit trace: Trace): ZStream[R1, E1, A3] =
    self
      .map(l)
      .merge(that.map(r), strategy)

  /**
   * Runs the specified effect with the cause when this stream fails, dies or is
   * interrupted. The effect runs once, can't be interrupted, and completes
   * before the operators after this one see the failure. If it dies, its defect
   * is added to the cause of the stream.
   *
   * As with `ZIO#onError`, the effect does not run when this stream succeeds,
   * nor for a failure of an operator applied to the result. It does not run
   * either when such an operator ends the stream early, as `take` and
   * `interruptWhen` do.
   *
   * Some operators, such as `buffer` and `zip`, run this stream on another
   * fiber, and interrupt that fiber when the result ends or fails before this
   * stream does. The effect then runs.
   */
  def onError[R1 <: R](cleanup: Cause[E] => URIO[R1, Any])(implicit trace: Trace): ZStream[R1, E, A] =
    ZStream.unwrap {
      ZIO.environmentWith[R1] { environment =>
        // `true` once this stream has succeeded, or its cleanup has started
        var hasEnded = false

        def cleanUp(cause: Cause[E]): UIO[Any] =
          ZIO.suspendSucceed {
            hasEnded = true
            cleanup(cause)
          }.provideEnvironment(environment)

        new ZStream(
          channel
            .foldCauseChannel(
              cause => ZChannel.fromZIO(Exit.failCause(cause).onError(cleanUp)),
              done => {
                hasEnded = true
                ZChannel.succeedNow(done)
              }
            )
            .ensuringWith {
              // The finalizer also receives the failures of the operators applied to the result: their errors are not
              // of type `E`, and they may contain an interruption. Only an interrupted fiber means that this stream was
              // interrupted. The finalizer can also run after this stream has succeeded, when a sink is still working.
              case Exit.Failure(cause) if cause.isInterrupted =>
                ZIO.descriptorWith { fiber =>
                  if (fiber.interrupters.nonEmpty && !hasEnded) cleanUp(cause.stripFailures) else Exit.unit
                }
              case _ => Exit.unit
            }
        )
      }
    }

  /**
   * Locks the execution of this stream to the specified executor. Operators
   * applied to the result, such as `map` or `mapZIO`, also run on `executor`.
   * When this stream ends, a stream appended after it with `++` shifts back to
   * the executor that was locked before, if one was. If no executor was locked
   * before, the appended streams are no longer locked to any executor: they
   * stay on the thread of `executor` only until their next yield or
   * asynchronous step, and then run on the default executor.
   */
  def onExecutor(executor: => Executor)(implicit trace: Trace): ZStream[R, E, A] =
    ZStream.scoped(ZIO.onExecutorScoped(executor)) *> self

  /**
   * Translates any failure into a stream termination, making the stream
   * infallible and all failures unchecked.
   */
  def orDie(implicit ev1: E IsSubtypeOfError Throwable, ev2: CanFail[E], trace: Trace): ZStream[R, Nothing, A] =
    self.orDieWith(ev1)

  /**
   * Keeps none of the errors, and terminates the stream with them, using the
   * specified function to convert the `E` into a `Throwable`.
   */
  def orDieWith(f: E => Throwable)(implicit ev: CanFail[E], trace: Trace): ZStream[R, Nothing, A] =
    new ZStream(self.channel.orDieWith(f))

  /**
   * Switches to the provided stream in case this one fails with a typed error.
   * The elements emitted before the failure stay in the result. Defects are not
   * caught.
   *
   * See also [[ZStream#catchAll]].
   */
  def orElse[R1 <: R, E1, A1 >: A](
    that: => ZStream[R1, E1, A1]
  )(implicit ev: CanFail[E], trace: Trace): ZStream[R1, E1, A1] =
    new ZStream(self.channel.orElse(that.channel))

  /**
   * Switches to the provided stream in case this one fails with a typed error,
   * emitting the elements of this stream as `Left` and those of the provided
   * stream as `Right`.
   *
   * See also [[ZStream#catchAll]].
   */
  def orElseEither[R1 <: R, E2, A2](
    that: => ZStream[R1, E2, A2]
  )(implicit ev: CanFail[E], trace: Trace): ZStream[R1, E2, Either[A, A2]] =
    self.map(Left(_)) orElse that.map(Right(_))

  /**
   * Fails with given error in case this one fails with a typed error.
   *
   * See also [[ZStream#catchAll]].
   */
  def orElseFail[E1](e1: => E1)(implicit ev: CanFail[E], trace: Trace): ZStream[R, E1, A] =
    orElse(ZStream.fail(e1))

  /**
   * Produces the specified element if this stream ends without emitting an
   * element. A stream that emits only empty chunks counts as empty.
   */
  def orElseIfEmpty[A1 >: A](a: A1)(implicit trace: Trace): ZStream[R, E, A1] =
    orElseIfEmpty(Chunk.single(a))

  /**
   * Produces the specified chunk if this stream ends without emitting an
   * element. A stream that emits only empty chunks counts as empty.
   */
  def orElseIfEmpty[A1 >: A](chunk: Chunk[A1])(implicit trace: Trace): ZStream[R, E, A1] =
    orElseIfEmpty(new ZStream(ZChannel.write(chunk)))

  /**
   * Switches to the provided stream if this stream ends without emitting an
   * element. A stream that emits only empty chunks counts as empty. A failure
   * of this stream is passed on unchanged.
   */
  def orElseIfEmpty[R1 <: R, E1 >: E, A1 >: A](
    stream: ZStream[R1, E1, A1]
  )(implicit trace: Trace): ZStream[R1, E1, A1] = {
    lazy val writer: ZChannel[R1, E, Chunk[A], Any, E1, Chunk[A1], Any] =
      ZChannel.readWithCause(
        (in: Chunk[A]) => if (in.isEmpty) writer else ZChannel.write(in) *> ZChannel.identity[E, Chunk[A], Any],
        (e: Cause[E]) => ZChannel.refailCause(e),
        (_: Any) => stream.channel
      )

    new ZStream(self.channel >>> writer)
  }

  /**
   * Switches to the provided stream in case this one fails with the `None`
   * value.
   *
   * See also [[ZStream#catchAll]].
   */
  def orElseOptional[R1 <: R, E1, A1 >: A](
    that: => ZStream[R1, Option[E1], A1]
  )(implicit ev: E <:< Option[E1], trace: Trace): ZStream[R1, Option[E1], A1] =
    catchAll(ev(_).fold(that)(e => ZStream.fail(Some(e))))

  /**
   * Emits the specified value and ends if this stream fails with a typed error.
   * The elements emitted before the failure stay in the result.
   */
  def orElseSucceed[A1 >: A](A1: => A1)(implicit ev: CanFail[E], trace: Trace): ZStream[R, Nothing, A1] =
    orElse(ZStream.succeed(A1))

  /**
   * Partitions a stream using a predicate. The first stream contains the
   * elements for which `p` returns `true`, and the second one those for which
   * it returns `false`. The faster stream may advance by up to `buffer`
   * elements further than the slower one, so if one of the two streams is never
   * consumed, the other one stops making progress once `buffer` elements are
   * waiting for the unconsumed one.
   */
  def partition(p: A => Boolean, buffer: => Int = 16)(implicit
    trace: Trace
  ): ZIO[R with Scope, Nothing, (ZStream[Any, E, A], ZStream[Any, E, A])] =
    self.partitionEither(a => if (p(a)) ZIO.succeed(Left(a)) else ZIO.succeed(Right(a)), buffer)

  /**
   * Splits a stream with an effectful function: the `Left` results go to the
   * first stream and the `Right` results to the second one. The faster stream
   * may advance by up to `buffer` elements further than the slower one.
   */
  def partitionEither[R1 <: R, E1 >: E, A2, A3](
    p: A => ZIO[R1, E1, Either[A2, A3]],
    buffer: => Int = 16
  )(implicit trace: Trace): ZIO[R1 with Scope, Nothing, (ZStream[Any, E1, A2], ZStream[Any, E1, A3])] =
    self
      .mapZIO(p)
      .distributedWith(
        2,
        buffer,
        {
          case Left(_)  => ZIO.succeed(_ == 0)
          case Right(_) => ZIO.succeed(_ == 1)
        }
      )
      .flatMap {
        case q1 :: q2 :: Nil =>
          ZIO.succeed {
            (
              ZStream.fromQueueWithShutdown(q1).flattenExitOption.collectLeft,
              ZStream.fromQueueWithShutdown(q2).flattenExitOption.collectRight
            )
          }
        case otherwise => ZIO.dieMessage(s"partitionEither: expected two streams but got $otherwise")
      }

  /**
   * Peels off enough material from the stream to construct a `Z` using the
   * provided [[ZSink]] and then returns both the `Z` and the rest of the
   * [[ZStream]] in a scope. The rest of the stream starts with the sink's
   * leftovers. Like all scoped values, the provided stream is valid only within
   * the scope.
   */
  def peel[R1 <: R, E1 >: E, A1 >: A, Z](
    sink: => ZSink[R1, E1, A1, A1, Z]
  )(implicit trace: Trace): ZIO[R1 with Scope, E1, (Z, ZStream[Any, E, A1])] = {
    sealed trait Signal
    object Signal {
      case class Emit(els: Chunk[A1])  extends Signal
      case class Halt(cause: Cause[E]) extends Signal
      case object End                  extends Signal
    }

    (for {
      p       <- Promise.make[E1, Z]
      handoff <- ZStream.Handoff.make[Signal]
    } yield {
      // Only the sink is shielded from upstream failures, so that `loop` can
      // observe them and forward them to the remainder of the stream as is.
      val consumer: ZChannel[R1, E, Chunk[A1], Any, E1, Chunk[Nothing], Unit] = sink.collectLeftover.channel
        .failOnInputError[E1]
        .foldCauseChannel(
          c => ZChannel.fromZIO(p.failCause(c)) *> ZChannel.refailCause(c),
          { case (z1, leftovers) =>
            lazy val loop: ZChannel[Any, E, Chunk[A1], Any, E, Nothing, Unit] = ZChannel.readWithCause(
              (in: Chunk[A1]) => ZChannel.fromZIO(handoff.offer(Signal.Emit(in))) *> loop,
              (e: Cause[E]) => ZChannel.fromZIO(handoff.offer(Signal.Halt(e))) *> ZChannel.refailCause(e),
              (_: Any) => ZChannel.fromZIO(handoff.offer(Signal.End))
            )
            ZChannel.fromZIO(p.succeed(z1) *> handoff.offer(Signal.Emit(leftovers))) *> loop
          }
        )

      lazy val producer: ZChannel[Any, Any, Any, Any, E, Chunk[A1], Unit] = ZChannel.unwrap(
        handoff.take.map {
          case Signal.Emit(els)   => ZChannel.write(els) *> producer
          case Signal.Halt(cause) => ZChannel.refailCause(cause)
          case Signal.End         => ZChannel.unit
        }
      )

      for {
        _ <- (self.channel >>> consumer).runDrain.forkScoped
        z <- p.await
      } yield (z, new ZStream(producer))
    }).flatten
  }

  /**
   * Pipes the values of this stream through the provided sink and emits the
   * sink's leftovers. The sink's result is discarded, and the stream ends when
   * the sink ends, even if this stream has more elements.
   *
   * @see
   *   [[transduce]]
   */
  def pipeThrough[R1 <: R, E1 >: E, L, Z](sink: => ZSink[R1, E1, A, L, Z])(implicit
    trace: Trace
  ): ZStream[R1, E1, L] =
    new ZStream(self.channel pipeToOrFail sink.channel)

  /**
   * Pipes all the values from this stream through the provided channel and
   * emits the channel's output.
   */
  def pipeThroughChannel[R1 <: R, E2, A2](channel: => ZChannel[R1, E, Chunk[A], Any, E2, Chunk[A2], Any])(implicit
    trace: Trace
  ): ZStream[R1, E2, A2] =
    new ZStream(self.channel >>> channel)

  /**
   * Pipes all values from this stream through the provided channel, passing
   * through any error emitted by this stream unchanged.
   */
  def pipeThroughChannelOrFail[R1 <: R, E1 >: E, A2](channel: ZChannel[R1, Nothing, Chunk[A], Any, E1, Chunk[A2], Any])(
    implicit trace: Trace
  ): ZStream[R1, E1, A2] =
    new ZStream(self.channel pipeToOrFail channel)

  /**
   * Provides the stream with its required environment, which eliminates its
   * dependency on `R`.
   */
  def provideEnvironment(
    r: => ZEnvironment[R]
  )(implicit trace: Trace): ZStream[Any, E, A] =
    new ZStream(channel.provideEnvironment(r))

  /**
   * Provides a layer to the stream, which eliminates its dependency on `R`. The
   * layer is built when the stream starts, and its resources are released when
   * the stream ends. If the layer fails to build, the stream fails with the
   * layer's error.
   */
  def provideLayer[E1 >: E, R0](
    layer: => ZLayer[R0, E1, R]
  )(implicit trace: Trace): ZStream[R0, E1, A] =
    new ZStream(
      ZChannel.unwrapScopedWith { scope =>
        layer.build(scope).map(r => self.channel.provideEnvironment(r))
      }
    )

  /**
   * Transforms the environment being provided to the stream with the specified
   * function.
   */
  def provideSomeEnvironment[R0](
    env: ZEnvironment[R0] => ZEnvironment[R]
  )(implicit trace: Trace): ZStream[R0, E, A] =
    ZStream.environmentWithStream[R0] { r0 =>
      self.provideEnvironment(env(r0))
    }

  /**
   * Splits the environment into two parts, providing one part using the
   * specified layer and leaving the remainder `R0`.
   *
   * {{{
   * import zio._
   *
   * trait Greeter { def greet(name: String): String }
   * trait Names   { def all: List[String] }
   *
   * val greeterLayer: ZLayer[Any, Nothing, Greeter] =
   *   ZLayer.succeed(new Greeter { def greet(n: String) = "Hello, " + n })
   *
   * val greetings: ZStream[Greeter with Names, Nothing, String] =
   *   for {
   *     names   <- ZStream.service[Names]
   *     greeter <- ZStream.service[Greeter]
   *     name    <- ZStream.fromIterable(names.all)
   *   } yield greeter.greet(name)
   *
   * val needsNames: ZStream[Names, Nothing, String] =
   *   greetings.provideSomeLayer[Names](greeterLayer)
   * }}}
   */
  def provideSomeLayer[R0]: ZStream.ProvideSomeLayer[R0, R, E, A] =
    new ZStream.ProvideSomeLayer[R0, R, E, A](self)

  /**
   * Re-chunks the elements of the stream into chunks of `n` elements each. The
   * last chunk might contain less than `n` elements. A value of `n` below 1 is
   * treated as 1.
   */
  def rechunk(n: => Int)(implicit trace: Trace): ZStream[R, E, A] =
    self >>> ZPipeline.rechunk(n)

  /**
   * Keeps the errors that `pf` is defined for, mapped by `pf`, and turns the
   * other errors into defects that end the stream.
   */
  def refineOrDie[E1](
    pf: PartialFunction[E, E1]
  )(implicit ev1: E <:< Throwable, ev2: CanFail[E], trace: Trace): ZStream[R, E1, A] =
    refineOrDieWith(pf)(identity(_))

  /**
   * Keeps the errors that `pf` is defined for, mapped by `pf`, and turns the
   * other errors into defects that end the stream, using `f` to convert each of
   * them into a `Throwable`.
   */
  def refineOrDieWith[E1](
    pf: PartialFunction[E, E1]
  )(f: E => Throwable)(implicit ev: CanFail[E], trace: Trace): ZStream[R, E1, A] =
    mapErrorCause(_.flatMap(pf.andThen(Cause.fail(_)).applyOrElse(_, (e: E) => Cause.die(f(e)))))

  /**
   * Repeats the entire stream using the specified schedule. The stream runs
   * once, and then runs again each time the schedule continues, so
   * `Schedule.recurs(2)` runs it three times in total.
   */
  def repeat[R1 <: R, B](schedule: => Schedule[R1, Any, B])(implicit
    trace: Trace
  ): ZStream[R1, E, A] =
    repeatEither(schedule) collect { case Right(a) => a }

  /**
   * Repeats the entire stream using the specified schedule. The stream runs
   * once, and then runs again each time the schedule continues. The elements
   * are emitted as `Right`, and the schedule's output is emitted as `Left`
   * after each repetition; nothing is emitted after the first run or when the
   * schedule ends.
   */
  def repeatEither[R1 <: R, B](schedule: => Schedule[R1, Any, B])(implicit
    trace: Trace
  ): ZStream[R1, E, Either[B, A]] =
    repeatWith(schedule)(Right(_), Left(_))

  /**
   * Repeats each element of the stream using the provided schedule. Repetitions
   * are done in addition to the first emission, so `Schedule.recurs(1)` emits
   * each element twice. The schedule is reset before the next element.
   */
  def repeatElements[R1 <: R](schedule: => Schedule[R1, A, Any])(implicit
    trace: Trace
  ): ZStream[R1, E, A] =
    repeatElementsEither(schedule).collect { case Right(a) => a }

  /**
   * Repeats each element of the stream using the provided schedule, emitting
   * the elements as `Right`. When the schedule is finished for an element, its
   * output is emitted as `Left` and the schedule is reset for the next element.
   * Repetitions are done in addition to the first emission, so
   * `Schedule.recurs(1)` emits each element twice.
   */
  def repeatElementsEither[R1 <: R, E1 >: E, B](
    schedule: => Schedule[R1, A, B]
  )(implicit trace: Trace): ZStream[R1, E1, Either[B, A]] =
    repeatElementsWith(schedule)(Right.apply, Left.apply)

  /**
   * Repeats each element of the stream using the provided schedule. When the
   * schedule is finished for an element, its output is emitted and the schedule
   * is reset for the next element. Repetitions are done in addition to the
   * first emission, so `Schedule.recurs(1)` emits each element twice.
   *
   * This function accepts two conversion functions, which allow the output of
   * this stream and the output of the provided schedule to be unified into a
   * single type. For example, `Either` or similar data type.
   */
  def repeatElementsWith[R1 <: R, E1 >: E, B, C](
    schedule: => Schedule[R1, A, B]
  )(f: A => C, g: B => C)(implicit trace: Trace): ZStream[R1, E1, C] = new ZStream(
    self.channel >>> {
      val driver = schedule.unsafe.driver(trace, Unsafe)
      def feed(in: Chunk[A]): ZChannel[R1, E1, Chunk[A], Any, E1, Chunk[C], Unit] =
        if (in.isEmpty) loop
        else {
          val a = in(0)
          ZChannel.write(Chunk.single(f(a))) *> step(in.drop(1), a)
        }

      def step(in: Chunk[A], a: A): ZChannel[R1, E1, Chunk[A], Any, E1, Chunk[C], Unit] = {
        val advance = driver.next(a).as(ZChannel.write(Chunk.single(f(a))) *> step(in, a))
        val reset: ZIO[R1, Nothing, ZChannel[R1, E1, Chunk[A], Any, E1, Chunk[C], Unit]] =
          for {
            b <- driver.last.orDie
            _ <- driver.reset
          } yield ZChannel.write(Chunk.single(g(b))) *> feed(in)

        ZChannel.unwrap(advance orElse reset)
      }

      lazy val loop: ZChannel[R1, E1, Chunk[A], Any, E1, Chunk[C], Unit] =
        ZChannel.readWithCause(
          feed,
          ZChannel.refailCause,
          ZChannel.unitChannelFn
        )

      loop
    }
  )

  /**
   * Repeats the entire stream using the specified schedule. The stream runs
   * once, and then runs again each time the schedule continues. The elements
   * are mapped with `f`, and the schedule's output is mapped with `g` and
   * emitted after each repetition; nothing is emitted after the first run or
   * when the schedule ends.
   */
  def repeatWith[R1 <: R, B, C](
    schedule: => Schedule[R1, Any, B]
  )(f: A => C, g: B => C)(implicit trace: Trace): ZStream[R1, E, C] =
    ZStream.suspend {
      val driver         = schedule.unsafe.driver(trace, Unsafe)
      val scheduleOutput = driver.last.orDie.map(g)
      val process        = self.map(f).channel
      lazy val loop: ZChannel[R1, Any, Any, Any, E, Chunk[C], Unit] =
        ZChannel.unwrap(
          driver
            .next(())
            .fold(
              ZChannel.unitChannelFn,
              _ => process *> ZChannel.unwrap(scheduleOutput.map(o => ZChannel.write(Chunk.single(o)))) *> loop
            )
        )

      new ZStream(process *> loop)
    }

  /**
   * When the stream fails with a typed error, retries it according to the given
   * schedule. Defects are not retried. When the schedule ends, the stream fails
   * with the last error.
   *
   * This retries the entire stream, so it re-executes all of the stream's
   * acquire operations, and the elements emitted by a failed attempt stay in
   * the result.
   *
   * The schedule is reset each time an element passes through the stream again,
   * so a stream that emits an element before each failure is retried without
   * limit.
   *
   * @param schedule
   *   Schedule receiving as input the errors of the stream
   * @return
   *   Stream outputting elements of all attempts of the stream
   */
  def retry[R1 <: R](
    schedule: => Schedule[R1, E, _]
  )(implicit trace: Trace): ZStream[R1, E, A] =
    ZStream.suspend {
      val driver = schedule.unsafe.driver(trace, Unsafe)
      lazy val loop: ZStream[R1, E, A] =
        self.catchAll { e =>
          ZStream.unwrap(
            driver
              .next(e)
              .foldZIO(
                _ => Exit.failCause(Cause.fail(e)),
                _ => ZIO.succeed(loop.tap(_ => driver.reset))
              )
          )
        }
      loop
    }

  /**
   * Emits the values inside the `Right` elements and fails with the error
   * `None` at the first `Left` element. Errors of this stream are wrapped in
   * `Some`.
   */
  def right[A1, A2](implicit ev: A <:< Either[A1, A2], trace: Trace): ZStream[R, Option[E], A2] =
    self.mapError(Some(_)).rightOrFail(None)

  /**
   * Emits the values inside the `Right` elements and fails with the given error
   * `e` at the first `Left` element.
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def rightOrFail[A1, A2, E1 >: E](
    e: => E1
  )(implicit ev: A <:< Either[A1, A2], trace: Trace): ZStream[R, E1, A2] =
    self.mapZIO(ev(_).fold(_ => ZIO.fail(e), ZIO.succeed(_)))

  /**
   * Runs the sink on the stream to produce either the sink's result or an
   * error. When the sink finishes before the stream ends, the stream stops and
   * its finalizers run; the sink's leftovers are discarded.
   *
   * {{{
   * import zio._
   *
   * val total: ZIO[Any, Nothing, Int] =
   *   ZStream(1, 2, 3).run(ZSink.sum[Int])
   * // 6
   *
   * val firstTwo: ZIO[Any, Nothing, Chunk[Int]] =
   *   ZStream.iterate(1)(_ + 1).run(ZSink.take[Int](2))
   * // Chunk(1, 2)
   * }}}
   */
  def run[R1 <: R, E1 >: E, Z](sink: => ZSink[R1, E1, A, Any, Z])(implicit trace: Trace): ZIO[R1, E1, Z] =
    (channel pipeToOrFail sink.channel).runDrain

  /**
   * Runs the sink on the stream like [[ZStream#run]], but keeps the stream's
   * resources open until the enclosing `Scope` closes, instead of releasing
   * them when the sink finishes.
   *
   * {{{
   * import zio._
   *
   * val sum: ZIO[Scope, Nothing, Int] =
   *   ZStream
   *     .acquireReleaseWith(ZIO.succeed(10))(_ => ZIO.debug("released"))
   *     .flatMap(n => ZStream(n, n + 1))
   *     .runScoped(ZSink.sum[Int])
   *
   * val program: ZIO[Any, Nothing, Int] = ZIO.scoped(sum)
   * // 21; "released" is printed when `ZIO.scoped` closes the scope
   * }}}
   */
  def runScoped[R1 <: R, E1 >: E, B](sink: => ZSink[R1, E1, A, Any, B])(implicit
    trace: Trace
  ): ZIO[R1 with Scope, E1, B] =
    (channel pipeToOrFail sink.channel).drain.runScoped

  /**
   * Runs the stream and collects all of its elements to a chunk. The effect
   * completes only when the stream ends, so do not use it on an infinite
   * stream.
   *
   * {{{
   * import zio._
   *
   * val tens: ZIO[Any, Nothing, Chunk[Int]] =
   *   ZStream(1, 2, 3).map(_ * 10).runCollect
   * // Chunk(10, 20, 30)
   * }}}
   */
  def runCollect(implicit trace: Trace): ZIO[R, E, Chunk[A]] =
    run(ZSink.collectAll)

  /**
   * Runs the stream and returns the number of elements it emitted.
   *
   * Equivalent to `run(ZSink.count)`.
   */
  def runCount(implicit trace: Trace): ZIO[R, E, Long] =
    run(ZSink.count)

  /**
   * Runs the stream only for its effects. The emitted elements are discarded,
   * and the effect completes with `()` when the stream ends, or fails with the
   * stream's error.
   */
  def runDrain(implicit trace: Trace): ZIO[R, E, Unit] =
    run(ZSink.drain)

  /**
   * Executes a pure fold over the stream of values: reduces all elements in the
   * stream to a value of type `S`, starting from `s`.
   *
   * {{{
   * import zio._
   *
   * val sum: ZIO[Any, Nothing, Int] = ZStream(1, 2, 3).runFold(0)(_ + _)
   * // 6
   * }}}
   */
  def runFold[S](s: => S)(f: (S, A) => S)(implicit trace: Trace): ZIO[R, E, S] =
    run(ZSink.foldLeft[A, S](s)(f))

  /**
   * Executes a pure fold over the stream of values. The stream's resources stay
   * open until the enclosing `Scope` closes, instead of being released when the
   * fold ends.
   */
  def runFoldScoped[S](s: => S)(f: (S, A) => S)(implicit trace: Trace): ZIO[R with Scope, E, S] =
    runScoped(ZSink.foldLeft[A, S](s)(f))

  /**
   * Executes an effectful fold over the stream of values. The stream's
   * resources stay open until the enclosing `Scope` closes, instead of being
   * released when the fold ends.
   */
  def runFoldScopedZIO[R1 <: R, E1 >: E, S](s: => S)(f: (S, A) => ZIO[R1, E1, S])(implicit
    trace: Trace
  ): ZIO[R1 with Scope, E1, S] =
    runScoped(ZSink.foldLeftZIO[R1, E1, A, S](s)(f))

  /**
   * Reduces the elements in the stream to a value of type `S`. Before each
   * element the state is checked with `cont`, and the fold stops as soon as
   * `cont` returns `false`, so it also ends on an infinite stream.
   *
   * {{{
   * import zio._
   *
   * val sum: ZIO[Any, Nothing, Int] =
   *   ZStream(1).forever.runFoldWhile(0)(_ <= 4)(_ + _)
   * // 5
   * }}}
   */
  def runFoldWhile[S](s: => S)(cont: S => Boolean)(f: (S, A) => S)(implicit trace: Trace): ZIO[R, E, S] =
    run(ZSink.fold(s)(cont)(f))

  /**
   * Executes an effectful fold over the stream of values. Before each element
   * the state is checked with `cont`, and the fold stops as soon as `cont`
   * returns `false`. The stream's resources stay open until the enclosing
   * `Scope` closes, instead of being released when the fold ends.
   *
   * {{{
   * import zio._
   *
   * val sum: ZIO[Scope, Nothing, Int] =
   *   ZStream(1).forever.runFoldWhileScopedZIO(0)(_ <= 4) { (s, a) =>
   *     ZIO.succeed(s + a)
   *   }
   * // 5
   * }}}
   *
   * @param cont
   *   function which defines the early termination condition
   */
  def runFoldWhileScopedZIO[R1 <: R, E1 >: E, S](
    s: => S
  )(cont: S => Boolean)(f: (S, A) => ZIO[R1, E1, S])(implicit trace: Trace): ZIO[R1 with Scope, E1, S] =
    runScoped(ZSink.foldZIO(s)(cont)(f))

  /**
   * Executes an effectful fold over the stream of values. Before each element
   * the state is checked with `cont`, and the fold stops as soon as `cont`
   * returns `false`, so it also ends on an infinite stream.
   *
   * {{{
   * import zio._
   *
   * val sum: ZIO[Any, Nothing, Int] =
   *   ZStream(1).forever.runFoldWhileZIO(0)(_ <= 4) { (s, a) =>
   *     ZIO.succeed(s + a)
   *   }
   * // 5
   * }}}
   *
   * @param cont
   *   function which defines the early termination condition
   */
  def runFoldWhileZIO[R1 <: R, E1 >: E, S](s: => S)(cont: S => Boolean)(
    f: (S, A) => ZIO[R1, E1, S]
  )(implicit trace: Trace): ZIO[R1, E1, S] =
    run(ZSink.foldZIO(s)(cont)(f))

  /**
   * Executes a pure fold over the stream of values. Before each element the
   * state is checked with `cont`, and the fold stops as soon as `cont` returns
   * `false`. The stream's resources stay open until the enclosing `Scope`
   * closes, instead of being released when the fold ends.
   */
  def runFoldWhileScoped[S](s: => S)(cont: S => Boolean)(f: (S, A) => S)(implicit
    trace: Trace
  ): ZIO[R with Scope, E, S] =
    runScoped(ZSink.fold(s)(cont)(f))

  /**
   * Executes an effectful fold over the stream of values, starting from `s`.
   * The fold fails with the first error of `f` or of the stream.
   */
  def runFoldZIO[R1 <: R, E1 >: E, S](s: => S)(f: (S, A) => ZIO[R1, E1, S])(implicit
    trace: Trace
  ): ZIO[R1, E1, S] =
    run(ZSink.foldLeftZIO[R1, E1, A, S](s)(f))

  /**
   * Consumes all elements of the stream, passing them one at a time and in
   * order to the specified callback. If the callback fails, the stream stops
   * and the effect fails with that error.
   *
   * {{{
   * import zio._
   *
   * val printAll: ZIO[Any, java.io.IOException, Unit] =
   *   ZStream("a", "b", "c").runForeach(Console.printLine(_))
   * }}}
   */
  def runForeach[R1 <: R, E1 >: E](f: A => ZIO[R1, E1, Any])(implicit trace: Trace): ZIO[R1, E1, Unit] =
    run(ZSink.foreach(f))

  /**
   * Consumes all elements of the stream, passing each chunk of elements to the
   * specified callback.
   */
  def runForeachChunk[R1 <: R, E1 >: E](f: Chunk[A] => ZIO[R1, E1, Any])(implicit
    trace: Trace
  ): ZIO[R1, E1, Unit] =
    run(ZSink.foreachChunk(f))

  /**
   * Like [[ZStream#runForeachChunk]], but returns a scoped `ZIO`: the stream's
   * resources stay open until the enclosing `Scope` closes, so the finalization
   * order can be controlled.
   */
  def runForeachChunkScoped[R1 <: R, E1 >: E](f: Chunk[A] => ZIO[R1, E1, Any])(implicit
    trace: Trace
  ): ZIO[R1 with Scope, E1, Unit] =
    runScoped(ZSink.foreachChunk(f))

  /**
   * Like [[ZStream#runForeach]], but returns a scoped `ZIO`: the stream's
   * resources stay open until the enclosing `Scope` closes, so the finalization
   * order can be controlled.
   */
  def runForeachScoped[R1 <: R, E1 >: E](f: A => ZIO[R1, E1, Any])(implicit
    trace: Trace
  ): ZIO[R1 with Scope, E1, Unit] =
    runScoped(ZSink.foreach(f))

  /**
   * Consumes elements of the stream, passing them to the specified callback,
   * and terminating consumption when the callback returns `false`. The callback
   * has already run for the element on which it returns `false`.
   */
  def runForeachWhile[R1 <: R, E1 >: E](f: A => ZIO[R1, E1, Boolean])(implicit
    trace: Trace
  ): ZIO[R1, E1, Unit] =
    run(ZSink.foreachWhile(f))

  /**
   * Like [[ZStream#runForeachWhile]], but returns a scoped `ZIO`: the stream's
   * resources stay open until the enclosing `Scope` closes, so the finalization
   * order can be controlled.
   */
  def runForeachWhileScoped[R1 <: R, E1 >: E](f: A => ZIO[R1, E1, Boolean])(implicit
    trace: Trace
  ): ZIO[R1 with Scope, E1, Unit] =
    runScoped(ZSink.foreachWhile(f))

  /**
   * Runs the stream until it emits its first value and returns that value, or
   * `None` if the stream ends without emitting one. The stream stops after the
   * first value and its finalizers run, so this also works on an infinite
   * stream.
   *
   * {{{
   * import zio._
   *
   * val first: ZIO[Any, Nothing, Option[Int]] =
   *   ZStream.iterate(1)(_ * 2).runHead
   * // Some(1)
   * }}}
   */
  def runHead(implicit trace: Trace): ZIO[R, E, Option[A]] =
    run(ZSink.head)

  /**
   * Publishes the chunks of this stream to a hub, each as a [[Take]]. The
   * failure of the stream is published as a failed `Take` and its end as
   * `Take.end`; the returned effect itself succeeds in both cases.
   */
  def runIntoHub[E1 >: E, A1 >: A](
    hub: => Hub[Take[E1, A1]]
  )(implicit trace: Trace): ZIO[R, Nothing, Unit] =
    runIntoQueue(hub)

  /**
   * Like [[ZStream#runIntoHub]], but provides the result as a scoped [[ZIO]] to
   * allow for scope composition.
   */
  def runIntoHubScoped[E1 >: E, A1 >: A](
    hub: => Hub[Take[E1, A1]]
  )(implicit trace: Trace): ZIO[R with Scope, Nothing, Unit] =
    runIntoQueueScoped(hub)

  /**
   * Enqueues the chunks of this stream into a queue, each as a [[Take]]. The
   * failure of the stream is enqueued as a failed `Take` and its end as
   * `Take.end`; the returned effect itself succeeds in both cases.
   */
  def runIntoQueue(
    queue: => Enqueue[Take[E, A]]
  )(implicit trace: Trace): ZIO[R, Nothing, Unit] =
    ZIO.scoped[R](runIntoQueueScoped(queue))

  /**
   * Like [[ZStream#runIntoQueue]], but provides the result as a scoped [[ZIO]]
   * to allow for scope composition.
   */
  def runIntoQueueScoped(
    queue: => Enqueue[Take[E, A]]
  )(implicit trace: Trace): ZIO[R with Scope, Nothing, Unit] = {
    lazy val writer: ZChannel[R, E, Chunk[A], Any, Nothing, Take[E, A], Any] = ZChannel
      .readWithCause[R, E, Chunk[A], Any, Nothing, Take[E, A], Any](
        in => ZChannel.write(Take.chunk(in)) *> writer,
        cause => ZChannel.write(Take.failCause(cause)),
        _ => ZChannel.write(Take.end)
      )

    (self.channel >>> writer)
      .mapOutZIO(queue.offer)
      .drain
      .runScoped
      .unit
  }

  /**
   * Enqueues the elements of this stream into a queue one by one, each as
   * `Exit.succeed`. The failure of the stream is enqueued as a failure with the
   * error in `Some`, and its end as `Exit.fail(None)`. Returns a scoped [[ZIO]]
   * to allow for scope composition.
   */
  def runIntoQueueElementsScoped(
    queue: => Enqueue[Exit[Option[E], A]]
  )(implicit trace: Trace): ZIO[R with Scope, Nothing, Unit] = {
    lazy val writer: ZChannel[R, E, Chunk[A], Any, Nothing, Exit[Option[E], A], Any] =
      ZChannel.readWithCause[R, E, Chunk[A], Any, Nothing, Exit[Option[E], A], Any](
        in => ZChannel.fromZIO(queue.offerAll(in.map(Exit.succeed(_)))) *> writer,
        err => ZChannel.fromZIO(queue.offer(Exit.failCause(err.map(Some(_))))),
        _ => ZChannel.fromZIO(queue.offer(Exit.fail(None)))
      )

    (self.channel >>> writer).drain.runScoped.unit
  }

  /**
   * Runs the stream to completion and yields the last value emitted by it,
   * discarding the rest of the elements.
   */
  def runLast(implicit trace: Trace): ZIO[R, E, Option[A]] =
    run(ZSink.last)

  /**
   * Runs the stream to a sink which sums elements, provided they are Numeric.
   *
   * Equivalent to `run(ZSink.sum[A])`.
   */
  def runSum[A1 >: A](implicit ev: Numeric[A1], trace: Trace): ZIO[R, E, A1] =
    run(ZSink.sum[A1])

  /**
   * Statefully maps over the elements of this stream to produce all
   * intermediate results of type `S`, starting with the initial `s`. An empty
   * stream emits only `s`.
   *
   * {{{
   * val runningTotals: ZStream[Any, Nothing, Int] =
   *   ZStream(1, 2, 3).scan(0)(_ + _)
   * // emits 0, 1, 3, 6
   * }}}
   */
  def scan[S](s: => S)(f: (S, A) => S)(implicit trace: Trace): ZStream[R, E, S] =
    self >>> ZPipeline.scan(s)(f)

  /**
   * Statefully maps over the elements of this stream to produce all
   * intermediate results. The first element is emitted as it is and serves as
   * the initial state; an empty stream emits nothing.
   *
   * See also [[ZStream#scan]].
   */
  def scanReduce[A1 >: A](f: (A1, A) => A1)(implicit trace: Trace): ZStream[R, E, A1] =
    mapAccum[A1, A1](NoValue.asInstanceOf[A1]) { (s, a) =>
      val isFirstElement = s.asInstanceOf[AnyRef] eq NoValue
      val a1             = if (isFirstElement) a else f(s, a)
      (a1, a1)
    }

  /**
   * Statefully and effectfully maps over the elements of this stream to produce
   * all intermediate results. The first element is emitted as it is and serves
   * as the initial state.
   *
   * See also [[ZStream#scanZIO]].
   */
  def scanReduceZIO[R1 <: R, E1 >: E, A1 >: A](
    f: (A1, A) => ZIO[R1, E1, A1]
  )(implicit trace: Trace): ZStream[R1, E1, A1] =
    mapAccumZIO[R1, E1, Option[A1], A1](Option.empty[A1]) {
      case (Some(a1), a) => f(a1, a).map(a2 => Some(a2) -> a2)
      case (None, a)     => ZIO.succeed(Some(a) -> a)
    }

  /**
   * Statefully and effectfully maps over the elements of this stream to produce
   * all intermediate results of type `S`, starting with the initial `s`.
   */
  def scanZIO[R1 <: R, E1 >: E, S](s: => S)(f: (S, A) => ZIO[R1, E1, S])(implicit
    trace: Trace
  ): ZStream[R1, E1, S] =
    self >>> ZPipeline.scanZIO(s)(f)

  /**
   * Schedules the output of the stream using the provided `schedule`, emitting
   * the elements as `Right`. Each time the schedule ends, its output is emitted
   * as `Left` after the current element and the schedule is reset.
   */
  def scheduleEither[R1 <: R, E1 >: E, B](
    schedule: => Schedule[R1, A, B]
  )(implicit trace: Trace): ZStream[R1, E1, Either[B, A]] =
    scheduleWith(schedule)(Right.apply, Left.apply)

  /**
   * Schedules the output of the stream using the provided `schedule`. Before
   * each element is emitted, the schedule is stepped with it and its delay is
   * waited, so the first element is delayed too. When the schedule ends, it is
   * reset and the stream goes on; no element is dropped.
   *
   * {{{
   * import zio._
   *
   * val spaced: ZStream[Any, Nothing, Int] =
   *   ZStream(1, 2, 3).schedule(Schedule.spaced(100.millis))
   * // emits 1, 2 and 3, each about 100 milliseconds after the previous one
   * }}}
   */
  def schedule[R1 <: R](schedule: => Schedule[R1, A, Any])(implicit
    trace: Trace
  ): ZStream[R1, E, A] =
    scheduleEither(schedule).collect { case Right(a) => a }

  /**
   * Schedules the output of the stream using the provided `schedule`. Each time
   * the schedule ends, its output is emitted after the current element and the
   * schedule is reset. Uses the provided functions to align the stream and
   * schedule outputs on the same type.
   */
  def scheduleWith[R1 <: R, E1 >: E, B, C](
    schedule: => Schedule[R1, A, B]
  )(f: A => C, g: B => C)(implicit trace: Trace): ZStream[R1, E1, C] = {

    def loop(
      driver: Schedule.Driver[Any, R1, A, B],
      chunkIterator: Chunk.ChunkIterator[A],
      index: Int
    ): ZChannel[R1, E1, Chunk[A], Any, E1, Chunk[C], Any] =
      if (chunkIterator.hasNextAt(index))
        ZChannel.unwrap {
          val a = chunkIterator.nextAt(index)
          driver
            .next(a)
            .foldZIO(
              _ =>
                driver.last.orDie.map { b =>
                  ZChannel.write(Chunk(f(a), g(b))) *> loop(driver, chunkIterator, index + 1)
                } <* driver.reset,
              _ => ZIO.succeed(ZChannel.write(Chunk.single(f(a))) *> loop(driver, chunkIterator, index + 1))
            )
        }
      else
        ZChannel.readWithCause(
          chunk => loop(driver, chunk.chunkIterator, 0),
          ZChannel.refailCause,
          ZChannel.succeedNow(_)
        )

    new ZStream(
      ZChannel.suspend {
        val driver = schedule.unsafe.driver(trace, Unsafe)
        self.channel >>> loop(driver, Chunk.ChunkIterator.empty, 0)
      }
    )
  }

  /**
   * Converts an option on values into an option on errors: emits the values
   * inside the `Some` elements, fails with `None` at the first `None` element,
   * and wraps the errors of this stream in `Some`.
   */
  def some[A2](implicit ev: A <:< Option[A2], trace: Trace): ZStream[R, Option[E], A2] =
    self.mapError(Some(_)).someOrFail(None)

  /**
   * Extracts the optional value, or returns the given 'default'. Superseded by
   * `someOrElse` with better type inference. This method was left for binary
   * compatibility.
   */
  protected def someOrElse[A2](default: => A2)(implicit ev: A <:< Option[A2], trace: Trace): ZStream[R, E, A2] =
    map(_.getOrElse(default))

  /**
   * Extracts the optional value, or returns the given 'default'.
   */
  def someOrElse[A2, C](default: => C)(implicit ev0: A <:< Option[A2], ev1: C <:< A2, trace: Trace): ZStream[R, E, A2] =
    map(_.getOrElse(default))

  /**
   * Extracts the optional value, or fails with the given error `e` at the first
   * `None`.
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def someOrFail[A2, E1 >: E](e: => E1)(implicit ev: A <:< Option[A2], trace: Trace): ZStream[R, E1, A2] =
    self.mapZIO(ev(_).fold[IO[E1, A2]](ZIO.fail(e))(ZIO.succeed(_)))

  /**
   * Emits sliding windows of `chunkSize0` elements, each window starting
   * `stepSize0` elements after the previous one. A non-empty stream shorter
   * than `chunkSize0` emits one window with all of its elements, and the last
   * window can be shorter. When the stream ends or fails, a last window that
   * holds at least one element not yet emitted is emitted, before the failure
   * if there is one.
   *
   * {{{
   * import zio._
   *
   * val windows: ZIO[Any, Nothing, Chunk[Chunk[Int]]] =
   *   ZStream(1, 2, 3, 4).sliding(2).runCollect
   * // Chunk(Chunk(1, 2), Chunk(2, 3), Chunk(3, 4))
   * }}}
   */
  def sliding(chunkSize0: => Int, stepSize0: Int = 1)(implicit trace: Trace): ZStream[R, E, Chunk[A]] =
    ZStream.suspend {
      val chunkSize = chunkSize0
      val stepSize  = stepSize0

      // `skip` is the number of elements between the last window and the next
      // one that have not arrived yet. It is larger than 0 only when `stepSize`
      // is larger than `chunkSize`, and then `chunk` is empty.
      def slidingChunk(chunk: Chunk[A], skip: Int, in: Chunk[A]): (Chunk[A], Int, Chunk[Chunk[A]]) = {
        val updatedChunk = chunk ++ in.drop(skip)
        val remaining    = (skip - in.length).max(0)
        val length       = updatedChunk.length
        if (length >= chunkSize) {
          val array      = new Array[Chunk[A]]((length - chunkSize) / stepSize + 1)
          var arrayIndex = 0
          var chunkIndex = 0
          while (chunkIndex + chunkSize <= length) {
            array(arrayIndex) = updatedChunk.slice(chunkIndex, chunkIndex + chunkSize)
            arrayIndex += 1
            chunkIndex += stepSize
          }
          (updatedChunk.drop(chunkIndex), (chunkIndex - length).max(0), Chunk.fromArray(array))
        } else (updatedChunk, remaining, Chunk.empty)
      }

      def sliding(
        chunk: Chunk[A],
        skip: Int,
        written: Boolean
      ): ZChannel[Any, E, Chunk[A], Any, E, Chunk[Chunk[A]], Any] =
        ZChannel.readWithCause(
          in => {
            val (updatedChunk, updatedSkip, out) = slidingChunk(chunk, skip, in)
            if (out.isEmpty) sliding(updatedChunk, updatedSkip, written)
            else ZChannel.write(out) *> sliding(updatedChunk, updatedSkip, true)
          },
          err => {
            val index = if (written && chunkSize > stepSize) chunkSize - stepSize else 0
            if (index >= chunk.length) ZChannel.refailCause(err)
            else ZChannel.write(Chunk.single(chunk)) *> ZChannel.refailCause(err)
          },
          done => {
            val index = if (written && chunkSize > stepSize) chunkSize - stepSize else 0
            if (index >= chunk.length) ZChannel.succeedNow(done)
            else ZChannel.write(Chunk.single(chunk)) *> ZChannel.succeedNow(done)
          }
        )

      ZStream.fromChannel(self.channel >>> sliding(Chunk.empty, 0, false))
    }

  /**
   * Splits elements based on a predicate: the elements for which `f` returns
   * `true` are separators and are dropped, and each group of elements between
   * them is emitted as a chunk. Empty groups, such as those between two
   * adjacent separators, are not emitted.
   *
   * {{{
   * import zio._
   *
   * val groups: ZIO[Any, Nothing, Chunk[Chunk[Int]]] =
   *   ZStream.range(1, 10).split(_ % 4 == 0).runCollect
   * // Chunk(Chunk(1, 2, 3), Chunk(5, 6, 7), Chunk(9))
   * }}}
   */
  def split(f: A => Boolean)(implicit trace: Trace): ZStream[R, E, Chunk[A]] = {
    def split(leftovers: Chunk[A])(in: Chunk[A]): ZChannel[R, E, Chunk[A], Any, E, Chunk[Chunk[A]], Any] = {
      val (chunk, remaining) = (leftovers ++ in).splitWhere(f)
      if (chunk.isEmpty || remaining.isEmpty) loop(chunk ++ remaining.drop(1))
      else ZChannel.write(Chunk.single(chunk)) *> split(Chunk.empty)(remaining.drop(1))
    }

    def loop(leftovers: Chunk[A]): ZChannel[R, E, Chunk[A], Any, E, Chunk[Chunk[A]], Any] =
      ZChannel.readWithCause(
        (in: Chunk[A]) => split(leftovers)(in),
        (e: Cause[E]) => ZChannel.refailCause(e),
        (_: Any) => {
          if (leftovers.isEmpty) ZChannel.unit
          else if (leftovers.find(f).isEmpty) ZChannel.write(Chunk.single(leftovers))
          else split(Chunk.empty)(leftovers)
        }
      )

    new ZStream(self.channel >>> loop(Chunk.empty))
  }

  /**
   * Splits elements on a delimiter sequence: the delimiters are dropped, and
   * the elements between them are emitted as chunks. A delimiter at the start
   * or two consecutive delimiters produce an empty chunk; a delimiter at the
   * end does not.
   */
  def splitOnChunk[A1 >: A](delimiter: => Chunk[A1])(implicit trace: Trace): ZStream[R, E, Chunk[A]] =
    ZStream.suspend {
      val delimiter0 = delimiter

      def next(
        leftover: Option[Chunk[A]],
        delimiterIndex: Int
      ): ZChannel[R, E, Chunk[A], Any, E, Chunk[Chunk[A]], Any] =
        ZChannel.readWithCause(
          inputChunk => {
            var buffer = null.asInstanceOf[collection.mutable.ArrayBuffer[Chunk[A]]]
            inputChunk.foldLeft((leftover getOrElse Chunk.empty, delimiterIndex)) {
              case ((carry, delimiterCursor), a) =>
                val concatenated = carry :+ a
                if (delimiterCursor < delimiter0.length && a == delimiter0(delimiterCursor)) {
                  if (delimiterCursor + 1 == delimiter0.length) {
                    if (buffer eq null) buffer = collection.mutable.ArrayBuffer[Chunk[A]]()
                    buffer += concatenated.take(concatenated.length - delimiter0.length)
                    (Chunk.empty, 0)
                  } else (concatenated, delimiterCursor + 1)
                } else (concatenated, if (a == delimiter0(0)) 1 else 0)
            } match {
              case (carry, delimiterCursor) =>
                ZChannel.write(
                  if (buffer eq null) Chunk.empty
                  else Chunk.fromArray(buffer.toArray)
                ) *> next(if (carry.nonEmpty) Some(carry) else None, delimiterCursor)
            }
          },
          halt =>
            leftover match {
              case Some(chunk) => ZChannel.write(Chunk.single(chunk)) *> ZChannel.refailCause(halt)
              case None        => ZChannel.refailCause(halt)
            },
          done =>
            leftover match {
              case Some(chunk) => ZChannel.write(Chunk.single(chunk)) *> ZChannel.succeed(done)
              case None        => ZChannel.succeed(done)
            }
        )
      new ZStream(self.channel >>> next(None, 0))
    }

  /**
   * Takes the specified number of elements from this stream and then ends,
   * without pulling more elements, so it also works on an infinite stream. If
   * `n` is 0 or negative, the result is empty.
   *
   * {{{
   * val firstThree: ZStream[Any, Nothing, Int] =
   *   ZStream.iterate(0)(_ + 1).take(3)
   * // emits 0, 1, 2
   * }}}
   */
  def take(n: => Long)(implicit trace: Trace): ZStream[R, E, A] =
    self >>> ZPipeline.take(n)

  /**
   * Takes the last specified number of elements from this stream. They are
   * emitted together when this stream ends. If `n` is 0 or negative, the result
   * is empty and this stream is not run.
   */
  def takeRight(n: => Int)(implicit trace: Trace): ZStream[R, E, A] =
    new ZStream(
      ZChannel.suspend {
        val n0 = n
        if (n0 <= 0) ZChannel.unit
        else {
          val queue = SingleThreadedRingBuffer[A](n0)

          lazy val reader: ZChannel[Any, E, Chunk[A], Any, E, Chunk[A], Unit] =
            ZChannel.readWithCause(
              in = (in: Chunk[A]) => {
                in.foreach(queue.put)
                reader
              },
              halt = ZChannel.refailCause,
              done = (_: Any) => ZChannel.write(queue.toChunk)
            )

          self.channel >>> reader
        }
      }
    )

  /**
   * Takes all elements of the stream until the specified predicate evaluates to
   * `true`. The element for which it is `true` is emitted too, and then the
   * stream ends.
   */
  def takeUntil(f: A => Boolean)(implicit trace: Trace): ZStream[R, E, A] =
    self >>> ZPipeline.takeUntil(f)

  /**
   * Takes all elements of the stream until the specified effectual predicate
   * evaluates to `true`. The element for which it is `true` is emitted too, and
   * then the stream ends.
   */
  def takeUntilZIO[R1 <: R, E1 >: E](
    f: A => ZIO[R1, E1, Boolean]
  )(implicit trace: Trace): ZStream[R1, E1, A] =
    self >>> ZPipeline.takeUntilZIO(f)

  /**
   * Takes all elements of the stream for as long as the specified predicate
   * evaluates to `true`. The stream ends at the first element for which it is
   * `false`, and that element is not emitted.
   *
   * {{{
   * val small: ZStream[Any, Nothing, Int] =
   *   ZStream(1, 2, 3, 1).takeWhile(_ < 3)
   * // emits 1, 2
   * }}}
   */
  def takeWhile(f: A => Boolean)(implicit trace: Trace): ZStream[R, E, A] =
    self >>> ZPipeline.takeWhile(f)

  /**
   * Takes all elements of the stream for as long as the specified effectual
   * predicate evaluates to `true`. The stream ends at the first element for
   * which it is `false`, and that element is not emitted.
   */
  def takeWhileZIO[R1 <: R, E1 >: E](f: A => ZIO[R1, E1, Boolean])(implicit trace: Trace): ZStream[R1, E1, A] =
    self >>> ZPipeline.takeWhileZIO(f)

  /**
   * Runs the effect `f` on each element, in order, before emitting the element
   * unchanged. If `f` fails, the stream fails with that error.
   *
   * {{{
   * import zio._
   *
   * val logged: ZStream[Any, Nothing, Int] =
   *   ZStream(1, 2, 3).tap(n => ZIO.debug("saw " + n))
   * }}}
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def tap[R1 <: R, E1 >: E](f: A => ZIO[R1, E1, Any])(implicit trace: Trace): ZStream[R1, E1, A] = {

    def loop(chunkIterator: Chunk.ChunkIterator[A], index: Int): ZChannel[R1, E, Chunk[A], Any, E1, Chunk[A], Any] =
      if (chunkIterator.hasNextAt(index))
        ZChannel.unwrap {
          val a = chunkIterator.nextAt(index)
          f(a).as(ZChannel.write(Chunk.single(a)) *> loop(chunkIterator, index + 1))
        }
      else
        ZChannel.readWithCause(
          elem => loop(elem.chunkIterator, 0),
          err => ZChannel.refailCause(err),
          done => ZChannel.succeed(done)
        )

    new ZStream(self.channel >>> loop(Chunk.ChunkIterator.empty, 0))
  }

  /**
   * Adds an effect to consume the underlying chunks of the stream.
   */
  def tapChunks[R1 <: R, E1 >: E](f: Chunk[A] => ZIO[R1, E1, Any])(implicit trace: Trace): ZStream[R1, E1, A] =
    mapChunksZIO(chunk => f(chunk).as(chunk))

  /**
   * Returns a stream that runs `g` on every element before emitting it, and
   * runs `f` on the typed error when the stream fails, then fails with the same
   * error.
   *
   * @note
   *   This combinator destroys the chunking structure.
   */
  def tapBoth[R1 <: R, E1 >: E](
    f: E => ZIO[R1, E1, Any],
    g: A => ZIO[R1, E1, Any]
  )(implicit ev: CanFail[E], trace: Trace): ZStream[R1, E1, A] =
    tapError(f).tap(g)

  /**
   * Returns a stream that effectfully "peeks" at the failure of the stream:
   * when the stream fails with a typed error, `f` runs with that error and the
   * stream then fails with the same cause. `f` does not run for a cause that
   * holds only defects or interruption.
   */
  def tapError[R1 <: R, E1 >: E](
    f: E => ZIO[R1, E1, Any]
  )(implicit ev: CanFail[E], trace: Trace): ZStream[R1, E1, A] =
    tapErrorCause(_.failureOrCause.fold(f, ZIO.unitZIOFn))

  /**
   * Returns a stream that effectfully "peeks" at the cause of failure of the
   * stream: `f` runs with the cause when the stream fails, dies or interrupts
   * itself, and the stream then fails with the same cause. `f` does not run
   * when the stream is interrupted from outside.
   */
  def tapErrorCause[R1 <: R, E1 >: E](
    f: Cause[E] => ZIO[R1, E1, Any]
  )(implicit ev: CanFail[E], trace: Trace): ZStream[R1, E1, A] = {
    lazy val tapErrorCause: ZChannel[R1, E, Chunk[A], Any, E1, Chunk[A], Any] =
      ZChannel.readWithCause(
        chunk => ZChannel.write(chunk) *> tapErrorCause,
        cause => ZChannel.fromZIO(f(cause)) *> ZChannel.refailCause(cause),
        done => ZChannel.succeedNow(done)
      )

    new ZStream(self.channel.pipeTo(tapErrorCause))
  }

  /**
   * Sends all elements emitted by this stream to the specified sink in addition
   * to emitting them. The sink runs concurrently on its own fiber. If the sink
   * finishes early, the stream keeps emitting its elements; if the sink fails,
   * the stream fails with the sink's error.
   */
  def tapSink[R1 <: R, E1 >: E](
    sink: => ZSink[R1, E1, A, Any, Any]
  )(implicit trace: Trace): ZStream[R1, E1, A] =
    ZStream.suspend {
      // `Queue.bounded` and `Promise.make` would record the fiber that runs the stream. The promise's id would only
      // show in a fiber dump, and the queue's id is the interruptor of the `offer` that its shutdown interrupts, whose
      // cause the loop below ignores.
      val queue   = Queue.unsafe.bounded[Take[E1, A]](1, FiberId.None)(Unsafe.unsafe)
      val promise = Promise.unsafe.make[Nothing, Unit](FiberId.None)(Unsafe.unsafe)
      val right   = ZStream.fromQueue(queue, 1).flattenTake
      lazy val loop: ZChannel[R1, E, Chunk[A], Any, E1, Chunk[A], Any] =
        ZChannel.readWithCause(
          chunk =>
            ZChannel
              .fromZIO(queue.offer(Take.chunk(chunk)))
              .foldCauseChannel(
                _ => ZChannel.write(chunk) *> ZChannel.identity,
                _ => ZChannel.write(chunk) *> loop
              ),
          cause =>
            ZChannel
              .fromZIO(queue.offer(Take.failCause(cause)))
              .foldCauseChannel(
                _ => ZChannel.refailCause(cause),
                _ => ZChannel.refailCause(cause)
              ),
          _ =>
            ZChannel
              .fromZIO(queue.offer(Take.end))
              .foldCauseChannel(
                ZChannel.unitChannelFn,
                ZChannel.unitChannelFn
              )
        )
      new ZStream(
        ZChannel.fromZIO(promise.await) *> self.channel
          .pipeTo(loop)
          .ensuring(queue.offer(Take.end).forkDaemon *> queue.awaitShutdown)
      )
        .merge(ZStream.execute((promise.succeedUnit *> right.run(sink)).ensuring(queue.shutdown)), HaltStrategy.Both)
    }

  /**
   * Throttles the chunks of this stream according to the given bandwidth
   * parameters using the token bucket algorithm. Allows for burst in the
   * processing of elements by allowing the token bucket to accumulate tokens up
   * to a `units + burst` threshold. Chunks that do not meet the bandwidth
   * constraints are dropped. The weight of each chunk is determined by the
   * `costFn` function.
   *
   * The bucket starts with `units` tokens, not `units + burst`, and refills at
   * `units` tokens per `duration`. A chunk whose cost is more than the tokens
   * available is dropped without using tokens. The cost is computed per chunk,
   * so use `rechunk(1)` to throttle element by element.
   */
  def throttleEnforce(units: => Long, duration: => Duration, burst: => Long = 0)(
    costFn: Chunk[A] => Long
  )(implicit trace: Trace): ZStream[R, E, A] =
    self >>> ZPipeline.throttleEnforce(units, duration, burst)(costFn)

  /**
   * Throttles the chunks of this stream according to the given bandwidth
   * parameters using the token bucket algorithm. Allows for burst in the
   * processing of elements by allowing the token bucket to accumulate tokens up
   * to a `units + burst` threshold. Chunks that do not meet the bandwidth
   * constraints are dropped. The weight of each chunk is determined by the
   * `costFn` effectful function.
   *
   * The bucket starts with `units` tokens, not `units + burst`, and refills at
   * `units` tokens per `duration`. A chunk whose cost is more than the tokens
   * available is dropped without using tokens.
   */
  def throttleEnforceZIO[R1 <: R, E1 >: E](units: => Long, duration: => Duration, burst: => Long = 0)(
    costFn: Chunk[A] => ZIO[R1, E1, Long]
  )(implicit trace: Trace): ZStream[R1, E1, A] =
    self >>> ZPipeline.throttleEnforceZIO(units, duration, burst)(costFn)

  /**
   * Delays the chunks of this stream according to the given bandwidth
   * parameters using the token bucket algorithm. Allows for burst in the
   * processing of elements by allowing the token bucket to accumulate tokens up
   * to a `units + burst` threshold. The weight of each chunk is determined by
   * the `costFn` function.
   *
   * The bucket starts with `units` tokens, not `units + burst`, and refills at
   * `units` tokens per `duration`. A chunk whose cost is more than the tokens
   * available waits until enough tokens have accumulated; no chunk is dropped.
   * The cost is computed per chunk, so use `rechunk(1)` to throttle element by
   * element.
   *
   * {{{
   * import zio._
   *
   * val twoPerSecond: ZStream[Any, Nothing, Int] =
   *   ZStream(1, 2, 3, 4).rechunk(1).throttleShape(2, 1.second)(_.size.toLong)
   * // emits 1 and 2 at once, then 3 and 4 about half a second apart
   * }}}
   */
  def throttleShape(units: => Long, duration: => Duration, burst: => Long = 0)(
    costFn: Chunk[A] => Long
  )(implicit trace: Trace): ZStream[R, E, A] =
    self >>> ZPipeline.throttleShape(units, duration, burst)(costFn)

  /**
   * Delays the chunks of this stream according to the given bandwidth
   * parameters using the token bucket algorithm. Allows for burst in the
   * processing of elements by allowing the token bucket to accumulate tokens up
   * to a `units + burst` threshold. The weight of each chunk is determined by
   * the `costFn` effectful function.
   *
   * The bucket starts with `units` tokens, not `units + burst`, and refills at
   * `units` tokens per `duration`. A chunk whose cost is more than the tokens
   * available waits until enough tokens have accumulated; no chunk is dropped.
   */
  def throttleShapeZIO[R1 <: R, E1 >: E](units: => Long, duration: => Duration, burst: => Long = 0)(
    costFn: Chunk[A] => ZIO[R1, E1, Long]
  )(implicit trace: Trace): ZStream[R1, E1, A] =
    self >>> ZPipeline.throttleShapeZIO(units, duration, burst)(costFn)

  /**
   * Ends the stream successfully when pulling its next chunk takes longer than
   * `d`. The time limit applies to each chunk separately, the pending pull is
   * interrupted, and the elements emitted before stay in the result.
   *
   * {{{
   * import zio._
   *
   * val stream: ZStream[Any, Nothing, Int] =
   *   ZStream(1) ++ ZStream.fromZIO(ZIO.sleep(1.second).as(2))
   *
   * val cut: ZStream[Any, Nothing, Int] = stream.timeout(100.millis)
   * // emits 1, then ends
   * }}}
   */
  def timeout(d: => Duration)(implicit trace: Trace): ZStream[R, E, A] =
    ZStream.suspend {
      val d0 = d
      ZStream.fromPull[R, E, A] {
        self.toPull.map { pull =>
          // None case on the error channel of pull indicates completion/done.
          // Move it to success channel before calling timeout effect so that it does not log completion as failure.
          // In the end, move None case back to error channel for further stream processing
          pull.unsome.timeoutTo(None)(identity)(d0).some
        }
      }
    }

  /**
   * Fails the stream with the given error when pulling its next chunk takes
   * longer than `d`. The time limit applies to each chunk separately.
   */
  def timeoutFail[E1 >: E](e: => E1)(d: Duration)(implicit
    trace: Trace
  ): ZStream[R, E1, A] =
    self.timeoutTo[R, E1, A](d)(ZStream.fail(e))

  /**
   * Fails the stream with the given cause when pulling its next chunk takes
   * longer than `d`. The time limit applies to each chunk separately.
   */
  def timeoutFailCause[E1 >: E](
    cause: => Cause[E1]
  )(d: => Duration)(implicit trace: Trace): ZStream[R, E1, A] =
    ZStream.suspend {
      val cause0 = cause
      val d0     = d
      ZStream.fromPull[R, E1, A] {
        self.toPull.map { pull =>
          // None case on the error channel of pull indicates completion/done.
          // Move it to success channel before calling timeout effect so that it does not log completion as failure.
          // In the end, move None case back to error channel for further stream processing
          pull.unsome.timeoutFailCause(cause0)(d0).some
        }
      }
    }

  /**
   * Switches to the stream `that` when pulling the next chunk of this stream
   * takes longer than `d`. The time limit applies to each chunk separately, the
   * elements emitted before the switch stay in the result, and no time limit
   * applies to `that`.
   */
  def timeoutTo[R1 <: R, E1 >: E, A2 >: A](
    d: => Duration
  )(that: => ZStream[R1, E1, A2])(implicit trace: Trace): ZStream[R1, E1, A2] = {
    final case class StreamTimeout() extends Throwable
    self.timeoutFailCause(Cause.die(StreamTimeout()))(d).catchSomeCause { case Cause.Die(StreamTimeout(), _) => that }
  }

  /** Converts the stream to its underlying channel */
  def toChannel: ZChannel[R, Any, Any, Any, E, Chunk[A], Any] =
    self.channel

  /**
   * Converts the stream to a scoped hub of chunks. After the scope is closed,
   * the hub will never again produce values and should be discarded.
   */
  def toHub[E1 >: E, A1 >: A](
    capacity: => Int
  )(implicit trace: Trace): ZIO[R with Scope, Nothing, Hub[Take[E1, A1]]] =
    for {
      hub <- ZIO.acquireRelease(Hub.bounded[Take[E1, A1]](capacity))(_.shutdown)
      _   <- self.runIntoHubScoped(hub).forkScoped
    } yield hub

  /**
   * Converts this stream of bytes into a `java.io.InputStream` wrapped in a
   * scoped [[ZIO]]. The returned input stream will only be valid within the
   * scope.
   */
  def toInputStream(implicit
    ev0: E <:< Throwable,
    ev1: A <:< Byte,
    trace: Trace
  ): ZIO[R with Scope, E, java.io.InputStream] =
    for {
      runtime <- ZIO.runtime[R]
      pull    <- toPull.asInstanceOf[ZIO[R with Scope, Nothing, ZIO[R, Option[Throwable], Chunk[Byte]]]]
    } yield ZInputStream.fromPull(runtime, pull)

  /**
   * Converts this stream into a `scala.collection.Iterator` wrapped in a scoped
   * [[ZIO]]. The elements appear as `Right`, and a failure of the stream as a
   * final `Left`. The returned iterator will only be valid within the scope.
   */
  def toIterator(implicit trace: Trace): ZIO[R with Scope, Nothing, Iterator[Either[E, A]]] = for {
    runtime <- ZIO.runtime[R]
    pull    <- either.toPull
  } yield unfoldPull(runtime, pull)(trace, Unsafe.unsafe).flatten

  /**
   * Returns in a scope a ZIO effect that can be used to repeatedly pull chunks
   * from the stream. The pull effect fails with None when the stream is
   * finished, or with Some error if it fails, otherwise it returns a chunk of
   * the stream's output.
   */
  def toPull(implicit trace: Trace): ZIO[R with Scope, Nothing, ZIO[R, Option[E], Chunk[A]]] =
    channel.toPull.map { pull =>
      pull.foldZIO(
        success = {
          case Right(elem) => Exit.succeed(elem)
          case _           => Exit.failNone
        },
        failure = error => Exit.fail(Some(error))
      )
    }

  /**
   * Converts this stream of chars into a `java.io.Reader` wrapped in a scoped
   * [[ZIO]]. The returned reader will only be valid within the scope.
   */
  def toReader(implicit
    ev0: E <:< Throwable,
    ev1: A <:< Char,
    trace: Trace
  ): ZIO[R with Scope, E, java.io.Reader] =
    for {
      runtime <- ZIO.runtime[R]
      pull    <- toPull.asInstanceOf[ZIO[R with Scope, Nothing, ZIO[R, Option[Throwable], Chunk[Char]]]]
    } yield ZReader.fromPull(runtime, pull)

  /**
   * Converts the stream to a scoped queue of chunks. After the scope is closed,
   * the queue will never again produce values and should be discarded.
   */
  def toQueue(
    capacity: => Int = 2
  )(implicit trace: Trace): ZIO[R with Scope, Nothing, Dequeue[Take[E, A]]] =
    for {
      queue <- ZIO.acquireRelease(Queue.bounded[Take[E, A]](capacity))(_.shutdown)
      _     <- self.runIntoQueueScoped(queue).forkScoped
    } yield queue

  /**
   * Converts the stream to a dropping scoped queue of chunks: when the queue is
   * full, new chunks are dropped. After the scope is closed, the queue will
   * never again produce values and should be discarded.
   */
  def toQueueDropping(
    capacity: => Int = 2
  )(implicit trace: Trace): ZIO[R with Scope, Nothing, Dequeue[Take[E, A]]] =
    for {
      queue <- ZIO.acquireRelease(Queue.dropping[Take[E, A]](capacity))(_.shutdown)
      _     <- self.runIntoQueueScoped(queue).forkScoped
    } yield queue

  /**
   * Converts the stream to a scoped queue of elements. After the scope is
   * closed, the queue will never again produce values and should be discarded.
   */
  def toQueueOfElements(
    capacity: => Int = 2
  )(implicit trace: Trace): ZIO[R with Scope, Nothing, Dequeue[Exit[Option[E], A]]] =
    for {
      queue <- ZIO.acquireRelease(Queue.bounded[Exit[Option[E], A]](capacity))(_.shutdown)
      _     <- self.runIntoQueueElementsScoped(queue).forkScoped
    } yield queue

  /**
   * Converts the stream to a sliding scoped queue of chunks: when the queue is
   * full, the oldest chunk is dropped to make room. After the scope is closed,
   * the queue will never again produce values and should be discarded.
   */
  def toQueueSliding(
    capacity: => Int = 2
  )(implicit trace: Trace): ZIO[R with Scope, Nothing, Dequeue[Take[E, A]]] =
    for {
      queue <- ZIO.acquireRelease(Queue.sliding[Take[E, A]](capacity))(_.shutdown)
      _     <- self.runIntoQueueScoped(queue).forkScoped
    } yield queue

  /**
   * Converts the stream into an unbounded scoped queue. After the scope is
   * closed, the queue will never again produce values and should be discarded.
   */
  def toQueueUnbounded(implicit trace: Trace): ZIO[R with Scope, Nothing, Dequeue[Take[E, A]]] =
    for {
      queue <- ZIO.acquireRelease(Queue.unbounded[Take[E, A]])(_.shutdown)
      _     <- self.runIntoQueueScoped(queue).forkScoped
    } yield queue

  /**
   * Runs the sink repeatedly over the stream and emits the result of each run.
   * The leftovers of one run are fed to the next one. On an empty stream the
   * sink still runs once and its result is emitted.
   *
   * {{{
   * import zio._
   *
   * val pairs: ZStream[Any, Nothing, Chunk[Int]] =
   *   ZStream(1, 2, 3, 4, 5).transduce(ZSink.collectAllN[Int](2))
   * // emits Chunk(1, 2), Chunk(3, 4), Chunk(5)
   * }}}
   */
  def transduce[R1 <: R, E1 >: E, A1 >: A, Z](
    sink: => ZSink[R1, E1, A1, A1, Z]
  )(implicit trace: Trace): ZStream[R1, E1, Z] =
    self >>> ZPipeline.fromSink(sink)

  /**
   * Updates a service in the environment of this stream.
   */
  def updateService[M] =
    new ZStream.UpdateService[R, E, A, M](self)

  /**
   * Updates a service at the specified key in the environment of this stream.
   */
  def updateServiceAt[Service]: ZStream.UpdateServiceAt[R, E, A, Service] =
    new ZStream.UpdateServiceAt[R, E, A, Service](self)

  /**
   * Threads the stream through a transformation pipeline and returns the
   * pipeline's output stream.
   *
   * {{{
   * val doubled: ZStream[Any, Nothing, Int] =
   *   ZStream(1, 2, 3).via(ZPipeline.map[Int, Int](_ * 2))
   * // emits 2, 4, 6
   * }}}
   */
  def via[R1 <: R, E1 >: E, B](pipeline: => ZPipeline[R1, E1, A, B])(implicit
    trace: Trace
  ): ZStream[R1, E1, B] =
    ZStream.suspend(pipeline(self))

  /**
   * Threads the stream through the transformation function `f`.
   */
  def viaFunction[R2, E2, B](f: ZStream[R, E, A] => ZStream[R2, E2, B])(implicit
    trace: Trace
  ): ZStream[R2, E2, B] =
    f(self)

  /**
   * Returns this stream if the specified condition is satisfied, otherwise
   * returns an empty stream.
   */
  def when(b: => Boolean)(implicit trace: Trace): ZStream[R, E, A] =
    ZStream.when(b)(self)

  /**
   * Returns this stream if the specified effectful condition is satisfied,
   * otherwise returns an empty stream.
   */
  def whenZIO[R1 <: R, E1 >: E](b: => ZIO[R1, E1, Boolean])(implicit trace: Trace): ZStream[R1, E1, A] =
    ZStream.whenZIO(b)(self)

  /**
   * Equivalent to [[filter]] but enables the use of filter clauses in
   * for-comprehensions
   */
  def withFilter(predicate: A => Boolean)(implicit trace: Trace): ZStream[R, E, A] =
    filter(predicate)

  /**
   * Zips this stream with another point-wise and emits tuples of elements from
   * both streams. Both streams are pulled concurrently.
   *
   * The new stream will end when one of the sides ends, and the other side is
   * then stopped. If either side fails, the new stream fails.
   *
   * {{{
   * val pairs: ZStream[Any, Nothing, (Int, String)] =
   *   ZStream(1, 2, 3).zip(ZStream("a", "b"))
   * // emits (1, "a"), (2, "b")
   * }}}
   */
  def zip[R1 <: R, E1 >: E, A2](that: => ZStream[R1, E1, A2])(implicit
    zippable: Zippable[A, A2],
    trace: Trace
  ): ZStream[R1, E1, zippable.Out] =
    zipWith(that)(zippable.zip(_, _))

  /**
   * Zips this stream with another point-wise, creating a new stream of pairs of
   * elements from both sides.
   *
   * The defaults `defaultLeft` and `defaultRight` will be used if the streams
   * have different lengths: when this stream ends first, the remaining elements
   * of the other stream are paired with `defaultLeft`, and when the other
   * stream ends first, the remaining elements of this stream are paired with
   * `defaultRight`.
   */
  def zipAll[R1 <: R, E1 >: E, A1 >: A, A2](
    that: => ZStream[R1, E1, A2]
  )(defaultLeft: => A1, defaultRight: => A2)(implicit trace: Trace): ZStream[R1, E1, (A1, A2)] =
    zipAllWith(that)((_, defaultRight), (defaultLeft, _))((_, _))

  /**
   * Zips this stream with another point-wise, and keeps only elements from this
   * stream.
   *
   * If this stream ends before the other one, the provided default value is
   * emitted once for each remaining element of the other stream. If the other
   * stream ends first, the rest of this stream is emitted unchanged.
   */
  def zipAllLeft[R1 <: R, E1 >: E, A1 >: A, A2](that: => ZStream[R1, E1, A2])(default: => A1)(implicit
    trace: Trace
  ): ZStream[R1, E1, A1] =
    zipAllWith(that)(identity, _ => default)((o, _) => o)

  /**
   * Zips this stream with another point-wise, and keeps only elements from the
   * other stream.
   *
   * If the other stream ends before this one, the provided default value is
   * emitted once for each remaining element of this stream. If this stream ends
   * first, the rest of the other stream is emitted unchanged.
   */
  def zipAllRight[R1 <: R, E1 >: E, A2](that: => ZStream[R1, E1, A2])(default: => A2)(implicit
    trace: Trace
  ): ZStream[R1, E1, A2] =
    zipAllWith(that)(_ => default, identity)((_, A2) => A2)

  /**
   * Zips this stream with another point-wise. The provided functions will be
   * used to create elements for the composed stream.
   *
   * The function `both` combines the elements of the two streams. If the other
   * stream ends first, `left` maps each remaining element of this stream; if
   * this stream ends first, `right` maps each remaining element of the other
   * stream.
   */
  def zipAllWith[R1 <: R, E1 >: E, A2, A3](
    that: => ZStream[R1, E1, A2]
  )(left: A => A3, right: A2 => A3)(both: (A, A2) => A3)(implicit trace: Trace): ZStream[R1, E1, A3] = {

    sealed trait State[+A, +A2]
    case object DrainLeft                                extends State[Nothing, Nothing]
    case object DrainRight                               extends State[Nothing, Nothing]
    case object PullBoth                                 extends State[Nothing, Nothing]
    final case class PullLeft[A2](rightChunk: Chunk[A2]) extends State[Nothing, A2]
    final case class PullRight[A](leftChunk: Chunk[A])   extends State[A, Nothing]

    def pull(
      state: State[A, A2],
      pullLeft: ZIO[R, Option[E], Chunk[A]],
      pullRight: ZIO[R1, Option[E1], Chunk[A2]]
    ): ZIO[R1, Nothing, Exit[Option[E1], (Chunk[A3], State[A, A2])]] =
      state match {
        case DrainLeft =>
          pullLeft.foldZIO(
            err => ZIO.succeed(Exit.fail(err)),
            leftChunk => ZIO.succeed(Exit.succeed(leftChunk.map(left) -> DrainLeft))
          )
        case DrainRight =>
          pullRight.foldZIO(
            err => ZIO.succeed(Exit.fail(err)),
            rightChunk => ZIO.succeed(Exit.succeed(rightChunk.map(right) -> DrainRight))
          )
        case PullBoth =>
          pullLeft.unsome
            .zipPar(pullRight.unsome)
            .foldZIO(
              err => ZIO.succeed(Exit.fail(Some(err))),
              {
                case (Some(leftChunk), Some(rightChunk)) =>
                  if (leftChunk.isEmpty && rightChunk.isEmpty)
                    pull(PullBoth, pullLeft, pullRight)
                  else if (leftChunk.isEmpty)
                    pull(PullLeft(rightChunk), pullLeft, pullRight)
                  else if (rightChunk.isEmpty)
                    pull(PullRight(leftChunk), pullLeft, pullRight)
                  else
                    ZIO.succeed(Exit.succeed(zipWithChunks(leftChunk, rightChunk, both)))
                case (Some(leftChunk), None) =>
                  ZIO.succeed(Exit.succeed(leftChunk.map(left) -> DrainLeft))
                case (None, Some(rightChunk)) =>
                  ZIO.succeed(Exit.succeed(rightChunk.map(right) -> DrainRight))
                case (None, None) =>
                  ZIO.succeed(Exit.fail(None))
              }
            )
        case PullLeft(rightChunk) =>
          pullLeft.foldZIO(
            {
              case Some(err) => ZIO.succeed(Exit.fail(Some(err)))
              case None      => ZIO.succeed(Exit.succeed(rightChunk.map(right) -> DrainRight))
            },
            leftChunk =>
              if (leftChunk.isEmpty)
                pull(PullLeft(rightChunk), pullLeft, pullRight)
              else if (rightChunk.isEmpty)
                pull(PullRight(leftChunk), pullLeft, pullRight)
              else
                ZIO.succeed(Exit.succeed(zipWithChunks(leftChunk, rightChunk, both)))
          )
        case PullRight(leftChunk) =>
          pullRight.foldZIO(
            {
              case Some(err) => ZIO.succeed(Exit.fail(Some(err)))
              case None      => ZIO.succeed(Exit.succeed(leftChunk.map(left) -> DrainLeft))
            },
            rightChunk =>
              if (rightChunk.isEmpty)
                pull(PullRight(leftChunk), pullLeft, pullRight)
              else if (leftChunk.isEmpty)
                pull(PullLeft(rightChunk), pullLeft, pullRight)
              else
                ZIO.succeed(Exit.succeed(zipWithChunks(leftChunk, rightChunk, both)))
          )
      }

    def zipWithChunks(
      leftChunk: Chunk[A],
      rightChunk: Chunk[A2],
      f: (A, A2) => A3
    ): (Chunk[A3], State[A, A2]) =
      zipChunks(leftChunk, rightChunk, f) match {
        case (out, Left(leftChunk)) =>
          if (leftChunk.isEmpty)
            out -> PullBoth
          else
            out -> PullRight(leftChunk)
        case (out, Right(rightChunk)) =>
          if (rightChunk.isEmpty)
            out -> PullBoth
          else
            out -> PullLeft(rightChunk)
      }

    self.combineChunks[R1, E1, State[A, A2], A2, A3](that)(PullBoth)(pull)
  }

  /**
   * Zips the two streams so that when a value is emitted by either of the two
   * streams, it is combined with the latest value from the other stream to
   * produce a result.
   *
   * Once both streams have emitted a chunk, each element of a chunk that
   * arrives later is combined with the latest value of the other stream;
   * nothing is emitted before that. Both streams run concurrently, so the order
   * of the results depends on timing. The result ends when both streams have
   * ended, or as soon as one of them ends without having emitted an element.
   *
   * Note: tracking the latest value is done on a per-chunk basis. Only the last
   * element of a chunk becomes the latest value of its stream, so the other
   * elements are never paired with later values of the other stream.
   */
  def zipLatest[R1 <: R, E1 >: E, A2, A3](
    that: => ZStream[R1, E1, A2]
  )(implicit zippable: Zippable[A, A2], trace: Trace): ZStream[R1, E1, zippable.Out] =
    self.zipLatestWith(that)(zippable.zip(_, _))

  /**
   * Zips the two streams so that when a value is emitted by either of the two
   * streams, it is combined with the latest value from the other stream to
   * produce a result.
   *
   * Once both streams have emitted a chunk, each element of a chunk that
   * arrives later is combined with the latest value of the other stream;
   * nothing is emitted before that. Both streams run concurrently, so the order
   * of the results depends on timing. The result ends when both streams have
   * ended, or as soon as one of them ends without having emitted an element.
   *
   * Note: tracking the latest value is done on a per-chunk basis. Only the last
   * element of a chunk becomes the latest value of its stream, so the other
   * elements are never paired with later values of the other stream.
   */
  def zipLatestWith[R1 <: R, E1 >: E, A2, A3](
    that: => ZStream[R1, E1, A2]
  )(f: (A, A2) => A3)(implicit trace: Trace): ZStream[R1, E1, A3] = {
    def pullNonEmpty[R, E, O](pull: ZIO[R, Option[E], Chunk[O]]): ZIO[R, Option[E], Chunk[O]] =
      pull.flatMap(chunk => if (chunk.isEmpty) pullNonEmpty(pull) else Exit.succeed(chunk))

    ZStream.fromPull[R1, E1, A3] {
      for {
        left  <- self.toPull.map(pullNonEmpty(_))
        right <- that.toPull.map(pullNonEmpty(_))
        pull <- new ZStream(
                  ZChannel.unwrap {
                    left
                      .raceWith(right)(
                        (leftDone, rightFiber) => leftDone.zipWith(rightFiber.join)((_, _, true)),
                        (rightDone, leftFiber) => rightDone.zipWith(leftFiber.join)((r, l) => (l, r, false))
                      )
                      .fold[ZChannel[R1, Any, Any, Any, E1, Chunk[A3], Any]](
                        {
                          case Some(e) => ZChannel.fail(e)
                          case _       => ZChannel.unit
                        },
                        { case (l, r, leftFirst) =>
                          val latest = Ref.unsafe.make(l(l.size - 1) -> r(r.size - 1))(Unsafe)
                          (ZStream.fromChunk(
                            if (leftFirst) r.map(f(l(l.size - 1), _))
                            else l.map(f(_, r(r.size - 1)))
                          ) ++
                            ZStream
                              .repeatZIOOption(left)
                              .mergeEither(ZStream.repeatZIOOption(right))
                              .mapZIO {
                                case Left(leftChunk) =>
                                  latest.modify { case (_, rightLatest) =>
                                    (leftChunk.map(f(_, rightLatest)), (leftChunk(leftChunk.size - 1), rightLatest))
                                  }
                                case Right(rightChunk) =>
                                  latest.modify { case (leftLatest, _) =>
                                    (rightChunk.map(f(leftLatest, _)), (leftLatest, rightChunk(rightChunk.size - 1)))
                                  }
                              }
                              .flatMap(ZStream.fromChunk(_))).channel
                        }
                      )
                  }
                ).toPull

      } yield pull
    }
  }

  /**
   * Zips this stream with another point-wise, but keeps only the outputs of
   * this stream.
   *
   * The new stream will end when one of the sides ends.
   */
  def zipLeft[R1 <: R, E1 >: E, A2](that: => ZStream[R1, E1, A2])(implicit trace: Trace): ZStream[R1, E1, A] =
    zipWithChunks(that)((cl, cr) =>
      if (cl.size > cr.size)
        (cl.take(cr.size), Left(cl.drop(cr.size)))
      else
        (cl, Right(cr.drop(cl.size)))
    )

  /**
   * Zips this stream with another point-wise, but keeps only the outputs of the
   * other stream.
   *
   * The new stream will end when one of the sides ends.
   */
  def zipRight[R1 <: R, E1 >: E, A2](that: => ZStream[R1, E1, A2])(implicit trace: Trace): ZStream[R1, E1, A2] =
    zipWithChunks(that)((cl, cr) =>
      if (cl.size > cr.size)
        (cr, Left(cl.drop(cr.size)))
      else
        (cr.take(cl.size), Right(cr.drop(cl.size)))
    )

  /**
   * Zips this stream with another point-wise and applies the function to the
   * paired elements. Both streams are pulled concurrently.
   *
   * The new stream will end when one of the sides ends.
   *
   * {{{
   * val sums: ZStream[Any, Nothing, Int] =
   *   ZStream(1, 2, 3).zipWith(ZStream(10, 20, 30))(_ + _)
   * // emits 11, 22, 33
   * }}}
   */
  def zipWith[R1 <: R, E1 >: E, A2, A3](
    that: => ZStream[R1, E1, A2]
  )(f: (A, A2) => A3)(implicit trace: Trace): ZStream[R1, E1, A3] =
    zipWithChunks(that)(zipChunks(_, _, f))

  /**
   * Zips this stream with another chunk by chunk. The function `f` receives a
   * non-empty chunk from each side and returns the chunk to emit together with
   * the elements it did not use: `Left` with the rest of the left chunk or
   * `Right` with the rest of the right chunk. Those leftovers are passed to the
   * next call of `f`.
   *
   * The new stream will end when one of the sides ends.
   */
  def zipWithChunks[R1 <: R, E1 >: E, A1 >: A, A2, A3](
    that: => ZStream[R1, E1, A2]
  )(
    f: (Chunk[A1], Chunk[A2]) => (Chunk[A3], Either[Chunk[A1], Chunk[A2]])
  )(implicit trace: Trace): ZStream[R1, E1, A3] = {
    sealed trait State[+A1, +A2]
    case object PullBoth                                 extends State[Nothing, Nothing]
    final case class PullLeft[A2](rightChunk: Chunk[A2]) extends State[Nothing, A2]
    final case class PullRight[A1](leftChunk: Chunk[A1]) extends State[A1, Nothing]

    def pull(
      state: State[A1, A2],
      pullLeft: ZIO[R, Option[E], Chunk[A1]],
      pullRight: ZIO[R1, Option[E1], Chunk[A2]]
    ): ZIO[R1, Nothing, Exit[Option[E1], (Chunk[A3], State[A1, A2])]] =
      state match {
        case PullBoth =>
          pullLeft.unsome
            .zipPar(pullRight.unsome)
            .foldZIO(
              err => ZIO.succeed(Exit.fail(Some(err))),
              {
                case (Some(leftChunk), Some(rightChunk)) =>
                  if (leftChunk.isEmpty && rightChunk.isEmpty)
                    pull(PullBoth, pullLeft, pullRight)
                  else if (leftChunk.isEmpty)
                    pull(PullLeft(rightChunk), pullLeft, pullRight)
                  else if (rightChunk.isEmpty)
                    pull(PullRight(leftChunk), pullLeft, pullRight)
                  else
                    ZIO.succeed(Exit.succeed(zipWithChunks(leftChunk, rightChunk)))
                case _ => ZIO.succeed(Exit.fail(None))
              }
            )
        case PullLeft(rightChunk) =>
          pullLeft.foldZIO(
            err => ZIO.succeed(Exit.fail(err)),
            leftChunk =>
              if (leftChunk.isEmpty)
                pull(PullLeft(rightChunk), pullLeft, pullRight)
              else if (rightChunk.isEmpty)
                pull(PullRight(leftChunk), pullLeft, pullRight)
              else
                ZIO.succeed(Exit.succeed(zipWithChunks(leftChunk, rightChunk)))
          )
        case PullRight(leftChunk) =>
          pullRight.foldZIO(
            err => ZIO.succeed(Exit.fail(err)),
            rightChunk =>
              if (rightChunk.isEmpty)
                pull(PullRight(leftChunk), pullLeft, pullRight)
              else if (leftChunk.isEmpty)
                pull(PullLeft(rightChunk), pullLeft, pullRight)
              else
                ZIO.succeed(Exit.succeed(zipWithChunks(leftChunk, rightChunk)))
          )
      }

    def zipWithChunks(
      leftChunk: Chunk[A1],
      rightChunk: Chunk[A2]
    ): (Chunk[A3], State[A1, A2]) =
      f(leftChunk, rightChunk) match {
        case (out, Left(leftChunk)) =>
          if (leftChunk.isEmpty)
            out -> PullBoth
          else
            out -> PullRight(leftChunk)
        case (out, Right(rightChunk)) =>
          if (rightChunk.isEmpty)
            out -> PullBoth
          else
            out -> PullLeft(rightChunk)
      }

    self.combineChunks[R1, E1, State[A1, A2], A2, A3](that)(PullBoth)(pull)
  }

  /**
   * Zips this stream together with the index of elements, starting at 0.
   */
  def zipWithIndex(implicit trace: Trace): ZStream[R, E, (A, Long)] =
    mapAccum(0L)((index, a) => (index + 1, (a, index)))

  /**
   * Zips the two streams so that when a value is emitted by either of the two
   * streams, it is combined with the latest value from the other stream to
   * produce a result.
   *
   * Deprecated: use `zipLatestWith`, which this method calls.
   *
   * Note: tracking the latest value is done on a per-chunk basis. Only the last
   * element of a chunk becomes the latest value of its stream, so the other
   * elements are never paired with later values of the other stream.
   */
  @deprecated("use zipLatestWith", "2.0.3")
  def zipWithLatest[R1 <: R, E1 >: E, A2, A3](
    that: => ZStream[R1, E1, A2]
  )(f: (A, A2) => A3)(implicit trace: Trace): ZStream[R1, E1, A3] =
    zipLatestWith(that)(f)

  /**
   * Zips each element with the next element if present. The last element is
   * paired with `None`, so it is emitted only when the stream ends.
   */
  def zipWithNext(implicit trace: Trace): ZStream[R, E, (A, Option[A])] =
    self >>> ZPipeline.zipWithNext[A]

  /**
   * Zips each element with the previous element. Initially accompanied by
   * `None`.
   */
  def zipWithPrevious(implicit trace: Trace): ZStream[R, E, (Option[A], A)] =
    self >>> ZPipeline.zipWithPrevious

  /**
   * Zips each element with both the previous and next element. The first
   * element has `None` as its previous one and the last element `None` as its
   * next one.
   */
  def zipWithPreviousAndNext(implicit trace: Trace): ZStream[R, E, (Option[A], A, Option[A])] =
    self >>> ZPipeline.zipWithPreviousAndNext
}

/**
 * Constructors of [[ZStream]] values, and the types they use.
 *
 * The main entry points:
 *
 *   - from values and collections: `apply`, `succeed`, `fromIterable`,
 *     `fromChunk`, `fromChunks`, `range`
 *   - from effects: `fromZIO`, `fromZIOOption`, `repeatZIO`, `unwrap`
 *   - from queues and hubs: `fromQueue`, `fromHub`, `fromTQueue`
 *   - by unfolding a state: `iterate`, `unfold`, `unfoldZIO`, `paginate`,
 *     `paginateZIO`
 *   - over time: `tick`, `fromSchedule`, `repeatWithSchedule`
 *   - from resources: `acquireReleaseWith`, `scoped`, `unwrapScoped`
 *   - from callbacks: `async`, `asyncZIO`, `asyncScoped`
 *   - from any supported input: `from`, which picks the constructor from the
 *     type of its argument
 *   - from several streams: `concatAll`, `mergeAll`
 *
 * {{{
 * import zio._
 *
 * val numbers: ZStream[Any, Nothing, Int] = ZStream(1, 2, 3)
 * val squares: ZStream[Any, Nothing, Int] = ZStream.range(1, 4).map(n => n * n)
 *
 * val all: ZIO[Any, Nothing, Chunk[Int]] = (numbers ++ squares).runCollect
 * // Chunk(1, 2, 3, 1, 4, 9)
 * }}}
 *
 * @see
 *   [[https://zio.dev/reference/stream/zstream/creating-zio-streams/ Creating ZIO Streams]]
 */
object ZStream extends ZStreamPlatformSpecificConstructors {

  /**
   * The default chunk size used by the various combinators and constructors of
   * [[ZStream]].
   */
  final val DefaultChunkSize = 4096

  /**
   * Submerges the error case of an `Either` into the `ZStream`: emits the
   * values of the `Right` elements and fails with the value of the first
   * `Left`. Elements after the first `Left` are not emitted.
   */
  def absolve[R, E, O](xs: ZStream[R, E, Either[E, O]])(implicit trace: Trace): ZStream[R, E, O] = {
    lazy val loop: ZChannel[Any, E, Chunk[Either[E, O]], Any, E, Chunk[O], Any] = ZChannel.readWithCause(
      (in: Chunk[Either[E, O]]) => {
        val mapped = in.collectWhile { case Right(o) => o }
        if (mapped.size == in.size) ZChannel.write(mapped) *> loop
        else {
          val firstError = in(mapped.size).asInstanceOf[Left[E, O]]
          ZChannel.write(mapped) *> ZChannel.fail(firstError.value)
        }
      },
      (cause: Cause[E]) => ZChannel.refailCause(cause),
      ZChannel.unitChannelFn
    )

    xs.pipeThroughChannel(loop)
  }

  /**
   * Creates a single-element stream from a resource: runs `acquire`, emits the
   * acquired value, and runs `release` when the stream ends, whether it
   * succeeds, fails or is interrupted. A stream composed with `flatMap` runs
   * while the resource is open; a stream appended with `++` runs after
   * `release`. When `acquire` fails, the stream fails and `release` does not
   * run.
   *
   * {{{
   * import zio._
   *
   * final case class Connection(id: Int) {
   *   def close(): Unit = ()
   * }
   *
   * val rows: ZStream[Any, Nothing, Int] =
   *   ZStream
   *     .acquireReleaseWith(ZIO.succeed(Connection(7)))(c => ZIO.succeed(c.close()))
   *     .flatMap(c => ZStream(c.id * 10, c.id * 10 + 1))
   * // emits 70 and 71, then closes the connection
   * }}}
   *
   * @see
   *   [[https://zio.dev/reference/stream/zstream/resourceful-streams/ Resourceful Streams]]
   */
  def acquireReleaseWith[R, E, A](acquire: => ZIO[R, E, A])(release: A => URIO[R, Any])(implicit
    trace: Trace
  ): ZStream[R, E, A] =
    scoped[R](ZIO.acquireRelease(acquire)(release))

  /**
   * Like `acquireReleaseWith`, but `release` also receives the `Exit` with
   * which the stream ended: a failure when the stream fails, dies or is
   * interrupted.
   */
  def acquireReleaseExitWith[R, E, A](
    acquire: => ZIO[R, E, A]
  )(release: (A, Exit[Any, Any]) => URIO[R, Any])(implicit trace: Trace): ZStream[R, E, A] =
    scoped[R](ZIO.acquireReleaseExit(acquire)(release))

  /**
   * An infinite stream of random alphanumeric characters.
   */
  def alphanumeric(implicit trace: Trace): ZStream[Any, Nothing, Char] =
    ZStream.repeatZIO {
      val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
      Random.nextIntBounded(chars.length).map(chars.charAt)
    }

  /**
   * Creates a pure stream from a variable list of values, emitted in order.
   * `ZStream(1, 2, 3)` emits `1`, `2` and `3` in one chunk, then ends.
   */
  def apply[A](as: A*)(implicit trace: Trace): ZStream[Any, Nothing, A] = fromIterable(as)

  /**
   * Runs the specified stream on the blocking executor. Operators applied to
   * the returned stream (such as `map`, `mapZIO` or `flatMap`) also run on the
   * blocking executor while they process its elements. A stream appended with
   * `++` runs with the previous executor again, though its first effects can
   * still run on the blocking thread until the fiber yields or suspends.
   */
  def blocking[R, E, A](stream: => ZStream[R, E, A])(implicit trace: Trace): ZStream[R, E, A] =
    ZStream.unwrap(ZIO.blockingExecutor.map(executor => ZStream.suspend(stream.onExecutor(executor))))

  /**
   * Concatenates all of the streams in the chunk to one stream.
   */
  def concatAll[R, E, O](streams: => Chunk[ZStream[R, E, O]])(implicit trace: Trace): ZStream[R, E, O] =
    ZStream.suspend(streams.foldLeft[ZStream[R, E, O]](empty)(_ ++ _))

  /**
   * Prints the specified message to the console for debugging purposes.
   */
  def debug(value: => Any)(implicit trace: Trace): ZStream[Any, Nothing, Unit] =
    ZStream.fromZIO(ZIO.debug(value))

  /**
   * The stream that dies with the `ex`.
   */
  def die(ex: => Throwable)(implicit trace: Trace): ZStream[Any, Nothing, Nothing] =
    fromZIO(ZIO.die(ex))

  /**
   * The stream that dies with a `RuntimeException` whose message is `msg`.
   */
  def dieMessage(msg: => String)(implicit trace: Trace): ZStream[Any, Nothing, Nothing] =
    fromZIO(ZIO.dieMessage(msg))

  /**
   * The stream that emits the success value of the [[zio.Exit]] value `exit` as
   * its only element, or fails with the cause of `exit`.
   */
  @deprecated("use `ZStream.fromZIO` instead", "2.1.14")
  def done[E, A](exit: => Exit[E, A])(implicit trace: Trace): ZStream[Any, E, A] =
    fromZIO(exit)

  /**
   * The empty stream
   */
  def empty(implicit trace: Trace): ZStream[Any, Nothing, Nothing] =
    emptyStream

  /**
   * Accesses the whole environment of the stream.
   */
  def environment[R](implicit trace: Trace): ZStream[R, Nothing, ZEnvironment[R]] =
    fromZIO(ZIO.environment[R])

  /**
   * Accesses the environment of the stream.
   */
  def environmentWith[R]: EnvironmentWithPartiallyApplied[R] =
    new EnvironmentWithPartiallyApplied[R]

  /**
   * Accesses the environment of the stream in the context of an effect.
   */
  def environmentWithZIO[R]: EnvironmentWithZIOPartiallyApplied[R] =
    new EnvironmentWithZIOPartiallyApplied[R]

  /**
   * Accesses the environment of the stream in the context of a stream.
   */
  def environmentWithStream[R]: EnvironmentWithStreamPartiallyApplied[R] =
    new EnvironmentWithStreamPartiallyApplied[R]

  /**
   * Creates a stream that executes the specified effect but emits no elements.
   */
  def execute[R, E](zio: => ZIO[R, E, Any])(implicit trace: Trace): ZStream[R, E, Nothing] =
    ZStream.fromZIO(zio).drain

  /**
   * The stream that always fails with the `error`
   */
  def fail[E](error: => E)(implicit trace: Trace): ZStream[Any, E, Nothing] =
    fromZIO(ZIO.fail(error))

  /**
   * The stream that always fails with `cause`.
   */
  def failCause[E](cause: => Cause[E])(implicit trace: Trace): ZStream[Any, E, Nothing] =
    fromZIO(Exit.failCause(cause))

  /**
   * Creates a stream that emits a single unit value and runs `finalizer` when
   * the stream ends. A stream composed with `flatMap` runs before the
   * finalizer; a stream appended with `++` runs after it.
   */
  def finalizer[R](finalizer: => URIO[R, Any])(implicit trace: Trace): ZStream[R, Nothing, Any] =
    scoped[R](ZIO.addFinalizer(finalizer))

  /**
   * Creates a stream from `input`, with the constructor that an implicit
   * [[zio.stream.ZStream.ZStreamConstructor]] picks from the static type of
   * `input`. For example, an `Iterable` goes through `fromIterable`, a `ZIO`
   * through `fromZIO`, a `Queue` through `fromQueue` and a `Chunk` through
   * `fromChunk`; a value of any other type becomes a single-element stream.
   *
   * {{{
   * import zio._
   *
   * val fromList: ZStream[Any, Nothing, Int]     = ZStream.from(List(1, 2, 3))
   * val fromEffect: ZStream[Any, Nothing, Int]   = ZStream.from(ZIO.succeed(4))
   * val fromValue: ZStream[Any, Nothing, String] = ZStream.from("five")
   * }}}
   */
  def from[Input](
    input: => Input
  )(implicit constructor: ZStreamConstructor[Input], trace: Trace): constructor.Out =
    constructor.make(input)

  /**
   * Creates a stream from a [[zio.stream.ZChannel]]
   */
  def fromChannel[R, E, A](channel: ZChannel[R, Any, Any, Any, E, Chunk[A], Any]): ZStream[R, E, A] =
    new ZStream(channel)

  /**
   * Creates a stream from a [[zio.Chunk]] of values, emitted as one chunk. An
   * empty chunk gives an empty stream. `ZStream.fromChunk(Chunk(1, 2, 3))`
   * emits `1`, `2` and `3`, then ends.
   *
   * @param chunk
   *   a chunk of values
   * @return
   *   a finite stream of values
   */
  def fromChunk[O](chunk: => Chunk[O])(implicit trace: Trace): ZStream[Any, Nothing, O] =
    new ZStream(
      ZChannel.suspend {
        val chunk0 = chunk
        if (chunk0.isEmpty) ZChannel.unit else ZChannel.write(chunk0)
      }
    )

  /**
   * Creates a stream from a subscription to a hub.
   */
  def fromChunkHub[O](hub: => Hub[Chunk[O]])(implicit
    trace: Trace
  ): ZStream[Any, Nothing, O] =
    scoped(hub.subscribe).flatMap(queue => fromChunkQueue(queue))

  /**
   * Creates a stream from a subscription to a hub in the context of a scoped
   * effect. The scoped effect describes subscribing to receive messages from
   * the hub while the stream describes taking messages from the hub.
   */
  def fromChunkHubScoped[O](
    hub: => Hub[Chunk[O]]
  )(implicit trace: Trace): ZIO[Scope, Nothing, ZStream[Any, Nothing, O]] =
    ZIO.suspendSucceed(hub.subscribe).map(queue => fromChunkQueue(queue))

  /**
   * Creates a stream from a subscription to a hub.
   *
   * The hub will be shut down once the stream is closed.
   */
  def fromChunkHubWithShutdown[O](hub: => Hub[Chunk[O]])(implicit
    trace: Trace
  ): ZStream[Any, Nothing, O] =
    ZStream.suspend {
      val hub0 = hub
      fromChunkHub(hub0).ensuring(hub0.shutdown)
    }

  /**
   * Creates a stream from a subscription to a hub in the context of a scoped
   * effect. The scoped effect describes subscribing to receive messages from
   * the hub while the stream describes taking messages from the hub.
   *
   * The hub will be shut down once the stream is closed, or when the scope
   * closes, whichever happens first. It is shut down even when the stream is
   * never run.
   */
  def fromChunkHubScopedWithShutdown[O](
    hub: => Hub[Chunk[O]]
  )(implicit trace: Trace): ZIO[Scope, Nothing, ZStream[Any, Nothing, O]] =
    ZIO.suspendSucceed {
      val hub0 = hub
      // Added before subscribing, so the hub is shut down after the subscription is released
      ZIO.addFinalizer(hub0.shutdown) *> fromChunkHubScoped(hub0).map(_.ensuring(hub0.shutdown))
    }

  /**
   * Creates a stream from a queue of chunks, emitting the elements of each
   * chunk taken from the queue. The stream ends when the queue is shut down.
   */
  def fromChunkQueue[O](
    queue: => Dequeue[Chunk[O]]
  )(implicit trace: Trace): ZStream[Any, Nothing, O] =
    repeatZIOChunkOption {
      val queue0 = queue
      queue0.take
        .catchAllCause(c =>
          queue0.isShutdown.flatMap { down =>
            if (down && c.isInterrupted) Pull.end
            else Pull.failCause(c)
          }
        )
    }

  /**
   * Creates a stream from a queue of chunks, emitting the elements of each
   * chunk taken from the queue. The queue will be shutdown once the stream is
   * closed.
   */
  def fromChunkQueueWithShutdown[O](queue: => Dequeue[Chunk[O]])(implicit
    trace: Trace
  ): ZStream[Any, Nothing, O] =
    ZStream.suspend {
      val queue0 = queue
      fromChunkQueue(queue0).ensuring(queue0.shutdown)
    }

  /**
   * Creates a stream from an arbitrary number of chunks. Each non-empty chunk
   * is emitted as one chunk, in order; empty chunks are skipped.
   */
  def fromChunks[O](cs: Chunk[O]*)(implicit trace: Trace): ZStream[Any, Nothing, O] = {
    def loop(iterator: Iterator[Chunk[O]]): ZChannel[Any, Any, Any, Any, Nothing, Chunk[O], Any] = {
      var chunk: Chunk[O] = Chunk.empty
      while (chunk.isEmpty && iterator.hasNext) chunk = iterator.next()
      if (chunk.isEmpty) ZChannel.unit
      else ZChannel.write(chunk) *> loop(iterator)
    }

    new ZStream(ZChannel.suspend(loop(cs.iterator)))
  }

  /**
   * Creates a stream from a subscription to a hub. The stream subscribes when
   * it starts, so it receives only the values published after that, and it ends
   * when the hub is shut down. Each chunk holds at most `maxChunkSize` values.
   */
  def fromHub[A](
    hub: => Hub[A],
    maxChunkSize: => Int = DefaultChunkSize
  )(implicit trace: Trace): ZStream[Any, Nothing, A] =
    scoped(hub.subscribe).flatMap(queue => fromQueue(queue, maxChunkSize))

  /**
   * Creates a stream from a subscription to a hub in the context of a scoped
   * effect. The scoped effect describes subscribing to receive messages from
   * the hub while the stream describes taking messages from the hub.
   *
   * The stream receives the values published after the scoped effect has run,
   * including those published before the stream starts.
   */
  def fromHubScoped[A](
    hub: => Hub[A],
    maxChunkSize: => Int = DefaultChunkSize
  )(implicit trace: Trace): ZIO[Scope, Nothing, ZStream[Any, Nothing, A]] =
    ZIO.suspendSucceed(hub.subscribe.map(queue => fromQueueWithShutdown(queue, maxChunkSize)))

  /**
   * Creates a stream from a subscription to a hub.
   *
   * The hub will be shut down once the stream is closed.
   */
  def fromHubWithShutdown[A](
    hub: => Hub[A],
    maxChunkSize: => Int = DefaultChunkSize
  )(implicit trace: Trace): ZStream[Any, Nothing, A] =
    ZStream.suspend {
      val hub0 = hub
      fromHub(hub0, maxChunkSize).ensuring(hub0.shutdown)
    }

  /**
   * Creates a stream from a subscription to a hub in the context of a scoped
   * effect. The scoped effect describes subscribing to receive messages from
   * the hub while the stream describes taking messages from the hub.
   *
   * The hub will be shut down once the stream is closed, or when the scope
   * closes, whichever happens first. It is shut down even when the stream is
   * never run.
   */
  def fromHubScopedWithShutdown[A](
    hub: => Hub[A],
    maxChunkSize: => Int = DefaultChunkSize
  )(implicit trace: Trace): ZIO[Scope, Nothing, ZStream[Any, Nothing, A]] =
    ZIO.suspendSucceed {
      val hub0 = hub
      // Added before subscribing, so the hub is shut down after the subscription is released
      ZIO.addFinalizer(hub0.shutdown) *> fromHubScoped(hub0, maxChunkSize).map(_.ensuring(hub0.shutdown))
    }

  /**
   * Creates a stream from a `java.io.InputStream`, reading at most `chunkSize`
   * bytes per chunk. The stream ends when the input stream returns end of
   * input, and it does not close the input stream.
   */
  def fromInputStream(
    is: => InputStream,
    chunkSize: => Int = ZStream.DefaultChunkSize
  )(implicit trace: Trace): ZStream[Any, IOException, Byte] =
    ZStream.suspend {
      val is0        = is
      val chunkSize0 = chunkSize
      val bufArray   = Array.ofDim[Byte](chunkSize0) // Reusable

      ZStream.repeatZIOChunkOption {
        ZIO.suspend { // is0.available can throw an IOException, so we need to use `suspend`
          if (is0.available() > 0) {
            // Non-blocking read since data is available
            Exit.succeed(is0.read(bufArray))
          } else {
            // No bytes are immediately available, so the read will block
            ZIO.attemptBlockingInterrupt(is0.read(bufArray))
          }
        }
          .refineToOrDie[IOException]
          .asSomeError
          .flatMap {
            case -1 =>
              Exit.failNone
            case 0 =>
              Exit.emptyChunk
            case bytesRead =>
              val arr = bufArray.take(bytesRead) // We must make a copy!
              Exit.succeed(Chunk.fromArray(arr))
          }
      }
    }

  /**
   * Creates a stream from a `java.io.InputStream`. Closes the input stream when
   * the stream ends, whether it succeeds, fails or is interrupted.
   */
  def fromInputStreamZIO[R](
    is: => ZIO[R, IOException, InputStream],
    chunkSize: => Int = ZStream.DefaultChunkSize
  )(implicit trace: Trace): ZStream[R, IOException, Byte] =
    fromInputStreamScoped[R](ZIO.acquireRelease(is)(is => ZIO.succeed(is.close())), chunkSize)

  /**
   * Creates a stream from a scoped `java.io.InputStream` value.
   */
  def fromInputStreamScoped[R](
    is: => ZIO[Scope with R, IOException, InputStream],
    chunkSize: => Int = ZStream.DefaultChunkSize
  )(implicit trace: Trace): ZStream[R, IOException, Byte] =
    ZStream.scoped[R](is).flatMap(fromInputStream(_, chunkSize))

  /**
   * Creates a stream from an iterable collection of values, emitted in
   * iteration order. A [[zio.Chunk]] is emitted as one chunk; other collections
   * are emitted in chunks of at most `DefaultChunkSize` values.
   * `ZStream.fromIterable(List(1, 2, 3))` emits `1`, `2` and `3`.
   */
  def fromIterable[O](as: => Iterable[O])(implicit trace: Trace): ZStream[Any, Nothing, O] =
    fromIterable(as, DefaultChunkSize)

  /**
   * Creates a stream from an iterable collection of values, emitted in
   * iteration order in chunks of at most `chunkSize` values. A [[zio.Chunk]] is
   * emitted as one chunk, whatever the `chunkSize`.
   */
  def fromIterable[O](as: => Iterable[O], chunkSize: => Int)(implicit trace: Trace): ZStream[Any, Nothing, O] =
    ZStream.suspend {
      as match {
        case chunk: Chunk[O]       => ZStream.fromChunk(chunk)
        case iterable: Iterable[O] => ZStream.fromIteratorSucceed(iterable.iterator, chunkSize)
      }
    }

  /**
   * Creates a stream from an effect producing a value of type `Iterable[O]`,
   * emitting the elements of the collection. The stream fails when the effect
   * fails.
   */
  def fromIterableZIO[R, E, O](iterable: => ZIO[R, E, Iterable[O]])(implicit trace: Trace): ZStream[R, E, O] =
    fromIterableZIO(iterable, DefaultChunkSize)

  /**
   * Creates a stream from an effect producing a value of type `Iterable[O]`,
   * emitting the elements of the collection in chunks of at most `chunkSize`
   * values (a [[zio.Chunk]] is emitted as one chunk). The stream fails when the
   * effect fails.
   */
  def fromIterableZIO[R, E, O](iterable: => ZIO[R, E, Iterable[O]], chunkSize: => Int)(implicit
    trace: Trace
  ): ZStream[R, E, O] =
    ZStream.unwrap(iterable.map(fromIterable(_, chunkSize)))

  /**
   * Creates a stream from an iterator, reading at most `maxChunkSize` elements
   * per chunk. An exception thrown by `hasNext` or `next` fails the stream.
   */
  def fromIterator[A](iterator: => Iterator[A], maxChunkSize: => Int = DefaultChunkSize)(implicit
    trace: Trace
  ): ZStream[Any, Throwable, A] = {
    // Each `try` fails the stream with a non-fatal exception thrown while making
    // or reading the iterator. The stream dies with a `VirtualMachineError`.
    def writeOneByOne(it: Iterator[A]): ZChannel[Any, Any, Any, Any, Throwable, Chunk[A], Any] =
      try {
        if (it.hasNext) ZChannel.write(Chunk.single(it.next())) *> writeOneByOne(it)
        else ZChannel.unit
      } catch {
        case t if nonFatal(t) => ZChannel.fail(t)
      }

    def writeChunks(it: Iterator[A], maxChunkSize0: Int): ZChannel[Any, Any, Any, Any, Throwable, Chunk[A], Any] = {
      val builder = ChunkBuilder.make[A](maxChunkSize0)

      // Without any effect, a stream can write 32 chunks before its fiber checks for an interruption. That's too long
      // with big chunks and a slow iterator, so this effect makes the fiber check after each of them.
      // With only `Exit.unit`, the stream would read one more chunk before it stops.
      val checkInterruption = ZChannel.fromZIO(ZIO.suspendSucceed(Exit.unit))

      def loop(): ZChannel[Any, Any, Any, Any, Throwable, Chunk[A], Any] =
        try {
          builder.clear()
          var count = 0
          while (count < maxChunkSize0 && it.hasNext) {
            builder += it.next()
            count += 1
          }
          if (count > 32) ZChannel.write(builder.result()) *> checkInterruption *> loop()
          else if (count > 0) ZChannel.write(builder.result()) *> loop()
          else ZChannel.unit
        } catch {
          case t if nonFatal(t) => ZChannel.fail(t)
        }

      loop()
    }

    new ZStream(
      ZChannel.suspend {
        val maxChunkSize0 = maxChunkSize
        try {
          val it = iterator
          if (maxChunkSize0 == 1) writeOneByOne(it) else writeChunks(it, maxChunkSize0)
        } catch {
          case t if nonFatal(t) => ZChannel.fail(t)
        }
      }
    )
  }

  /**
   * Creates a stream from a scoped iterator
   */
  def fromIteratorScoped[R, A](
    iterator: => ZIO[Scope with R, Throwable, Iterator[A]],
    maxChunkSize: => Int = DefaultChunkSize
  )(implicit
    trace: Trace
  ): ZStream[R, Throwable, A] =
    scoped[R](iterator).flatMap(fromIterator(_, maxChunkSize))

  /**
   * Creates a stream from an iterator that does not throw, reading at most
   * `maxChunkSize` elements per chunk. An exception thrown by the iterator
   * makes the stream die.
   */
  def fromIteratorSucceed[A](iterator: => Iterator[A], maxChunkSize: => Int = DefaultChunkSize)(implicit
    trace: Trace
  ): ZStream[Any, Nothing, A] = {
    def writeOneByOne(iterator: Iterator[A]): ZChannel[Any, Any, Any, Any, Nothing, Chunk[A], Any] =
      if (iterator.hasNext)
        ZChannel.write(Chunk.single(iterator.next())) *> writeOneByOne(iterator)
      else
        ZChannel.unit

    def writeChunks(iterator: Iterator[A], maxChunkSize0: Int): ZChannel[Any, Any, Any, Any, Nothing, Chunk[A], Any] = {
      val builder = ChunkBuilder.make[A](maxChunkSize0)

      def loop(iterator: Iterator[A]): ZChannel[Any, Any, Any, Any, Nothing, Chunk[A], Any] = {
        builder.clear()
        var count = 0
        while (count < maxChunkSize0 && iterator.hasNext) {
          builder += iterator.next()
          count += 1
        }

        if (count > 0)
          ZChannel.write(builder.result()) *> loop(iterator)
        else
          ZChannel.unit
      }

      loop(iterator)
    }

    ZStream.fromChannel {
      ZChannel.suspend {
        val maxChunkSize0 = maxChunkSize

        if (maxChunkSize0 == 1)
          writeOneByOne(iterator)
        else
          writeChunks(iterator, maxChunkSize0)
      }
    }
  }

  /**
   * Creates a stream from an iterator that may potentially throw exceptions
   */
  def fromIteratorZIO[R, A](iterator: => ZIO[R, Throwable, Iterator[A]])(implicit
    trace: Trace
  ): ZStream[R, Throwable, A] =
    fromIteratorZIO(iterator, DefaultChunkSize)

  /**
   * Creates a stream from an iterator that may potentially throw exceptions
   */
  def fromIteratorZIO[R, A](
    iterator: => ZIO[R, Throwable, Iterator[A]],
    chunkSize: Int
  )(implicit trace: Trace): ZStream[R, Throwable, A] =
    unwrap(iterator.map(fromIterator(_, chunkSize)))

  /**
   * Creates a stream from a Java iterator that may throw exceptions
   */
  def fromJavaIterator[A](iterator: => java.util.Iterator[A])(implicit trace: Trace): ZStream[Any, Throwable, A] =
    fromJavaIterator(iterator, DefaultChunkSize)

  /**
   * Creates a stream from a Java iterator that may throw exceptions
   */
  def fromJavaIterator[A](
    iterator: => java.util.Iterator[A],
    chunkSize: Int
  )(implicit trace: Trace): ZStream[Any, Throwable, A] =
    fromIterator(
      {
        val it = iterator // Scala 2.13 scala.collection.Iterator has `iterator` in local scope
        new Iterator[A] {
          def next(): A        = it.next
          def hasNext: Boolean = it.hasNext
        }
      },
      chunkSize
    )

  /**
   * Creates a stream from a scoped iterator
   */
  def fromJavaIteratorScoped[R, A](iterator: => ZIO[Scope with R, Throwable, java.util.Iterator[A]])(implicit
    trace: Trace
  ): ZStream[R, Throwable, A] =
    fromJavaIteratorScoped[R, A](iterator, DefaultChunkSize)

  /**
   * Creates a stream from a scoped iterator
   */
  def fromJavaIteratorScoped[R, A](
    iterator: => ZIO[Scope with R, Throwable, java.util.Iterator[A]],
    chunkSize: Int
  )(implicit
    trace: Trace
  ): ZStream[R, Throwable, A] =
    scoped[R](iterator).flatMap(fromJavaIterator(_, chunkSize))

  /**
   * Creates a stream from a Java iterator
   */
  def fromJavaIteratorSucceed[A](iterator: => java.util.Iterator[A])(implicit trace: Trace): ZStream[Any, Nothing, A] =
    fromJavaIteratorSucceed(iterator, DefaultChunkSize)

  /**
   * Creates a stream from a Java iterator
   */
  def fromJavaIteratorSucceed[A](
    iterator: => java.util.Iterator[A],
    chunkSize: Int
  )(implicit trace: Trace): ZStream[Any, Nothing, A] =
    fromIteratorSucceed(
      {
        val it = iterator // Scala 2.13 scala.collection.Iterator has `iterator` in local scope
        new Iterator[A] {
          def next(): A        = it.next
          def hasNext: Boolean = it.hasNext
        }
      },
      chunkSize
    )

  /**
   * Creates a stream from a Java iterator that may potentially throw exceptions
   */
  def fromJavaIteratorZIO[R, A](iterator: => ZIO[R, Throwable, java.util.Iterator[A]])(implicit
    trace: Trace
  ): ZStream[R, Throwable, A] =
    fromJavaIteratorZIO(iterator, DefaultChunkSize)

  /**
   * Creates a stream from a Java iterator that may potentially throw exceptions
   */
  def fromJavaIteratorZIO[R, A](
    iterator: => ZIO[R, Throwable, java.util.Iterator[A]],
    chunkSize: Int
  )(implicit trace: Trace): ZStream[R, Throwable, A] =
    unwrap(iterator.map(fromJavaIterator(_, chunkSize)))

  /**
   * Creates a stream from a ZIO effect that pulls elements from another stream.
   * See `toPull` for reference
   */
  def fromPull[R, E, A](zio: ZIO[Scope with R, Nothing, ZIO[R, Option[E], Chunk[A]]])(implicit
    trace: Trace
  ): ZStream[R, E, A] =
    ZStream.unwrapScoped[R](zio.map(pull => repeatZIOChunkOption(pull)))

  /**
   * Creates a stream from a queue of values. Each pull waits until the queue
   * holds at least one value, then takes up to `maxChunkSize` values. The
   * stream ends when the queue is shut down; values still in the queue at that
   * point are not emitted. The stream does not shut down the queue (see
   * `fromQueueWithShutdown`).
   *
   * {{{
   * import zio._
   *
   * val firstTwo: ZIO[Any, Nothing, Chunk[Int]] =
   *   for {
   *     queue <- Queue.unbounded[Int]
   *     _     <- queue.offerAll(List(1, 2, 3))
   *     taken <- ZStream.fromQueue(queue).take(2).runCollect
   *   } yield taken
   * // Chunk(1, 2)
   * }}}
   *
   * @param maxChunkSize
   *   Maximum number of queued elements to put in one chunk in the stream
   */
  def fromQueue[O](
    queue: => Dequeue[O],
    maxChunkSize: => Int = DefaultChunkSize
  )(implicit trace: Trace): ZStream[Any, Nothing, O] =
    repeatZIOChunkOption {
      val queue0 = queue
      queue0
        .takeBetween(1, maxChunkSize)
        .catchAllCause(c =>
          queue0.isShutdown.flatMap { down =>
            if (down && c.isInterrupted) Pull.end
            else Pull.failCause(c)
          }
        )
    }

  /**
   * Creates a stream from a queue of values. The queue will be shutdown once
   * the stream is closed.
   *
   * @param maxChunkSize
   *   Maximum number of queued elements to put in one chunk in the stream
   */
  def fromQueueWithShutdown[O](
    queue: => Dequeue[O],
    maxChunkSize: => Int = DefaultChunkSize
  )(implicit trace: Trace): ZStream[Any, Nothing, O] =
    ZStream.suspend {
      val queue0 = queue
      fromQueue(queue0, maxChunkSize).ensuring(queue0.shutdown)
    }

  /**
   * Creates a stream from a [[zio.Schedule]] that does not require any further
   * input. At each step the stream waits for the delay of the schedule, then
   * emits the output of the schedule; it ends when the schedule is done.
   * `ZStream.fromSchedule(Schedule.recurs(3))` emits `0`, `1` and `2`.
   */
  def fromSchedule[R, A](schedule: => Schedule[R, Any, A])(implicit
    trace: Trace
  ): ZStream[R, Nothing, A] =
    ZStream.suspend {
      val driver = schedule.unsafe.driver(trace, Unsafe)
      repeatZIOOption(driver.next(()))
    }

  /**
   * Creates a stream from a [[zio.stm.TPriorityQueue]] of values, emitting each
   * value taken from the queue in its own chunk.
   */
  def fromTPriorityQueue[A](queue: => TPriorityQueue[A])(implicit trace: Trace): ZStream[Any, Nothing, A] =
    repeatZIOChunk(queue.take.map(Chunk.single(_)).commit)

  /**
   * Creates a stream from a [[zio.stm.TQueue]] of values, emitting each value
   * taken from the queue in its own chunk.
   */
  def fromTQueue[A](queue: => TDequeue[A])(implicit trace: Trace): ZStream[Any, Nothing, A] =
    repeatZIOChunk(queue.take.map(Chunk.single(_)).commit)

  /**
   * Creates a single-element stream from an effect producing a value of type
   * `A`: the stream emits the success value of the effect, or fails with its
   * error. `ZStream.fromZIO(ZIO.succeed(4))` emits `4`, then ends.
   */
  def fromZIO[R, E, A](fa: => ZIO[R, E, A])(implicit trace: Trace): ZStream[R, E, A] =
    new ZStream(
      ZChannel.unwrap(
        fa.fold(
          e => ZChannel.fail(e),
          a => ZChannel.write(Chunk.single(a))
        )
      )
    )

  /**
   * Creates a stream from an effect producing a value of type `A` or an empty
   * Stream: the stream emits the success value of the effect, ends without
   * elements when the effect fails with `None`, and fails with `e` when the
   * effect fails with `Some(e)`.
   */
  def fromZIOOption[R, E, A](fa: => ZIO[R, Option[E], A])(implicit trace: Trace): ZStream[R, E, A] =
    new ZStream(
      ZChannel.unwrap(
        fa.fold(
          {
            case Some(e) => ZChannel.fail(e)
            case _       => ZChannel.unit
          },
          a => ZChannel.write(Chunk.single(a))
        )
      )
    )

  /**
   * The infinite stream of iterative function application: a, f(a), f(f(a)),
   * f(f(f(a))), ... `ZStream.iterate(1)(_ * 2).take(5)` emits `1`, `2`, `4`,
   * `8` and `16`.
   */
  def iterate[A](a: => A)(f: A => A)(implicit trace: Trace): ZStream[Any, Nothing, A] = {
    def loop(a: A): ZChannel[Any, Any, Any, Any, Nothing, Chunk[A], Any] = {
      val next = f(a)
      ZChannel.write(Chunk.single(a)) *> loop(next)
    }

    new ZStream(ZChannel.suspend(loop(a)))
  }

  /**
   * Logs the specified message at the current log level.
   */
  def log(message: => String)(implicit trace: Trace): ZStream[Any, Nothing, Unit] =
    ZStream.fromZIO(ZIO.log(message))

  /**
   * Annotates each log in streams composed after this with the specified log
   * annotation. It applies to streams composed with `flatMap` (or `*>`); a
   * stream appended with `++` does not see the annotation.
   */
  def logAnnotate(key: => String, value: => String)(implicit
    trace: Trace
  ): ZStream[Any, Nothing, Unit] =
    logAnnotate(LogAnnotation(key, value))

  /**
   * Annotates each log in streams composed after this with the specified log
   * annotation. It applies to streams composed with `flatMap` (or `*>`); a
   * stream appended with `++` does not see the annotation.
   */
  def logAnnotate(annotation: => LogAnnotation, annotations: LogAnnotation*)(implicit
    trace: Trace
  ): ZStream[Any, Nothing, Unit] =
    logAnnotate(Set(annotation) ++ annotations.toSet)

  /**
   * Annotates each log in streams composed after this with the specified log
   * annotation. It applies to streams composed with `flatMap` (or `*>`); a
   * stream appended with `++` does not see the annotation.
   */
  def logAnnotate(annotations: => Set[LogAnnotation])(implicit
    trace: Trace
  ): ZStream[Any, Nothing, Unit] =
    ZStream.scoped(ZIO.logAnnotateScoped(annotations))

  /**
   * Retrieves the log annotations associated with the current scope.
   */
  def logAnnotations(implicit trace: Trace): ZStream[Any, Nothing, Map[String, String]] =
    ZStream.fromZIO(FiberRef.currentLogAnnotations.get)

  /**
   * Logs the specified message at the debug log level.
   */
  def logDebug(message: => String)(implicit trace: Trace): ZStream[Any, Nothing, Unit] =
    ZStream.fromZIO(ZIO.logDebug(message))

  /**
   * Logs the specified message at the error log level.
   */
  def logError(message: => String)(implicit trace: Trace): ZStream[Any, Nothing, Unit] =
    ZStream.fromZIO(ZIO.logError(message))

  /**
   * Logs the specified cause as an error.
   */
  def logErrorCause(cause: => Cause[Any])(implicit trace: Trace): ZStream[Any, Nothing, Unit] =
    ZStream.fromZIO(ZIO.logErrorCause(cause))

  /**
   * Logs the specified message at the fatal log level.
   */
  def logFatal(message: => String)(implicit trace: Trace): ZStream[Any, Nothing, Unit] =
    ZStream.fromZIO(ZIO.logFatal(message))

  /**
   * Logs the specified message at the informational log level.
   */
  def logInfo(message: => String)(implicit trace: Trace): ZStream[Any, Nothing, Unit] =
    ZStream.fromZIO(ZIO.logInfo(message))

  /**
   * Sets the log level for streams composed after this with `flatMap` (or
   * `*>`). A stream appended with `++` uses the previous log level.
   */
  def logLevel(level: LogLevel)(implicit trace: Trace): ZStream[Any, Nothing, Unit] =
    ZStream.scoped(ZIO.logLevelScoped(level))

  /**
   * Adjusts the label for the logging span for streams composed after this with
   * `flatMap` (or `*>`). A stream appended with `++` is not in the span.
   */
  def logSpan(label: => String)(implicit trace: Trace): ZStream[Any, Nothing, Unit] =
    ZStream.scoped(ZIO.logSpanScoped(label))

  /**
   * Logs the specified message at the trace log level.
   */
  def logTrace(message: => String)(implicit trace: Trace): ZStream[Any, Nothing, Unit] =
    ZStream.fromZIO(ZIO.logTrace(message))

  /**
   * Logs the specified message at the warning log level.
   */
  def logWarning(message: => String)(implicit trace: Trace): ZStream[Any, Nothing, Unit] =
    ZStream.fromZIO(ZIO.logWarning(message))

  /**
   * Creates a single-valued stream from a scoped resource. The resource is
   * acquired when the stream starts and released when the stream ends, after
   * the streams composed with `flatMap` and before a stream appended with `++`.
   *
   * {{{
   * import zio._
   *
   * val lines: ZStream[Any, Throwable, String] =
   *   ZStream
   *     .scoped(ZIO.fromAutoCloseable(ZIO.attempt(scala.io.Source.fromString("a\nb"))))
   *     .flatMap(source => ZStream.fromIterator(source.getLines()))
   * // emits "a" and "b", then closes the source
   * }}}
   *
   * @see
   *   [[https://zio.dev/reference/stream/zstream/resourceful-streams/ Resourceful Streams]]
   */
  def scoped[R]: ScopedPartiallyApplied[R] =
    new ScopedPartiallyApplied[R]

  /**
   * Creates a single-valued stream from a scoped resource
   */
  def scopedWith[R, E, A](f: Scope => ZIO[R, E, A])(implicit trace: Trace): ZStream[R, E, A] =
    new ZStream(ZChannel.scopedWith(scope => f(scope).map(Chunk.single)))

  /**
   * Merges a variable list of streams in a non-deterministic fashion. Up to `n`
   * streams may be consumed in parallel and up to `outputBuffer` chunks may be
   * buffered by this operator. The merged stream fails when one of the streams
   * fails.
   *
   * `ZStream.mergeAll(2)(ZStream(1, 2), ZStream(3, 4))` emits `1`, `2`, `3` and
   * `4`, with the elements of the two streams interleaved in no fixed order.
   * With `n = 1` the streams run one after the other.
   */
  def mergeAll[R, E, O](n: => Int, outputBuffer: => Int = 16)(
    streams: ZStream[R, E, O]*
  )(implicit trace: Trace): ZStream[R, E, O] =
    fromIterable(streams).flattenPar(n, outputBuffer)

  /**
   * Like [[mergeAll]], but runs all streams concurrently.
   */
  def mergeAllUnbounded[R, E, O](outputBuffer: => Int = 16)(
    streams: ZStream[R, E, O]*
  )(implicit trace: Trace): ZStream[R, E, O] = mergeAll(Int.MaxValue, outputBuffer)(streams: _*)

  /**
   * The stream that never produces any value or fails with any error.
   */
  def never(implicit trace: Trace): ZStream[Any, Nothing, Nothing] =
    ZStream.fromZIO(ZIO.never)

  /**
   * Like [[unfold]], but allows the emission of values to end one step further
   * than the unfolding of the state. This is useful for embedding paginated
   * APIs, hence the name. `f` returns the value to emit and the next state; the
   * stream ends after emitting a value whose next state is `None`.
   * `ZStream.paginate(0)(s => (s, if (s < 3) Some(s + 1) else None))` emits
   * `0`, `1`, `2` and `3`.
   */
  def paginate[R, E, A, S](s: => S)(f: S => (A, Option[S]))(implicit trace: Trace): ZStream[Any, Nothing, A] = {
    def loop(s: S): ZChannel[Any, Any, Any, Any, Nothing, Chunk[A], Any] =
      f(s) match {
        case (a, Some(s)) => ZChannel.write(Chunk.single(a)) *> loop(s)
        case (a, _)       => ZChannel.write(Chunk.single(a))
      }

    new ZStream(ZChannel.suspend(loop(s)))
  }

  /**
   * Like [[unfoldChunk]], but allows the emission of values to end one step
   * further than the unfolding of the state. This is useful for embedding
   * paginated APIs, hence the name.
   */
  def paginateChunk[A, S](
    s: => S
  )(f: S => (Chunk[A], Option[S]))(implicit trace: Trace): ZStream[Any, Nothing, A] = {
    def loop(s: S): ZChannel[Any, Any, Any, Any, Nothing, Chunk[A], Any] =
      f(s) match {
        case (as, Some(s)) => ZChannel.write(as) *> loop(s)
        case (as, _)       => ZChannel.write(as)
      }

    new ZStream(ZChannel.suspend(loop(s)))
  }

  /**
   * Like [[unfoldChunkZIO]], but allows the emission of values to end one step
   * further than the unfolding of the state. This is useful for embedding
   * paginated APIs, hence the name.
   */
  def paginateChunkZIO[R, E, A, S](
    s: => S
  )(f: S => ZIO[R, E, (Chunk[A], Option[S])])(implicit trace: Trace): ZStream[R, E, A] = {
    def loop(s: S): ZChannel[R, Any, Any, Any, E, Chunk[A], Any] =
      ZChannel.unwrap {
        f(s).map {
          case (as, Some(s)) => ZChannel.write(as) *> loop(s)
          case (as, _)       => ZChannel.write(as)
        }
      }

    new ZStream(ZChannel.suspend(loop(s)))
  }

  /**
   * Provides `stream` with the services `ROut` built by `layer`. The resulting
   * stream needs the input of the layer (`RIn`) and the rest of the environment
   * of `stream` (`RIn2`), and fails when building the layer fails.
   */
  def provideLayer[RIn, E, ROut, RIn2, ROut2](layer: ZLayer[RIn, E, ROut])(
    stream: => ZStream[ROut with RIn2, E, ROut2]
  )(implicit
    ev: EnvironmentTag[RIn2],
    tag: EnvironmentTag[ROut],
    trace: Trace
  ): ZStream[RIn with RIn2, E, ROut2] =
    ZStream.suspend(stream.provideSomeLayer[RIn with RIn2](ZLayer.environment[RIn2] <*> layer))

  /**
   * Like [[unfoldZIO]], but allows the emission of values to end one step
   * further than the unfolding of the state. This is useful for embedding
   * paginated APIs, hence the name.
   */
  def paginateZIO[R, E, A, S](s: => S)(f: S => ZIO[R, E, (A, Option[S])])(implicit
    trace: Trace
  ): ZStream[R, E, A] = {
    def loop(s: S): ZChannel[R, Any, Any, Any, E, Chunk[A], Any] =
      ZChannel.unwrap {
        f(s).map {
          case (a, Some(s)) => ZChannel.write(Chunk.single(a)) *> loop(s)
          case (a, _)       => ZChannel.write(Chunk.single(a))
        }
      }

    new ZStream(ZChannel.suspend(loop(s)))
  }

  /**
   * Constructs a stream from a range of integers (lower bound included, upper
   * bound not included), in chunks of at most `chunkSize` values.
   * `ZStream.range(1, 5)` emits `1`, `2`, `3` and `4`, and `ZStream.range(5,
   * 1)` is empty.
   */
  def range(min: => Int, max: => Int, chunkSize: => Int = DefaultChunkSize)(implicit
    trace: Trace
  ): ZStream[Any, Nothing, Int] =
    ZStream.suspend {
      def go(min: Int, max: Int, chunkSize: Int): ZChannel[Any, Any, Any, Any, Nothing, Chunk[Int], Any] = {
        val remaining = max.toLong - min.toLong

        if (remaining > chunkSize)
          ZChannel.write(Chunk.fromArray(Array.range(min, min + chunkSize))) *> go(min + chunkSize, max, chunkSize)
        else {
          ZChannel.write(Chunk.fromArray(Array.range(min, max)))
        }
      }

      new ZStream(go(min, max, chunkSize))
    }

  /**
   * Repeats the provided value infinitely.
   */
  def repeat[A](a: => A)(implicit trace: Trace): ZStream[Any, Nothing, A] =
    new ZStream(
      ZChannel.suspend {
        val a0 = a
        val v  = Chunk.single(a0)
        ZChannel.write(v).repeated
      }
    )

  /**
   * Repeats the value using the provided schedule: emits `a` once, then once
   * more at each step of the schedule. `ZStream.repeatWithSchedule("ping",
   * Schedule.recurs(2))` emits `"ping"` three times.
   */
  def repeatWithSchedule[R, A](a: => A, schedule: => Schedule[R, A, _])(implicit
    trace: Trace
  ): ZStream[R, Nothing, A] =
    repeatZIOWithSchedule(ZIO.succeed(a), schedule)

  /**
   * Creates a stream from an effect producing a value of type `A` which repeats
   * until it fails: the stream emits each result of `fa` and fails with the
   * first error of `fa`. `ZStream.repeatZIO(Random.nextInt).take(3)` emits
   * three random numbers.
   */
  def repeatZIO[R, E, A](fa: => ZIO[R, E, A])(implicit trace: Trace): ZStream[R, E, A] =
    repeatValues(fa)(ZIO.failFn)

  /**
   * Creates a stream from an effect producing chunks of `A` values which
   * repeats until it fails: the stream emits the elements of each chunk and
   * fails with the first error of `fa`.
   */
  def repeatZIOChunk[R, E, A](fa: => ZIO[R, E, Chunk[A]])(implicit trace: Trace): ZStream[R, E, A] =
    repeatChunks(fa)(ZIO.failFn)

  /**
   * Creates a stream from an effect producing chunks of `A` values until it
   * fails with None.
   */
  def repeatZIOChunkOption[R, E, A](
    fa: => ZIO[R, Option[E], Chunk[A]]
  )(implicit trace: Trace): ZStream[R, E, A] =
    repeatChunks(fa)(failOrEndOnNone)

  /**
   * Creates a stream from an effect producing values of type `A` until it fails
   * with None.
   */
  def repeatZIOOption[R, E, A](fa: => ZIO[R, Option[E], A])(implicit trace: Trace): ZStream[R, E, A] =
    repeatValues(fa)(failOrEndOnNone)

  /**
   * The loop of `repeatZIO` and `repeatZIOOption`: each pull runs `fa` once and
   * emits its value. `onFailure` turns a failure of `fa` into the stream's
   * failure or its end.
   */
  private def repeatValues[R, E, E1, A](fa: => ZIO[R, E1, A])(
    onFailure: E1 => ZIO[Any, E, ZChannel[Any, Any, Any, Any, Nothing, Nothing, Any]]
  )(implicit trace: Trace): ZStream[R, E, A] =
    new ZStream(
      ZChannel.suspend {
        val fa0 = fa
        // `ZChannel.unwrap` takes its effect by name and evaluates it every time `loop` runs, so `pull` is a val to
        // build that effect once per run instead of once per pull. Both are lazy because each refers to the other.
        lazy val pull: ZIO[R, E, ZChannel[R, Any, Any, Any, E, Chunk[A], Any]] =
          fa0.foldZIO(onFailure, a => Exit.succeed(ZChannel.write(Chunk.single(a)) *> loop))
        lazy val loop: ZChannel[R, Any, Any, Any, E, Chunk[A], Any] =
          ZChannel.unwrap(pull)
        loop
      }
    )

  /**
   * The loop of `repeatZIOChunk` and `repeatZIOChunkOption`, like
   * `repeatValues` but emitting each chunk of `fa` as it is.
   */
  private def repeatChunks[R, E, E1, A](fa: => ZIO[R, E1, Chunk[A]])(
    onFailure: E1 => ZIO[Any, E, ZChannel[Any, Any, Any, Any, Nothing, Nothing, Any]]
  )(implicit trace: Trace): ZStream[R, E, A] =
    new ZStream(
      ZChannel.suspend {
        val fa0 = fa
        // `pull` and `loop` are lazy vals for the reason given in `repeatValues`.
        lazy val pull: ZIO[R, E, ZChannel[R, Any, Any, Any, E, Chunk[A], Any]] =
          fa0.foldZIO(onFailure, chunk => Exit.succeed(ZChannel.write(chunk) *> loop))
        lazy val loop: ZChannel[R, Any, Any, Any, E, Chunk[A], Any] =
          ZChannel.unwrap(pull)
        loop
      }
    )

  /**
   * The failure handler of the `Option` variants of `repeatZIO`: `None` ends
   * the stream, `Some(e)` fails it with `e`.
   */
  private def failOrEndOnNone[E]: Option[E] => ZIO[Any, E, ZChannel[Any, Any, Any, Any, Nothing, Nothing, Any]] = {
    case None    => ZChannel.unitChannelExit
    case Some(e) => Exit.fail(e)
  }

  /**
   * Creates a stream from an effect producing a value of type `A`, which is
   * repeated using the specified schedule. The effect runs once when the stream
   * starts, then once more at each step of the schedule, which receives the
   * last value. The stream ends when the schedule is done.
   */
  def repeatZIOWithSchedule[R, E, A](
    effect: => ZIO[R, E, A],
    schedule: => Schedule[R, A, Any]
  )(implicit trace: Trace): ZStream[R, E, A] =
    new ZStream(
      ZChannel.unwrap {
        val effect0 = effect
        val driver  = schedule.unsafe.driver(trace, Unsafe)
        def loop(a: A): ZChannel[R, Any, Any, Any, E, Chunk[A], Any] =
          ZChannel.unwrap {
            driver
              .next(a)
              .foldZIO(
                _ => ZChannel.unitChannelExit,
                _ => effect0.map(nextA => ZChannel.write(Chunk.single(nextA)) *> loop(nextA))
              )
          }

        effect0.map { a =>
          ZChannel.write(Chunk.single(a)) *> loop(a)
        }
      }
    )

  /**
   * Accesses the specified service in the environment of the stream, emitting
   * it as the only element.
   */
  def service[A: Tag](implicit trace: Trace): ZStream[A, Nothing, A] =
    ZStream.serviceWith(identity)

  /**
   * Accesses the service corresponding to the specified key in the environment.
   */
  def serviceAt[Service]: ZStream.ServiceAtPartiallyApplied[Service] =
    new ZStream.ServiceAtPartiallyApplied[Service]

  /**
   * Accesses the specified service in the environment of the stream.
   */
  def serviceWith[Service]: ServiceWithPartiallyApplied[Service] =
    new ServiceWithPartiallyApplied[Service]

  /**
   * Accesses the specified service in the environment of the stream in the
   * context of an effect.
   */
  def serviceWithZIO[Service]: ServiceWithZIOPartiallyApplied[Service] =
    new ServiceWithZIOPartiallyApplied[Service]

  /**
   * Accesses the specified service in the environment of the stream in the
   * context of a stream.
   */
  def serviceWithStream[Service]: ServiceWithStreamPartiallyApplied[Service] =
    new ServiceWithStreamPartiallyApplied[Service]

  /**
   * Creates a single-valued pure stream. `a` is evaluated each time the stream
   * runs. `ZStream.succeed(5)` emits `5`, then ends.
   */
  def succeed[A](a: => A)(implicit trace: Trace): ZStream[Any, Nothing, A] =
    new ZStream(ZChannel.suspend(ZChannel.write(Chunk.single(a))))

  /**
   * Returns a lazily constructed stream.
   */
  def suspend[R, E, A](stream: => ZStream[R, E, A]): ZStream[R, E, A] =
    new ZStream(ZChannel.suspend(stream.channel))

  /**
   * Annotates each metric in streams composed after this with the specified
   * tag. It applies to streams composed with `flatMap` (or `*>`); a stream
   * appended with `++` does not see the tag.
   */
  def tagged(key: => String, value: => String)(implicit trace: Trace): ZStream[Any, Nothing, Unit] =
    tagged(Set(MetricLabel(key, value)))

  /**
   * Annotates each metric in streams composed after this with the specified
   * tag. It applies to streams composed with `flatMap` (or `*>`); a stream
   * appended with `++` does not see the tag.
   */
  def tagged(tag: => MetricLabel, tags: MetricLabel*)(implicit trace: Trace): ZStream[Any, Nothing, Unit] =
    tagged(Set(tag) ++ tags.toSet)

  /**
   * Annotates each metric in streams composed after this with the specified
   * tag. It applies to streams composed with `flatMap` (or `*>`); a stream
   * appended with `++` does not see the tag.
   */
  def tagged(tags: => Set[MetricLabel])(implicit trace: Trace): ZStream[Any, Nothing, Unit] =
    ZStream.scoped(ZIO.taggedScoped(tags))

  /**
   * Retrieves the metric tags associated with the current scope.
   */
  def tags(implicit trace: Trace): ZStream[Any, Nothing, Set[MetricLabel]] =
    ZStream.fromZIO(ZIO.tags)

  /**
   * A stream that emits Unit values spaced by the specified duration. The first
   * value is emitted when the stream starts, and the stream does not end.
   * `ZStream.tick(1.second).take(3)` emits three `()` values about one second
   * apart.
   */
  def tick(interval: => Duration)(implicit trace: Trace): ZStream[Any, Nothing, Unit] =
    repeatWithSchedule((), Schedule.spaced(interval))

  /**
   * A stream that contains a single `Unit` value.
   */
  val unit: ZStream[Any, Nothing, Unit] =
    succeed(())(Trace.empty)

  /**
   * Creates a stream by peeling off the "layers" of a value of type `S`. `f`
   * returns the next value and the next state, or `None` to end the stream.
   * `ZStream.unfold(3)(n => if (n == 0) None else Some((n, n - 1)))` emits `3`,
   * `2` and `1`.
   */
  def unfold[S, A](s: => S)(f: S => Option[(A, S)])(implicit trace: Trace): ZStream[Any, Nothing, A] = {
    def loop(s: S): ZChannel[Any, Any, Any, Any, Nothing, Chunk[A], Any] =
      f(s) match {
        case Some((a, s)) => ZChannel.write(Chunk.single(a)) *> loop(s)
        case None         => ZChannel.unit
      }

    new ZStream(ZChannel.suspend(loop(s)))
  }

  /**
   * Creates a stream by peeling off the "layers" of a value of type `S`.
   */
  def unfoldChunk[S, A](
    s: => S
  )(f: S => Option[(Chunk[A], S)])(implicit trace: Trace): ZStream[Any, Nothing, A] = {
    def loop(s: S): ZChannel[Any, Any, Any, Any, Nothing, Chunk[A], Any] =
      f(s) match {
        case Some((as, s)) => ZChannel.write(as) *> loop(s)
        case None          => ZChannel.unit
      }

    new ZStream(ZChannel.suspend(loop(s)))
  }

  /**
   * Creates a stream by effectfully peeling off the "layers" of a value of type
   * `S`
   */
  def unfoldChunkZIO[R, E, A, S](
    s: => S
  )(f: S => ZIO[R, E, Option[(Chunk[A], S)]])(implicit trace: Trace): ZStream[R, E, A] = {
    def loop(s: S): ZChannel[R, Any, Any, Any, E, Chunk[A], Any] =
      ZChannel.unwrap {
        f(s).map {
          case Some((as, s)) => ZChannel.write(as) *> loop(s)
          case None          => ZChannel.unit
        }
      }

    new ZStream(ZChannel.suspend(loop(s)))
  }

  /**
   * Creates a stream by effectfully peeling off the "layers" of a value of type
   * `S`. Like `unfold`, but `f` is an effect; the stream fails when `f` fails.
   *
   * {{{
   * import zio._
   *
   * val counted: ZStream[Any, Nothing, Int] =
   *   ZStream.unfoldZIO(1)(n => ZIO.succeed(if (n > 3) None else Some((n, n + 1))))
   * // emits 1, 2 and 3
   * }}}
   */
  def unfoldZIO[R, E, A, S](s: => S)(f: S => ZIO[R, E, Option[(A, S)]])(implicit
    trace: Trace
  ): ZStream[R, E, A] = {
    def loop(s: S): ZChannel[R, Any, Any, Any, E, Chunk[A], Any] =
      ZChannel.unwrap {
        f(s).map {
          case Some((a, s)) => ZChannel.write(Chunk.single(a)) *> loop(s)
          case None         => ZChannel.unit
        }
      }

    new ZStream(ZChannel.suspend(loop(s)))
  }

  /**
   * Creates a stream produced from an effect
   */
  def unwrap[R, E, A](fa: => ZIO[R, E, ZStream[R, E, A]])(implicit trace: Trace): ZStream[R, E, A] =
    new ZStream(
      ZChannel.unwrap(
        fa.fold(
          e => ZChannel.fail(e),
          a => a.channel
        )
      )
    )

  /**
   * Creates a stream produced from a scoped [[ZIO]]
   */
  def unwrapScoped[R]: UnwrapScopedPartiallyApplied[R] =
    new UnwrapScopedPartiallyApplied[R]

  /**
   * Creates a stream produced from a scoped [[ZIO]]
   */
  def unwrapScopedWith[R, E, A](f: Scope => ZIO[R, E, ZStream[R, E, A]])(implicit trace: Trace): ZStream[R, E, A] =
    scopedWith(scope => f(scope)).flatten

  /**
   * Returns the specified stream if the given condition is satisfied, otherwise
   * returns an empty stream.
   */
  def when[R, E, O](b: => Boolean)(zStream: => ZStream[R, E, O])(implicit trace: Trace): ZStream[R, E, O] =
    suspend(if (b) zStream else ZStream.empty)

  /**
   * Returns the resulting stream when the given `PartialFunction` is defined
   * for the given value, otherwise returns an empty stream.
   */
  def whenCase[R, E, A, O](a: => A)(pf: PartialFunction[A, ZStream[R, E, O]])(implicit trace: Trace): ZStream[R, E, O] =
    whenCaseZIO(Exit.succeed(a))(pf)

  /**
   * Returns the resulting stream when the given `PartialFunction` is defined
   * for the given effectful value, otherwise returns an empty stream.
   */
  def whenCaseZIO[R, E, A](a: => ZIO[R, E, A]): WhenCaseZIO[R, E, A] =
    new WhenCaseZIO(() => a)

  /**
   * Returns the specified stream if the given effectful condition is satisfied,
   * otherwise returns an empty stream.
   */
  def whenZIO[R, E](b: => ZIO[R, E, Boolean]) =
    new WhenZIO(() => b)

  /**
   * Partially applies the environment type of `ZStream.environmentWith`, so
   * that the other type parameters are inferred from the function.
   */
  final class EnvironmentWithPartiallyApplied[R](private val dummy: Boolean = true) extends AnyVal {

    /**
     * Creates a single-element stream that emits `f` applied to the
     * environment.
     */
    def apply[A](f: ZEnvironment[R] => A)(implicit trace: Trace): ZStream[R, Nothing, A] =
      ZStream.fromZIO(ZIO.environmentWith[R](f))
  }

  /**
   * Partially applies the environment type of `ZStream.environmentWithZIO`, so
   * that the other type parameters are inferred from the function.
   */
  final class EnvironmentWithZIOPartiallyApplied[R](private val dummy: Boolean = true) extends AnyVal {

    /**
     * Creates a single-element stream that runs the effect returned by `f` for
     * the environment and emits its result.
     */
    def apply[R1 <: R, E, A](f: ZEnvironment[R] => ZIO[R1, E, A])(implicit
      trace: Trace
    ): ZStream[R with R1, E, A] =
      ZStream.fromZIO(ZIO.environmentWithZIO[R](f))
  }

  /**
   * Partially applies the environment type of `ZStream.environmentWithStream`,
   * so that the other type parameters are inferred from the function.
   */
  final class EnvironmentWithStreamPartiallyApplied[R](private val dummy: Boolean = true) extends AnyVal {

    /**
     * Creates the stream returned by `f` for the environment.
     */
    def apply[R1 <: R, E, A](f: ZEnvironment[R] => ZStream[R1, E, A])(implicit
      trace: Trace
    ): ZStream[R with R1, E, A] =
      // `unwrap` runs the stream that `f` returns as it is; `flatMap` would run it as a substream, through a layer
      // that passes on each of its chunks
      ZStream.unwrap[R with R1, E, A](ZIO.environmentWith[R](f))
  }

  /**
   * Partially applies the environment type of `ZStream.scoped`, so that the
   * other type parameters are inferred from the scoped effect.
   */
  final class ScopedPartiallyApplied[R](private val dummy: Boolean = true) extends AnyVal {

    /**
     * Creates a single-element stream that acquires the scoped resource when
     * the stream starts and releases it when the stream ends.
     */
    def apply[E, A](zio: => ZIO[Scope with R, E, A])(implicit trace: Trace): ZStream[R, E, A] =
      new ZStream(ZChannel.scoped[R](zio.map(Chunk.single)))
  }

  /**
   * Partially applies the service type of `ZStream.serviceAt`, so that the key
   * type is inferred from the key.
   */
  final class ServiceAtPartiallyApplied[Service](private val dummy: Boolean = true) extends AnyVal {

    /**
     * Creates a single-element stream that emits the service stored under `key`
     * in the `Map[Key, Service]` of the environment, or `None` when the key is
     * missing.
     */
    def apply[Key](
      key: => Key
    )(implicit
      tag: EnvironmentTag[Map[Key, Service]],
      trace: Trace
    ): ZStream[Map[Key, Service], Nothing, Option[Service]] =
      ZStream.environmentWith(_.getAt(key))
  }

  /**
   * Partially applies the service type of `ZStream.serviceWith`, so that the
   * result type is inferred from the function.
   */
  final class ServiceWithPartiallyApplied[Service](private val dummy: Boolean = true) extends AnyVal {

    /**
     * Creates a single-element stream that emits `f` applied to the service.
     */
    def apply[A](f: Service => A)(implicit
      tag: Tag[Service],
      trace: Trace
    ): ZStream[Service, Nothing, A] =
      ZStream.fromZIO(ZIO.serviceWith[Service](f))
  }

  /**
   * Partially applies the service type of `ZStream.serviceWithZIO`, so that the
   * other type parameters are inferred from the function.
   */
  final class ServiceWithZIOPartiallyApplied[Service](private val dummy: Boolean = true) extends AnyVal {

    /**
     * Creates a single-element stream that runs the effect returned by `f` for
     * the service and emits its result.
     */
    def apply[R <: Service, E, A](f: Service => ZIO[R, E, A])(implicit
      tag: Tag[Service],
      trace: Trace
    ): ZStream[R with Service, E, A] =
      ZStream.fromZIO(ZIO.serviceWithZIO[Service](f))
  }

  /**
   * Partially applies the service type of `ZStream.serviceWithStream`, so that
   * the other type parameters are inferred from the function.
   */
  final class ServiceWithStreamPartiallyApplied[Service](private val dummy: Boolean = true) extends AnyVal {

    /**
     * Creates the stream returned by `f` for the service.
     */
    def apply[R <: Service, E, A](f: Service => ZStream[R, E, A])(implicit
      tag: Tag[Service],
      trace: Trace
    ): ZStream[R with Service, E, A] =
      // `unwrap` runs the stream that `f` returns as it is; `flatMap` would run it as a substream, through a layer
      // that passes on each of its chunks
      ZStream.unwrap[R with Service, E, A](ZIO.serviceWith[Service](f))
  }

  /**
   * Partially applies the environment type of `ZStream.unwrapScoped`, so that
   * the other type parameters are inferred from the scoped effect.
   */
  final class UnwrapScopedPartiallyApplied[R](private val dummy: Boolean = true) extends AnyVal {

    /**
     * Creates the stream produced by the scoped effect `fa`. The scope stays
     * open while the stream runs and closes when it ends.
     */
    def apply[E, A](fa: => ZIO[Scope with R, E, ZStream[R, E, A]])(implicit
      trace: Trace
    ): ZStream[R, E, A] =
      scoped[R](fa).flatten
  }

  /**
   * Representation of a grouped stream. This allows to filter which groups will
   * be processed. Once this is applied all groups will be processed in parallel
   * and the results will be merged in arbitrary order.
   */
  sealed trait GroupBy[-R, +E, +K, +V] { self =>

    protected def grouped(implicit trace: Trace): ZStream[R, E, (K, Dequeue[Take[E, V]])]

    /**
     * Run the function across all groups, collecting the results in an
     * arbitrary order.
     */
    def apply[R1 <: R, E1 >: E, A](f: (K, ZStream[Any, E, V]) => ZStream[R1, E1, A], buffer: => Int = 16)(implicit
      trace: Trace
    ): ZStream[R1, E1, A] =
      grouped.flatMapPar[R1, E1, A](Int.MaxValue, buffer) { case (k, q) =>
        f(k, ZStream.fromQueueWithShutdown(q).flattenTake)
      }

    /**
     * Only consider the first n groups found in the stream. The elements of the
     * other groups are dropped.
     */
    def first(n: => Int): GroupBy[R, E, K, V] =
      new GroupBy[R, E, K, V] {
        override def grouped(implicit trace: Trace): ZStream[R, E, (K, Dequeue[Take[E, V]])] =
          self.grouped.zipWithIndex.filterZIO { case elem @ ((_, q), i) =>
            if (i < n) ZIO.succeed(elem).as(true)
            else q.shutdown.as(false)
          }.map(_._1)
      }

    /**
     * Filter the groups to be processed.
     */
    def filter(f: K => Boolean): GroupBy[R, E, K, V] =
      new GroupBy[R, E, K, V] {
        override def grouped(implicit trace: Trace): ZStream[R, E, (K, Dequeue[Take[E, V]])] =
          self.grouped.filterZIO { case elem @ (k, q) =>
            if (f(k)) ZIO.succeed(elem).as(true)
            else q.shutdown.as(false)
          }
      }
  }

  /**
   * Partially applies the remaining environment type `R0` of
   * `ZStream#provideSomeLayer`, so that the output type of the layer is
   * inferred from the layer.
   */
  final class ProvideSomeLayer[R0, -R, +E, +A](private val self: ZStream[R, E, A]) extends AnyVal {

    /**
     * Provides the stream with the services built by `layer`; the result still
     * needs `R0`.
     */
    def apply[E1 >: E, R1](
      layer: => ZLayer[R0, E1, R1]
    )(implicit
      ev: R0 with R1 <:< R,
      tagged: EnvironmentTag[R1],
      trace: Trace
    ): ZStream[R0, E1, A] =
      self.asInstanceOf[ZStream[R0 with R1, E, A]].provideLayer(ZLayer.environment[R0] <*> layer)
  }

  /**
   * Partially applies the service type `M` of `ZStream#updateService`.
   */
  final class UpdateService[-R, +E, +A, M](private val self: ZStream[R, E, A]) extends AnyVal {

    /**
     * Runs the stream with the service `M` of its environment replaced by `f`
     * applied to it.
     */
    def apply[R1 <: R with M](
      f: M => M
    )(implicit tag: Tag[M], trace: Trace): ZStream[R1, E, A] =
      self.provideSomeEnvironment(_.update(f))
  }

  /**
   * Partially applies the service type of `ZStream#updateServiceAt`, so that
   * the key type is inferred from the key.
   */
  final class UpdateServiceAt[-R, +E, +A, Service](private val self: ZStream[R, E, A]) extends AnyVal {

    /**
     * Runs the stream with the service stored under `key` in the `Map[Key,
     * Service]` of its environment replaced by `f` applied to it.
     */
    def apply[R1 <: R with Map[Key, Service], Key](key: => Key)(
      f: Service => Service
    )(implicit tag: Tag[Map[Key, Service]], trace: Trace): ZStream[R1, E, A] =
      self.provideSomeEnvironment(_.updateAt(key)(f))
  }

  /**
   * A `ZStreamConstructor[Input]` knows how to construct a `ZStream` value from
   * an input of type `Input`. This allows the type of the `ZStream` value
   * constructed to depend on `Input`.
   */
  trait ZStreamConstructor[Input] {

    /**
     * The type of the `ZStream` value.
     */
    type Out

    /**
     * Constructs a `ZStream` value from the specified input.
     */
    def make(input: => Input)(implicit trace: Trace): Out
  }

  /**
   * The implicit [[zio.stream.ZStream.ZStreamConstructor]] instances that
   * `ZStream.from` uses. The instances defined here take priority over those of
   * the `ZStreamConstructorLowPriority` traits.
   */
  object ZStreamConstructor extends ZStreamConstructorPlatformSpecific {

    /**
     * Constructs a `ZStream[R, E, A]` from a [[zio.stream.ZChannel]]
     */
    implicit def ChannelConstructor[R, E, A]: WithOut[ZChannel[R, Any, Any, Any, E, Chunk[A], Any], ZStream[R, E, A]] =
      new ZStreamConstructor[ZChannel[R, Any, Any, Any, E, Chunk[A], Any]] {
        type Out = ZStream[R, E, A]
        def make(input: => ZChannel[R, Any, Any, Any, E, Chunk[A], Any])(implicit trace: Trace): ZStream[R, E, A] =
          ZStream.fromChannel(input)
      }

    /**
     * Constructs a `ZStream[Any, Nothing, A]` from a `Hub[Chunk[A]]`.
     */
    implicit def ChunkHubConstructor[A]: WithOut[Hub[Chunk[A]], ZStream[Any, Nothing, A]] =
      new ZStreamConstructor[Hub[Chunk[A]]] {
        type Out = ZStream[Any, Nothing, A]
        def make(input: => Hub[Chunk[A]])(implicit trace: Trace): ZStream[Any, Nothing, A] =
          ZStream.fromChunkHub(input)
      }

    /**
     * Constructs a `ZStream[Any, Nothing, A]` from a `Queue[Chunk[A]]`.
     */
    implicit def ChunkQueueConstructor[A]: WithOut[Queue[Chunk[A]], ZStream[Any, Nothing, A]] =
      new ZStreamConstructor[Queue[Chunk[A]]] {
        type Out = ZStream[Any, Nothing, A]
        def make(input: => Queue[Chunk[A]])(implicit trace: Trace): ZStream[Any, Nothing, A] =
          ZStream.fromChunkQueue(input)
      }

    /**
     * Constructs a `ZStream[Any, Nothing, A]` from an `Iterable[Chunk[A]]`.
     */
    implicit def ChunksConstructor[A, Collection[Element] <: Iterable[Element]]
      : WithOut[Collection[Chunk[A]], ZStream[Any, Nothing, A]] =
      new ZStreamConstructor[Collection[Chunk[A]]] {
        type Out = ZStream[Any, Nothing, A]
        def make(input: => Collection[Chunk[A]])(implicit trace: Trace): ZStream[Any, Nothing, A] =
          ZStream.fromIterable(input).flatMap(ZStream.fromChunk(_))
      }

    /**
     * Constructs a `ZStream[R, E, A]` from a `ZIO[R, E, Iterable[A]]`.
     */
    implicit def IterableZIOConstructor[R, E, A, Collection[Element] <: Iterable[Element]]
      : WithOut[ZIO[R, E, Collection[A]], ZStream[R, E, A]] =
      new ZStreamConstructor[ZIO[R, E, Collection[A]]] {
        type Out = ZStream[R, E, A]
        def make(input: => ZIO[R, E, Collection[A]])(implicit trace: Trace): ZStream[R, E, A] =
          ZStream.fromIterableZIO(input)
      }

    /**
     * Constructs a `ZStream[Any, Throwable, A]` from an `Iterator[A]`.
     */
    implicit def IteratorConstructor[A, IteratorLike[Element] <: Iterator[Element]]
      : WithOut[IteratorLike[A], ZStream[Any, Throwable, A]] =
      new ZStreamConstructor[IteratorLike[A]] {
        type Out = ZStream[Any, Throwable, A]
        def make(input: => IteratorLike[A])(implicit trace: Trace): ZStream[Any, Throwable, A] =
          ZStream.fromIterator(input)
      }

    /**
     * Constructs a `ZStream[R, Throwable, A]` from a `ZIO[R with Scope,
     * Throwable, Iterator[A]]`.
     */
    implicit def IteratorScopedConstructor[R, E <: Throwable, A, IteratorLike[Element] <: Iterator[Element]]
      : WithOut[ZIO[Scope with R, E, IteratorLike[A]], ZStream[R, Throwable, A]] =
      new ZStreamConstructor[ZIO[Scope with R, E, IteratorLike[A]]] {
        type Out = ZStream[R, Throwable, A]
        def make(input: => ZIO[Scope with R, E, IteratorLike[A]])(implicit
          trace: Trace
        ): ZStream[R, Throwable, A] =
          ZStream.fromIteratorScoped[R, A](input)
      }

    /**
     * Constructs a `ZStream[R, Throwable, A]` from a `ZIO[R, Throwable,
     * Iterator[A]]`.
     */
    implicit def IteratorZIOConstructor[R, E <: Throwable, A, IteratorLike[Element] <: Iterator[Element]]
      : WithOut[ZIO[R, E, IteratorLike[A]], ZStream[R, Throwable, A]] =
      new ZStreamConstructor[ZIO[R, E, IteratorLike[A]]] {
        type Out = ZStream[R, Throwable, A]
        def make(input: => ZIO[R, E, IteratorLike[A]])(implicit trace: Trace): ZStream[R, Throwable, A] =
          ZStream.fromIteratorZIO(input)
      }

    /**
     * Constructs a `ZStream[Any, Throwable, A]` from a `java.util.Iterator[A]`.
     */
    implicit def JavaIteratorConstructor[A, JaveIteratorLike[Element] <: java.util.Iterator[Element]]
      : WithOut[JaveIteratorLike[A], ZStream[Any, Throwable, A]] =
      new ZStreamConstructor[JaveIteratorLike[A]] {
        type Out = ZStream[Any, Throwable, A]
        def make(input: => JaveIteratorLike[A])(implicit trace: Trace): ZStream[Any, Throwable, A] =
          ZStream.fromJavaIterator(input)
      }

    /**
     * Constructs a `ZStream[R, Throwable, A]` from a `ZIO[R with Scope,
     * Throwable, java.util.Iterator[A]]`.
     */
    implicit def JavaIteratorScopedConstructor[R, E <: Throwable, A, JaveIteratorLike[Element] <: java.util.Iterator[
      Element
    ]]: WithOut[ZIO[Scope with R, E, JaveIteratorLike[A]], ZStream[R, Throwable, A]] =
      new ZStreamConstructor[ZIO[Scope with R, E, JaveIteratorLike[A]]] {
        type Out = ZStream[R, Throwable, A]
        def make(input: => ZIO[Scope with R, E, JaveIteratorLike[A]])(implicit
          trace: Trace
        ): ZStream[R, Throwable, A] =
          ZStream.fromJavaIteratorScoped[R, A](input)
      }

    /**
     * Constructs a `ZStream[R, Throwable, A]` from a `ZIO[R, Throwable,
     * java.util.Iterator[A]]`.
     */
    implicit def JavaIteratorZIOConstructor[R, E <: Throwable, A, JaveIteratorLike[Element] <: java.util.Iterator[
      Element
    ]]: WithOut[ZIO[R, E, JaveIteratorLike[A]], ZStream[R, Throwable, A]] =
      new ZStreamConstructor[ZIO[R, E, JaveIteratorLike[A]]] {
        type Out = ZStream[R, Throwable, A]
        def make(input: => ZIO[R, E, JaveIteratorLike[A]])(implicit trace: Trace): ZStream[R, Throwable, A] =
          ZStream.fromJavaIteratorZIO(input)
      }

    /**
     * Constructs a `ZStream[R, Nothing, A]` from a `Schedule[R, Any, A]`.
     */
    implicit def ScheduleConstructor[R, A]: WithOut[Schedule[R, Any, A], ZStream[R, Nothing, A]] =
      new ZStreamConstructor[Schedule[R, Any, A]] {
        type Out = ZStream[R, Nothing, A]
        def make(input: => Schedule[R, Any, A])(implicit trace: Trace): ZStream[R, Nothing, A] =
          ZStream.fromSchedule(input)
      }

    /**
     * Constructs a `ZStream[Any, Nothing, A]` from a `TQueue[A]`.
     */
    implicit def TQueueConstructor[A]: WithOut[TQueue[A], ZStream[Any, Nothing, A]] =
      new ZStreamConstructor[TQueue[A]] {
        type Out = ZStream[Any, Nothing, A]
        def make(input: => TQueue[A])(implicit trace: Trace): ZStream[Any, Nothing, A] =
          ZStream.fromTQueue(input)
      }
  }

  /**
   * [[zio.stream.ZStream.ZStreamConstructor]] instances for chunks, hubs,
   * iterables, queues and effects that fail with an `Option`, used when no
   * instance of `ZStreamConstructor` matches.
   */
  trait ZStreamConstructorLowPriority1 extends ZStreamConstructorLowPriority2 {

    /**
     * Constructs a `ZStream[Any, Nothing, A]` from a `Chunk[A]`.
     */
    implicit def ChunkConstructor[A]: WithOut[Chunk[A], ZStream[Any, Nothing, A]] =
      new ZStreamConstructor[Chunk[A]] {
        type Out = ZStream[Any, Nothing, A]
        def make(input: => Chunk[A])(implicit trace: Trace): ZStream[Any, Nothing, A] =
          ZStream.fromChunk(input)
      }

    /**
     * Constructs a `ZStream[Any, Nothing, A]` from a `Hub[A]`.
     */
    implicit def HubConstructor[A]: WithOut[Hub[A], ZStream[Any, Nothing, A]] =
      new ZStreamConstructor[Hub[A]] {
        type Out = ZStream[Any, Nothing, A]
        def make(input: => Hub[A])(implicit trace: Trace): ZStream[Any, Nothing, A] =
          ZStream.fromHub(input)
      }

    /**
     * Constructs a `ZStream[Any, Nothing, A]` from a `Iterable[A]`.
     */
    implicit def IterableConstructor[A, Collection[Element] <: Iterable[Element]]
      : WithOut[Collection[A], ZStream[Any, Nothing, A]] =
      new ZStreamConstructor[Collection[A]] {
        type Out = ZStream[Any, Nothing, A]
        def make(input: => Collection[A])(implicit trace: Trace): ZStream[Any, Nothing, A] =
          ZStream.fromIterable(input)
      }

    /**
     * Constructs a `ZStream[Any, Nothing, A]` from a `Queue[A]`.
     */
    implicit def QueueConstructor[A]: WithOut[Queue[A], ZStream[Any, Nothing, A]] =
      new ZStreamConstructor[Queue[A]] {
        type Out = ZStream[Any, Nothing, A]
        def make(input: => Queue[A])(implicit trace: Trace): ZStream[Any, Nothing, A] =
          ZStream.fromQueue(input)
      }

    /**
     * Construct a `ZStream[R, E, A]` from a `ZIO[R, Option[E], A]`.
     */
    implicit def ZIOOptionConstructor[R, E, A]: WithOut[ZIO[R, Option[E], A], ZStream[R, E, A]] =
      new ZStreamConstructor[ZIO[R, Option[E], A]] {
        type Out = ZStream[R, E, A]
        def make(input: => ZIO[R, Option[E], A])(implicit trace: Trace): ZStream[R, E, A] =
          ZStream.fromZIOOption(input)
      }

    /**
     * Construct a `ZStream[R, Nothing, A]` from a `ZIO[R, None.type, A]`.
     */
    implicit def ZIOOptionNoneConstructor[R, A]: WithOut[ZIO[R, None.type, A], ZStream[R, Nothing, A]] =
      new ZStreamConstructor[ZIO[R, None.type, A]] {
        type Out = ZStream[R, Nothing, A]
        def make(input: => ZIO[R, None.type, A])(implicit trace: Trace): ZStream[R, Nothing, A] =
          ZStream.fromZIOOption(input)
      }

    /**
     * Construct a `ZStream[R, E, A]` from a `ZIO[R, Some[E], A]`.
     */
    implicit def ZIOOptionSomeConstructor[R, E, A]: WithOut[ZIO[R, Some[E], A], ZStream[R, E, A]] =
      new ZStreamConstructor[ZIO[R, Some[E], A]] {
        type Out = ZStream[R, E, A]
        def make(input: => ZIO[R, Some[E], A])(implicit trace: Trace): ZStream[R, E, A] =
          ZStream.fromZIOOption(input)
      }
  }

  /**
   * The [[zio.stream.ZStream.ZStreamConstructor]] instance for any `ZIO`
   * effect, used when no higher-priority instance matches.
   */
  trait ZStreamConstructorLowPriority2 extends ZStreamConstructorLowPriority3 {

    /**
     * Construct a `ZStream[R, E, A]` from a `ZIO[R, E, A]`.
     */
    implicit def ZIOConstructor[R, E, A]: WithOut[ZIO[R, E, A], ZStream[R, E, A]] =
      new ZStreamConstructor[ZIO[R, E, A]] {
        type Out = ZStream[R, E, A]
        def make(input: => ZIO[R, E, A])(implicit trace: Trace): ZStream[R, E, A] =
          ZStream.fromZIO(input)
      }
  }

  /**
   * The fallback [[zio.stream.ZStream.ZStreamConstructor]] instance, which
   * turns a value of any type into a single-element stream.
   */
  trait ZStreamConstructorLowPriority3 {

    /**
     * The type of the `ZStreamConstructor` with the type of the `ZStream`
     * value.
     */
    type WithOut[In, Out0] = ZStreamConstructor[In] { type Out = Out0 }

    /**
     * Construct a single-element `ZStream[Any, Nothing, A]` from a value of any
     * type `A` that no other constructor matches.
     */
    implicit def SucceedConstructor[A]: WithOut[A, ZStream[Any, Nothing, A]] =
      new ZStreamConstructor[A] {
        type Out = ZStream[Any, Nothing, A]
        def make(input: => A)(implicit trace: Trace): ZStream[Any, Nothing, A] =
          ZStream.succeed(input)
      }
  }

  /**
   * An effect that pulls the next chunk of a stream: it succeeds with the
   * chunk, fails with `Some(e)` when the stream fails with `e`, and fails with
   * `None` when the stream ends. `ZStream#toPull` returns one inside a scoped
   * effect, and `ZStream.fromPull` builds a stream from such a scoped effect.
   */
  type Pull[-R, +E, +A] = ZIO[R, Option[E], Chunk[A]]

  private[zio] object Pull {
    def emit[A](a: A)(implicit trace: Trace): IO[Nothing, Chunk[A]]         = ZIO.succeed(Chunk.single(a))
    def emit[A](as: Chunk[A])(implicit trace: Trace): IO[Nothing, Chunk[A]] = ZIO.succeed(as)
    def fromDequeue[E, A](d: Dequeue[stream.Take[E, A]])(implicit trace: Trace): IO[Option[E], Chunk[A]] =
      d.take.flatMap(_.exit)
    def fail[E](e: E)(implicit trace: Trace): IO[Option[E], Nothing] = ZIO.fail(Some(e))
    def failCause[E](c: Cause[E])(implicit trace: Trace): IO[Option[E], Nothing] =
      Exit.failCause(c.map(Some(_)))
    def empty[A](implicit trace: Trace): IO[Nothing, Chunk[A]]   = Exit.emptyChunk
    def end(implicit trace: Trace): IO[Option[Nothing], Nothing] = Exit.failNone
  }

  private[zio] case class BufferedPull[R, E, A](
    upstream: ZIO[R, Option[E], Chunk[A]],
    done: Ref[Boolean],
    cursor: Ref[(Chunk[A], Int)]
  ) {
    def ifNotDone[R1, E1, A1](fa: ZIO[R1, Option[E1], A1])(implicit trace: Trace): ZIO[R1, Option[E1], A1] =
      done.get.flatMap(
        if (_) Pull.end
        else fa
      )

    def update(implicit trace: Trace): ZIO[R, Option[E], Unit] =
      ifNotDone {
        upstream.foldZIO(
          {
            case None    => done.set(true) *> Pull.end
            case Some(e) => Pull.fail(e)
          },
          chunk => cursor.set(chunk -> 0)
        )
      }

    def pullElement(implicit trace: Trace): ZIO[R, Option[E], A] =
      ifNotDone {
        cursor.modify { case (chunk, idx) =>
          if (idx >= chunk.size) (update *> pullElement, (Chunk.empty, 0))
          else (ZIO.succeed(chunk(idx)), (chunk, idx + 1))
        }.flatten
      }

    def pullChunk(implicit trace: Trace): ZIO[R, Option[E], Chunk[A]] =
      ifNotDone {
        cursor.modify { case (chunk, idx) =>
          if (idx >= chunk.size) (update *> pullChunk, (Chunk.empty, 0))
          else (ZIO.succeed(chunk.drop(idx)), (Chunk.empty, 0))
        }.flatten
      }

  }

  private[zio] object BufferedPull {
    def make[R, E, A](
      pull: ZIO[R, Option[E], Chunk[A]]
    )(implicit trace: Trace): ZIO[R, Nothing, BufferedPull[R, E, A]] =
      for {
        done   <- Ref.make(false)
        cursor <- Ref.make[(Chunk[A], Int)](Chunk.empty -> 0)
      } yield BufferedPull(pull, done, cursor)
  }

  /**
   * A synchronous queue-like abstraction that allows a producer to offer an
   * element and wait for it to be taken, and allows a consumer to wait for an
   * element to be available.
   *
   * After `shutdown`, `offer`, `take` and `poll` are interrupted. So are the
   * calls that were already waiting.
   */
  private[zio] class Handoff[A](ref: Ref[Handoff.State[A]]) {
    def offer(a: A)(implicit trace: Trace): UIO[Unit] =
      ZIO.fiberIdWith { fiberId =>
        // Created inside `modify` so that a promise is only allocated when it is stored.
        // If the CAS is retried, the promise of the lost iteration is discarded with its state.
        ref.modify {
          case s @ Handoff.State.Full(_, notifyProducer) => (notifyProducer.await *> offer(a), s)
          case Handoff.State.Empty(notifyConsumer) =>
            val p = Promise.unsafe.make[Nothing, Unit](fiberId)(Unsafe)
            (notifyConsumer.succeedUnit *> p.await, Handoff.State.Full(a, p))
          case Handoff.State.Shutdown => (ZIO.interrupt, Handoff.State.Shutdown)
        }.flatten
      }

    def take(implicit trace: Trace): UIO[A] =
      ZIO.fiberIdWith { fiberId =>
        ref.modify {
          case Handoff.State.Full(a, notifyProducer) =>
            val p = Promise.unsafe.make[Nothing, Unit](fiberId)(Unsafe)
            (notifyProducer.succeedUnit.as(a), Handoff.State.Empty(p))
          case s @ Handoff.State.Empty(notifyConsumer) => (notifyConsumer.await *> take, s)
          case Handoff.State.Shutdown                  => (ZIO.interrupt, Handoff.State.Shutdown)
        }.flatten
      }

    def poll(implicit trace: Trace): UIO[Option[A]] =
      ZIO.fiberIdWith { fiberId =>
        ref
          .modify[UIO[Option[A]]] {
            case Handoff.State.Full(a, notifyProducer) =>
              val p = Promise.unsafe.make[Nothing, Unit](fiberId)(Unsafe)
              (notifyProducer.succeedUnit.as(Some(a)), Handoff.State.Empty(p))
            case s @ Handoff.State.Empty(_) => (Exit.none, s)
            case Handoff.State.Shutdown     => (ZIO.interrupt, Handoff.State.Shutdown)
          }
          .flatten
      }

    def shutdown(implicit trace: Trace): UIO[Unit] =
      ref
        .modify[UIO[Any]] {
          case Handoff.State.Full(_, notifyProducer) => (notifyProducer.interrupt, Handoff.State.Shutdown)
          case Handoff.State.Empty(notifyConsumer)   => (notifyConsumer.interrupt, Handoff.State.Shutdown)
          case Handoff.State.Shutdown                => (Exit.unit, Handoff.State.Shutdown)
        }
        .flatten
        .unit
  }

  private[zio] object Handoff {
    def make[A](implicit trace: Trace): UIO[Handoff[A]] =
      ZIO.fiberIdWith { fiberId =>
        val p = Promise.unsafe.make[Nothing, Unit](fiberId)(Unsafe)
        Exit.succeed(new Handoff(Ref.unsafe.make[State[A]](State.Empty(p))(Unsafe)))
      }

    sealed trait State[+A]
    object State {
      case class Empty(notifyConsumer: Promise[Nothing, Unit])          extends State[Nothing]
      case class Full[+A](a: A, notifyProducer: Promise[Nothing, Unit]) extends State[A]
      case object Shutdown                                              extends State[Nothing]
    }
  }

  /**
   * Holds the condition of `ZStream.whenZIO` until the stream is given.
   */
  final class WhenZIO[R, E](private val b: () => ZIO[R, E, Boolean]) extends AnyVal {

    /**
     * Runs the condition, then runs `zStream` when it is `true` or ends without
     * elements when it is `false`. The stream fails when the condition fails.
     */
    def apply[R1 <: R, E1 >: E, O](zStream: ZStream[R1, E1, O])(implicit trace: Trace): ZStream[R1, E1, O] =
      unwrap[R1, E1, O](b().map(if (_) zStream else ZStream.empty))
  }

  /**
   * Holds the effect of `ZStream.whenCaseZIO` until the partial function is
   * given.
   */
  final class WhenCaseZIO[R, E, A](private val a: () => ZIO[R, E, A]) extends AnyVal {

    /**
     * Runs the effect, then runs the stream that `pf` returns for its result,
     * or ends without elements when `pf` is not defined there.
     */
    def apply[R1 <: R, E1 >: E, O](pf: PartialFunction[A, ZStream[R1, E1, O]])(implicit
      trace: Trace
    ): ZStream[R1, E1, O] =
      unwrap[R1, E1, O](a().map(a => ZStream.suspend(pf.applyOrElse(a, ZStream.emptyStreamFn))))
  }

  /**
   * Decides when a merged stream ends, for `merge`, `mergeLeft`, `mergeRight`
   * and `mergeWith` of [[ZStream]]. The default of these operators is
   * `HaltStrategy.Both`.
   */
  sealed trait HaltStrategy

  /**
   * The cases of [[zio.stream.ZStream.HaltStrategy]].
   */
  object HaltStrategy {

    /**
     * The merged stream ends when the left stream (the receiver) ends.
     */
    case object Left extends HaltStrategy

    /**
     * The merged stream ends when the right stream (the argument) ends.
     */
    case object Right extends HaltStrategy

    /**
     * The merged stream ends when both streams have ended.
     */
    case object Both extends HaltStrategy

    /**
     * The merged stream ends as soon as one of the two streams ends.
     */
    case object Either extends HaltStrategy
  }

  /**
   * Adds `refineToOrDie` to streams whose error type is a `Throwable`.
   */
  implicit final class RefineToOrDieOps[R, E <: Throwable, A](private val self: ZStream[R, E, A]) extends AnyVal {

    /**
     * Keeps the failures of type `E1`, and makes the stream die with the other
     * failures.
     */
    def refineToOrDie[E1 <: E: ClassTag](implicit ev: CanFail[E], trace: Trace): ZStream[R, E1, A] =
      self.refineOrDie { case e: E1 => e }
  }

  /**
   * Adds `collectType` to streams.
   */
  implicit final class SyntaxOps[-R, +E, O](self: ZStream[R, E, O]) {

    /**
     * Collect elements of the given type flowing through the stream, and
     * filters out others. The check uses the runtime class from the `ClassTag`,
     * so type arguments of `O1` are not checked. For a primitive type such as
     * `Int`, the runtime class is the primitive class, so no element matches.
     */
    def collectType[O1 <: O](implicit tag: ClassTag[O1], trace: Trace): ZStream[R, E, O1] =
      self.collect { case o if tag.runtimeClass.isInstance(o) => o.asInstanceOf[O1] }
  }

  private[zio] class Rechunker[A](n: Int) {
    private var buffer: Chunk[A]              = Chunk.empty[A]
    private var chunkBuilder: ChunkBuilder[A] = null
    private var pos: Int                      = 0

    def isEmpty: Boolean = pos == 0

    final def rechunk(
      chunk: Chunk[A]
    )(implicit trace: Trace): ZChannel[Any, ZNothing, Any, Any, ZNothing, Chunk[A], Any] = {
      val chunkSize = chunk.size
      if (chunkSize == 0) {
        null
      } else if (isEmpty && chunkSize == n) {
        ZChannel.write(chunk)
      } else if (n == 1) {
        rechunk1(chunk, chunkSize)
      } else if (chunkSize < 25) {
        // Optimized for small chunks. The limit 25 comes from testing with benchmarks
        var i = 0

        var channel: ZChannel[Any, ZNothing, Any, Any, ZNothing, Chunk[A], Any] = null

        if (chunkBuilder == null) {
          chunkBuilder = ChunkBuilder.make(n)
        }

        while (i < chunkSize) {
          chunkBuilder.addOne(chunk(i))
          i += 1
          pos += 1
          if (pos == n) {
            buffer ++= chunkBuilder.result()
            chunkBuilder.clear()

            // Flush buffer
            val result = ZChannel.write(buffer)
            pos = 0
            buffer = Chunk.empty[A]
            if (channel == null) channel = result
            else channel = channel *> result
          }
        }

        channel
      } else {
        // Optimized for large chunks
        var channel: ZChannel[Any, ZNothing, Any, Any, ZNothing, Chunk[A], Any] = null
        var chunkOffset                                                         = 0

        if (chunkBuilder != null) {
          // Last chunk might have been small and written to chunkBuilder,
          // so add to buffer before continuing with large chunk
          buffer ++= chunkBuilder.result()
          chunkBuilder.clear()
        }

        while (chunkOffset < chunkSize) {
          val needed    = n - pos
          val available = chunkSize - chunkOffset
          val size      = math.min(needed, available)
          buffer ++= chunk.slice(chunkOffset, chunkOffset + size)
          pos += size
          chunkOffset += size

          if (size == needed) {
            // Flush buffer
            val result = ZChannel.write(buffer)
            pos = 0
            buffer = Chunk.empty[A]
            if (channel == null) channel = result
            else channel = channel *> result
          }
        }

        channel
      }
    }

    private def rechunk1(chunk: Chunk[A], len: Int)(implicit
      trace: Trace
    ): ZChannel[Any, ZNothing, Any, Any, ZNothing, Chunk[A], Any] = {
      var channel: ZChannel[Any, ZNothing, Any, Any, ZNothing, Chunk[A], Any] = ZChannel.write(Chunk.single(chunk.head))

      var i = 1
      while (i < len) {
        val c = Chunk.single(chunk(i))
        channel = channel *> ZChannel.write(c)
        i += 1
      }

      channel
    }

    def done()(implicit trace: Trace): ZChannel[Any, ZNothing, Any, Any, ZNothing, Chunk[A], Any] = {
      // Last chunk might have been small and written to chunkBuilder,
      // so add to buffer before last flush
      if (chunkBuilder != null) {
        buffer ++= chunkBuilder.result()
        chunkBuilder.clear()
      }

      if (isEmpty) ZChannel.unit
      else ZChannel.write(buffer)
    }

  }

  private[zio] sealed trait SinkEndReason
  private[zio] object SinkEndReason {
    case object ScheduleEnd extends SinkEndReason
    case object UpstreamEnd extends SinkEndReason
  }

  private[zio] sealed trait HandoffSignal[E, A]
  private[zio] object HandoffSignal {
    case class Emit[E, A](els: Chunk[A])        extends HandoffSignal[E, A]
    case class Halt[E, A](error: Cause[E])      extends HandoffSignal[E, A]
    case class End[E, A](reason: SinkEndReason) extends HandoffSignal[E, A]
  }

  private[zio] sealed trait DebounceState[+E, +A]
  private[zio] object DebounceState {
    case object NotStarted                                         extends DebounceState[Nothing, Nothing]
    case class Previous[A](fiber: Fiber[Nothing, Chunk[A]])        extends DebounceState[Nothing, A]
    case class Current[E, A](fiber: Fiber[E, HandoffSignal[E, A]]) extends DebounceState[E, A]
  }

  /**
   * An `Emit[R, E, A, B]` represents an asynchronous callback that can be
   * called multiple times. The callback can be called with a value of type
   * `ZIO[R, Option[E], Chunk[A]]`, where succeeding with a `Chunk[A]` indicates
   * to emit those elements, failing with `Some[E]` indicates to terminate with
   * that error, and failing with `None` indicates to terminate with an end of
   * stream signal.
   */
  trait Emit[+R, -E, -A, +B] extends (ZIO[R, Option[E], Chunk[A]] => B) {

    /**
     * Sends `v1` to the stream: when `v1` succeeds its chunk is emitted, when
     * it fails with `Some(e)` the stream fails with `e`, and when it fails with
     * `None` the stream ends.
     */
    def apply(v1: ZIO[R, Option[E], Chunk[A]]): B

    /**
     * Emits a chunk containing the specified values.
     */
    def chunk(as: Chunk[A])(implicit trace: Trace): B =
      apply(ZIO.succeed(as))

    /**
     * Terminates with a cause that dies with the specified `Throwable`.
     */
    def die(t: Throwable)(implicit trace: Trace): B =
      apply(ZIO.die(t))

    /**
     * Terminates with a cause that dies with a `Throwable` with the specified
     * message.
     */
    def dieMessage(message: String)(implicit trace: Trace): B =
      apply(ZIO.dieMessage(message))

    /**
     * Either emits the specified value if this `Exit` is a `Success` or else
     * terminates with the specified cause if this `Exit` is a `Failure`.
     */
    def done(exit: Exit[E, A])(implicit trace: Trace): B =
      apply(exit.mapBothExit(e => Some(e), a => Chunk.single(a)))

    /**
     * Terminates with an end of stream signal.
     */
    def end(implicit trace: Trace): B =
      apply(Exit.failNone)

    /**
     * Terminates with the specified error.
     */
    def fail(e: E)(implicit trace: Trace): B =
      apply(ZIO.fail(Some(e)))

    /**
     * Either emits the success value of this effect or terminates the stream
     * with the failure value of this effect.
     */
    def fromEffect(zio: ZIO[R, E, A])(implicit trace: Trace): B =
      apply(zio.mapBoth(e => Some(e), a => Chunk.single(a)))

    /**
     * Either emits the success value of this effect or terminates the stream
     * with the failure value of this effect.
     */
    def fromEffectChunk(zio: ZIO[R, E, Chunk[A]])(implicit trace: Trace): B =
      apply(zio.mapError(e => Some(e)))

    /**
     * Terminates the stream with the specified cause.
     */
    def halt(cause: Cause[E])(implicit trace: Trace): B =
      apply(Exit.failCause(cause.map(e => Some(e))))

    /**
     * Emits a chunk containing the specified value.
     */
    def single(a: A)(implicit trace: Trace): B =
      apply(ZIO.succeed(Chunk.single(a)))
  }

  /**
   * Provides extension methods for streams that are sorted by distinct keys.
   */
  implicit final class SortedByKey[R, E, K, A](private val self: ZStream[R, E, (K, A)]) {

    /**
     * Zips this stream that is sorted by distinct keys and the specified stream
     * that is sorted by distinct keys to produce a new stream that is sorted by
     * distinct keys. Combines values associated with each key into a tuple,
     * using the specified values `defaultLeft` and `defaultRight` to fill in
     * missing values.
     *
     * This allows zipping potentially unbounded streams of data by key while
     * holding at most one chunk of each stream at a time, but the caller is
     * responsible for ensuring that the streams are sorted by distinct keys.
     */
    def zipAllSortedByKey[R1 <: R, E1 >: E, B](
      that: => ZStream[R1, E1, (K, B)]
    )(defaultLeft: => A, defaultRight: => B)(implicit
      ord: Ordering[K],
      trace: Trace
    ): ZStream[R1, E1, (K, (A, B))] =
      zipAllSortedByKeyWith(that)((_, defaultRight), (defaultLeft, _))((_, _))

    /**
     * Zips this stream that is sorted by distinct keys and the specified stream
     * that is sorted by distinct keys to produce a new stream that is sorted by
     * distinct keys. Keeps only values from this stream, using the specified
     * value `default` to fill in missing values.
     *
     * This allows zipping potentially unbounded streams of data by key while
     * holding at most one chunk of each stream at a time, but the caller is
     * responsible for ensuring that the streams are sorted by distinct keys.
     */
    def zipAllSortedByKeyLeft[R1 <: R, E1 >: E, B](
      that: => ZStream[R1, E1, (K, B)]
    )(default: => A)(implicit ord: Ordering[K], trace: Trace): ZStream[R1, E1, (K, A)] =
      zipAllSortedByKeyWith(that)(identity, _ => default)((a, _) => a)

    /**
     * Zips this stream that is sorted by distinct keys and the specified stream
     * that is sorted by distinct keys to produce a new stream that is sorted by
     * distinct keys. Keeps only values from that stream, using the specified
     * value `default` to fill in missing values.
     *
     * This allows zipping potentially unbounded streams of data by key while
     * holding at most one chunk of each stream at a time, but the caller is
     * responsible for ensuring that the streams are sorted by distinct keys.
     */
    def zipAllSortedByKeyRight[R1 <: R, E1 >: E, B](
      that: => ZStream[R1, E1, (K, B)]
    )(default: => B)(implicit ord: Ordering[K], trace: Trace): ZStream[R1, E1, (K, B)] =
      zipAllSortedByKeyWith(that)(_ => default, identity)((_, b) => b)

    /**
     * Zips this stream that is sorted by distinct keys and the specified stream
     * that is sorted by distinct keys to produce a new stream that is sorted by
     * distinct keys. Uses the functions `left`, `right`, and `both` to handle
     * the cases where a key and value exist in this stream, that stream, or
     * both streams.
     *
     * This allows zipping potentially unbounded streams of data by key while
     * holding at most one chunk of each stream at a time, but the caller is
     * responsible for ensuring that the streams are sorted by distinct keys.
     */
    def zipAllSortedByKeyWith[R1 <: R, E1 >: E, B, C](
      that: => ZStream[R1, E1, (K, B)]
    )(left: A => C, right: B => C)(
      both: (A, B) => C
    )(implicit ord: Ordering[K], trace: Trace): ZStream[R1, E1, (K, C)] = {
      sealed trait State
      case object DrainLeft                                extends State
      case object DrainRight                               extends State
      case object PullBoth                                 extends State
      final case class PullLeft(rightChunk: Chunk[(K, B)]) extends State
      final case class PullRight(leftChunk: Chunk[(K, A)]) extends State

      def pull(
        state: State,
        pullLeft: ZIO[R, Option[E], Chunk[(K, A)]],
        pullRight: ZIO[R1, Option[E1], Chunk[(K, B)]]
      ): ZIO[R1, Nothing, Exit[Option[E1], (Chunk[(K, C)], State)]] =
        state match {
          case DrainLeft =>
            pullLeft.fold(
              e => Exit.fail(e),
              leftChunk => Exit.succeed(leftChunk.map { case (k, a) => (k, left(a)) } -> DrainLeft)
            )
          case DrainRight =>
            pullRight.fold(
              e => Exit.fail(e),
              rightChunk => Exit.succeed(rightChunk.map { case (k, b) => (k, right(b)) } -> DrainRight)
            )
          case PullBoth =>
            pullLeft.unsome
              .zipPar(pullRight.unsome)
              .foldZIO(
                e => ZIO.succeed(Exit.fail(Some(e))),
                {
                  case (Some(leftChunk), Some(rightChunk)) =>
                    if (leftChunk.isEmpty && rightChunk.isEmpty) pull(PullBoth, pullLeft, pullRight)
                    else if (leftChunk.isEmpty) pull(PullLeft(rightChunk), pullLeft, pullRight)
                    else if (rightChunk.isEmpty) pull(PullRight(leftChunk), pullLeft, pullRight)
                    else ZIO.succeed(Exit.succeed(mergeSortedByKeyChunk(leftChunk, rightChunk)))
                  case (Some(leftChunk), None) =>
                    if (leftChunk.isEmpty) pull(DrainLeft, pullLeft, pullRight)
                    else ZIO.succeed(Exit.succeed(leftChunk.map { case (k, a) => (k, left(a)) } -> DrainLeft))
                  case (None, Some(rightChunk)) =>
                    if (rightChunk.isEmpty) pull(DrainRight, pullLeft, pullRight)
                    else
                      ZIO.succeed(Exit.succeed(rightChunk.map { case (k, b) => (k, right(b)) } -> DrainRight))
                  case (None, None) => ZIO.succeed(Exit.fail(None))
                }
              )
          case PullLeft(rightChunk) =>
            pullLeft.foldZIO(
              {
                case Some(e) => ZIO.succeed(Exit.fail(Some(e)))
                case None =>
                  ZIO.succeed(Exit.succeed(rightChunk.map { case (k, b) => (k, right(b)) } -> DrainRight))
              },
              leftChunk =>
                if (leftChunk.isEmpty) pull(PullLeft(rightChunk), pullLeft, pullRight)
                else ZIO.succeed(Exit.succeed(mergeSortedByKeyChunk(leftChunk, rightChunk)))
            )
          case PullRight(leftChunk) =>
            pullRight.foldZIO(
              {
                case Some(e) => ZIO.succeed(Exit.fail(Some(e)))
                case None    => ZIO.succeed(Exit.succeed(leftChunk.map { case (k, a) => (k, left(a)) } -> DrainLeft))
              },
              rightChunk =>
                if (rightChunk.isEmpty) pull(PullRight(leftChunk), pullLeft, pullRight)
                else ZIO.succeed(Exit.succeed(mergeSortedByKeyChunk(leftChunk, rightChunk)))
            )
        }

      def mergeSortedByKeyChunk(
        leftChunk: Chunk[(K, A)],
        rightChunk: Chunk[(K, B)]
      ): (Chunk[(K, C)], State) = {
        val builder       = ChunkBuilder.make[(K, C)]()
        var state         = null.asInstanceOf[State]
        val leftIterator  = leftChunk.iterator
        val rightIterator = rightChunk.iterator
        var leftTuple     = leftIterator.next()
        var rightTuple    = rightIterator.next()
        var k1            = leftTuple._1
        var a             = leftTuple._2
        var k2            = rightTuple._1
        var b             = rightTuple._2
        var loop          = true
        while (loop) {
          val compare = ord.compare(k1, k2)
          if (compare == 0) {
            builder += k1 -> both(a, b)
            if (leftIterator.hasNext && rightIterator.hasNext) {
              leftTuple = leftIterator.next()
              rightTuple = rightIterator.next()
              k1 = leftTuple._1
              a = leftTuple._2
              k2 = rightTuple._1
              b = rightTuple._2
            } else if (leftIterator.hasNext) {
              state = PullRight(Chunk.fromIterator(leftIterator))
              loop = false
            } else if (rightIterator.hasNext) {
              state = PullLeft(Chunk.fromIterator(rightIterator))
              loop = false
            } else {
              state = PullBoth
              loop = false
            }
          } else if (compare < 0) {
            builder += k1 -> left(a)
            if (leftIterator.hasNext) {
              leftTuple = leftIterator.next()
              k1 = leftTuple._1
              a = leftTuple._2
            } else {
              val rightBuilder = ChunkBuilder.make[(K, B)]()
              rightBuilder += rightTuple
              rightBuilder ++= rightIterator
              state = PullLeft(rightBuilder.result())
              loop = false
            }
          } else {
            builder += k2 -> right(b)
            if (rightIterator.hasNext) {
              rightTuple = rightIterator.next()
              k2 = rightTuple._1
              b = rightTuple._2
            } else {
              val leftBuilder = ChunkBuilder.make[(K, A)]()
              leftBuilder += leftTuple
              leftBuilder ++= leftIterator
              state = PullRight(leftBuilder.result())
              loop = false
            }
          }
        }
        (builder.result(), state)
      }

      self.combineChunks[R1, E1, State, (K, B), (K, C)](that)(PullBoth)(pull)
    }
  }

  private def mapDequeue[A, B](dequeue: Dequeue[A])(f: A => B): Dequeue[B] =
    new Dequeue.Internal[B] {
      def awaitShutdown(implicit trace: Trace): UIO[Unit] =
        dequeue.awaitShutdown
      def capacity: Int =
        dequeue.capacity
      def isShutdown(implicit trace: Trace): UIO[Boolean] =
        dequeue.isShutdown
      def shutdown(implicit trace: Trace): UIO[Unit] =
        dequeue.shutdown
      def size(implicit trace: Trace): UIO[Int] =
        dequeue.size
      def take(implicit trace: Trace): UIO[B] =
        dequeue.take.map(f)
      def takeAll(implicit trace: Trace): UIO[Chunk[B]] =
        dequeue.takeAll.map(_.map(f))
      def takeUpTo(max: Int)(implicit trace: Trace): UIO[Chunk[B]] =
        dequeue.takeUpTo(max).map(_.map(f))
    }

  /**
   * A variant of `groupBy` that retains the insertion order of keys.
   */
  private def groupBy[K, V](values: Iterable[V])(f: V => K): Chunk[(K, Chunk[V])] = {

    class GroupedBuilder extends Function1[K, ChunkBuilder[V]] { self =>
      val builder = ChunkBuilder.make[(K, ChunkBuilder[V])]()
      def apply(key: K): ChunkBuilder[V] = {
        val builder = ChunkBuilder.make[V]()
        self.builder += key -> builder
        builder
      }
      def result(): Chunk[(K, Chunk[V])] = {
        val chunk = builder.result()
        chunk.map { case (key, builder) => key -> builder.result() }
      }
    }

    val groupedBuilder = new GroupedBuilder
    val iterator       = values.iterator
    val map            = mutable.Map.empty[K, ChunkBuilder[V]]
    while (iterator.hasNext) {
      val value   = iterator.next()
      val key     = f(value)
      val builder = map.getOrElseUpdate(key, groupedBuilder(key))
      builder += value
    }
    groupedBuilder.result()
  }

  private def zipChunks[A, B, C](cl: Chunk[A], cr: Chunk[B], f: (A, B) => C): (Chunk[C], Either[Chunk[A], Chunk[B]]) =
    if (cl.size > cr.size)
      (cl.take(cr.size).zipWith(cr)(f), Left(cl.drop(cr.size)))
    else
      (cl.zipWith(cr.take(cl.size))(f), Right(cr.drop(cl.size)))

  private val emptyStream: ZStream[Any, Nothing, Nothing]          = new ZStream(ZChannel.unit)
  private val emptyStreamFn: Any => ZStream[Any, Nothing, Nothing] = (_: Any) => emptyStream

  // The default of `PartialFunction#applyOrElse` in the collect operators: it marks an element at which the
  // partial function is not defined, without allocating.
  private[stream] val noValueFn: Any => Any = (_: Any) => NoValue
}
