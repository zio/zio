/*
 * Copyright 2020-2024 John A. De Goes and the ZIO Contributors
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
import zio.internal.{NoValue, SingleThreadedRingBuffer}
import zio.stacktracer.TracingImplicits.disableAutoTrace
import zio.stream.encoding.EncodingException
import zio.stream.internal.CharacterSet.{BOM, CharsetUtf32BE, CharsetUtf32LE}

import java.nio.charset._
import java.nio.{ByteBuffer, CharBuffer}
import scala.collection.mutable.ArrayBuilder

/**
 * A `ZPipeline[Env, Err, In, Out]` is a polymorphic stream transformer.
 * Pipelines accept a stream as input, and return the transformed stream as
 * output.
 *
 * Pipelines can be thought of as a recipe for calling a bunch of methods on a
 * source stream, to yield a new (transformed) stream. A nice mental model is
 * the following type alias:
 *
 * {{{
 * type ZPipeline[Env, Err, In, Out] = ZStream[Env, Err, In] => ZStream[Env, Err, Out]
 * }}}
 *
 * This encoding of a pipeline with a type alias is not used because it does not
 * infer well. In its place, this class captures the polymorphism inherent to
 * many pipelines, which can therefore be more flexible about the environment
 * and error types of the streams they transform.
 *
 * There is no fundamental requirement for pipelines to exist, because
 * everything pipelines do can be done directly on a stream. However, because
 * pipelines separate the stream transformation from the source stream itself,
 * it becomes possible to abstract over stream transformations at the level of
 * values, creating, storing, and passing around reusable transformation
 * pipelines that can be applied to many different streams.
 *
 * A pipeline wraps a [[ZChannel]] (see `toChannel`). The companion object
 * builds pipelines from functions (`map`, `mapZIO`, `filter`), from a sink
 * (`fromSink`), from a channel (`fromChannel`), from a push function
 * (`fromPush`) or from a stream transformation (`fromFunction`), and has many
 * constructors that mirror methods of [[ZStream]]. Pipelines compose with `>>>`
 * and are applied to a stream with `ZStream#via` or `apply`.
 *
 * {{{
 * import zio._
 * import java.nio.charset.CharacterCodingException
 *
 * val lines: ZPipeline[Any, CharacterCodingException, Byte, String] =
 *   ZPipeline.utf8Decode >>> ZPipeline.splitLines
 *
 * val result: IO[CharacterCodingException, Chunk[String]] =
 *   ZStream.fromChunk(Chunk.fromArray("one\r\ntwo\n".getBytes("UTF-8"))).via(lines).runCollect
 * // Chunk(one,two)
 * }}}
 *
 * @see
 *   [[https://zio.dev/reference/stream/zpipeline/ ZPipeline]]
 */
