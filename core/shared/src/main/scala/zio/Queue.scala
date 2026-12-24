/*
 * Copyright 2017-2024 John A. De Goes and the ZIO Contributors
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

package zio

import zio.internal.{MutableConcurrentQueue, Sync}
import zio.stacktracer.TracingImplicits.disableAutoTrace

import java.util.concurrent.atomic.AtomicBoolean
import scala.annotation.tailrec

/**
 * A `Queue` is an asynchronous queue into which values can be enqueued and of
 * which elements can be dequeued. Fibers `offer` values and `take` them in the
 * order in which they were offered. `take` on an empty queue suspends the fiber
 * until a value arrives.
 *
 * What `offer` does on a full queue depends on how the queue was made:
 *   - `Queue.bounded` suspends the offering fiber until there is room (back
 *     pressure).
 *   - `Queue.dropping` drops the new value, and `offer` returns `false`.
 *   - `Queue.sliding` drops the oldest value to make room for the new one.
 *   - `Queue.unbounded` has a capacity of `Int.MaxValue`.
 *
 * `shutdown` interrupts the fibers suspended in `offer` and `take`. After it,
 * the other operations, except `isShutdown`, `awaitShutdown` and `shutdown`,
 * are interrupted.
 *
 * {{{
 * val program: UIO[(Int, Chunk[Int])] =
 *   for {
 *     queue <- Queue.bounded[Int](2)
 *     _     <- queue.offerAll(List(1, 2, 3)).fork // waits for room for 3
 *     first <- queue.take
 *     rest  <- queue.takeN(2)
 *   } yield (first, rest)
 * // succeeds with (1,Chunk(2,3))
 * }}}
 *
 * @see
 *   [[https://zio.dev/reference/concurrency/queue/ Queue]]
 */
sealed abstract class Queue[A] extends Dequeue.Internal[A] with Enqueue.Internal[A] {

  /**
   * Checks whether the queue is currently empty. It is `true` while fibers are
   * suspended in `take`, when `size` is negative.
   */
  override final def isEmpty(implicit trace: Trace): UIO[Boolean] =
    size.map(_ <= 0)

  /**
   * Checks whether the queue is currently full. It is `true` while fibers are
   * suspended in `offer`, when `size` is greater than `capacity`.
   */
  override final def isFull(implicit trace: Trace): UIO[Boolean] =
    size.map(_ >= capacity)
}

/**
 * Constructors for [[Queue]]: `bounded`, `dropping`, `sliding` and `unbounded`,
 * each also available in `Queue.unsafe`.
 */
object Queue extends QueuePlatformSpecific {
  private val interruptAsNone = ZIO.interruptAs(FiberId.None)(Trace.empty)

  private[zio] abstract class Internal[A] extends Queue[A]

  /**
   * Makes a new bounded queue. When the capacity of the queue is reached, any
   * additional calls to `offer` will be suspended until there is more room in
   * the queue.
   *
   * The capacity is the requested one: it is not rounded. The returned effect
   * dies when `requestedCapacity` is less than 1.
   *
   * @note
   *   when possible use only power of 2 capacities; this will provide better
   *   performance by utilising an optimised version of the underlying
   *   [[zio.internal.RingBuffer]].
   *
   * @param requestedCapacity
   *   capacity of the `Queue`
   * @tparam A
   *   type of the `Queue`
   * @return
   *   `UIO[Queue[A]]`
   */
  def bounded[A](requestedCapacity: => Int)(implicit trace: Trace): UIO[Queue[A]] =
    ZIO.fiberId.map(unsafe.bounded(requestedCapacity, _)(Unsafe.unsafe))

  /**
   * Makes a new bounded queue with the dropping strategy. When the capacity of
   * the queue is reached, new elements will be dropped: `offer` returns `false`
   * and `offerAll` returns the values it did not place.
   *
   * The capacity is the requested one: it is not rounded. The returned effect
   * dies when `requestedCapacity` is less than 1.
   *
   * @note
   *   when possible use only power of 2 capacities; this will provide better
   *   performance by utilising an optimised version of the underlying
   *   [[zio.internal.RingBuffer]].
   *
   * @param requestedCapacity
   *   capacity of the `Queue`
   * @tparam A
   *   type of the `Queue`
   * @return
   *   `UIO[Queue[A]]`
   */
  def dropping[A](requestedCapacity: => Int)(implicit trace: Trace): UIO[Queue[A]] =
    ZIO.fiberId.map(unsafe.dropping(requestedCapacity, _)(Unsafe.unsafe))

