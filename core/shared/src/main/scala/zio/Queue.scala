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

import zio.internal.{MutableConcurrentQueue, Poller}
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
      createQueue(MutableConcurrentQueue.bounded[A](requestedCapacity), new Strategy.BackPressure(_), fiberId)

    /**
     * Makes a new bounded queue with the dropping strategy, outside of a ZIO
     * effect. Throws when `requestedCapacity` is less than 1.
     */
    def dropping[A](requestedCapacity: Int, fiberId: FiberId)(implicit unsafe: Unsafe): Queue[A] =
      createQueue(MutableConcurrentQueue.bounded[A](requestedCapacity), new Strategy.Dropping(_), fiberId)

    /**
     * Makes a new bounded queue with the sliding strategy, outside of a ZIO
     * effect. Throws when `requestedCapacity` is less than 1.
     */
    def sliding[A](requestedCapacity: Int, fiberId: FiberId)(implicit unsafe: Unsafe): Queue[A] =
      createQueue(MutableConcurrentQueue.bounded[A](requestedCapacity), new Strategy.Sliding(_), fiberId)

    /**
     * Makes a new unbounded queue outside of a ZIO effect.
     */
    def unbounded[A](fiberId: FiberId)(implicit unsafe: Unsafe): Queue[A] =
      createQueue(MutableConcurrentQueue.unbounded[A], new Strategy.Dropping(_), fiberId)

  }

  private[zio] def createQueue[A](
    queue: MutableConcurrentQueue[A],
    makeStrategy: AtomicBoolean => Strategy[A],
    fiberId: FiberId
  )(implicit unsafe: Unsafe): Queue[A] = {
    val p            = Promise.unsafe.make[Nothing, Unit](fiberId)
    val shutdownFlag = new AtomicBoolean(false)
    unsafeCreate(
      queue,
      new ConcurrentDeque[Poller[A]],
      p,
      shutdownFlag,
      makeStrategy(shutdownFlag)
    )
  }

  private[zio] def unsafeCreate[A](
    queue: MutableConcurrentQueue[A],
    takers: ConcurrentDeque[Poller[A]],
    shutdownHook: Promise[Nothing, Unit],
    shutdownFlag: AtomicBoolean,
    strategy: Strategy[A]
  ): Queue[A] = new QueueImpl[A](queue, takers, shutdownHook, shutdownFlag, strategy)

  private final class QueueImpl[A](
    queue: MutableConcurrentQueue[A],
    takers: ConcurrentDeque[Poller[A]],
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
          else strategy.handleSurplus(Chunk.single(a), queue, takers)
        }
      }

    @tailrec
    private[this] def offerToTaker(a: A): Boolean = {
      val taker = takers.poll()
      if (taker eq null) false
      else if (taker.claim()) {
        unsafeCompletePromise(taker.promise, a)
        true
      } else offerToTaker(a)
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
              strategy.handleSurplus(surplus, queue, takers).map { offered =>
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
            it.next().promise.unsafe.interruptAs(fiberId)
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
                // add the poller to takers, then:
                // - try take again in case a value was added since
                // - wait for the promise to be completed
                // - give up in case of interruption
                val taker = new Poller(Promise.unsafe.make[Nothing, A](fiberId)(Unsafe))

                takers.offer(taker)
                strategy.unsafeCompleteTakers(queue, takers)
                // `shutdown` may have interrupted the takers before this one was added, so check again.
                // Only after `unsafeCompleteTakers`: if that gave an item to this `take`, `giveUp` returns it.
                val awaitItem = if (shutdownFlag.get) ZIO.interrupt else restore(taker.promise.await)
                awaitItem.catchAllCause(giveUp(taker, _))
              }
            case item =>
              strategy.unsafeOnQueueEmptySpace(queue, takers)
              Exit.succeed(item)
          }
        }
      }

    /**
     * Called when the wait in `take` fails, because the fiber was interrupted
     * or the queue was shut down. If no other fiber has claimed `taker`, no
     * item will be removed for it, and this fails with `cause`.
     *
     * If one has, this waits for that fiber, which holds a claim only while it
     * polls the queue. It either gives an item, which this returns so that it
     * is not lost, or finds none and interrupts the promise, and then this
     * fails with `cause`. When it returns an item, the interruption takes
     * effect at the next point where it is enabled.
     */
    @tailrec
    private[this] def giveUp(taker: Poller[A], cause: Cause[Nothing])(implicit trace: Trace): UIO[A] =
      if (taker.giveUpUnclaimed()) {
        takers.remove(taker)
        Exit.failCause(cause)
      } else if (taker.giveUpClaimed()) {
        taker.promise.await.catchAllCause(_ => Exit.failCause(cause))
      } else giveUp(taker, cause)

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

  private[zio] sealed abstract class Strategy[A](protected val shutdownFlag: AtomicBoolean) extends Serializable {
    private[this] val draining = new AtomicBoolean(false)

    def handleSurplus(
      as: Iterable[A],
      queue: MutableConcurrentQueue[A],
      takers: ConcurrentDeque[Poller[A]]
    )(implicit trace: Trace): UIO[Boolean]

    def unsafeOnQueueEmptySpace(
      queue: MutableConcurrentQueue[A],
      takers: ConcurrentDeque[Poller[A]]
    ): Unit

    def surplusSize: Int

    def shutdown(fiberId: FiberId)(implicit trace: Trace, unsafe: Unsafe): Unit

    @tailrec
    final def unsafeCompleteTakers(
      queue: MutableConcurrentQueue[A],
      takers: ConcurrentDeque[Poller[A]]
    ): Unit =
      if (!takers.isEmpty && draining.compareAndSet(false, true)) {
        try {
          var keepPolling      = !queue.isEmpty()
          val empty            = null.asInstanceOf[A]
          var notifyEmptySpace = false
          while (keepPolling) {
            val taker = takers.poll()
            if (taker eq null) keepPolling = false
            // Claim the taker before removing an item for it: an item put back could find the queue full, or end up
            // behind items that were offered after it.
            else if (taker.claim()) {
              queue.poll(empty) match {
                case null =>
                  if (taker.unclaim()) {
                    takers.addFirst(taker)
                    // `giveUp` cannot remove `taker` while it is out of `takers`. Check only after `addFirst`: if
                    // `taker` gives up after this check, `giveUp` finds it.
                    if (taker.hasGivenUp()) takers.remove(taker)
                    // `shutdown` can have run while `taker` was out of `takers`, so nobody else would interrupt it.
                    // On Native, `addFirst` takes all the others out for a moment too: that's why all of them are
                    // interrupted here.
                    if (shutdownFlag.get) unsafePollAll(takers).foreach(t => unsafeInterruptPromise(t.promise))
                  } else {
                    // `taker` gave up after the claim, and waits for this fiber: without this, it waits forever.
                    unsafeInterruptPromise(taker.promise)
                  }
                  keepPolling = false
                case a =>
                  unsafeCompletePromise(taker.promise, a)
                  notifyEmptySpace = true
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

    final class BackPressure[A](flag: AtomicBoolean) extends Strategy[A](flag) {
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
        takers: ConcurrentDeque[Poller[A]]
      )(implicit trace: Trace): UIO[Boolean] =
        ZIO.fiberIdWith { fiberId =>
          val p = Promise.unsafe.make[Nothing, Boolean](fiberId)(Unsafe.unsafe)

          ZIO.suspendSucceed {
            unsafeOffer(as, p)
            unsafeOnQueueEmptySpace(queue, takers)
            unsafeCompleteTakers(queue, takers)
            if (shutdownFlag.get) ZIO.interrupt else p.await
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
        takers: ConcurrentDeque[Poller[A]]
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
                  // `shutdown` can have run while `putter` was out of `putters`, so nobody else would interrupt it.
                  // On Native, `addFirst` takes all the others out for a moment too: that's why all of them are
                  // interrupted here.
                  if (shutdownFlag.get) shutdown(FiberId.None)(Trace.empty, Unsafe)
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

    final class Dropping[A](flag: AtomicBoolean) extends Strategy[A](flag) {
      // do nothing, drop the surplus
      def handleSurplus(
        as: Iterable[A],
        queue: MutableConcurrentQueue[A],
        takers: ConcurrentDeque[Poller[A]]
      )(implicit trace: Trace): UIO[Boolean] = Exit.`false`

      def unsafeOnQueueEmptySpace(
        queue: MutableConcurrentQueue[A],
        takers: ConcurrentDeque[Poller[A]]
      ): Unit = ()

      def surplusSize: Int = 0

      def shutdown(fiberId: FiberId)(implicit trace: Trace, unsafe: Unsafe): Unit = ()
    }

    final class Sliding[A](flag: AtomicBoolean) extends Strategy[A](flag) {
      def handleSurplus(
        as: Iterable[A],
        queue: MutableConcurrentQueue[A],
        takers: ConcurrentDeque[Poller[A]]
      )(implicit trace: Trace): UIO[Boolean] = {
        def unsafeSlidingOffer(as: Iterable[A]): Unit =
          if (!as.isEmpty && queue.capacity > 0) {
            val iterator = as.iterator
            var a        = iterator.next()
            var loop     = true
            val empty    = null.asInstanceOf[A]
            while (loop) {
              queue.poll(empty)
              val offered = queue.offer(a)
              if (offered && iterator.hasNext) {
                a = iterator.next()
              } else if (offered && !iterator.hasNext) {
                loop = false
              }
            }
          }

        ZIO.succeed {
          unsafeSlidingOffer(as)
          unsafeCompleteTakers(queue, takers)
          true
        }
      }

      def unsafeOnQueueEmptySpace(
        queue: MutableConcurrentQueue[A],
        takers: ConcurrentDeque[Poller[A]]
      ): Unit = ()

      def surplusSize: Int = 0

      def shutdown(fiberId: FiberId)(implicit trace: Trace, unsafe: Unsafe): Unit = ()
    }
  }

  private def unsafeCompletePromise[A](p: Promise[Nothing, A], a: A): Unit = {
    p.unsafe.completeWith(Exit.succeed(a))(Unsafe)
    ()
  }

  private def unsafeInterruptPromise[A](p: Promise[Nothing, A]): Unit = {
    p.unsafe.completeWith(interruptAsNone)(Unsafe)
    ()
  }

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