final class ZPipeline[-Env, +Err, -In, +Out] private (
  val channel: ZChannel[Env, ZNothing, Chunk[In], Any, Err, Chunk[Out], Any]
) {
  self =>

  /** Attach this pipeline to the given stream */
  def apply[Env1 <: Env, Err1 >: Err](stream: => ZStream[Env1, Err1, In])(implicit
    trace: Trace
  ): ZStream[Env1, Err1, Out] =
    ZStream.suspend(stream).pipeThroughChannelOrFail(channel)

  /**
   * Composes two pipelines into one pipeline, by first applying the
   * transformation of this pipeline, and then applying the transformation of
   * the specified pipeline.
   */
  def >>>[Env1 <: Env, Err1 >: Err, Out2](
    that: => ZPipeline[Env1, Err1, Out, Out2]
  )(implicit trace: Trace): ZPipeline[Env1, Err1, In, Out2] =
    new ZPipeline(self.channel.pipeToOrFail(that.channel))

  /**
   * Compose this pipeline with a sink, resulting in a sink that processes
   * elements by piping them through this pipeline and piping the results into
   * the sink.
   */
  def >>>[Env1 <: Env, Err1 >: Err, Leftover, Out2](that: => ZSink[Env1, Err1, Out, Leftover, Out2])(implicit
    trace: Trace
  ): ZSink[Env1, Err1, In, Leftover, Out2] =
    ZSink.fromChannel(self.channel.pipeToOrFail(that.channel))

  /**
   * Composes two pipelines into one pipeline, by first applying the
   * transformation of the specified pipeline, and then applying the
   * transformation of this pipeline.
   */
  def <<<[Env1 <: Env, Err1 >: Err, In2](
    that: => ZPipeline[Env1, Err1, In2, In]
  )(implicit trace: Trace): ZPipeline[Env1, Err1, In2, Out] =
    ZPipeline.suspend(new ZPipeline(that.channel.pipeToOrFail(self.channel)))

  /**
   * Aggregates elements of this stream using the provided sink for as long as
   * the downstream operators on the stream are busy.
   *
   * This operator divides the stream into two asynchronous "islands". Operators
   * upstream of this operator run on one fiber, while downstream operators run
   * on another. Whenever the downstream fiber is busy processing elements, the
   * upstream fiber will feed elements into the sink until it signals
   * completion.
   *
   * Any sink can be used here, but see [[ZSink.foldWeightedZIO]] and
   * [[ZSink.foldUntilZIO]] for sinks that cover the common usecases.
   */
  def aggregateAsync[Env1 <: Env, Err1 >: Err, Out1 >: Out, Out2](sink: ZSink[Env1, Err1, Out1, Out1, Out2])(implicit
    trace: Trace
  ): ZPipeline[Env1, Err1, In, Out2] =
    self >>> ZPipeline.aggregateAsync(sink)

  /**
   * Like `aggregateAsyncWithinEither`, but only returns the `Right` results.
   */
  def aggregateAsyncWithin[Env1 <: Env, Err1 >: Err, Out1 >: Out, Out2](
    sink: ZSink[Env1, Err1, Out1, Out1, Out2],
    schedule: Schedule[Env1, Option[Out2], Any]
  )(implicit trace: Trace): ZPipeline[Env1, Err1, In, Out2] =
    self >>> ZPipeline.aggregateAsyncWithin(sink, schedule)

  /**
   * Aggregates elements using the provided sink until it completes, or until
   * the delay signalled by the schedule has passed.
   *
   * This operator divides the stream into two asynchronous islands. Operators
   * upstream of this operator run on one fiber, while downstream operators run
   * on another. Elements will be aggregated by the sink until the downstream
   * fiber pulls the aggregated value, or until the schedule's delay has passed.
   *
   * The schedule receives the last aggregate (`None` before the first one).
   * When the schedule's delay ends an aggregate, the stream emits the aggregate
   * as `Right` and then the schedule's output as `Left`; when the sink
   * completes first, it emits only the `Right`.
   */
  def aggregateAsyncWithinEither[Env1 <: Env, Err1 >: Err, Out1 >: Out, Out2, Out3](
    sink: ZSink[Env1, Err1, Out1, Out1, Out2],
    schedule: Schedule[Env1, Option[Out2], Out3]
  )(implicit trace: Trace): ZPipeline[Env1, Err1, In, Either[Out3, Out2]] =
    self >>> ZPipeline.aggregateAsyncWithinEither(sink, schedule)

  /**
   * A named version of the `>>>` operator.
   */
  def andThen[Env1 <: Env, Err1 >: Err, Out2](
    that: => ZPipeline[Env1, Err1, Out, Out2]
  )(implicit trace: Trace): ZPipeline[Env1, Err1, In, Out2] =
    self >>> that

  /**
   * Returns a new pipeline that only emits elements that are not equal to the
   * previous element emitted, using natural equality to determine whether two
   * elements are equal.
   */
  def changes(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    self >>> ZPipeline.changes

  /**
   * Returns a new pipeline that emits an element only when it differs from the
   * element immediately before it in the input, using `f` to decide whether two
   * elements are equal. The first element is always emitted. Each element is
   * compared with its input predecessor, also when that predecessor was not
   * emitted.
   */
  def changesWith(f: (Out, Out) => Boolean)(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    self >>> ZPipeline.changesWith(f)

  /**
   * Returns a new pipeline that emits an element only when it differs from the
   * element immediately before it in the input, using the effectful function
   * `f` to decide whether two elements are equal. The first element is always
   * emitted.
   */
  def changesWithZIO(f: (Out, Out) => UIO[Boolean])(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    self >>> ZPipeline.changesWithZIO(f)

  /**
   * Exposes the underlying chunks of the stream as a stream of chunks of
   * elements.
   */
  def chunks(implicit trace: Trace): ZPipeline[Env, Err, In, Chunk[Out]] =
    self >>> ZPipeline.mapChunks(Chunk.single[Chunk[Out]])

  /**
   * Performs a filter and map in a single step.
   */
  def collect[Out2](pf: PartialFunction[Out, Out2])(implicit trace: Trace): ZPipeline[Env, Err, In, Out2] =
    self >>> ZPipeline.collect(pf)

  /**
   * Emits the values inside `Left` elements and drops `Right` elements.
   */
  def collectLeft[A, B](implicit ev: Out <:< Either[A, B], trace: Trace): ZPipeline[Env, Err, In, A] =
    self.asInstanceOf[ZPipeline[Env, Err, In, Either[A, B]]] >>> ZPipeline.collectLeft[Err, A, B]

  /**
   * Emits the values inside `Some` elements and drops `None` elements.
   */
  def collectSome[Out2](implicit ev: Out <:< Option[Out2], trace: Trace): ZPipeline[Env, Err, In, Out2] =
    self.asInstanceOf[ZPipeline[Env, Err, In, Option[Out2]]] >>> ZPipeline.collectSome[Err, Out2]

  /**
   * Emits the values of `Exit.Success` elements and drops `Exit.Failure`
   * elements.
   */
  def collectSuccess[Out2, L1](implicit
    ev: Out <:< Exit[L1, Out2],
    trace: Trace
  ): ZPipeline[Env, Err, In, Out2] =
    self.asInstanceOf[ZPipeline[Env, Err, In, Exit[L1, Out2]]] >>> ZPipeline.collectSuccess

  /**
   * Emits the values inside `Right` elements and drops `Left` elements.
   */
  def collectRight[A, B](implicit ev: Out <:< Either[A, B], trace: Trace): ZPipeline[Env, Err, In, B] =
    self.asInstanceOf[ZPipeline[Env, Err, In, Either[A, B]]] >>> ZPipeline.collectRight[Err, A, B]

  /**
   * Transforms all elements of the pipeline for as long as the specified
   * partial function is defined.
   */
  def collectWhile[Out2](pf: PartialFunction[Out, Out2])(implicit trace: Trace): ZPipeline[Env, Err, In, Out2] =
    self >>> ZPipeline.collectWhile(pf)

  /**
   * Emits the values inside `Left` elements and ends the stream at the first
   * `Right`.
   */
  def collectWhileLeft[A, B](implicit ev: Out <:< Either[A, B], trace: Trace): ZPipeline[Env, Err, In, A] =
    self.asInstanceOf[ZPipeline[Env, Err, In, Either[A, B]]] >>> ZPipeline.collectWhileLeft

  /**
   * Emits the values inside `Right` elements and ends the stream at the first
   * `Left`.
   */
  def collectWhileRight[A, B](implicit ev: Out <:< Either[A, B], trace: Trace): ZPipeline[Env, Err, In, B] =
    self.asInstanceOf[ZPipeline[Env, Err, In, Either[A, B]]] >>> ZPipeline.collectWhileRight

  /**
   * Emits the values inside `Some` elements and ends the stream at the first
   * `None`.
   */
  def collectWhileSome[Out2](implicit ev: Out <:< Option[Out2], trace: Trace): ZPipeline[Env, Err, In, Out2] =
    self.asInstanceOf[ZPipeline[Env, Err, In, Option[Out2]]] >>> ZPipeline.collectWhileSome

  /**
   * Emits the values of `Exit.Success` elements and ends the stream at the
   * first `Exit.Failure`, without failing.
   */
  def collectWhileSuccess[Err2, Out2](implicit
    ev: Out <:< Exit[Err2, Out2],
    trace: Trace
  ): ZPipeline[Env, Err, In, Out2] =
    self.asInstanceOf[ZPipeline[Env, Err, In, Exit[Err2, Out2]]] >>> ZPipeline.collectWhileSuccess

  /**
   * Effectfully transforms all elements of the pipeline for as long as the
   * specified partial function is defined.
   */
  def collectWhileZIO[Env2 <: Env, Err2 >: Err, Out2](pf: PartialFunction[Out, ZIO[Env2, Err2, Out2]])(implicit
    trace: Trace
  ): ZPipeline[Env2, Err2, In, Out2] =
    self >>> ZPipeline.collectWhileZIO(pf)

  /**
   * A named version of the `<<<` operator.
   */
  def compose[Env1 <: Env, Err1 >: Err, In2](
    that: => ZPipeline[Env1, Err1, In2, In]
  )(implicit trace: Trace): ZPipeline[Env1, Err1, In2, Out] =
    self <<< that

  /**
   * Returns a new pipeline which is the same as this one but applies the given
   * function to the pipeline's input.
   */
  def contramap[In2](f: In2 => In)(implicit trace: Trace): ZPipeline[Env, Err, In2, Out] =
    ZPipeline.fromChannel(channel.contramapIn(_.map(f)))

  /**
   * Converts this pipeline to a pipeline that executes its effects but emits no
   * elements. Useful for running a pipeline only for its effects:
   *
   * {{{
   * import zio._
   *
   * val logOnly: ZPipeline[Any, Nothing, Int, Nothing] =
   *   ZPipeline.tap[Any, Nothing, Int](i => Console.printLine(s"got \$i").orDie).drain
   *
   * val result: UIO[Chunk[Nothing]] = ZStream(1, 2, 3).via(logOnly).runCollect
   * // prints got 1, got 2, got 3; result is Chunk()
   * }}}
   */
  def drain(implicit trace: Trace): ZPipeline[Env, Err, In, Nothing] =
    self >>> ZPipeline.drain

  /**
   * Transforms the input and output types of this pipeline using the specified
   * functions.
   */
  def dimap[In2, Out2](f: In2 => In, g: Out => Out2)(implicit trace: Trace): ZPipeline[Env, Err, In2, Out2] =
    contramap(f).map(g)

  /**
   * Drops the specified number of elements from this stream.
   */
  def drop(n: => Int)(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    self >>> ZPipeline.drop(n)

  /**
   * Drops elements up to and including the first element for which the
   * predicate is `true`, then emits the rest.
   */
  def dropUntil(f: Out => Boolean)(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    self >>> ZPipeline.dropUntil(f)

  /**
   * Drops elements up to and including the first element for which the
   * effectful predicate `f` returns `true`, then emits the rest.
   */
  def dropUntilZIO[Env1 <: Env, Err1 >: Err](f: Out => ZIO[Env1, Err1, Boolean])(implicit
    trace: Trace
  ): ZPipeline[Env1, Err1, In, Out] =
    self >>> ZPipeline.dropUntilZIO(f)

  /**
   * Drops the last specified number of elements from this pipeline.
   *
   * @note
   *   This combinator keeps `n` elements in memory. Be careful with big
   *   numbers.
   */
  def dropRight(n: => Int)(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    self >>> ZPipeline.dropRight(n)

  /**
   * Drops all elements of the pipeline for as long as the specified predicate
   * evaluates to `true`.
   */
  def dropWhile(f: Out => Boolean)(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    self >>> ZPipeline.dropWhile(f)

  /**
   * Drops elements for as long as the effectful predicate `f` returns `true`,
   * then emits the rest.
   */
  def dropWhileZIO[Env1 <: Env, Err1 >: Err](f: Out => ZIO[Env1, Err1, Boolean])(implicit
    trace: Trace
  ): ZPipeline[Env1, Err1, In, Out] =
    self >>> ZPipeline.dropWhileZIO(f)

  /**
   * Filters the elements emitted by this pipeline using the provided function.
   */
  def filter(f: Out => Boolean)(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    self >>> ZPipeline.filter(f)

  /**
   * Effectfully filters the elements emitted by this pipeline.
   */
  def filterZIO[Env2 <: Env, Err2 >: Err](f: Out => ZIO[Env2, Err2, Boolean])(implicit
    trace: Trace
  ): ZPipeline[Env2, Err2, In, Out] =
    self >>> ZPipeline.filterZIO(f)

  /**
   * Flattens the chunks emitted by this pipeline into their elements.
   */
  def flattenChunks[Out2](implicit ev: Out <:< Chunk[Out2], trace: Trace): ZPipeline[Env, Err, In, Out2] =
    self.asInstanceOf[ZPipeline[Env, Err, In, Chunk[Out2]]] >>> ZPipeline.flattenChunks[Out2]

  /**
   * Flattens [[Exit]] values. `Exit.Failure` values translate to pipeline
   * failures while `Exit.Success` values translate to stream elements.
   */
  def flattenExit[Err2, Out2](implicit ev: Out <:< Exit[Err2, Out2], trace: Trace): ZPipeline[Env, Err2, In, Out2] =
    self.asInstanceOf[ZPipeline[Env, Err2, In, Exit[Err2, Out2]]] >>> ZPipeline.flattenExit[Err2, Out2]

  /**
   * Flattens the iterables emitted by this pipeline into their elements.
   */
  def flattenIterables[Out2](implicit ev: Out <:< Iterable[Out2], trace: Trace): ZPipeline[Env, Err, In, Out2] =
    self.asInstanceOf[ZPipeline[Env, Err, In, Iterable[Out2]]] >>> ZPipeline.flattenIterables[Out2]

  /**
   * Flattens the `Take` values emitted by this pipeline: emits the elements of
   * each successful `Take`, fails with the cause of a failed `Take` and ends
   * the stream at `Take.end`.
   */
  def flattenTake[Err1 >: Err, Out2](implicit
    ev: Out <:< Take[Err1, Out2],
    trace: Trace
  ): ZPipeline[Env, Err1, In, Out2] =
    self.asInstanceOf[ZPipeline[Env, Err1, In, Take[Err1, Out2]]] >>> ZPipeline.flattenTake

  /**
   * Groups the elements emitted by this pipeline into chunks of `chunkSize`
   * elements; the last chunk can be smaller. A `chunkSize` less than 1 is
   * treated as 1.
   *
   * @param chunkSize
   *   size of the chunk
   */
  def grouped(chunkSize: => Int)(implicit trace: Trace): ZPipeline[Env, Err, In, Chunk[Out]] =
    self >>> ZPipeline.grouped(chunkSize)

  /**
   * Partitions the stream with the specified chunkSize or until the specified
   * duration has passed, whichever is satisfied first.
   */
  def groupedWithin(chunkSize: => Int, within: => Duration)(implicit
    trace: Trace
  ): ZPipeline[Env, Err, In, Chunk[Out]] =
    self >>> ZPipeline.groupedWithin(chunkSize, within)

  /**
   * Intersperse pipeline with provided element similar to
   * <code>List.mkString</code>.
   */
  def intersperse[Out2 >: Out](middle: => Out2)(implicit trace: Trace): ZPipeline[Env, Err, In, Out2] =
    self >>> ZPipeline.intersperse(middle)

  /**
   * Intersperse and also add a prefix and a suffix
   */
  def intersperse[Out2 >: Out](start: => Out2, middle: => Out2, end: => Out2)(implicit
    trace: Trace
  ): ZPipeline[Env, Err, In, Out2] =
    self >>> ZPipeline.intersperse(start, middle, end)

  /**
   * Transforms the elements of this pipeline using the supplied function.
   */
  def map[Out2](f: Out => Out2)(implicit trace: Trace): ZPipeline[Env, Err, In, Out2] =
    self >>> ZPipeline.map(f)

  /**
   * Statefully maps over the elements of this pipeline to produce new elements.
   */
  def mapAccum[State, Out2](
    s: => State
  )(f: (State, Out) => (State, Out2))(implicit trace: Trace): ZPipeline[Env, Err, In, Out2] =
    self >>> ZPipeline.mapAccum(s)(f)

  /**
   * Statefully and effectfully maps over the elements of this pipeline to
   * produce new elements.
   */
  def mapAccumZIO[Env2 <: Env, Err2 >: Err, State, Out2](
    s: => State
  )(f: (State, Out) => ZIO[Env2, Err2, (State, Out2)])(implicit trace: Trace): ZPipeline[Env2, Err2, In, Out2] =
    self >>> ZPipeline.mapAccumZIO(s)(f)

  /**
   * Transforms the chunks emitted by this stream.
   */
  def mapChunks[Out2](
    f: Chunk[Out] => Chunk[Out2]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, Out2] =
    self >>> ZPipeline.mapChunks(f)

  /**
   * Creates a pipeline that maps chunks of elements with the specified effect.
   */
  def mapChunksZIO[Env2 <: Env, Err2 >: Err, Out2](
    f: Chunk[Out] => ZIO[Env2, Err2, Chunk[Out2]]
  )(implicit trace: Trace): ZPipeline[Env2, Err2, In, Out2] =
    self >>> ZPipeline.mapChunksZIO(f)

  /**
   * Creates a pipeline that maps elements with the specified function that
   * returns a stream.
   */
  def mapStream[Env2 <: Env, Err2 >: Err, Out2](
    f: Out => ZStream[Env2, Err2, Out2]
  )(implicit trace: Trace): ZPipeline[Env2, Err2, In, Out2] =
    self >>> ZPipeline.mapStream(f)

  /**
   * Creates a pipeline that maps elements with the specified effectful
   * function.
   */
  def mapZIO[Env2 <: Env, Err2 >: Err, Out2](
    f: Out => ZIO[Env2, Err2, Out2]
  )(implicit trace: Trace): ZPipeline[Env2, Err2, In, Out2] =
    self >>> ZPipeline.mapZIO(f)

  /**
   * Creates a pipeline that maps over elements of the stream with the specified
   * effectful function.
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
  def mapZIOChunked[Env2 <: Env, Err2 >: Err, Out2](
    f: Out => ZIO[Env2, Err2, Out2]
  )(implicit trace: Trace): ZPipeline[Env2, Err2, In, Out2] =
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
   * @param n
   *   The maximum number of elements to map in parallel. Uses a default
   *   `bufferSize` of 16, so the internal buffer holds up to `n + 16` in-flight
   *   elements (unbounded when `n + 16 > 65536`), meaning a very large `n` with
   *   a slow consumer will read ahead through the stream.
   * @note
   *   This combinator destroys the chunking structure. It's recommended to use
   *   rechunk afterwards.
   */
  def mapZIOPar[Env2 <: Env, Err2 >: Err, Out2](n: => Int)(f: Out => ZIO[Env2, Err2, Out2])(implicit
    trace: Trace
  ): ZPipeline[Env2, Err2, In, Out2] =
    mapZIOPar[Env2, Err2, Out2](n, 16)(f)

  /**
   * Maps over elements of the stream with the specified effectful function,
   * executing up to `n` invocations of `f` concurrently. Transformed elements
   * are emitted in the original order, each in its own chunk. `bufferSize` is
   * the number of elements that can be buffered downstream.
   *
   * While `n` invocations of `f` run, the next input element is already pulled,
   * and waits. To run an effect only for the elements that `f` can process
   * right away, call it in `f`, not before this operator.
   */
  def mapZIOPar[Env2 <: Env, Err2 >: Err, Out2](n: => Int, bufferSize: => Int = 16)(f: Out => ZIO[Env2, Err2, Out2])(
    implicit trace: Trace
  ): ZPipeline[Env2, Err2, In, Out2] =
    self >>> ZPipeline.mapZIOPar(n, bufferSize)(f)

  /**
   * Maps over elements of the stream with the specified effectful function,
   * executing up to `n` invocations of `f` concurrently. The element order is
   * not enforced by this combinator, and elements may be reordered.
   *
   * While `n` invocations of `f` run, the next input element is already pulled,
   * and waits. To run an effect only for the elements that `f` can process
   * right away, call it in `f`, not before this operator.
   */
  def mapZIOParUnordered[Env2 <: Env, Err2 >: Err, Out2](n: => Int)(f: Out => ZIO[Env2, Err2, Out2])(implicit
    trace: Trace
  ): ZPipeline[Env2, Err2, In, Out2] =
    mapZIOParUnordered[Env2, Err2, Out2](n, 16)(f)

  /**
   * Maps over elements of the stream with the specified effectful function,
   * executing up to `n` invocations of `f` concurrently. The element order is
   * not enforced by this combinator, and elements may be reordered.
   *
   * While `n` invocations of `f` run, the next input element is already pulled,
   * and waits. To run an effect only for the elements that `f` can process
   * right away, call it in `f`, not before this operator.
   */
  def mapZIOParUnordered[Env2 <: Env, Err2 >: Err, Out2](n: => Int, bufferSize: => Int = 16)(
    f: Out => ZIO[Env2, Err2, Out2]
  )(implicit trace: Trace): ZPipeline[Env2, Err2, In, Out2] =
    self >>> ZPipeline.mapZIOParUnordered(n, bufferSize)(f)

  /**
   * Transforms the errors emitted by this pipeline using `f`.
   */
  def mapError[Err2](
    f: Err => Err2
  )(implicit trace: Trace): ZPipeline[Env, Err2, In, Out] =
    new ZPipeline(self.channel.mapError(f))

  /**
   * Transforms the full [[Cause]] of this pipeline's failures using `f`, so
   * that defects and interruptions can be seen and changed as well.
   */
  def mapErrorCause[Err2](
    f: Cause[Err] => Cause[Err2]
  )(implicit trace: Trace): ZPipeline[Env, Err2, In, Out] =
    new ZPipeline(self.channel.mapErrorCause(f))

  /**
   * Transforms the errors emitted by this pipeline using the effectful function
   * `f`.
   */
  def mapErrorZIO[Env1 <: Env, Err2](
    f: Err => URIO[Env1, Err2]
  )(implicit trace: Trace): ZPipeline[Env1, Err2, In, Out] =
    new ZPipeline(self.channel.mapErrorZIO(f))

  /**
   * Translates pipeline failure into death of the fiber, making all failures
   * unchecked and not a part of the type of the effect.
   */
  def orDie(implicit
    ev: Err <:< Throwable,
    trace: Trace
  ): ZPipeline[Env, Nothing, In, Out] =
    orDieWith(ev)

  /**
   * Converts the failure of this pipeline into a defect, using `f` to turn the
   * `Err` value into a `Throwable`.
   */
  def orDieWith(f: Err => Throwable)(implicit trace: Trace): ZPipeline[Env, Nothing, In, Out] =
    new ZPipeline(self.channel.orDieWith(f))

  /**
   * Takes the specified number of elements from this pipeline.
   */
  def take(n: => Long)(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    self >>> ZPipeline.take(n)

  /**
   * Emits elements up to and including the first element for which the
   * predicate is `true`, then ends the stream.
   */
  def takeUntil(f: Out => Boolean)(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    self >>> ZPipeline.takeUntil(f)

  /**
   * Emits elements up to and including the first element for which the
   * effectful predicate returns `true`, then ends the stream.
   */
  def takeUntilZIO[Env1 <: Env, Err1 >: Err](f: Out => ZIO[Env1, Err1, Boolean])(implicit
    trace: Trace
  ): ZPipeline[Env1, Err1, In, Out] =
    self >>> ZPipeline.takeUntilZIO(f)

  /**
   * Takes all elements of the pipeline for as long as the specified predicate
   * evaluates to `true`.
   */
  def takeWhile(f: Out => Boolean)(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    self >>> ZPipeline.takeWhile(f)

  /**
   * Takes all elements of the pipeline for as long as the specified effectual
   * predicate evaluates to `true`.
   */
  def takeWhileZIO[Env1 <: Env, Err1 >: Err](f: Out => ZIO[Env1, Err1, Boolean])(implicit
    trace: Trace
  ): ZPipeline[Env1, Err1, In, Out] =
    self >>> ZPipeline.takeWhileZIO(f)

  /**
   * Adds an effect to consumption of every element of the pipeline.
   */
  def tap[Env2 <: Env, Err2 >: Err](f: Out => ZIO[Env2, Err2, Any])(implicit
    trace: Trace
  ): ZPipeline[Env2, Err2, In, Out] =
    self >>> ZPipeline.tap(f)

  /**
   * Throttles the chunks of this pipeline according to the given bandwidth
   * parameters using the token bucket algorithm. Allows for burst in the
   * processing of elements by allowing the token bucket to accumulate tokens up
   * to a `units + burst` threshold. Chunks that do not meet the bandwidth
   * constraints are dropped. The weight of each chunk is determined by the
   * `costFn` function.
   */
  def throttleEnforce(units: Long, duration: => Duration, burst: => Long = 0)(
    costFn: Chunk[Out] => Long
  )(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    self >>> ZPipeline.throttleEnforce(units, duration, burst)(costFn)

  /**
   * Throttles the chunks of this pipeline according to the given bandwidth
   * parameters using the token bucket algorithm. Allows for burst in the
   * processing of elements by allowing the token bucket to accumulate tokens up
   * to a `units + burst` threshold. Chunks that do not meet the bandwidth
   * constraints are dropped. The weight of each chunk is determined by the
   * `costFn` effectful function.
   */
  def throttleEnforceZIO[Env2 <: Env, Err2 >: Err](units: => Long, duration: => Duration, burst: => Long = 0)(
    costFn: Chunk[Out] => ZIO[Env2, Err2, Long]
  )(implicit trace: Trace): ZPipeline[Env2, Err2, In, Out] =
    self >>> ZPipeline.throttleEnforceZIO(units, duration, burst)(costFn)

  /**
   * Delays the chunks of this pipeline according to the given bandwidth
   * parameters using the token bucket algorithm. Allows for burst in the
   * processing of elements by allowing the token bucket to accumulate tokens up
   * to a `units + burst` threshold. The weight of each chunk is determined by
   * the `costFn` function.
   */
  def throttleShape(units: => Long, duration: => Duration, burst: Long = 0)(
    costFn: Chunk[Out] => Long
  )(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    self >>> ZPipeline.throttleShape(units, duration, burst)(costFn)

  /**
   * Delays the chunks of this pipeline according to the given bandwidth
   * parameters using the token bucket algorithm. Allows for burst in the
   * processing of elements by allowing the token bucket to accumulate tokens up
   * to a `units + burst` threshold. The weight of each chunk is determined by
   * the `costFn` effectful function.
   */
  def throttleShapeZIO[Env2 <: Env, Err2 >: Err](units: => Long, duration: => Duration, burst: => Long = 0)(
    costFn: Chunk[Out] => ZIO[Env2, Err2, Long]
  )(implicit trace: Trace): ZPipeline[Env2, Err2, In, Out] =
    self >>> ZPipeline.throttleShapeZIO(units, duration, burst)(costFn)

  /** Converts this pipeline to its underlying channel */
  def toChannel: ZChannel[Env, ZNothing, Chunk[In], Any, Err, Chunk[Out], Any] =
    self.channel

  /**
   * Pairs each element emitted by this pipeline with its index, starting at 0.
   */
  def zipWithIndex(implicit trace: Trace): ZPipeline[Env, Err, In, (Out, Long)] =
    self >>> ZPipeline.zipWithIndex

  /**
   * Pairs each element emitted by this pipeline with the next one, or with
   * `None` for the last element.
   */
  def zipWithNext(implicit trace: Trace): ZPipeline[Env, Err, In, (Out, Option[Out])] =
    self >>> ZPipeline.zipWithNext

  /**
   * Pairs each element emitted by this pipeline with the previous one, or with
   * `None` for the first element.
   */
  def zipWithPrevious(implicit trace: Trace): ZPipeline[Env, Err, In, (Option[Out], Out)] =
    self >>> ZPipeline.zipWithPrevious

  /**
   * Pairs each element emitted by this pipeline with the previous and the next
   * element, using `None` where there is no such element.
   */
  def zipWithPreviousAndNext(implicit trace: Trace): ZPipeline[Env, Err, In, (Option[Out], Out, Option[Out])] =
    self >>> ZPipeline.zipWithPreviousAndNext

}

/**
 * Constructors for [[ZPipeline]]: from functions and effects (`map`, `mapZIO`,
 * `filter`), from a sink, channel, push function or stream transformation
 * (`fromSink`, `fromChannel`, `fromPush`, `fromFunction`), text decoders,
 * encoders and line splitting (`utf8Decode`, `utf8Encode`, `splitLines`), and
 * pipelines that mirror methods of [[ZStream]].
 */
object ZPipeline extends ZPipelinePlatformSpecificConstructors {

  /**
   * The smallest buffer that the pipelines that encode or decode characters
   * use. A coder that finds no room for a whole character asks for more room,
   * so with a smaller buffer it would ask forever. No character of a supported
   * charset needs more than 16 bytes, or more than 2 `Char`s.
   */
  private final val MinCoderBufferSize = 16

  private def coderBufferSize(size: Int): Int = math.max(size, MinCoderBufferSize)

  /**
   * Aggregates elements of this stream using the provided sink for as long as
   * the downstream operators on the stream are busy.
   *
   * This operator divides the stream into two asynchronous "islands". Operators
   * upstream of this operator run on one fiber, while downstream operators run
   * on another. Whenever the downstream fiber is busy processing elements, the
   * upstream fiber will feed elements into the sink until it signals
   * completion.
   *
   * Any sink can be used here, but see [[ZSink.foldWeightedZIO]] and
   * [[ZSink.foldUntilZIO]] for sinks that cover the common usecases.
   */
  def aggregateAsync[Env, Err, In, Out](sink: => ZSink[Env, Err, In, In, Out])(implicit
    trace: Trace
  ): ZPipeline[Env, Err, In, Out] =
    ZPipeline.fromFunction(_.aggregateAsync(sink))

  /**
   * Like `aggregateAsyncWithinEither`, but only returns the `Right` results.
   */
  def aggregateAsyncWithin[Env, Err, In, Out](
    sink: => ZSink[Env, Err, In, In, Out],
    schedule: => Schedule[Env, Option[Out], Any]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    ZPipeline.fromFunction(_.aggregateAsyncWithin(sink, schedule))

  /**
   * Aggregates elements using the provided sink until it completes, or until
   * the delay signalled by the schedule has passed.
   *
   * This operator divides the stream into two asynchronous islands. Operators
   * upstream of this operator run on one fiber, while downstream operators run
   * on another. Elements will be aggregated by the sink until the downstream
   * fiber pulls the aggregated value, or until the schedule's delay has passed.
   *
   * The schedule receives the last aggregate (`None` before the first one).
   * When the schedule's delay ends an aggregate, the stream emits the aggregate
   * as `Right` and then the schedule's output as `Left`; when the sink
   * completes first, it emits only the `Right`.
   */
  def aggregateAsyncWithinEither[Env, Err, In, Out, Out2](
    sink: => ZSink[Env, Err, In, In, Out],
    schedule: => Schedule[Env, Option[Out], Out2]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, Either[Out2, Out]] =
    ZPipeline.fromFunction(_.aggregateAsyncWithinEither(sink, schedule))

  /**
   * A shorter version of [[ZPipeline.identity]], which can facilitate more
   * compact definition of pipelines.
   *
   * {{{
   * val odd: ZPipeline[Any, Nothing, Int, Int] =
   *   ZPipeline[Int] >>> ZPipeline.filter[Int](_ % 2 != 0)
   * }}}
   */
  def apply[In](implicit trace: Trace): ZPipeline[Any, Nothing, In, In] =
    identity[In]

  /**
   * Creates a pipeline that emits all elements of the stream, then the provided
   * chunk. The chunk is emitted only when the stream ends without failing.
   */
  def append[In](values: => Chunk[In])(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] =
    new ZPipeline(ZChannel.identity[Nothing, Chunk[In], Any] *> ZChannel.write(values))

  /**
   * A dynamic pipeline that first collects `n` elements from the stream, then
   * creates another pipeline with the function `f` and sends all the following
   * elements through that. The collected elements are only passed to `f`, not
   * through the new pipeline. When the stream ends before `n` elements arrive,
   * `f` receives the elements collected so far.
   */
  def branchAfter[Env, Err, In, Out](
    n: => Int
  )(f: Chunk[In] => ZPipeline[Env, Err, In, Out])(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    ZPipeline.suspend {
      def bufferring(acc: Chunk[In]): ZChannel[Env, ZNothing, Chunk[In], Any, Err, Chunk[Out], Any] =
        ZChannel
          .readWithCause(
            (inElem: Chunk[In]) => {
              val nextSz = acc.size + inElem.size
              if (nextSz >= n) {
                val (b1, b2) = inElem.splitAt(n - acc.size)
                running(acc ++ b1, b2)
              } else {
                bufferring(acc ++ inElem)
              }
            },
            (err: Cause[Err]) => ZChannel.refailCause(err),
            (done: Any) => running(acc, Chunk.empty)
          )

      def running(
        prefix: Chunk[In],
        leftOver: Chunk[In]
      ): ZChannel[Env, ZNothing, Chunk[In], Any, Err, Chunk[Out], Any] = {
        val nextUpstream = ZPipeline.prepend(leftOver)
        val pl           = f(prefix)
        val resPl        = nextUpstream >>> pl
        resPl.toChannel
      }

      ZPipeline.fromChannel(bufferring(Chunk.empty))
    }

  /**
   * Creates a pipeline that emits an element only when it is not equal (`==`)
   * to the element immediately before it. The first element is always emitted.
   */
  def changes[Err, In](implicit trace: Trace): ZPipeline[Any, Err, In, In] =
    changesWith(_ == _)

  /**
   * Creates a pipeline that emits an element only when it differs from the
   * element immediately before it in the input, using `f` to decide whether two
   * elements are equal. The first element is always emitted. Each element is
   * compared with its input predecessor, also when that predecessor was not
   * emitted.
   */
  def changesWith[Err, In](f: (In, In) => Boolean)(implicit trace: Trace): ZPipeline[Any, Err, In, In] = {
    // `previous` is the element before this chunk, or `NoValue` before the first element of the stream:
    // elements can be `null`. For the same reason, the output is built in an array of references: a `ChunkBuilder`
    // whose first element is a boxed `Int` would store a later `null` as `0`.
    def writer(previous: In): ZChannel[Any, Err, Chunk[In], Any, Err, Chunk[In], Unit] =
      ZChannel.readWithCause(
        (chunk: Chunk[In]) => {
          val iterator = chunk.chunkIterator
          var prev     = previous
          var index    = 0
          // Until the first repeated element, every element is kept: if there is none, the chunk is written as it
          // is, without copying it.
          var isKept = true
          while (isKept && iterator.hasNextAt(index)) {
            val in             = iterator.nextAt(index)
            val isFirstElement = prev.asInstanceOf[AnyRef] eq NoValue
            isKept = isFirstElement || !f(prev, in)
            prev = in
            index += 1
          }

          val out =
            if (isKept) chunk
            else {
              // The element at `index - 1` is the first repeated one: the elements before it are kept. They are read
              // with a new iterator, because the iterator of some chunks can be read only once.
              val builder = ArrayBuilder.make[AnyRef]
              val prefix  = chunk.chunkIterator
              var kept    = 0
              while (kept < index - 1) {
                builder += prefix.nextAt(kept).asInstanceOf[AnyRef]
                kept += 1
              }
              // `prev` is an element of this chunk from here on.
              while (iterator.hasNextAt(index)) {
                val in = iterator.nextAt(index)
                if (!f(prev, in)) builder += in.asInstanceOf[AnyRef]
                prev = in
                index += 1
              }
              Chunk.fromArray(builder.result()).asInstanceOf[Chunk[In]]
            }

          // `*>` takes its argument by name: passing the `var` itself would box it.
          val last = prev
          ZChannel.write(out) *> writer(last)
        },
        (cause: Cause[Err]) => ZChannel.refailCause(cause),
        ZChannel.unitChannelFn
      )

    new ZPipeline(writer(NoValue.asInstanceOf[In]))
  }

  /**
   * Creates a pipeline that emits an element only when it differs from the
   * element immediately before it in the input, using the effectful function
   * `f` to decide whether two elements are equal. The first element is always
   * emitted.
   */
  def changesWithZIO[Env, Err, In](
    f: (In, In) => ZIO[Env, Err, Boolean]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, In] = {
    type Channel = ZChannel[Env, Err, Chunk[In], Any, Err, Chunk[In], Unit]

    // `previous` is the element before this chunk, or `NoValue` before the first element of the stream:
    // elements can be `null`. For the same reason, the output is built in an array of references: a `ChunkBuilder`
    // whose first element is a boxed `Int` would store a later `null` as `0`.
    def writer(previous: In): Channel =
      ZChannel.readWithCause(
        (chunk: Chunk[In]) =>
          // `suspendSucceed` runs `f` in the fiber's own loop: a fatal error stays fatal, and a defect keeps its trace
          ZChannel.unwrap(ZIO.suspendSucceed {
            val iterator = chunk.chunkIterator
            val builder  = ArrayBuilder.make[AnyRef]

            // An `Exit.Success` is consumed by the `while` loop, without recursing, so a long run of them
            // cannot overflow the stack. Any other effect ends the `while` loop: the rest of the chunk
            // runs in its `flatMap`, which the fiber runs without growing the stack.
            def loop(start: Int, previous: In): ZIO[Env, Err, Channel] = {
              var index                        = start
              var prev                         = previous
              var next: ZIO[Env, Err, Channel] = null
              while (next eq null) {
                if (iterator.hasNextAt(index)) {
                  val in             = iterator.nextAt(index)
                  val isFirstElement = prev.asInstanceOf[AnyRef] eq NoValue
                  if (isFirstElement) {
                    builder += in.asInstanceOf[AnyRef]
                    prev = in
                    index += 1
                  } else
                    f(prev, in) match {
                      case Exit.Success(equal) =>
                        if (!equal) builder += in.asInstanceOf[AnyRef]
                        prev = in
                        index += 1
                      case effect =>
                        val i = index
                        next = effect.flatMap { equal =>
                          if (!equal) builder += in.asInstanceOf[AnyRef]
                          loop(i + 1, in)
                        }
                    }
                } else {
                  // `*>` takes its argument by name: passing the `var` itself would box it.
                  val last = prev
                  next = Exit.succeed(
                    ZChannel.write(Chunk.fromArray(builder.result()).asInstanceOf[Chunk[In]]) *> writer(last)
                  )
                }
              }
              next
            }

            loop(0, previous)
          }),
        (cause: Cause[Err]) => ZChannel.refailCause(cause),
        ZChannel.unitChannelFn
      )

    new ZPipeline(writer(NoValue.asInstanceOf[In]))
  }

  /**
   * Creates a pipeline that exposes the chunk structure of the stream.
   */
  def chunks[In](implicit trace: Trace): ZPipeline[Any, Nothing, In, Chunk[In]] =
    mapChunks(Chunk.single(_))

  /**
   * Creates a pipeline that collects elements with the specified partial
   * function.
   *
   * {{{
   * ZPipeline.collect[Option[Int], Int] { case Some(v) => v }
   * }}}
   */
  def collect[In, Out](f: PartialFunction[In, Out])(implicit trace: Trace): ZPipeline[Any, Nothing, In, Out] =
    new ZPipeline(ZChannel.identity[Nothing, Chunk[In], Any].mapOut(_.collect(f)))

  /**
   * Creates a pipeline that emits the values inside `Left` elements and drops
   * `Right` elements.
   */
  def collectLeft[Err, A, B](implicit trace: Trace): ZPipeline[Any, Err, Either[A, B], A] =
    collect { case Left(a) => a }

  /**
   * Creates a pipeline that emits the values inside `Some` elements and drops
   * `None` elements.
   */
  def collectSome[Err, A](implicit trace: Trace): ZPipeline[Any, Err, Option[A], A] =
    collect { case Some(a) => a }

  /**
   * Creates a pipeline that emits the values of `Exit.Success` elements and
   * drops `Exit.Failure` elements.
   */
  def collectSuccess[A, B](implicit trace: Trace): ZPipeline[Any, Nothing, Exit[B, A], A] =
    collect { case Exit.Success(a) => a }

  /**
   * Creates a pipeline that emits the values inside `Right` elements and drops
   * `Left` elements.
   */
  def collectRight[Err, A, B](implicit trace: Trace): ZPipeline[Any, Err, Either[A, B], B] =
    collect { case Right(b) => b }

  /**
   * Creates a pipeline that maps elements with the partial function `pf` for as
   * long as it is defined, and ends the stream at the first element for which
   * it is not.
   */
  def collectWhile[Err, In, Out](pf: PartialFunction[In, Out])(implicit trace: Trace): ZPipeline[Any, Err, In, Out] = {
    lazy val loop: ZChannel[Any, Err, Chunk[In], Any, Err, Chunk[Out], Any] =
      ZChannel.readWith[Any, Err, Chunk[In], Any, Err, Chunk[Out], Any](
        in => {
          val mapped = in.collectWhile(pf)
          if (mapped.size == in.size)
            ZChannel.write(mapped) *> loop
          else
            ZChannel.write(mapped)
        },
        ZChannel.fail(_),
        ZChannel.succeed(_)
      )

    new ZPipeline(loop)
  }

  /**
   * Creates a pipeline that emits the values inside `Left` elements and ends
   * the stream at the first `Right`.
   */
  def collectWhileLeft[Err, A, B](implicit trace: Trace): ZPipeline[Any, Err, Either[A, B], A] =
    collectWhile { case Left(a) => a }

  /**
   * Creates a pipeline that emits the values inside `Right` elements and ends
   * the stream at the first `Left`.
   */
  def collectWhileRight[Err, A, B](implicit trace: Trace): ZPipeline[Any, Err, Either[A, B], B] =
    collectWhile { case Right(b) => b }

  /**
   * Creates a pipeline that emits the values inside `Some` elements and ends
   * the stream at the first `None`.
   */
  def collectWhileSome[Err, A](implicit trace: Trace): ZPipeline[Any, Err, Option[A], A] =
    collectWhile { case Some(a) => a }

  /**
   * Creates a pipeline that emits the values of `Exit.Success` elements and
   * ends the stream at the first `Exit.Failure`, without failing.
   */
  def collectWhileSuccess[Err, A](implicit trace: Trace): ZPipeline[Any, Nothing, Exit[Err, A], A] =
    collectWhile { case Exit.Success(a) => a }

  /**
   * Creates a pipeline that runs the effect returned by the partial function
   * `pf` for each element and emits its result, for as long as `pf` is defined,
   * and ends the stream at the first element for which it is not.
   */
  def collectWhileZIO[Env, Err, In, Out](
    pf: PartialFunction[In, ZIO[Env, Err, Out]]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, Out] = {
    def loop(
      chunkIterator: Chunk.ChunkIterator[In],
      index: Int
    ): ZChannel[Env, Err, Chunk[In], Any, Err, Chunk[Out], Any] =
      if (chunkIterator.hasNextAt(index))
        ZChannel.unwrap {
          val result    = pf.applyOrElse[In, Any](chunkIterator.nextAt(index), ZStream.noValueFn)
          val isDefined = result.asInstanceOf[AnyRef] ne NoValue
          if (isDefined)
            result
              .asInstanceOf[ZIO[Env, Err, Out]]
              .map(a1 => ZChannel.write(Chunk.single(a1)) *> loop(chunkIterator, index + 1))
          else ZChannel.unitChannelExit
        }
      else
        ZChannel.readWithCause(
          elem => loop(elem.chunkIterator, 0),
          err => ZChannel.refailCause(err),
          done => ZChannel.succeed(done)
        )

    new ZPipeline(loop(Chunk.ChunkIterator.empty, 0))
  }

  /**
   * Creates a pipeline that consumes all elements and emits none. Upstream
   * effects still run.
   */
  def drain[Err](implicit trace: Trace): ZPipeline[Any, Err, Any, Nothing] =
    new ZPipeline(ZChannel.identity[Err, Any, Any].drain)

  def dropRight[Err, In](n: => Int)(implicit trace: Trace): ZPipeline[Any, Err, In, In] =
    ZPipeline.suspend {
      if (n <= 0) ZPipeline.identity[In]
      else
        new ZPipeline({
          val queue = SingleThreadedRingBuffer[In](n)

          lazy val reader: ZChannel[Any, Err, Chunk[In], Any, Err, Chunk[In], Unit] =
            ZChannel.readWithCause(
              (in: Chunk[In]) => {
                val outs = in.flatMap { elem =>
                  val head = queue.head
                  queue.put(elem)
                  head
                }

                ZChannel.write(outs) *> reader
              },
              ZChannel.refailCause,
              ZChannel.unitChannelFn
            )

          reader
        })
    }

  /**
   * Delays the emission of values by holding new values for a set duration. If
   * no new values arrive during that time the value is emitted, however if a
   * new value is received during the holding period the previous value is
   * discarded and the process is repeated with the new value.
   *
   * This operator is useful if you have a stream of "bursty" events which
   * eventually settle down and you only need the final event of the burst.
   *
   * @example
   *   A search engine may only want to initiate a search after a user has
   *   paused typing so as to not prematurely recommend results.
   */
  def debounce[In](d: => Duration)(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] =
    ZPipeline.fromFunction(_.debounce(d))

  /**
   * Creates a pipeline that decodes a stream of bytes into a stream of strings
   * using the given charset. It fails with a
   * `java.nio.charset.CharacterCodingException` when the input is not valid in
   * the charset.
   */
  def decodeStringWith(
    charset: => Charset
  )(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, Byte, String] =
    ZPipeline.suspend {
      val decoding = new StringDecoding(charset.newDecoder(), DefaultCharsetBufferSize)
      new ZPipeline(charsetCodecChannel(decoding))
    }

  /**
   * Creates a pipeline that decodes a stream of bytes into a stream of
   * characters using the given charset. A character whose bytes are split
   * across chunks is decoded once all its bytes arrive. Malformed input,
   * including a stream that ends in the middle of a character, fails with a
   * `java.nio.charset.MalformedInputException`. A `bufSize` below 16 counts as
   * 16.
   */
  def decodeCharsWith(
    charset: => Charset,
    bufSize: => Int = 4096
  )(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, Byte, Char] =
    decodeCharsWithDecoder(charset.newDecoder(), bufSize)

  /**
   * Creates a pipeline that decodes a stream of bytes into a stream of
   * characters using the given charset decoder. The decoder's actions for
   * malformed input and unmappable characters apply, so a decoder configured
   * with `CodingErrorAction.REPLACE` emits replacement characters instead of
   * failing. A `bufSize` below 16 counts as 16.
   */
  def decodeCharsWithDecoder(
    charsetDecoder: => CharsetDecoder,
    bufSize: => Int = 4096
  )(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, Byte, Char] =
    ZPipeline.suspend {
      val decoding = new CharDecoding(charsetDecoder, bufSize)
      new ZPipeline(charsetCodecChannel(decoding))
    }

  /**
   * Creates a pipeline that drops the first `n` elements. A non-positive `n`
   * drops nothing.
   */
  def drop[In](n: => Int)(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] =
    ZPipeline.suspend {
      def loop(r: Int): ZChannel[Any, ZNothing, Chunk[In], Any, Nothing, Chunk[In], Any] =
        ZChannel
          .readWithCause(
            (in: Chunk[In]) => {
              val dropped  = in.drop(r)
              val leftover = (r - in.length).max(0)
              val more     = in.isEmpty || leftover > 0

              if (more) loop(leftover)
              else ZChannel.write(dropped) *> ZChannel.identity
            },
            (e: Cause[ZNothing]) => ZChannel.refailCause(e),
            ZChannel.unitChannelFn
          )

      new ZPipeline(loop(n))
    }

  /**
   * Creates a pipeline that drops elements up to and including the first
   * element for which the predicate is `true`, then emits the rest.
   *
   * {{{
   * ZPipeline.dropUntil[Int](_ > 100)
   * }}}
   */
  def dropUntil[In](f: In => Boolean)(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] =
    ZPipeline.dropWhile[In](!f(_)) >>> ZPipeline.drop(1)

  /**
   * Drops elements up to and including the first element for which the
   * effectful predicate `p` returns `true`, then emits the rest.
   */
  def dropUntilZIO[Env, Err, In](
    p: In => ZIO[Env, Err, Boolean]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, In] =
    ZPipeline.dropWhileZIO(p(_: In).negate) >>>
      ZPipeline.drop(1)

  /**
   * Creates a pipeline that drops elements while the specified predicate
   * evaluates to true.
   *
   * {{{
   * ZPipeline.dropWhile[Int](_ <= 100)
   * }}}
   */
  def dropWhile[In](f: In => Boolean)(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] = {

    def dropWhile(f: In => Boolean): ZChannel[Any, ZNothing, Chunk[In], Any, Nothing, Chunk[In], Any] =
      ZChannel.readWithCause(
        in => {
          val out = in.dropWhile(f)
          if (out.isEmpty) dropWhile(f)
          else ZChannel.write(out) *> ZChannel.identity[ZNothing, Chunk[In], Any]
        },
        err => ZChannel.refailCause(err),
        out => ZChannel.succeedNow(out)
      )

    new ZPipeline(dropWhile(f))
  }

  /**
   * Drops incoming elements as long as the effectful predicate `p` is
   * satisfied.
   */
  def dropWhileZIO[Env, Err, In, Out](
    p: In => ZIO[Env, Err, Boolean]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, In] = {

    lazy val loop: ZChannel[Env, Err, Chunk[In], Any, Err, Chunk[In], Any] = ZChannel.readWithCause(
      (in: Chunk[In]) =>
        ZChannel.unwrap(in.dropWhileZIO(p).map { leftover =>
          val more = leftover.isEmpty
          if (more) loop else ZChannel.write(leftover) *> ZChannel.identity[Err, Chunk[In], Any]
        }),
      (e: Cause[Err]) => ZChannel.refailCause(e),
      ZChannel.unitChannelFn
    )

    new ZPipeline(loop)
  }

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the given charset. When `bom` is not empty, it is emitted first, also
   * for an empty stream.
   */
  def encodeStringWith(
    charset: => Charset,
    bom: => Chunk[Byte] = Chunk.empty
  )(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] = {
    val withoutBOM =
      ZPipeline.suspend {
        val encoding = new StringEncoding(charset.newEncoder(), DefaultCharsetBufferSize)
        new ZPipeline(charsetCodecChannel(encoding))
      }

    if (bom.isEmpty) withoutBOM
    else {
      ZPipeline.fromChannel(ZChannel.write(bom) *> withoutBOM.channel)
    }
  }

  /**
   * Creates a pipeline that converts a stream of characters into a stream of
   * bytes using the given charset. A `bufferSize` below 16 counts as 16.
   */
  def encodeCharsWith(
    charset: => Charset,
    bufferSize: => Int = 4096
  )(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, Char, Byte] =
    ZPipeline.suspend {
      val encoding = new CharEncoding(charset.newEncoder(), bufferSize)
      new ZPipeline(charsetCodecChannel(encoding))
    }

  /**
   * Accesses the environment of the pipeline in the context of a pipeline.
   */
  def environmentWithPipeline[Env]: EnvironmentWithPipelinePartiallyApplied[Env] =
    new EnvironmentWithPipelinePartiallyApplied[Env]

  /**
   * Creates a pipeline that filters elements according to the specified
   * predicate.
   */
  def filter[In](f: In => Boolean)(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] =
    new ZPipeline(ZChannel.identity[Nothing, Chunk[In], Any].mapOut(_.filter(f)))

  /**
   * Creates a pipeline that keeps the elements for which the effectful
   * predicate `f` returns `true`.
   */
  def filterZIO[Env, Err, In](f: In => ZIO[Env, Err, Boolean])(implicit trace: Trace): ZPipeline[Env, Err, In, In] =
    ZPipeline.mapChunksZIO(_.filterZIO(f))

  /**
   * Creates a pipeline that submerges chunks into the structure of the stream.
   */
  def flattenChunks[In](implicit trace: Trace): ZPipeline[Any, Nothing, Chunk[In], In] =
    ZPipeline.mapChunks(_.flatten)

  /**
   * Creates a pipeline that converts exit results into a stream of values with
   * failure terminating the stream.
   */
  def flattenExit[Err, Out](implicit trace: Trace): ZPipeline[Any, Err, Exit[Err, Out], Out] =
    ZPipeline.mapZIO(ZIO.identityFn)

  /**
   * Creates a pipeline that submerges iterables into the structure of the
   * stream.
   */
  def flattenIterables[Out](implicit trace: Trace): ZPipeline[Any, Nothing, Iterable[Out], Out] =
    ZPipeline.mapChunks(_.flatMap(Chunk.fromIterable))

  /**
   * Creates a pipeline that flattens a stream of streams into a single stream
   * of values. Up to `n` streams run at the same time, their elements are
   * interleaved as they arrive, and up to `outputBuffer` chunks are buffered.
   */
  def flattenStreamsPar[Env, Err, Out](n: => Int, outputBuffer: => Int = 16)(implicit
    trace: Trace
  ): ZPipeline[Env, Err, ZStream[Env, Err, Out], Out] =
    new ZPipeline(
      ZChannel
        .identity[Nothing, Chunk[ZStream[Env, Err, Out]], Any]
        .concatMap(ZChannel.writeChunk(_))
        .mergeMap(n, outputBuffer)(_.channel)
    )

  /**
   * Creates a pipeline that flattens a stream of takes: it emits the elements
   * of each successful `Take`, fails with the cause of a failed `Take` and ends
   * the stream at `Take.end`.
   */
  def flattenTake[Err, Out](implicit trace: Trace): ZPipeline[Any, Err, Take[Err, Out], Out] = {

    lazy val channel: ZChannel[Any, ZNothing, Chunk[Take[Err, Out]], Any, Err, Chunk[Out], Any] =
      ZChannel.readWithCause(
        in => {
          val chunkBuilder  = ChunkBuilder.make[Chunk[Out]]()
          val chunkIterator = in.chunkIterator
          var failureOption = Option.empty[Cause[Option[Err]]]
          var index         = 0
          var loop          = true
          while (loop && chunkIterator.hasNextAt(index)) {
            val take = chunkIterator.nextAt(index)
            take match {
              case Take(Exit.Success(chunk)) =>
                chunkBuilder += chunk
              case Take(Exit.Failure(cause)) =>
                failureOption = Some(cause)
                loop = false
            }
            index += 1
          }
          val chunk = chunkBuilder.result()
          failureOption match {
            case Some(cause) =>
              Cause.flipCauseOption(cause) match {
                case Some(err) =>
                  if (chunk.isEmpty) ZChannel.refailCause(err)
                  else ZChannel.writeChunk(chunk) *> ZChannel.refailCause(err)
                case None =>
                  if (chunk.isEmpty) ZChannel.unit
                  else ZChannel.writeChunk(chunk)
              }
            case None =>
              if (chunk.isEmpty) channel
              else ZChannel.writeChunk(chunk) *> channel
          }
        },
        err => ZChannel.refailCause(err),
        done => ZChannel.succeedNow(done)
      )

    ZPipeline.fromChannel(channel)
  }

  /**
   * Creates a pipeline that groups on adjacent keys, calculated by function f.
   */
  def groupAdjacentBy[In, Key](
    f: In => Key
  )(implicit trace: Trace): ZPipeline[Any, Nothing, In, (Key, NonEmptyChunk[In])] = {

    def groupAdjacentByChunk(
      state: Option[(Key, NonEmptyChunk[In])],
      chunk: Chunk[In]
    ): (Option[(Key, NonEmptyChunk[In])], Chunk[(Key, NonEmptyChunk[In])]) =
      if (chunk.isEmpty) (state, Chunk.empty)
      else {
        val chunkBuilder  = ChunkBuilder.make[(Key, NonEmptyChunk[In])]()
        val chunkIterator = chunk.chunkIterator
        var from          = 0
        var until         = 0
        var key           = null.asInstanceOf[Key]
        var previousChunk = Chunk.empty[In]
        state match {
          case Some((previousKey, nonEmptyChunk)) =>
            key = previousKey
            var loop = true
            while (chunkIterator.hasNextAt(until) && loop) {
              val in         = chunkIterator.nextAt(until)
              val updatedKey = f(in)
              if (key != updatedKey) {
                chunkBuilder += ((key, nonEmptyChunk ++ NonEmptyChunk.nonEmpty(chunk.slice(from, until))))
                key = updatedKey
                from = until
                loop = false
              }
              until += 1
            }
            if (loop) {
              previousChunk = nonEmptyChunk.toChunk
            }
          case None =>
            key = f(chunkIterator.nextAt(until))
            until += 1
        }
        while (chunkIterator.hasNextAt(until)) {
          val in         = chunkIterator.nextAt(until)
          val updatedKey = f(in)
          if (key != updatedKey) {
            chunkBuilder += key -> NonEmptyChunk.nonEmpty(chunk.slice(from, until))
            key = updatedKey
            from = until
          }
          until += 1
        }
        val nonEmptyChunk = previousChunk ++ NonEmptyChunk.nonEmpty(chunk.slice(from, until))
        val out           = chunkBuilder.result()
        (Some((key, nonEmptyChunk)), out)
      }

    def groupAdjacentBy(
      state: Option[(Key, NonEmptyChunk[In])]
    ): ZChannel[Any, ZNothing, Chunk[In], Any, ZNothing, Chunk[(Key, NonEmptyChunk[In])], Any] =
      ZChannel.readWithCause(
        in => {
          val (updatedState, out) = groupAdjacentByChunk(state, in)
          if (out.isEmpty) groupAdjacentBy(updatedState)
          else ZChannel.write(out) *> groupAdjacentBy(updatedState)
        },
        err =>
          state match {
            case Some(out) => ZChannel.write(Chunk.single(out)) *> ZChannel.refailCause(err)
            case None      => ZChannel.refailCause(err)
          },
        done =>
          state match {
            case Some(out) => ZChannel.write(Chunk.single(out)) *> ZChannel.succeedNow(done)
            case None      => ZChannel.succeedNow(done)
          }
      )

    ZPipeline.fromChannel(groupAdjacentBy(None))
  }

  /**
   * Creates a pipeline that groups elements into chunks of `chunkSize`
   * elements; the last chunk can be smaller. A `chunkSize` less than 1 is
   * treated as 1.
   *
   * {{{
   * import zio.Chunk
   *
   * val pairs: ZStream[Any, Nothing, Chunk[Int]] =
   *   ZStream(1, 2, 3, 4, 5).via(ZPipeline.grouped[Int](2))
   * // Chunk(1,2), Chunk(3,4), Chunk(5)
   * }}}
   */
  def grouped[In](chunkSize: => Int)(implicit trace: Trace): ZPipeline[Any, Nothing, In, Chunk[In]] =
    rechunk(chunkSize).chunks

  /**
   * Partitions the stream with the specified chunkSize or until the specified
   * duration has passed, whichever is satisfied first.
   */
  def groupedWithin[In](chunkSize: => Int, within: => Duration)(implicit
    trace: Trace
  ): ZPipeline[Any, Nothing, In, Chunk[In]] =
    ZPipeline.fromFunction(_.groupedWithin(chunkSize, within))

  /**
   * Creates a pipeline that sends all the elements through the given channel.
   */
  def fromChannel[Env, Err, In, Out](
    channel: => ZChannel[Env, Nothing, Chunk[In], Any, Err, Chunk[Out], Any]
  ): ZPipeline[Env, Err, In, Out] =
    new ZPipeline(channel)

  /**
   * Constructs a pipeline from a stream transformation function.
   */
  def fromFunction[Env, Err, In, Out](
    f: ZStream[Any, Nothing, In] => ZStream[Env, Err, Out]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, Out] = {
    def fc(
      upstream: ZChannel[Any, Any, Any, Any, ZNothing, Chunk[In], Any]
    ): ZChannel[Env, Any, Any, Any, Err, Chunk[Out], Any] =
      f(upstream.toStream).toChannel

    val resCh: ZChannel.DeferedUpstream[Env, ZNothing, Chunk[In], Any, Err, Chunk[Out], Any] =
      ZChannel.DeferedUpstream(fc)
    val resPl: ZPipeline[Env, Err, In, Out] = resCh.toPipeline
    resPl
  }

  /**
   * Creates a pipeline from a chunk processing function. The scoped effect
   * `push` creates the function once per run; the function receives
   * `Some(chunk)` for each input chunk and `None` when the input ends, and its
   * outputs are emitted. The scope closes when the pipeline completes.
   */
  def fromPush[Env, Err, In, Out](
    push: => ZIO[Scope with Env, Nothing, Option[Chunk[In]] => ZIO[Env, Err, Chunk[Out]]]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, Out] = {

    def pull(
      push: Option[Chunk[In]] => ZIO[Env, Err, Chunk[Out]]
    ): ZChannel[Env, ZNothing, Chunk[In], Any, Err, Chunk[Out], Any] =
      ZChannel.readWithCause(
        in =>
          ZChannel
            .fromZIO(push(Some(in)))
            .flatMap(out => ZChannel.write(out)) *> pull(push),
        err => ZChannel.refailCause(err),
        _ => ZChannel.fromZIO(push(None)).flatMap(out => ZChannel.write(out))
      )

    val channel: ZChannel[Env, ZNothing, Chunk[In], Any, Err, Chunk[Out], Any] =
      ZChannel.unwrapScoped[Env](push.map(pull))

    new ZPipeline(channel)
  }

  /**
   * Creates a pipeline that repeatedly sends all elements through the given
   * sink. Each time the sink completes, its result is emitted and a new run of
   * the sink starts with its leftovers. An empty stream emits one result, the
   * sink's result for no input.
   */
  def fromSink[Env, Err, In, Out](
    sink: => ZSink[Env, Err, In, In, Out]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    new ZPipeline(
      ZChannel.suspend {
        var leftover: Chunk[In]   = Chunk.empty
        var upstreamDone: Boolean = false

        lazy val upstream: ZChannel[Any, Err, Chunk[In], Any, Err, Chunk[In], Any] =
          ZChannel.suspend {
            val l = leftover

            if (l.isEmpty)
              ZChannel.readWithCause(
                (c: Chunk[In]) => ZChannel.write(c) *> upstream,
                (e: Cause[Err]) => ZChannel.refailCause(e),
                (done: Any) => {
                  upstreamDone = true
                  ZChannel.succeedNow(done)
                }
              )
            else {
              leftover = Chunk.empty
              ZChannel.write(l) *> upstream
            }
          }

        lazy val writeDone: ZChannel[Any, Err, Chunk[In], Out, Err, Chunk[Out], Any] =
          ZChannel.readWithCause(
            elem => {
              leftover ++= elem
              writeDone
            },
            err => ZChannel.refailCause(err),
            out => ZChannel.write(Chunk.single(out))
          )

        lazy val transducer: ZChannel[Env, ZNothing, Chunk[In], Any, Err, Chunk[Out], Unit] =
          sink.channel.pipeTo(writeDone).flatMap { _ =>
            if (upstreamDone && leftover.isEmpty) ZChannel.unit
            else transducer
          }

        upstream pipeToOrFail transducer
      }
    )

  /**
   * Decode each pair of hex digit input characters (both lower or upper case
   * letters are allowed) as one output byte. Fails with an
   * [[zio.stream.encoding.EncodingException]] when a character is not a hex
   * digit or when the input ends after an odd number of characters.
   */
  def hexDecode(implicit trace: Trace): ZPipeline[Any, EncodingException, Char, Byte] = {
    def digitValue(c: Char): Int = c match {
      case d if d >= '0' && d <= '9' => d - '0'
      case l if l >= 'a' && l <= 'f' => 10 + l - 'a'
      case u if u >= 'A' && u <= 'F' => 10 + u - 'A'
      case _                         => -1
    }

    // `spare` is the digit left over from the previous chunk, or `NoSpareHexDigit` if there is none
    def decodeChannel(spare: Int): ZChannel[Any, Any, Chunk[Char], Any, EncodingException, Chunk[Byte], Unit] = {
      val hasSpare = spare != NoSpareHexDigit

      def in(in: Chunk[Char]): ZChannel[Any, Any, Chunk[Char], Any, EncodingException, Chunk[Byte], Unit] = {
        val length = in.length
        val total  = if (hasSpare) length + 1 else length
        if (total == 0) {
          decodeChannel(spare)
        } else {
          val bytes = new Array[Byte](total / 2)
          var bad   = false
          var badCh = ' '
          // `i` is the index of the high digit, or `SpareHexDigitIndex` when it is `spare`
          var i = if (hasSpare) SpareHexDigitIndex else 0
          var j = 0
          while (!bad && i + 1 < length) {
            val highIsSpare = i == SpareHexDigitIndex
            val ch          = if (highIsSpare) spare.toChar else in.char(i)
            val h           = digitValue(ch)
            if (h < 0) {
              bad = true
              badCh = ch
            } else {
              val cl = in.char(i + 1)
              val l  = digitValue(cl)
              if (l < 0) {
                bad = true
                badCh = cl
              } else {
                bytes(j) = ((h << 4) | l).toByte
                j += 1
                i += 2
              }
            }
          }
          if (bad) {
            // `ZChannel.fail` takes its argument by name: reading the `var` in it would box it.
            val invalidDigit = badCh
            ZChannel.fail(EncodingException(s"Not a valid hex digit: '$invalidDigit'"))
          } else {
            val spareUnpaired = i == SpareHexDigitIndex
            val newSpare =
              if (spareUnpaired) spare
              else if (i < length) in.char(i).toInt
              else NoSpareHexDigit
            ZChannel.write(Chunk.fromArray(bytes)) *> decodeChannel(newSpare)
          }
        }
      }
      def err(z: Any): ZChannel[Any, Any, Chunk[Char], Any, EncodingException, Chunk[Byte], Unit] =
        ZChannel.fail(EncodingException("Input stream should be infallible"))

      def done(u: Any): ZChannel[Any, Any, Chunk[Char], Any, EncodingException, Chunk[Byte], Unit] =
        if (hasSpare) {
          ZChannel.fail(EncodingException("Extra input at end after last fully encoded byte"))
        } else {
          ZChannel.succeed(())
        }

      ZChannel.readWith[Any, Any, zio.Chunk[Char], Any, EncodingException, zio.Chunk[Byte], Unit](
        in,
        err,
        done
      )
    }

    ZPipeline.fromChannel(decodeChannel(NoSpareHexDigit))
  }

  /**
   * Encode each input byte as two output characters, the lowercase hex digits
   * of the byte.
   */
  def hexEncode(implicit trace: Trace): ZPipeline[Any, Nothing, Byte, Char] = {
    def encode(in: Chunk[Byte]): Chunk[Char] = {
      val bytes = in.toArray
      val chars = new Array[Char](bytes.length * 2)
      var i     = 0
      while (i < bytes.length) {
        val b = bytes(i)
        chars(2 * i) = HexDigits((b >>> 4) & 0x0f)
        chars(2 * i + 1) = HexDigits(b & 0x0f)
        i += 1
      }
      Chunk.fromArray(chars)
    }

    lazy val loop: ZChannel[Any, ZNothing, Chunk[Byte], Any, Nothing, Chunk[Char], Any] =
      ZChannel.readWithCause(
        (in: Chunk[Byte]) => ZChannel.write(encode(in)) *> loop,
        (err: Cause[ZNothing]) => ZChannel.refailCause(err),
        (_: Any) => ZChannel.write(Chunk.empty[Char])
      )

    new ZPipeline(loop)
  }

  /**
   * The identity pipeline, which does not modify streams in any way.
   */
  def identity[In](implicit trace: Trace): ZPipeline[Any, Nothing, In, In] =
    identityAny.asInstanceOf[ZPipeline[Any, Nothing, In, In]]

  /**
   * Creates a pipeline that emits `middle` between every two elements, like
   * `List.mkString` with a separator.
   */
  def intersperse[Err, In](middle: => In)(implicit trace: Trace): ZPipeline[Any, Err, In, In] =
    new ZPipeline(
      ZChannel.suspend[Any, Err, Chunk[In], Any, Err, Chunk[In], Any] {
        def writer(isFirst: Boolean): ZChannel[Any, Err, Chunk[In], Any, Err, Chunk[In], Any] =
          ZChannel.readWithCause[Any, Err, Chunk[In], Any, Err, Chunk[In], Any](
            chunk => {
              val builder    = ChunkBuilder.make[In]()
              var flagResult = isFirst

              chunk.foreach { o =>
                if (flagResult) {
                  flagResult = false
                  builder += o
                } else {
                  builder += middle
                  builder += o
                }
              }

              ZChannel.write(builder.result()) *> writer(flagResult)
            },
            err => ZChannel.refailCause(err),
            ZChannel.unitChannelFn
          )

        writer(true)
      }
    )

  /**
   * Creates a pipeline that emits `start`, then the elements with `middle`
   * between every two of them, then `end` when the stream ends without failing.
   * An empty stream emits `start` and `end`.
   */
  def intersperse[In](start: => In, middle: => In, end: => In)(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] =
    ZPipeline.intersperse(middle) >>> ZPipeline.prepend(Chunk.single(start)) >>> ZPipeline.append(Chunk.single(end))

  /**
   * Creates a pipeline that converts a stream of bytes into a stream of strings
   * using the ISO_8859_1 charset
   */
  def iso_8859_1Decode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, Byte, String] =
    decodeStringWith(StandardCharsets.ISO_8859_1)

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the ISO_8859_1 charset
   */
  def iso_8859_1Encode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    encodeStringWith(StandardCharsets.ISO_8859_1)

  /**
   * Creates a pipeline that maps elements with the specified function.
   */
  def map[In, Out](f: In => Out)(implicit trace: Trace): ZPipeline[Any, Nothing, In, Out] =
    new ZPipeline(ZChannel.identity.mapOut(_.map(f)))

  /**
   * Creates a pipeline that statefully maps elements with the specified
   * function.
   */
  def mapAccum[In, State, Out](
    s: => State
  )(f: (State, In) => (State, Out))(implicit trace: Trace): ZPipeline[Any, Nothing, In, Out] =
    ZPipeline.suspend {
      def accumulator(currS: State): ZChannel[Any, ZNothing, Chunk[In], Any, Nothing, Chunk[Out], Any] =
        ZChannel.readWithCause(
          (in: Chunk[In]) => {
            val (nextS, outs) = in.mapAccum(currS)(f)
            ZChannel.write(outs) *> accumulator(nextS)
          },
          ZChannel.refailCause,
          ZChannel.unitChannelFn
        )

      new ZPipeline(accumulator(s))
    }

  /**
   * Creates a pipeline that statefully maps elements with the specified effect.
   */
  def mapAccumZIO[Env, Err, In, State, Out](
    s: => State
  )(f: (State, In) => ZIO[Env, Err, (State, Out)])(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    ZPipeline.suspend {
      def accumulator(s: State): ZChannel[Env, ZNothing, Chunk[In], Any, Err, Chunk[Out], Any] =
        ZChannel.readWithCause(
          (in: Chunk[In]) =>
            ZChannel.unwrap(
              ZIO.suspendSucceed {
                val outputChunk = ChunkBuilder.make[Out](in.size)
                val it          = in.chunkIterator

                // An `Exit.Success` is consumed by the `while` loop, without recursing, so a long
                // run of them cannot overflow the stack. Any other effect ends the `while` loop:
                // the rest of the chunk runs in its `flatMap`, which the fiber runs without
                // growing the stack.
                def loop(s0: State, start: Int): ZIO[Env, Err, State] = {
                  var s1                         = s0
                  var idx                        = start
                  var next: ZIO[Env, Err, State] = null
                  while (next eq null) {
                    if (it.hasNextAt(idx)) {
                      // Copied so that the closure below does not capture the `var`, which would box it.
                      val i = idx
                      f(s1, it.nextAt(i)) match {
                        case Exit.Success(sa) =>
                          outputChunk += sa._2
                          s1 = sa._1
                          idx = i + 1
                        case effect =>
                          next = effect.flatMap { sa =>
                            outputChunk += sa._2
                            loop(sa._1, i + 1)
                          }
                      }
                    } else next = Exit.succeed(s1)
                  }
                  next
                }

                loop(s, 0)
                  .fold(
                    failure => {
                      val partialResult = outputChunk.result()
                      if (partialResult.nonEmpty)
                        ZChannel.write(partialResult) *> ZChannel.fail(failure)
                      else
                        ZChannel.fail(failure)
                    },
                    out => ZChannel.write(outputChunk.result()) *> accumulator(out)
                  )
              }
            ),
          ZChannel.refailCause,
          ZChannel.unitChannelFn
        )

      new ZPipeline(accumulator(s))
    }

  /**
   * Creates a pipeline that maps chunks of elements with the specified
   * function.
   */
  def mapChunks[In, Out](
    f: Chunk[In] => Chunk[Out]
  )(implicit trace: Trace): ZPipeline[Any, Nothing, In, Out] =
    new ZPipeline(ZChannel.identity[Nothing, Chunk[In], Any].mapOut(f))

  /**
   * Creates a pipeline that maps chunks of elements with the specified effect.
   */
  def mapChunksZIO[Env, Err, In, Out](
    f: Chunk[In] => ZIO[Env, Err, Chunk[Out]]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    new ZPipeline(ZChannel.identity[Nothing, Chunk[In], Any].mapOutZIO(f))

  /**
   * Creates a pipeline that maps chunks of elements with the specified
   * function.
   *
   * Fails with the error of the first `Left`; the chunk that produced it is not
   * emitted.
   */
  def mapChunksEither[Env, Err, In, Out](
    f: Chunk[In] => Either[Err, Chunk[Out]]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, Out] = {
    lazy val reader: ZChannel[Env, Err, Chunk[In], Any, Err, Chunk[Out], Any] =
      ZChannel.readWithCause(
        chunk =>
          f(chunk) match {
            case r: Right[?, Chunk[Out]] => ZChannel.write(r.value) *> reader
            case l: Left[Err, ?]         => ZChannel.refailCause(Cause.fail(l.value))
          },
        err => ZChannel.refailCause(err),
        done => ZChannel.succeed(done)
      )

    new ZPipeline(reader)
  }

  /**
   * Creates a pipeline that maps elements with the specified function that
   * returns a stream.
   */
  def mapStream[Env, Err, In, Out](
    f: In => ZStream[Env, Err, Out]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    new ZPipeline(
      ZChannel
        .identity[Nothing, Chunk[In], Any]
        .concatMap(
          _.foldLeft(ZChannel.unit: ZChannel[Env, Any, Any, Any, Err, Chunk[Out], Any])((acc, elem) =>
            acc *> f(elem).channel
          )
        )
    )

  /**
   * Creates a pipeline that maps elements with the specified function.
   *
   * Fails with the error of the first `Left`; the elements mapped before it are
   * emitted.
   */
  def mapEitherChunked[Env, Err, In, Out](
    f: In => Either[Err, Out]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, Out] = {
    lazy val reader: ZChannel[Env, Err, Chunk[In], Any, Err, Chunk[Out], Any] =
      ZChannel.readWithCause(
        chunk => {
          val size = chunk.size

          if (size == 1) {
            val a = chunk.head

            f(a) match {
              case r: Right[?, Out] => ZChannel.write(Chunk.single(r.value)) *> reader
              case l: Left[Err, ?]  => ZChannel.refailCause(Cause.fail(l.value))
            }
          } else {
            // `error` is `NoValue` until a `Left`, because its value can be `null`.
            val builder: ChunkBuilder[Out] = ChunkBuilder.make[Out](size)
            val iterator                   = chunk.chunkIterator
            var index: Int                 = 0
            var error: Err                 = NoValue.asInstanceOf[Err]
            // Takes `error` as a parameter: reading the `var` from here would box it.
            def isNoError(value: Any): Boolean = value.asInstanceOf[AnyRef] eq NoValue

            while (index < size && isNoError(error)) {
              val in = iterator.nextAt(index)
              index += 1
              f(in) match {
                case r: Right[?, Out] => builder.addOne(r.value)
                case l: Left[Err, ?]  => error = l.value
              }
            }

            val values = builder.result()
            val next =
              if (isNoError(error)) reader
              else ZChannel.refailCause(Cause.fail(error))
            if (values.nonEmpty) ZChannel.write(values) *> next else next
          }
        },
        err => ZChannel.refailCause(err),
        done => ZChannel.succeed(done)
      )

    new ZPipeline(reader)
  }

  /**
   * Creates a pipeline that maps elements with the specified effectful
   * function.
   */
  def mapZIO[Env, Err, In, Out](f: In => ZIO[Env, Err, Out])(implicit
    trace: Trace
  ): ZPipeline[Env, Err, In, Out] = {

    def loop(
      chunkIterator: Chunk.ChunkIterator[In],
      index: Int
    ): ZChannel[Env, Err, Chunk[In], Any, Err, Chunk[Out], Any] =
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

    new ZPipeline(loop(Chunk.ChunkIterator.empty, 0))
  }

  /**
   * Creates a pipeline that maps over elements of the stream with the specified
   * effectful function.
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
  def mapZIOChunked[Env, Err, In, Out](
    f: In => ZIO[Env, Err, Out]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, Out] = {
    def writeWithNext(
      builder: ChunkBuilder[Out],
      next: ZChannel[Env, Err, Chunk[In], Any, Err, Chunk[Out], Any]
    ): ZChannel[Env, Err, Chunk[In], Any, Err, Chunk[Out], Any] = {
      val out = builder.result()
      if (out.nonEmpty) ZChannel.write(out) *> next else next
    }

    lazy val reader: ZChannel[Env, Err, Chunk[In], Any, Err, Chunk[Out], Any] =
      ZChannel.readWithCause(
        chunk =>
          ZChannel.unwrap {
            val builder = ChunkBuilder.make[Out](chunk.size)
            chunk
              .mapZIODiscard(f(_).map(builder += _))
              .foldCause(
                cause => writeWithNext(builder, ZChannel.refailCause(cause)),
                _ => writeWithNext(builder, reader)
              )
          },
        err => ZChannel.refailCause(err),
        done => ZChannel.succeed(done)
      )
    new ZPipeline(reader)
  }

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
   *   The maximum number of elements to map in parallel. Uses a default
   *   `bufferSize` of 16, so the internal buffer holds up to `n + 16` in-flight
   *   elements (unbounded when `n + 16 > 65536`), meaning a very large `n` with
   *   a slow consumer will read ahead through the stream.
   * @note
   *   This combinator destroys the chunking structure. It's recommended to use
   *   rechunk afterwards.
   */
  def mapZIOPar[Env, Err, In, Out](n: => Int)(f: In => ZIO[Env, Err, Out])(implicit
    trace: Trace
  ): ZPipeline[Env, Err, In, Out] =
    mapZIOPar(n, 16)(f)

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
   *   This combinator destroys the chunking structure. It's recommended to use
   *   rechunk afterwards.
   */
  def mapZIOPar[Env, Err, In, Out](n: => Int, bufferSize: => Int = 16)(f: In => ZIO[Env, Err, Out])(implicit
    trace: Trace
  ): ZPipeline[Env, Err, In, Out] =
    new ZPipeline(
      ZChannel
        .identity[Nothing, Chunk[In], Any]
        .concatMap(ZChannel.writeChunk(_))
        .mapOutZIOPar(n, bufferSize)(f)
        .mapOut(Chunk.single)
    )

  /**
   * Maps over elements of the stream with the specified effectful function,
   * executing up to `n` invocations of `f` concurrently. The element order is
   * not enforced by this combinator, and elements may be reordered.
   *
   * While `n` invocations of `f` run, the next input element is already pulled,
   * and waits. To run an effect only for the elements that `f` can process
   * right away, call it in `f`, not before this operator.
   */
  def mapZIOParUnordered[Env, Err, In, Out](n: => Int)(f: In => ZIO[Env, Err, Out])(implicit
    trace: Trace
  ): ZPipeline[Env, Err, In, Out] =
    mapZIOParUnordered(n, 16)(f)

  /**
   * Maps over elements of the stream with the specified effectful function,
   * executing up to `n` invocations of `f` concurrently. The element order is
   * not enforced by this combinator, and elements may be reordered.
   *
   * While `n` invocations of `f` run, the next input element is already pulled,
   * and waits. To run an effect only for the elements that `f` can process
   * right away, call it in `f`, not before this operator.
   */
  def mapZIOParUnordered[Env, Err, In, Out](n: => Int, bufferSize: => Int = 16)(f: In => ZIO[Env, Err, Out])(implicit
    trace: Trace
  ): ZPipeline[Env, Err, In, Out] =
    new ZPipeline(
      ZChannel
        .identity[Nothing, Chunk[In], Any]
        .concatMap(ZChannel.writeChunk(_))
        .mapOutZIOParUnordered(n, bufferSize)(f)
        .mapOut(Chunk.single)
    )

  /**
   * Emits the provided chunk before emitting any other value, also for an empty
   * stream.
   */
  def prepend[In](values: => Chunk[In])(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] =
    new ZPipeline(ZChannel.write(values) *> ZChannel.identity)

  /**
   * A pipeline that rechunks the stream into chunks of the specified size; the
   * last chunk can be smaller. A size less than 1 is treated as 1.
   */
  def rechunk[In](n: => Int)(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] =
    new ZPipeline(ZChannel.succeed(new ZStream.Rechunker[In](scala.math.max(n, 1))).flatMap { rechunker =>
      lazy val loop: ZChannel[Any, ZNothing, Chunk[In], Any, ZNothing, Chunk[In], Any] =
        ZChannel.readWithCause(
          (in: Chunk[In]) => {
            val out = rechunker.rechunk(in)
            if (out ne null) out *> loop
            else loop
          },
          (cause: Cause[ZNothing]) => rechunker.done() *> ZChannel.refailCause(cause),
          (_: Any) => rechunker.done()
        )

      loop
    })

  /**
   * Creates a pipeline that keeps each element with probability `p`, using the
   * `Random` service. `p` is clamped to the range 0 to 1, and `NaN` keeps no
   * element.
   */
  def sample[In](p: => Double)(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] = {
    val clamped = if (p.isNaN || p < 0.0d) 0.0d else if (p > 1.0d) 1.0d else p
    val channel = ZChannel
      .identity[Nothing, Chunk[In], Any]
      .mapOutZIO(_.filterZIO(_ => Random.nextDoubleBetween(0.0d, 1.0d).map(_ < clamped)))
    ZPipeline.fromChannel(channel)
  }

  /**
   * Creates a pipeline that scans elements with the specified function. It
   * emits the initial state `s` first, then the state after each element.
   */
  def scan[In, Out](s: => Out)(f: (Out, In) => Out)(implicit trace: Trace): ZPipeline[Any, Nothing, In, Out] =
    ZPipeline.suspend {
      val s0 = s
      new ZPipeline(
        ZChannel.write(Chunk.single(s0)) *>
          mapAccum[In, Out, Out](s0) { (s, a) =>
            val s1 = f(s, a)
            (s1, s1)
          }.channel
      )
    }

  /**
   * Creates a pipeline that scans elements with the specified effectful
   * function. It emits the initial state `s` first, then the state after each
   * element.
   */
  def scanZIO[Env, Err, In, Out](
    s: => Out
  )(f: (Out, In) => ZIO[Env, Err, Out])(implicit trace: Trace): ZPipeline[Env, Err, In, Out] =
    ZPipeline.suspend {
      val s0 = s
      new ZPipeline(
        ZChannel.write(Chunk.single(s0)) *>
          mapAccumZIO[Env, Err, In, Out, Out](s0)((s, a) => f(s, a).map(s => (s, s))).channel
      )
    }

  /**
   * Accesses the specified service in the environment of the pipeline in the
   * context of a pipeline.
   */
  def serviceWithPipeline[Service]: ServiceWithPipelinePartiallyApplied[Service] =
    new ServiceWithPipelinePartiallyApplied[Service]

  /**
   * Splits strings on a delimiter.
   */
  def splitOn(delimiter: => String)(implicit trace: Trace): ZPipeline[Any, Nothing, String, String] =
    ZPipeline.mapChunks[String, Char](_.flatMap(string => Chunk.fromArray(string.toArray))) >>>
      ZPipeline.splitOnChunk[Char](Chunk.fromArray(delimiter.toArray)) >>>
      ZPipeline.mapChunks[Char, String](chunk => Chunk.single(chunk.mkString("")))

  /**
   * Splits strings on a delimiter.
   */
  def splitOnChunk[In](delimiter: => Chunk[In])(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] =
    ZPipeline.suspend {

      def next(
        leftover: Option[Chunk[In]],
        delimiterIndex: Int
      ): ZChannel[Any, ZNothing, Chunk[In], Any, Nothing, Chunk[In], Any] =
        ZChannel.readWithCause(
          inputChunk => {
            var buffer = null.asInstanceOf[collection.mutable.ArrayBuffer[Chunk[In]]]
            inputChunk.foldLeft((leftover getOrElse Chunk.empty, delimiterIndex)) {
              case ((carry, delimiterCursor), a) =>
                val concatenated = carry :+ a
                if (delimiterCursor < delimiter.length && a == delimiter(delimiterCursor)) {
                  if (delimiterCursor + 1 == delimiter.length) {
                    if (buffer eq null) buffer = collection.mutable.ArrayBuffer[Chunk[In]]()
                    buffer += concatenated.take(concatenated.length - delimiter.length)
                    (Chunk.empty, 0)
                  } else (concatenated, delimiterCursor + 1)
                } else (concatenated, if (a == delimiter(0)) 1 else 0)
            } match {
              case (carry, delimiterCursor) =>
                ZChannel.writeChunk(if (buffer eq null) Chunk.empty else Chunk.fromArray(buffer.toArray)) *> next(
                  if (carry.nonEmpty) Some(carry) else None,
                  delimiterCursor
                )
            }
          },
          halt =>
            leftover match {
              case Some(chunk) => ZChannel.write(chunk) *> ZChannel.refailCause(halt)
              case None        => ZChannel.refailCause(halt)
            },
          done =>
            leftover match {
              case Some(chunk) => ZChannel.write(chunk) *> ZChannel.succeed(done)
              case None        => ZChannel.succeed(done)
            }
        )
      new ZPipeline(next(None, 0))
    }

  /**
   * Splits strings on newlines. Handles both Windows newlines (`\r\n`) and UNIX
   * newlines (`\n`).
   */
  def splitLines(implicit trace: Trace): ZPipeline[Any, Nothing, String, String] =
    ZPipeline.suspend {
      val stringBuilder = new StringBuilder
      var midCRLF       = false

      def splitLinesChunk(chunk: Chunk[String]): Chunk[String] = {
        val chunkBuilder = ChunkBuilder.make[String]()
        chunk.foreach { string =>
          if (string.nonEmpty) {
            var from      = 0
            var indexOfCR = string.indexOf('\r')
            var indexOfLF = string.indexOf('\n')
            if (midCRLF) {
              if (indexOfLF == 0) {
                chunkBuilder += stringBuilder.result()
                stringBuilder.clear()
                from = 1
                indexOfLF = string.indexOf('\n', from)
              } else {
                stringBuilder += '\r'
              }
              midCRLF = false
            }
            while (indexOfCR != -1 || indexOfLF != -1) {
              if (indexOfCR == -1 || (indexOfLF != -1 && indexOfLF < indexOfCR)) {
                if (stringBuilder.isEmpty) {
                  chunkBuilder += string.substring(from, indexOfLF)
                } else {
                  stringBuilder.append(string.substring(from, indexOfLF))
                  chunkBuilder += stringBuilder.result()
                  stringBuilder.clear()
                }
                from = indexOfLF + 1
                indexOfLF = string.indexOf('\n', from)
              } else {
                if (string.length == indexOfCR + 1) {
                  midCRLF = true
                  indexOfCR = -1
                } else {
                  if (indexOfLF == indexOfCR + 1) {
                    if (stringBuilder.isEmpty) {
                      chunkBuilder += string.substring(from, indexOfCR)
                    } else {
                      stringBuilder.append(string.substring(from, indexOfCR))
                      chunkBuilder += stringBuilder.result()
                      stringBuilder.clear()
                    }
                    from = indexOfCR + 2
                    indexOfCR = string.indexOf('\r', from)
                    indexOfLF = string.indexOf('\n', from)
                  } else {
                    indexOfCR = string.indexOf('\r', indexOfCR + 1)
                  }
                }
              }
            }

            if (midCRLF) stringBuilder.append(string.substring(from, string.length - 1))
            else stringBuilder.append(string.substring(from, string.length))
          }
        }
        chunkBuilder.result()
      }

      // The last line, without a newline after it. A `\r` that was held back
      // because a `\n` could follow it belongs to that line.
      def leftover(): String = {
        if (midCRLF) stringBuilder += '\r'
        stringBuilder.result()
      }

      lazy val loop: ZChannel[Any, ZNothing, Chunk[String], Any, Nothing, Chunk[String], Any] =
        ZChannel.readWithCause(
          in => {
            val out = splitLinesChunk(in)
            if (out.isEmpty) loop else ZChannel.write(out) *> loop
          },
          err => {
            val last = leftover()
            if (last.isEmpty) ZChannel.refailCause(err)
            else ZChannel.write(Chunk.single(last)) *> ZChannel.refailCause(err)
          },
          done => {
            val last = leftover()
            if (last.isEmpty) ZChannel.succeed(done)
            else ZChannel.write(Chunk.single(last)) *> ZChannel.succeed(done)
          }
        )

      new ZPipeline(loop)
    }

  /**
   * Lazily constructs a pipeline.
   */
  def suspend[Env, Err, In, Out](pipeline: => ZPipeline[Env, Err, In, Out]): ZPipeline[Env, Err, In, Out] =
    new ZPipeline(ZChannel.suspend(pipeline.channel))

  /**
   * Creates a pipeline that takes the first `n` elements and then ends the
   * stream. A non-positive `n` emits nothing.
   */
  def take[In](n: => Long)(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] =
    ZPipeline.suspend {

      def loop(n: Long): ZChannel[Any, ZNothing, Chunk[In], Any, Nothing, Chunk[In], Any] =
        ZChannel
          .readWithCause(
            (chunk: Chunk[In]) => {
              val taken    = chunk.take(n.min(Int.MaxValue).toInt)
              val leftover = (n - taken.length).max(0)
              val more     = leftover > 0

              if (more)
                ZChannel.write(taken) *> loop(leftover)
              else ZChannel.write(taken)
            },
            ZChannel.refailCause,
            ZChannel.succeed(_)
          )

      new ZPipeline(
        if (0 < n)
          loop(n)
        else
          ZChannel.unit
      )
    }

  /**
   * Creates a pipeline that emits elements up to and including the first
   * element for which the predicate is `true`, then ends the stream.
   */
  def takeUntil[In](f: In => Boolean)(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] = {
    lazy val loop: ZChannel[Any, ZNothing, Chunk[In], Any, Nothing, Chunk[In], Any] =
      ZChannel
        .readWithCause(
          (chunk: Chunk[In]) => {
            val taken = chunk.takeWhile(!f(_))
            val last  = chunk.drop(taken.length).take(1)

            if (last.isEmpty) ZChannel.write(taken) *> loop
            else ZChannel.write(taken ++ last)
          },
          ZChannel.refailCause,
          ZChannel.succeed(_)
        )

    new ZPipeline(loop)
  }

  /**
   * Creates a pipeline that emits elements up to and including the first
   * element for which the effectful predicate `f` returns `true`, then ends the
   * stream.
   */
  def takeUntilZIO[Env, Err, In](
    f: In => ZIO[Env, Err, Boolean]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, In] = {
    lazy val read: ZChannel[Env, ZNothing, Chunk[In], Any, Err, Chunk[In], Any] =
      ZChannel.readWithCause(
        elem => write(elem.chunkIterator, 0),
        err => ZChannel.refailCause(err),
        done => ZChannel.succeed(done)
      )

    def write(
      chunkIterator: Chunk.ChunkIterator[In],
      index: Int
    ): ZChannel[Env, ZNothing, Chunk[In], Any, Err, Chunk[In], Any] =
      if (chunkIterator.hasNextAt(index))
        ZChannel.unwrap {
          val a = chunkIterator.nextAt(index)
          f(a).map { b =>
            if (b) ZChannel.write(Chunk.single(a))
            else ZChannel.write(Chunk.single(a)) *> write(chunkIterator, index + 1)
          }
        }
      else read

    new ZPipeline(read)
  }

  /**
   * Creates a pipeline that takes elements while the specified predicate
   * evaluates to true.
   */
  def takeWhile[In](f: In => Boolean)(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] = {
    lazy val loop: ZChannel[Any, ZNothing, Chunk[In], Any, Nothing, Chunk[In], Any] =
      ZChannel
        .readWithCause(
          (chunk: Chunk[In]) => {
            val taken = chunk.takeWhile(f)
            val more  = taken.length == chunk.length

            if (more) ZChannel.write(taken) *> loop
            else ZChannel.write(taken)
          },
          ZChannel.refailCause,
          ZChannel.succeed(_)
        )

    new ZPipeline(loop)
  }

  /**
   * Creates a pipeline that takes elements while the specified effectual
   * predicate evaluates to true.
   */
  def takeWhileZIO[Env, Err, In](
    f: In => ZIO[Env, Err, Boolean]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, In] = {
    lazy val read: ZChannel[Env, ZNothing, Chunk[In], Any, Err, Chunk[In], Any] =
      ZChannel.readWithCause(
        elem => write(elem.chunkIterator, 0),
        err => ZChannel.refailCause(err),
        done => ZChannel.succeed(done)
      )

    def write(
      chunkIterator: Chunk.ChunkIterator[In],
      index: Int
    ): ZChannel[Env, ZNothing, Chunk[In], Any, Err, Chunk[In], Any] =
      if (chunkIterator.hasNextAt(index))
        ZChannel.unwrap {
          val a = chunkIterator.nextAt(index)
          f(a).map { b =>
            if (b) ZChannel.write(Chunk.single(a)) *> write(chunkIterator, index + 1)
            else ZChannel.unit
          }
        }
      else read

    new ZPipeline(read)
  }

  /**
   * Adds an effect to consumption of every element of the pipeline.
   */
  def tap[Env, Err, In](f: In => ZIO[Env, Err, Any])(implicit trace: Trace): ZPipeline[Env, Err, In, In] =
    new ZPipeline(ZChannel.identity[Err, Chunk[In], Any].mapOutZIO(chunk => chunk.mapZIODiscard(f).as(chunk)))

  /**
   * Throttles the chunks of this pipeline according to the given bandwidth
   * parameters using the token bucket algorithm. Allows for burst in the
   * processing of elements by allowing the token bucket to accumulate tokens up
   * to a `units + burst` threshold. Chunks that do not meet the bandwidth
   * constraints are dropped. The weight of each chunk is determined by the
   * `costFn` function.
   */
  def throttleEnforce[In](units: Long, duration: => Duration, burst: => Long = 0)(
    costFn: Chunk[In] => Long
  )(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] =
    throttleEnforceZIO(units, duration, burst)(costFn.andThen(ZIO.succeed(_)))

  /**
   * Throttles the chunks of this pipeline according to the given bandwidth
   * parameters using the token bucket algorithm. Allows for burst in the
   * processing of elements by allowing the token bucket to accumulate tokens up
   * to a `units + burst` threshold. Chunks that do not meet the bandwidth
   * constraints are dropped. The weight of each chunk is determined by the
   * `costFn` effectful function.
   */
  def throttleEnforceZIO[Env, Err, In](units: => Long, duration: => Duration, burst: => Long = 0)(
    costFn: Chunk[In] => ZIO[Env, Err, Long]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, In] =
    new ZPipeline(
      ZChannel.succeed((units, duration, burst)).flatMap { case (units, duration, burst) =>
        def loop(tokens: Long, timestamp: Long): ZChannel[Env, Err, Chunk[In], Any, Err, Chunk[In], Unit] =
          ZChannel.readWithCause[Env, Err, Chunk[In], Any, Err, Chunk[In], Unit](
            (in: Chunk[In]) =>
              ZChannel.unwrap((costFn(in) <*> Clock.nanoTime).map { case (weight, current) =>
                val elapsed = current - timestamp
                val cycles  = elapsed.toDouble / duration.toNanos
                val available = {
                  val sum = tokens + (cycles * units).toLong
                  val max =
                    if (units + burst < 0) Long.MaxValue
                    else units + burst

                  if (sum < 0) max
                  else math.min(sum, max)
                }

                if (weight <= available)
                  ZChannel.write(in) *> loop(available - weight, current)
                else
                  loop(tokens, timestamp)
              }),
            (e: Cause[Err]) => ZChannel.refailCause(e),
            ZChannel.unitChannelFn
          )

        ZChannel.unwrap(Clock.nanoTime.map(loop(units, _)))
      }
    )

  /**
   * Delays the chunks of this pipeline according to the given bandwidth
   * parameters using the token bucket algorithm. Allows for burst in the
   * processing of elements by allowing the token bucket to accumulate tokens up
   * to a `units + burst` threshold. The weight of each chunk is determined by
   * the `costFn` function.
   */
  def throttleShape[In](units: => Long, duration: => Duration, burst: Long = 0)(
    costFn: Chunk[In] => Long
  )(implicit trace: Trace): ZPipeline[Any, Nothing, In, In] =
    throttleShapeZIO(units, duration, burst)(costFn.andThen(ZIO.succeed(_)))

  /**
   * Delays the chunks of this pipeline according to the given bandwidth
   * parameters using the token bucket algorithm. Allows for burst in the
   * processing of elements by allowing the token bucket to accumulate tokens up
   * to a `units + burst` threshold. The weight of each chunk is determined by
   * the `costFn` effectful function.
   */
  def throttleShapeZIO[Env, Err, In](units: => Long, duration: => Duration, burst: => Long = 0)(
    costFn: Chunk[In] => ZIO[Env, Err, Long]
  )(implicit trace: Trace): ZPipeline[Env, Err, In, In] = new ZPipeline(
    ZChannel.succeed((units, duration, burst)).flatMap { case (units, duration, burst) =>
      def loop(tokens: Long, timestamp: Long): ZChannel[Env, Err, Chunk[In], Any, Err, Chunk[In], Unit] =
        ZChannel.readWithCause(
          (in: Chunk[In]) =>
            ZChannel.unwrap(for {
              weight  <- costFn(in)
              current <- Clock.nanoTime
            } yield {
              val elapsed = current - timestamp
              val cycles  = elapsed.toDouble / duration.toNanos
              val available = {
                val sum = tokens + (cycles * units).toLong
                val max =
                  if (units + burst < 0) Long.MaxValue
                  else units + burst

                if (sum < 0) max
                else math.min(sum, max)
              }

              val remaining = available - weight
              val waitCycles =
                if (remaining >= 0) 0
                else -remaining.toDouble / units

              val delay = Duration.Finite((waitCycles * duration.toNanos).toLong)

              if (delay > Duration.Zero)
                ZChannel.fromZIO(Clock.sleep(delay)) *> ZChannel.write(in) *> loop(remaining, current)
              else ZChannel.write(in) *> loop(remaining, current)
            }),
          (e: Cause[Err]) => ZChannel.refailCause(e),
          ZChannel.unitChannelFn
        )

      ZChannel.unwrap(Clock.nanoTime.map(loop(units, _)))
    }
  )

  /**
   * Creates a pipeline produced from an effect.
   */
  def unwrap[Env, Err, In, Out](zio: ZIO[Env, Err, ZPipeline[Env, Err, In, Out]])(implicit
    trace: Trace
  ): ZPipeline[Env, Err, In, Out] =
    new ZPipeline(ZChannel.unwrap(zio.map(_.channel)))

  /**
   * Creates a pipeline produced from a scoped effect. The scope closes when the
   * pipeline completes.
   */
  def unwrapScoped[Env]: UnwrapScopedPartiallyApplied[Env] =
    new UnwrapScopedPartiallyApplied[Env]

  /**
   * Creates a pipeline that converts a stream of bytes into a stream of strings
   * using the US ASCII charset
   */
  def usASCIIDecode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, Byte, String] =
    decodeStringWith(StandardCharsets.US_ASCII)

  /**
   * utfDecode determines the right decoder to use based on the Byte Order Mark
   * (BOM): UTF-32BE or UTF-32LE (when the platform supports them), UTF-8,
   * UTF-16BE or UTF-16LE. The BOM is not part of the output. If it doesn't
   * detect one, it defaults to utf8Decode. In the case of utf16 and utf32
   * without BOM, `utf16Decode` and `utf32Decode` should be used instead as both
   * default to their own default decoder respectively.
   */
  def utfDecode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, Byte, String] =
    utfDecodeDetectingBom(
      bomSize = 4,
      {
        case bytes @ BOM.Utf32BE if Charset.isSupported(CharsetUtf32BE.name) =>
          bytes -> CharsetUtf32BE
        case bytes @ BOM.Utf32LE if Charset.isSupported(CharsetUtf32LE.name) =>
          bytes -> CharsetUtf32LE
        case bytes if bytes.take(3) == BOM.Utf8 =>
          bytes.drop(3) -> StandardCharsets.UTF_8
        case bytes if bytes.take(2) == BOM.Utf16BE =>
          bytes.drop(2) -> StandardCharsets.UTF_16BE
        case bytes if bytes.take(2) == BOM.Utf16LE =>
          bytes.drop(2) -> StandardCharsets.UTF_16LE
        case bytes =>
          bytes -> StandardCharsets.UTF_8
      }
    )

  /**
   * Creates a pipeline that converts a stream of bytes into a stream of strings
   * using the UTF_8 charset. A UTF-8 BOM at the start of the stream is dropped.
   */
  def utf8Decode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, Byte, String] =
    utfDecodeDetectingBom(
      bomSize = 3,
      {
        case BOM.Utf8 =>
          Chunk.empty -> StandardCharsets.UTF_8
        case bytes =>
          bytes -> StandardCharsets.UTF_8
      }
    )

  /**
   * Creates a pipeline that converts a stream of bytes into a stream of strings
   * using the UTF_16 charset: little-endian after a UTF-16LE BOM, big-endian
   * after a UTF-16BE BOM or when there is no BOM. The BOM is not part of the
   * output.
   */
  def utf16Decode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, Byte, String] =
    utfDecodeDetectingBom(
      bomSize = 2,
      {
        case BOM.Utf16BE =>
          Chunk.empty -> StandardCharsets.UTF_16BE
        case BOM.Utf16LE =>
          Chunk.empty -> StandardCharsets.UTF_16LE
        case bytes =>
          bytes -> StandardCharsets.UTF_16BE
      }
    )

  /**
   * Creates a pipeline that converts a stream of bytes into a stream of strings
   * using the UTF_16BE charset
   */
  def utf16BEDecode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, Byte, String] =
    decodeStringWith(StandardCharsets.UTF_16BE)

  /**
   * Creates a pipeline that converts a stream of bytes into a stream of strings
   * using the UTF_16LE charset
   */
  def utf16LEDecode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, Byte, String] =
    decodeStringWith(StandardCharsets.UTF_16LE)

  /**
   * Creates a pipeline that converts a stream of bytes into a stream of strings
   * using the UTF_32 charset: little-endian after a UTF-32LE BOM, big-endian
   * otherwise. The BOM is not part of the output.
   */
  def utf32Decode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, Byte, String] =
    utfDecodeDetectingBom(
      bomSize = 4,
      {
        case bytes @ BOM.Utf32LE =>
          bytes -> CharsetUtf32LE
        case bytes =>
          bytes -> CharsetUtf32BE
      }
    )

  /**
   * Creates a pipeline that converts a stream of bytes into a stream of strings
   * using the UTF_32BE charset
   */
  def utf32BEDecode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, Byte, String] =
    decodeStringWith(CharsetUtf32BE)

  /**
   * Creates a pipeline that converts a stream of bytes into a stream of strings
   * using the UTF_32LE charset
   */
  def utf32LEDecode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, Byte, String] =
    decodeStringWith(CharsetUtf32LE)

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the US ASCII charset
   */
  def usASCIIEncode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    encodeStringWith(StandardCharsets.US_ASCII)

//    `utf*Encode` pipelines adhere to the same behavior of Java's
//    String#getBytes(charset)`, that is:
//      - utf8: No BOM
//      - utf16: Has BOM (the outlier)
//      - utf16BE & utf16LE: No BOM
//      - All utf32 variants: No BOM
//
//    If BOM is required, users can use the `*WithBomEncode` variants. (As
//    alluded above, `utf16Encode` always prepends BOM, just like
//    `getBytes("UTF-16")` in Java. In fact, it is an alias to both
//    `utf16BEWithBomEncode` and `utf16WithBomEncode`.

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the UTF_8 charset, without adding a BOM
   */
  def utf8Encode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    encodeStringWith(StandardCharsets.UTF_8)

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the UTF_8 charset prefixing it with a BOM
   */
  def utf8WithBomEncode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    encodeStringWith(StandardCharsets.UTF_8, bom = BOM.Utf8)

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the UTF_16BE charset, without adding a BOM
   */
  def utf16BEEncode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    encodeStringWith(StandardCharsets.UTF_16BE)

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the UTF_16BE charset prefixing it with a BOM
   */
  def utf16BEWithBomEncode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    encodeStringWith(StandardCharsets.UTF_16BE, bom = BOM.Utf16BE)

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the UTF_16LE charset, without adding a BOM
   */
  def utf16LEEncode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    encodeStringWith(StandardCharsets.UTF_16LE)

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the UTF_16LE charset prefixing it with a BOM
   */
  def utf16LEWithBomEncode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    encodeStringWith(StandardCharsets.UTF_16LE, bom = BOM.Utf16LE)

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the UTF_16BE charset prefixing it with a BOM
   */
  def utf16Encode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    utf16BEWithBomEncode

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the UTF_16 charset prefixing it with a BOM
   */
  def utf16WithBomEncode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    utf16BEWithBomEncode

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the UTF_32BE charset, without adding a BOM
   */
  def utf32BEEncode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    encodeStringWith(CharsetUtf32BE)

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the UTF_32BE charset prefixing it with a BOM
   */
  def utf32BEWithBomEncode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    encodeStringWith(CharsetUtf32BE, bom = BOM.Utf32BE)

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the UTF_32LE charset, without adding a BOM
   */
  def utf32LEEncode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    encodeStringWith(CharsetUtf32LE)

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the UTF_32LE charset prefixing it with a BOM
   */
  def utf32LEWithBomEncode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    encodeStringWith(CharsetUtf32LE, bom = BOM.Utf32LE)

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the UTF_32BE charset, without adding a BOM
   */
  def utf32Encode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    utf32BEEncode

  /**
   * Creates a pipeline that converts a stream of strings into a stream of bytes
   * using the UTF_32BE charset prefixing it with a BOM
   */
  def utf32WithBomEncode(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, String, Byte] =
    utf32BEWithBomEncode

  /**
   * Creates a pipeline that pairs each element with its index, starting at 0.
   */
  def zipWithIndex[In](implicit trace: Trace): ZPipeline[Any, Nothing, In, (In, Long)] =
    ZPipeline.mapAccum(0L)((index, a) => (index + 1, (a, index)))

  /**
   * Zips each element with the next element if present.
   */
  def zipWithNext[In](implicit trace: Trace): ZPipeline[Any, Nothing, In, (In, Option[In])] = {
    def process(last: Option[In]): ZChannel[Any, ZNothing, Chunk[In], Any, Nothing, Chunk[(In, Option[In])], Unit] =
      ZChannel.readWithCause(
        (in: Chunk[In]) => {
          val (newLast, chunk) = in.mapAccum(last)((prev, curr) => (Some(curr), prev.map((_, curr))))
          val out              = chunk.collect { case Some((prev, curr)) => (prev, Some(curr)) }
          ZChannel.write(out) *> process(newLast)
        },
        (err: Cause[ZNothing]) => ZChannel.refailCause(err),
        (_: Any) =>
          last match {
            case Some(value) =>
              ZChannel.write(Chunk.single((value, None)))
            case None =>
              ZChannel.unit
          }
      )

    new ZPipeline(process(None))
  }

  /**
   * Creates a pipeline that pairs each element with the previous one, or with
   * `None` for the first element.
   */
  def zipWithPrevious[In](implicit trace: Trace): ZPipeline[Any, Nothing, In, (Option[In], In)] =
    mapAccum[In, Option[In], (Option[In], In)](None)((prev, curr) => (Some(curr), (prev, curr)))

  /**
   * Creates a pipeline that pairs each element with the previous and the next
   * element, using `None` where there is no such element.
   */
  def zipWithPreviousAndNext[In](implicit trace: Trace): ZPipeline[Any, Nothing, In, (Option[In], In, Option[In])] =
    (zipWithPrevious[In].zipWithNext).map { case ((prev, curr), next) => (prev, curr, next.map(_._2)) }

  private def utfDecodeDetectingBom(
    bomSize: => Int,
    processBom: Chunk[Byte] => (Chunk[Byte], Charset)
  )(implicit trace: Trace): ZPipeline[Any, CharacterCodingException, Byte, String] =
    ZPipeline.suspend {

      type DecodingChannel = ZChannel[Any, ZNothing, Chunk[Byte], Any, CharacterCodingException, Chunk[String], Any]

      def lookingForBom(buffer: Chunk[Byte], bomSize: Int): DecodingChannel =
        ZChannel.readWithCause(
          received => {
            val data = buffer ++ received

            if (data.length >= bomSize) {
              val (bom, rest)             = data.splitAt(bomSize)
              val (bomRemainder, charset) = processBom(bom)
              val decoding                = new StringDecoding(charset.newDecoder(), DefaultCharsetBufferSize)

              writeCoded(decoding.push(bomRemainder ++ rest)) *> charsetCodecChannel(decoding)
            } else {
              lookingForBom(data, bomSize)
            }
          },
          halt = ZChannel.refailCause,
          done = _ =>
            if (buffer.isEmpty) ZChannel.unit
            else {
              val (bomRemainder, charset) = processBom(buffer)
              val decoding                = new StringDecoding(charset.newDecoder(), DefaultCharsetBufferSize)

              writeCoded(decoding.push(bomRemainder)) *> writeCoded(decoding.finish())
            }
        )

      new ZPipeline(lookingForBom(Chunk.empty, bomSize))
    }

  private final val DefaultCharsetBufferSize = 4096

  // The `spare` of `hexDecode` when no digit is left over from the previous chunk
  private final val NoSpareHexDigit = -1

  // The index of the high digit in `hexDecode` when that digit is `spare`, before the chunk
  private final val SpareHexDigitIndex = -1

  private val HexDigits: Array[Char] = "0123456789abcdef".toCharArray

  /**
   * A charset decoder or encoder with the buffers of one run of a pipeline. It
   * is mutable, so each run creates its own.
   */
  private abstract class CharsetCodec[In, Out] {

    /**
     * Codes a chunk of input and returns the output for the chunk. A character
     * that continues into the next chunk is kept until that chunk arrives.
     */
    def push(in: Chunk[In]): Chunk[Out]

    /**
     * Codes the rest of the input at the end of the stream and returns the last
     * output.
     */
    def finish(): Chunk[Out]

    protected final def checkResult(coderResult: CoderResult): Unit =
      if (coderResult.isMalformed) throw new MalformedInputException(coderResult.length())
      else if (coderResult.isUnmappable) throw new UnmappableCharacterException(coderResult.length())
      else if (!coderResult.isUnderflow && !coderResult.isOverflow)
        throw new RuntimeException(s"Unexpected coder result: $coderResult")
  }

  private abstract class CharsetDecoding[Out](decoder: CharsetDecoder, bufSize: Int) extends CharsetCodec[Byte, Out] {
    private[this] val byteBuffer = ByteBuffer.allocate(coderBufferSize(bufSize))
    private[this] val charBuffer =
      CharBuffer.allocate(coderBufferSize((bufSize.toFloat * decoder.averageCharsPerByte).round))

    decoder.reset()

    /**
     * Adds decoded characters to the output of the current chunk.
     */
    protected def append(chars: Array[Char], offset: Int, length: Int): Unit

    /**
     * Returns the output of the current chunk and starts the next one.
     */
    protected def result(): Chunk[Out]

    final def push(in: Chunk[Byte]): Chunk[Out] = {
      val length = in.length
      var copied = 0
      while (copied < length) {
        val n = math.min(byteBuffer.remaining(), length - copied)
        in.toArray(copied, byteBuffer.array(), byteBuffer.arrayOffset() + byteBuffer.position(), n)
        byteBuffer.position(byteBuffer.position() + n)
        copied += n
        decode(endOfInput = false)
      }
      result()
    }

    final def finish(): Chunk[Out] = {
      decode(endOfInput = true)
      var overflow = true
      while (overflow) overflow = drain(decoder.flush(charBuffer))
      result()
    }

    private def decode(endOfInput: Boolean): Unit = {
      var overflow = true
      while (overflow) {
        byteBuffer.flip()
        val coderResult = decoder.decode(byteBuffer, charBuffer, endOfInput)
        byteBuffer.compact()
        overflow = drain(coderResult)
      }
    }

    // Moves the decoded characters to the output and tells whether the decoder stopped on a full buffer
    private def drain(coderResult: CoderResult): Boolean = {
      checkResult(coderResult)
      charBuffer.flip()
      if (charBuffer.hasRemaining())
        append(charBuffer.array(), charBuffer.arrayOffset() + charBuffer.position(), charBuffer.remaining())
      charBuffer.clear()
      coderResult.isOverflow
    }
  }

  private final class CharDecoding(decoder: CharsetDecoder, bufSize: Int)
      extends CharsetDecoding[Char](decoder, bufSize) {
    private[this] var output: Chunk[Char] = Chunk.empty

    protected def append(chars: Array[Char], offset: Int, length: Int): Unit = {
      val copy = new Array[Char](length)
      java.lang.System.arraycopy(chars, offset, copy, 0, length)
      output = output ++ Chunk.fromArray(copy)
    }

    protected def result(): Chunk[Char] = {
      val chars = output
      output = Chunk.empty
      chars
    }
  }

  /**
   * Decodes each chunk into a single string, also when it is empty.
   */
  private final class StringDecoding(decoder: CharsetDecoder, bufSize: Int)
      extends CharsetDecoding[String](decoder, bufSize) {
    private[this] var string: String                   = ""
    private[this] var builder: java.lang.StringBuilder = null

    // The first piece goes to `string`, so a chunk that is decoded in one piece needs no builder
    private def hasSeveralPieces: Boolean = builder ne null

    protected def append(chars: Array[Char], offset: Int, length: Int): Unit =
      if (hasSeveralPieces) builder.append(chars, offset, length)
      else if (string.isEmpty) string = new String(chars, offset, length)
      else {
        builder = new java.lang.StringBuilder(2 * (string.length + length))
        builder.append(string).append(chars, offset, length)
        string = ""
      }

    protected def result(): Chunk[String] = {
      val result = if (hasSeveralPieces) builder.toString else string
      builder = null
      string = ""
      Chunk.single(result)
    }
  }

  private abstract class CharsetEncoding[In](encoder: CharsetEncoder, bufferSize: Int) extends CharsetCodec[In, Byte] {
    private[this] val charBuffer =
      CharBuffer.allocate(coderBufferSize((bufferSize.toFloat / encoder.averageBytesPerChar).round))
    private[this] val byteBuffer          = ByteBuffer.allocate(coderBufferSize(bufferSize))
    private[this] var output: Chunk[Byte] = Chunk.empty

    encoder.reset()

    /**
     * Copies the characters of a chunk to the buffer with `reserve`,
     * `bufferArray`, `bufferIndex` and `advance`.
     */
    protected def putAll(in: Chunk[In]): Unit

    /**
     * Returns how many of `wanted` characters fit in the buffer, encoding the
     * buffered characters first if it is full.
     */
    protected final def reserve(wanted: Int): Int = {
      if (!charBuffer.hasRemaining()) encode(endOfInput = false)
      math.min(charBuffer.remaining(), wanted)
    }

    protected final def bufferArray: Array[Char] = charBuffer.array()

    protected final def bufferIndex: Int = charBuffer.arrayOffset() + charBuffer.position()

    protected final def advance(n: Int): Unit = { charBuffer.position(charBuffer.position() + n); () }

    final def push(in: Chunk[In]): Chunk[Byte] = {
      putAll(in)
      if (hasBufferedChars) encode(endOfInput = false)
      result()
    }

    private def hasBufferedChars: Boolean = charBuffer.position() > 0

    final def finish(): Chunk[Byte] = {
      encode(endOfInput = true)
      var overflow = true
      while (overflow) overflow = drain(encoder.flush(byteBuffer))
      result()
    }

    private def encode(endOfInput: Boolean): Unit = {
      var overflow = true
      while (overflow) {
        charBuffer.flip()
        val coderResult = encoder.encode(charBuffer, byteBuffer, endOfInput)
        charBuffer.compact()
        overflow = drain(coderResult)
      }
    }

    // Moves the encoded bytes to the output and tells whether the encoder stopped on a full buffer
    private def drain(coderResult: CoderResult): Boolean = {
      checkResult(coderResult)
      byteBuffer.flip()
      if (byteBuffer.hasRemaining()) {
        val bytes = new Array[Byte](byteBuffer.remaining())
        byteBuffer.get(bytes)
        output = output ++ Chunk.fromArray(bytes)
      }
      byteBuffer.clear()
      coderResult.isOverflow
    }

    private def result(): Chunk[Byte] = {
      val bytes = output
      output = Chunk.empty
      bytes
    }
  }

  private final class CharEncoding(encoder: CharsetEncoder, bufferSize: Int)
      extends CharsetEncoding[Char](encoder, bufferSize) {
    protected def putAll(in: Chunk[Char]): Unit = {
      val length = in.length
      var copied = 0
      while (copied < length) {
        val n = reserve(length - copied)
        in.toArray(copied, bufferArray, bufferIndex, n)
        advance(n)
        copied += n
      }
    }
  }

  private final class StringEncoding(encoder: CharsetEncoder, bufferSize: Int)
      extends CharsetEncoding[String](encoder, bufferSize) {
    protected def putAll(in: Chunk[String]): Unit = {
      val strings = in.chunkIterator
      var index   = 0
      while (strings.hasNextAt(index)) {
        val string = strings.nextAt(index)
        index += 1
        val length = string.length
        var copied = 0
        while (copied < length) {
          val n = reserve(length - copied)
          string.getChars(copied, copied + n, bufferArray, bufferIndex)
          advance(n)
          copied += n
        }
      }
    }
  }

  private def charsetCodecChannel[In, Out](codec: CharsetCodec[In, Out])(implicit
    trace: Trace
  ): ZChannel[Any, ZNothing, Chunk[In], Any, CharacterCodingException, Chunk[Out], Any] = {
    lazy val loop: ZChannel[Any, ZNothing, Chunk[In], Any, CharacterCodingException, Chunk[Out], Any] =
      ZChannel.readWithCause(
        (in: Chunk[In]) => writeCoded(codec.push(in)) *> loop,
        (cause: Cause[ZNothing]) => ZChannel.refailCause(cause),
        (_: Any) => writeCoded(codec.finish())
      )
    loop
  }

  /**
   * Writes the output of a codec, or fails with its `CharacterCodingException`.
   * The channel executor turns any other exception into a defect.
   */
  private def writeCoded[Out](output: => Chunk[Out])(implicit
    trace: Trace
  ): ZChannel[Any, Any, Any, Any, CharacterCodingException, Chunk[Out], Unit] =
    try {
      val chunk = output
      ZChannel.write(chunk)
    } catch {
      case e: CharacterCodingException => ZChannel.fail(e)
    }

  /**
   * Partially applied form of `ZPipeline.environmentWithPipeline`, which fixes
   * the environment type `Env`.
   */
  final class EnvironmentWithPipelinePartiallyApplied[Env](private val dummy: Boolean = true) extends AnyVal {

    /**
     * Creates a pipeline that reads the environment and runs the pipeline that
     * `f` builds from it.
     */
    def apply[Env1 <: Env, Err, In, Out](f: ZEnvironment[Env] => ZPipeline[Env1, Err, In, Out])(implicit
      trace: Trace
    ): ZPipeline[Env with Env1, Err, In, Out] =
      ZPipeline.unwrap(ZIO.environmentWith(f))
  }

  /**
   * Partially applied form of `ZPipeline.serviceWithPipeline`, which fixes the
   * service type `Service`.
   */
  final class ServiceWithPipelinePartiallyApplied[Service](private val dummy: Boolean = true) extends AnyVal {

    /**
     * Creates a pipeline that reads the `Service` from the environment and runs
     * the pipeline that `f` builds from it.
     */
    def apply[Env <: Service, Err, In, Out](f: Service => ZPipeline[Env, Err, In, Out])(implicit
      tag: Tag[Service],
      trace: Trace
    ): ZPipeline[Env with Service, Err, In, Out] =
      ZPipeline.unwrap(ZIO.serviceWith[Service](f))
  }

  /**
   * Partially applied form of `ZPipeline.unwrapScoped`, which fixes the
   * environment type `Env`.
   */
  final class UnwrapScopedPartiallyApplied[Env](private val dummy: Boolean = true) extends AnyVal {

    /**
     * Creates a pipeline from the scoped effect `scoped`. The scope closes when
     * the pipeline completes.
     */
    def apply[Err, In, Out](scoped: => ZIO[Scope with Env, Err, ZPipeline[Env, Err, In, Out]])(implicit
      trace: Trace
    ): ZPipeline[Env, Err, In, Out] =
      new ZPipeline(ZChannel.unwrapScoped[Env](scoped.map(_.channel)))
  }

  private val identityAny: ZPipeline[Any, Nothing, Any, Any] =
    new ZPipeline(ZChannel.identity(Trace.empty))
}