  /**
   * Makes a new bounded queue with sliding strategy. When the capacity of the
   * queue is reached, new elements will be added and the oldest elements will
   * be dropped. `offer` returns `true`. When `offerAll` gets more values than
   * the capacity, the queue keeps the last ones.
   *
   * The capacity is the requested one: it is not rounded. The returned effect
   * dies when `requestedCapacity` is less than 1.
   *
   * @note
   *   when possible use only power of 2 capacities; this will provide better
   *   performance by utilising an optimised version of the underlying
   *   [[zio.internal.RingBuffer]].
   *
   * @param requestedCapacity
   *   capacity of the `Queue`
   * @tparam A
   *   type of the `Queue`
   * @return
   *   `UIO[Queue[A]]`
   */
  def sliding[A](requestedCapacity: => Int)(implicit trace: Trace): UIO[Queue[A]] =
    ZIO.fiberId.map(unsafe.sliding(requestedCapacity, _)(Unsafe.unsafe))

  /**
   * Makes a new unbounded queue. Its `capacity` is `Int.MaxValue`.
   *
   * @tparam A
   *   type of the `Queue`
   * @return
   *   `UIO[Queue[A]]`
   */
  def unbounded[A](implicit trace: Trace): UIO[Queue[A]] =
    ZIO.fiberId.map(unsafe.unbounded(_)(Unsafe.unsafe))

  /**
   * Constructors that create a `Queue` outside of a ZIO effect. They need an
   * implicit `Unsafe` value. `fiberId` is recorded as the fiber that
   * `awaitShutdown` waits on.
   */
  object unsafe {

    /**
     * Makes a new bounded queue with back pressure, outside of a ZIO effect.
     * Throws when `requestedCapacity` is less than 1.
     */
    def bounded[A](requestedCapacity: Int, fiberId: FiberId)(implicit unsafe: Unsafe): Queue[A] =
      createQueue(MutableConcurrentQueue.bounded[A](requestedCapacity), Strategy.BackPressure(), fiberId)

    /**
     * Makes a new bounded queue with the dropping strategy, outside of a ZIO
     * effect. Throws when `requestedCapacity` is less than 1.
     */
    def dropping[A](requestedCapacity: Int, fiberId: FiberId)(implicit unsafe: Unsafe): Queue[A] =
      createQueue(MutableConcurrentQueue.bounded[A](requestedCapacity), Strategy.Dropping(), fiberId)

    /**
     * Makes a new bounded queue with the sliding strategy, outside of a ZIO
     * effect. Throws when `requestedCapacity` is less than 1.
     */
    def sliding[A](requestedCapacity: Int, fiberId: FiberId)(implicit unsafe: Unsafe): Queue[A] =
      createQueue(MutableConcurrentQueue.bounded[A](requestedCapacity), Strategy.Sliding(), fiberId)

    /**
     * Makes a new unbounded queue outside of a ZIO effect.
     */
    def unbounded[A](fiberId: FiberId)(implicit unsafe: Unsafe): Queue[A] =
      createQueue(MutableConcurrentQueue.unbounded[A], Strategy.Dropping(), fiberId)

  }

  private def createQueue[A](
    queue: MutableConcurrentQueue[A],
    strategy: Strategy[A],
    fiberId: FiberId
  )(implicit unsafe: Unsafe): Queue[A] = {
    val p = Promise.unsafe.make[Nothing, Unit](fiberId)
    unsafeCreate(
      queue,
      new ConcurrentDeque[Promise[Nothing, A]],
      p,
      new AtomicBoolean(false),
      strategy
    )
  }

  private def unsafeCreate[A](
    queue: MutableConcurrentQueue[A],
    takers: ConcurrentDeque[Promise[Nothing, A]],
    shutdownHook: Promise[Nothing, Unit],
    shutdownFlag: AtomicBoolean,
    strategy: Strategy[A]
  ): Queue[A] = new QueueImpl[A](queue, takers, shutdownHook, shutdownFlag, strategy)

  private final class QueueImpl[A](
    queue: MutableConcurrentQueue[A],
    takers: ConcurrentDeque[Promise[Nothing, A]],
    shutdownHook: Promise[Nothing, Unit],
    shutdownFlag: AtomicBoolean,
    strategy: Strategy[A]
  ) extends Queue[A] {

    override def capacity: Int = queue.capacity

    override def offer(a: A)(implicit trace: Trace): UIO[Boolean] =
      ZIO.suspendSucceed {
        if (shutdownFlag.get) ZIO.interrupt
        else {
          if (tryOffer(a)) Exit.`true`
          else strategy.handleSurplus(Chunk.single(a), queue, takers, shutdownFlag)
        }
      }

    @tailrec
    private[this] def offerToTaker(a: A): Boolean = {
      val taker = takers.poll()
      if (taker eq null) false
      else if (unsafeCompletePromise(taker, a)) true
      else offerToTaker(a)
    }

    private def tryOffer(a: A): Boolean = {
      val noRemaining = if (queue.isEmpty()) offerToTaker(a) else false

      if (noRemaining) true
      else if (queue.offer(a)) {
        strategy.unsafeCompleteTakers(queue, takers)
        true
      } else false
    }

    override def offerAll[A1 <: A](as: Iterable[A1])(implicit trace: Trace): UIO[Chunk[A1]] =
      ZIO.suspendSucceed {
        if (shutdownFlag.get) ZIO.interrupt
        else {
          val remaining = if (queue.isEmpty()) as.dropWhile(offerToTaker) else as

          if (remaining.isEmpty) Exit.emptyChunk
          else {
            // not enough takers, offer to the queue
            val surplus = unsafeOfferAll(queue, remaining)

            if (surplus.isEmpty) {
              strategy.unsafeCompleteTakers(queue, takers)
              Exit.emptyChunk
            } else
              strategy.handleSurplus(surplus, queue, takers, shutdownFlag).map { offered =>
                if (offered) Chunk.empty else surplus
              }
          }
        }
      }

    override def awaitShutdown(implicit trace: Trace): UIO[Unit] = shutdownHook.await

    override def size(implicit trace: Trace): UIO[Int] =
      ZIO.suspendSucceed {
        if (shutdownFlag.get)
          ZIO.interrupt
        else
          Exit.succeed(queue.size() - takers.size() + strategy.surplusSize)
      }

    override def shutdown(implicit trace: Trace): UIO[Unit] =
      ZIO.fiberIdWith { fiberId =>
        if (shutdownFlag.compareAndSet(false, true)) {
          implicit val unsafe: Unsafe = Unsafe
          shutdownHook.unsafe.succeedUnit
          val it = unsafePollAll(takers).iterator
          while (it.hasNext) {
            it.next().unsafe.interruptAs(fiberId)
          }
          strategy.shutdown(fiberId)
        }
        Exit.unit
      }.uninterruptible

    override def isShutdown(implicit trace: Trace): UIO[Boolean] = ZIO.succeed(shutdownFlag.get)

    override def take(implicit trace: Trace): UIO[A] =
      ZIO.uninterruptibleMask { restore =>
        if (shutdownFlag.get) ZIO.interrupt
        else {
          queue.poll(null.asInstanceOf[A]) match {
            case null =>
              ZIO.fiberIdWith { fiberId =>
                // add the promise to takers, then:
                // - try take again in case a value was added since
                // - wait for the promise to be completed
                // - clean up resources in case of interruption
                val p = Promise.unsafe.make[Nothing, A](fiberId)(Unsafe)

                takers.offer(p)
                strategy.unsafeCompleteTakers(queue, takers)
                restore(p.await).catchAllCause { c =>
                  val removed = p.unsafe.completeWith(interruptAsNone)(Unsafe)
                  takers.remove(p)
                  if (removed) Exit.failCause(c)
                  else {
                    // The promise was already completed, so if we interrupt here we'll drop the item
                    // This is not ideal but instead of interrupting we recover temporarily.
                    // Interruption will resume at the next point where it's enabled
                    p.await
                  }
                }
              }
            case item =>
              strategy.unsafeOnQueueEmptySpace(queue, takers)
              Exit.succeed(item)
          }
        }
      }

    override def takeAll(implicit trace: Trace): UIO[Chunk[A]] =
      ZIO.suspendSucceed {
        if (shutdownFlag.get)
          ZIO.interrupt
        else {
          val as = unsafePollAll(queue)
          if (!as.isEmpty) {
            strategy.unsafeOnQueueEmptySpace(queue, takers)
            Exit.succeed(as)
          } else {
            Exit.emptyChunk
          }
        }
      }

    override def takeUpTo(max: Int)(implicit trace: Trace): UIO[Chunk[A]] =
      ZIO.suspendSucceed {
        if (shutdownFlag.get)
          ZIO.interrupt
        else {
          val as = unsafePollN(queue, max)
          if (!as.isEmpty) {
            strategy.unsafeOnQueueEmptySpace(queue, takers)
            Exit.succeed(as)
          } else {
            Exit.emptyChunk
          }
        }
      }

    override def poll(implicit trace: Trace): UIO[Option[A]] =
      ZIO.suspendSucceed {
        if (shutdownFlag.get)
          ZIO.interrupt
        else {
          queue.poll(null.asInstanceOf[A]) match {
            case null => Exit.none
            case v =>
              strategy.unsafeOnQueueEmptySpace(queue, takers)
              Exit.succeed(Some(v))
          }
        }
      }
  }

  private[zio] sealed abstract class Strategy[A] {
    private[this] val draining = new AtomicBoolean(false)

    def handleSurplus(
      as: Iterable[A],
      queue: MutableConcurrentQueue[A],
      takers: ConcurrentDeque[Promise[Nothing, A]],
      isShutdown: AtomicBoolean
    )(implicit trace: Trace): UIO[Boolean]

    def unsafeOnQueueEmptySpace(
      queue: MutableConcurrentQueue[A],
      takers: ConcurrentDeque[Promise[Nothing, A]]
    ): Unit

    def surplusSize: Int

    def shutdown(fiberId: FiberId)(implicit trace: Trace, unsafe: Unsafe): Unit

    @tailrec
    final def unsafeCompleteTakers(
      queue: MutableConcurrentQueue[A],
      takers: ConcurrentDeque[Promise[Nothing, A]]
    ): Unit =
      if (!takers.isEmpty && draining.compareAndSet(false, true)) {
        try {
          var keepPolling      = !queue.isEmpty()
          val empty            = null.asInstanceOf[A]
          var notifyEmptySpace = false
          var currentItem      = empty
          while (keepPolling) {
            val taker = takers.poll()
            if (taker eq null) {
              keepPolling = false
              if (currentItem != null) queue.offer(currentItem)
            } else if (!taker.unsafe.isDone(Unsafe)) {
              if (currentItem == null) currentItem = queue.poll(empty)
              currentItem match {
                case null =>
                  takers.addFirst(taker)
                  keepPolling = false
                case a =>
                  if (unsafeCompletePromise(taker, a)) {
                    notifyEmptySpace = true
                    currentItem = empty
                  } else {
                    currentItem = a
                  }
              }
            }
          }
          if (notifyEmptySpace) unsafeOnQueueEmptySpace(queue, takers)
        } finally {
          draining.set(false)
        }

        // We need to check in case someone added a putter or pulled from the queue since our last check
        // while we were still holding the lock
        if (!queue.isEmpty()) unsafeCompleteTakers(queue, takers)
      }
  }

  private[zio] object Strategy {

    final case class BackPressure[A]() extends Strategy[A] {
      private[this] val notifying = new AtomicBoolean(false)

      // A is an item to add
      // Promise[Nothing, Boolean] is the promise completing the whole offerAll
      // Boolean indicates if it's the last item to offer (promise should be completed once this item is added)
      private val putters = new ConcurrentDeque[(A, Promise[Nothing, Boolean], Boolean)]

      private def unsafeRemove(p: Promise[Nothing, Boolean]): Unit =
        putters.removeIf(_._2 eq p)

      def handleSurplus(
        as: Iterable[A],
        queue: MutableConcurrentQueue[A],
        takers: ConcurrentDeque[Promise[Nothing, A]],
        isShutdown: AtomicBoolean
      )(implicit trace: Trace): UIO[Boolean] =
        ZIO.fiberIdWith { fiberId =>
          val p = Promise.unsafe.make[Nothing, Boolean](fiberId)(Unsafe.unsafe)

          ZIO.suspendSucceed {
            unsafeOffer(as, p)
            unsafeOnQueueEmptySpace(queue, takers)
            unsafeCompleteTakers(queue, takers)
            if (isShutdown.get) ZIO.interrupt else p.await
          }.onInterrupt(ZIO.succeed(unsafeRemove(p)))
        }

      private def unsafeOffer(as: Iterable[A], p: Promise[Nothing, Boolean]): Unit = {
        val iterator = as.iterator
        var hasNext  = iterator.hasNext
        while (hasNext) {
          val a = iterator.next()
          hasNext = iterator.hasNext
          putters.offer((a, p, !hasNext))
        }
      }

      @tailrec
      def unsafeOnQueueEmptySpace(
        queue: MutableConcurrentQueue[A],
        takers: ConcurrentDeque[Promise[Nothing, A]]
      ): Unit = {
        val putters0 = putters
        if (!putters0.isEmpty && notifying.compareAndSet(false, true)) {
          var keepPolling = !queue.isFull()

          try {
            while (keepPolling) {
              val putter = putters0.poll()
              if (putter eq null) {
                keepPolling = false
                unsafeCompleteTakers(queue, takers)
              } else {
                val offered = queue.offer(putter._1)
                if (offered && putter._3)
                  putter._2.unsafe.done(Exit.`true`)(Unsafe.unsafe)
                else if (!offered) {
                  putters0.addFirst(putter)
                }
                if (!offered || queue.isFull()) {
                  unsafeCompleteTakers(queue, takers)
                  keepPolling = !queue.isFull()
                }
              }
            }
          } finally {
            notifying.set(false)
          }

          // We need to check in case someone added a putter or pulled from the queue since our last check
          // while we were still holding the lock
          if (!queue.isFull()) unsafeOnQueueEmptySpace(queue, takers)
        }
      }

      def surplusSize: Int = putters.size()

      def shutdown(fiberId: FiberId)(implicit trace: Trace, unsafe: Unsafe): Unit = {
        var next = putters.poll()
        while (next ne null) {
          val (_, promise, isLast) = next
          if (isLast) promise.unsafe.interruptAs(fiberId)
          next = putters.poll()
        }
      }
    }

    final case class Dropping[A]() extends Strategy[A] {
      // do nothing, drop the surplus
      def handleSurplus(
        as: Iterable[A],
        queue: MutableConcurrentQueue[A],
        takers: ConcurrentDeque[Promise[Nothing, A]],
        isShutdown: AtomicBoolean
      )(implicit trace: Trace): UIO[Boolean] = Exit.`false`

      def unsafeOnQueueEmptySpace(
        queue: MutableConcurrentQueue[A],
        takers: ConcurrentDeque[Promise[Nothing, A]]
      ): Unit = ()

      def surplusSize: Int = 0

      def shutdown(fiberId: FiberId)(implicit trace: Trace, unsafe: Unsafe): Unit = ()
    }

    final case class Sliding[A]() extends Strategy[A] {
      def handleSurplus(
        as: Iterable[A],
        queue: MutableConcurrentQueue[A],
        takers: ConcurrentDeque[Promise[Nothing, A]],
        isShutdown: AtomicBoolean
      )(implicit trace: Trace): UIO[Boolean] =
        ZIO.succeed {
          unsafeSlidingOffer(as, queue)
          unsafeCompleteTakers(queue, takers)
          true
        }

      /**
       * Slides values into the queue, dropping the oldest values to make room
       * for the new ones.
       *
       * Only the last `capacity` values can survive, so we take those and move
       * them in bulk: on a `RingBuffer`, `offerAll` reserves its space with a
       * single compare-and-set, rather than racing for one slot per value.
       * Dropping is still one `poll` per value, see `unsafeDrop`.
       *
       * We drop only the shortfall, the room the queue lacks, rather than one
       * slot per value we still hold. Dropping `remaining.length` every round
       * would evict whatever occupies those slots now, which on a retry round
       * can be values a concurrent producer has already been told were
       * accepted. `size` is approximate under concurrency, so the shortfall is
       * a hint: too low costs another round, while too high destroys someone
       * else's values, and we bias to the former.
       *
       * The drop finishes before any new value goes in. With a batch as large
       * as the capacity, other fibers can briefly see an empty queue: `size`
       * can report zero, and `poll` and `takeAll` can return nothing. No new
       * value is lost by this.
       *
       * `offerAll` returns the values it could not place, which is what we
       * retry with, never fewer, so a value is not dropped without being
       * offered. If a whole round places nothing then a concurrent producer
       * took the space we just freed, so hint that we are spinning.
       *
       * Exposed for testing.
       */
      private[zio] def unsafeSlidingOffer(as: Iterable[A], queue: MutableConcurrentQueue[A]): Unit = {
        val capacity = queue.capacity
        if (as.nonEmpty && capacity > 0) {
          val chunk = Chunk.fromIterable(as)
          if (chunk.length == 1) unsafeSlidingOfferOne(chunk(0), queue)
          else {
            var remaining = chunk.takeRight(capacity)
            while (remaining.nonEmpty) {
              unsafeDrop(queue, remaining.length - (capacity - queue.size()))
              val surplus = queue.offerAll(remaining)
              if (surplus.length == remaining.length) Sync.onSpinWait()
              remaining = surplus
            }
          }
        }
      }

      /**
       * The single value case, which `offer` always takes. Going through the
       * bulk path would allocate a slice and a surplus chunk to move one value,
       * so poll and offer it directly.
       */
      private def unsafeSlidingOfferOne(a: A, queue: MutableConcurrentQueue[A]): Unit = {
        val empty = null.asInstanceOf[A]
        var loop  = true
        while (loop) {
          if (queue.size() >= queue.capacity) queue.poll(empty)
          if (queue.offer(a)) loop = false
          else Sync.onSpinWait()
        }
      }

      /**
       * Drops up to `n` values. `pollUpTo` would build a chunk of them only for
       * it to be discarded, so poll them one at a time instead.
       */
      private def unsafeDrop(queue: MutableConcurrentQueue[A], n: Int): Unit = {
        val empty = null.asInstanceOf[A]
        var i     = n
        while (i > 0) {
          queue.poll(empty)
          i -= 1
        }
      }

      def unsafeOnQueueEmptySpace(
        queue: MutableConcurrentQueue[A],
        takers: ConcurrentDeque[Promise[Nothing, A]]
      ): Unit = ()

      def surplusSize: Int = 0

      def shutdown(fiberId: FiberId)(implicit trace: Trace, unsafe: Unsafe): Unit = ()
    }
  }

  private def unsafeCompletePromise[A](p: Promise[Nothing, A], a: A): Boolean =
    p.unsafe.completeWith(Exit.succeed(a))(Unsafe)

  /**
   * Offers items to the queue, returning the ones that did not fit.
   */
  private def unsafeOfferAll[A, B <: A](q: MutableConcurrentQueue[A], as: Iterable[B]): Chunk[B] =
    q.offerAll(as)

  /**
   * Polls all items from the queue.
   */
  private def unsafePollAll[A](q: MutableConcurrentQueue[A]): Chunk[A] =
    q.pollUpTo(Int.MaxValue)

  private def unsafePollAll[A <: AnyRef](q: ConcurrentDeque[A]): Chunk[A] = {
    val cb   = ChunkBuilder.make[A](q.size)
    var loop = true
    while (loop) {
      val a = q.poll()
      if (a eq null) loop = false
      else cb.addOne(a)
    }
    cb.result()
  }

  /**
   * Polls up to `max` items from the queue.
   */
  private def unsafePollN[A](q: MutableConcurrentQueue[A], max: Int): Chunk[A] =
    q.pollUpTo(max)

}
