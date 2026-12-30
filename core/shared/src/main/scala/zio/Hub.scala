/*
 * Copyright 2021-2024 John A. De Goes and the ZIO Contributors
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

import zio.internal.{MutableConcurrentQueue, Platform}
import zio.stacktracer.TracingImplicits.disableAutoTrace

import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import scala.annotation.tailrec

/**
 * A `Hub` is an asynchronous message hub. Publishers can offer messages to the
 * hub and subscribers can subscribe to take messages from the hub.
 *
 * Subscribers do not compete for messages: each subscriber takes them on its
 * own, whereas each value offered to a [[Queue]] goes to one taker. With
 * `Hub.bounded` and `Hub.unbounded`, a subscriber receives each message
 * published while it is subscribed. With `Hub.dropping` and `Hub.sliding`, it
 * can miss the messages that the hub dropped while it was full. `subscribe`
 * returns a [[Dequeue]] that stays subscribed until its `Scope` closes. A
 * message published while there are no subscribers is not kept.
 *
 * A bounded hub keeps each message until every subscriber has taken it, or,
 * with `Hub.sliding`, until a newer message replaces it. When it is full, what
 * `publish` does depends on how the hub was made:
 *   - `Hub.bounded` suspends the publishing fiber until there is room (back
 *     pressure).
 *   - `Hub.dropping` drops the new message, and `publish` returns `false`.
 *   - `Hub.sliding` drops the oldest message to make room for the new one.
 *   - `Hub.unbounded` has a capacity of `Int.MaxValue`.
 *
 * {{{
 * val program: UIO[(Chunk[String], Chunk[String])] =
 *   ZIO.scoped {
 *     for {
 *       hub    <- Hub.bounded[String](8)
 *       first  <- hub.subscribe
 *       second <- hub.subscribe
 *       _      <- hub.publishAll(List("a", "b"))
 *       a      <- first.takeAll
 *       b      <- second.takeN(2)
 *     } yield (a, b)
 *   }
 * // succeeds with (Chunk(a,b),Chunk(a,b))
 * }}}
 *
 * @see
 *   [[https://zio.dev/reference/concurrency/hub/ Hub]]
 */
sealed abstract class Hub[A] extends Enqueue.Internal[A] {

  /**
   * Publishes a message to the hub, returning whether the message was published
   * to the hub. When the hub has no subscribers, it returns `true` and the
   * message is not kept. When the hub is full, a `bounded` hub suspends the
   * fiber until there is room, a `dropping` hub returns `false`, and a
   * `sliding` hub drops the oldest message and returns `true`. Interrupted when
   * the hub is shut down.
   */
  def publish(a: A)(implicit trace: Trace): UIO[Boolean]

  /**
   * Publishes all of the specified messages to the hub, returning any messages
   * that were not published to the hub. Only a `dropping` hub returns messages:
   * a `bounded` hub suspends the fiber until all of them are published, and a
   * `sliding` hub drops older messages to make room. Interrupted when the hub
   * is shut down.
   */
  def publishAll[A1 <: A](as: Iterable[A1])(implicit trace: Trace): UIO[Chunk[A1]]

  /**
   * Subscribes to receive messages from the hub. The resulting subscription is
   * a [[Dequeue]] from which `take` and the other methods read the messages
   * published from now on, each one once. The subscription is shut down when
   * the scope closes, and `take` on it is then interrupted. On a hub that is
   * shut down, it returns a subscription that is already shut down.
   */
  def subscribe(implicit trace: Trace): ZIO[Scope, Nothing, Dequeue[A]]

  override final def isEmpty(implicit trace: Trace): UIO[Boolean] =
    size.map(_ == 0)

  override final def isFull(implicit trace: Trace): UIO[Boolean] =
    size.map(_ == capacity)

  /**
   * Publishes a message to the hub, as `publish` does.
   */
  final def offer(a: A)(implicit trace: Trace): UIO[Boolean] =
    publish(a)

  /**
   * Publishes the messages to the hub, as `publishAll` does.
   */
  final def offerAll[A1 <: A](as: Iterable[A1])(implicit trace: Trace): UIO[Chunk[A1]] =
    publishAll(as)
}

/**
 * Constructors for [[Hub]]: `bounded`, `dropping`, `sliding` and `unbounded`.
 */
object Hub {
  private val interruptAsNone = ZIO.interruptAs(FiberId.None)(Trace.empty)

  /**
   * Creates a bounded hub with the back pressure strategy. The hub will retain
   * messages until they have been taken by all subscribers, applying back
   * pressure to publishers if the hub is at capacity.
   *
   * For best performance use capacities that are powers of two. The capacity is
   * not rounded. The returned effect dies with an `IllegalArgumentException`
   * when `requestedCapacity` is less than 1.
   */
  def bounded[A](requestedCapacity: => Int)(implicit trace: Trace): UIO[Hub[A]] =
    ZIO.suspendSucceed {
      val hub = internal.Hub.bounded[A](requestedCapacity)

      makeHub(hub, Strategy.BackPressure())
    }

  /**
   * Creates a bounded hub with the dropping strategy. The hub will drop new
   * messages if the hub is at capacity.
   *
   * For best performance use capacities that are powers of two. The capacity is
   * not rounded. The returned effect dies with an `IllegalArgumentException`
   * when `requestedCapacity` is less than 1.
   */
  def dropping[A](requestedCapacity: => Int)(implicit trace: Trace): UIO[Hub[A]] =
    ZIO.suspendSucceed {
      val hub = internal.Hub.bounded[A](requestedCapacity)

      makeHub(hub, Strategy.Dropping())
    }

  /**
   * Creates a bounded hub with the sliding strategy. The hub will add new
   * messages and drop old messages if the hub is at capacity.
   *
   * For best performance use capacities that are powers of two. The capacity is
   * not rounded. The returned effect dies with an `IllegalArgumentException`
   * when `requestedCapacity` is less than 1.
   */
  def sliding[A](requestedCapacity: => Int)(implicit trace: Trace): UIO[Hub[A]] =
    ZIO.suspendSucceed {
      val hub = internal.Hub.bounded[A](requestedCapacity)

      makeHub(hub, Strategy.Sliding())
    }

  /**
   * Creates an unbounded hub. Its `capacity` is `Int.MaxValue`.
   */
  def unbounded[A](implicit trace: Trace): UIO[Hub[A]] =
    ZIO.suspendSucceed {
      val hub = internal.Hub.unbounded[A]

      makeHub(hub, Strategy.Dropping())
    }

  /**
   * Creates a hub with the specified strategy.
   */
  private def makeHub[A](hub: internal.Hub[A], strategy: Strategy[A])(implicit trace: Trace): UIO[Hub[A]] =
    ZIO.fiberIdWith { fiberId =>
      Exit.succeed {
        val scope   = Scope.unsafe.make(Unsafe)
        val promise = Promise.unsafe.make[Nothing, Unit](fiberId)(Unsafe)

        unsafeMakeHub(
          hub,
          Platform
            .newConcurrentSet[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])]()(Unsafe),
          scope,
          promise,
          new AtomicBoolean(false),
          strategy
        )
      }
    }

  /**
   * Unsafely creates a hub with the specified strategy.
   */
  private def unsafeMakeHub[A](
    hub: internal.Hub[A],
    subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])],
    scope: Scope.Closeable,
    shutdownHook: Promise[Nothing, Unit],
    shutdownFlag: AtomicBoolean,
    strategy: Strategy[A]
  ): Hub[A] =
    new Hub[A] {
      def awaitShutdown(implicit trace: Trace): UIO[Unit] =
        shutdownHook.await
      val capacity: Int =
        hub.capacity
      def isShutdown(implicit trace: Trace): UIO[Boolean] =
        ZIO.succeed(shutdownFlag.get)
      def publish(a: A)(implicit trace: Trace): UIO[Boolean] =
        ZIO.suspendSucceed {
          if (shutdownFlag.get) ZIO.interrupt
          else if (hub.publish(a)) {
            strategy.unsafeCompleteSubscribers(hub, subscribers)
            Exit.`true`
          } else {
            strategy.handleSurplus(hub, subscribers, Chunk.single(a), shutdownFlag)
          }
        }
      def publishAll[A1 <: A](as: Iterable[A1])(implicit trace: Trace): UIO[Chunk[A1]] =
        ZIO.suspendSucceed {
          if (shutdownFlag.get) ZIO.interrupt
          else {
            val surplus = unsafePublishAll(hub, as)
            strategy.unsafeCompleteSubscribers(hub, subscribers)
            if (surplus.isEmpty) Exit.emptyChunk
            else
              strategy
                .handleSurplus(hub, subscribers, surplus, shutdownFlag)
                .map(published => if (published) Chunk.empty else surplus)
          }
        }
      def shutdown(implicit trace: Trace): UIO[Unit] =
        ZIO.fiberIdWith { fiberId =>
          shutdownFlag.set(true)
          ZIO
            .whenZIODiscard(shutdownHook.succeedUnit) {
              scope.close(Exit.interrupt(fiberId)) *> strategy.shutdown
            }
        }.uninterruptible
      def size(implicit trace: Trace): UIO[Int] =
        ZIO.suspendSucceed {
          if (shutdownFlag.get) ZIO.interrupt
          else Exit.succeed(hub.size())
        }
      def subscribe(implicit trace: Trace): ZIO[Scope, Nothing, Dequeue[A]] =
        ZIO.acquireReleaseExit {
          for {
            child   <- scope.fork
            dequeue <- makeSubscription(hub, subscribers, strategy)
            _       <- child.addFinalizer(dequeue.shutdown)
          } yield (dequeue, child)
        } { case ((_, scope), exit) =>
          scope.close(exit)
        }.map(_._1)
    }

  /**
   * Creates a subscription with the specified strategy.
   */
  private def makeSubscription[A](
    hub: internal.Hub[A],
    subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])],
    strategy: Strategy[A]
  )(implicit trace: Trace): UIO[Dequeue[A]] =
    ZIO.fiberIdWith { fiberId =>
      Exit.succeed {
        val promise = Promise.unsafe.make[Nothing, Unit](fiberId)(Unsafe)

        unsafeMakeSubscription(
          hub,
          subscribers,
          hub.subscribe(),
          MutableConcurrentQueue.unbounded[Poller[A]],
          promise,
          new AtomicBoolean(false),
          strategy
        )
      }
    }

  /**
   * Unsafely creates a subscription with the specified strategy.
   */
  private def unsafeMakeSubscription[A](
    hub: internal.Hub[A],
    subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])],
    subscription: internal.Hub.Subscription[A],
    pollers: MutableConcurrentQueue[Poller[A]],
    shutdownHook: Promise[Nothing, Unit],
    shutdownFlag: AtomicBoolean,
    strategy: Strategy[A]
  ): Dequeue[A] =
    new Dequeue.Internal[A] { self =>
      def awaitShutdown(implicit trace: Trace): UIO[Unit] =
        shutdownHook.await
      val capacity: Int =
        hub.capacity
      def isShutdown(implicit trace: Trace): UIO[Boolean] =
        ZIO.succeed(shutdownFlag.get)
      def offer(a: Nothing)(implicit trace: Trace): UIO[Boolean] =
        ZIO.succeed(false)
      def offerAll[A1 <: Nothing](as: Iterable[A1])(implicit trace: Trace): UIO[Chunk[A1]] =
        ZIO.succeed(Chunk.fromIterable(as))
      def shutdown(implicit trace: Trace): UIO[Unit] =
        ZIO.fiberIdWith { fiberId =>
          shutdownFlag.set(true)
          ZIO
            .whenZIODiscard(shutdownHook.succeedUnit) {
              ZIO.suspendSucceed {
                // In this order: see `unsafeRegister`.
                subscription.unsubscribe()
                subscribers.remove(subscription -> pollers)
                ZIO.foreachParDiscard(unsafePollAll(pollers))(_.promise.interruptAs(fiberId))
              } *> Exit.succeed(strategy.unsafeOnHubEmptySpace(hub, subscribers))
            }
        }.uninterruptible
      def size(implicit trace: Trace): UIO[Int] =
        ZIO.suspendSucceed {
          if (shutdownFlag.get) ZIO.interrupt
          else Exit.succeed(subscription.size())
        }
      // The path that finds an item at once is inside the mask too: with it outside, the test "a take interrupted
      // while an item is published keeps the item" fails
      def take(implicit trace: Trace): UIO[A] =
        ZIO.uninterruptibleMask { restore =>
          if (shutdownFlag.get) ZIO.interrupt
          else {
            val empty   = null.asInstanceOf[A]
            val message = if (pollers.isEmpty()) subscription.poll(empty) else empty
            message match {
              case null =>
                ZIO.fiberIdWith { fiberId =>
                  val poller = new Poller(Promise.unsafe.make[Nothing, A](fiberId)(Unsafe))
                  pollers.offer(poller)
                  strategy.unsafeRegister(subscribers, subscription, pollers)
                  strategy.unsafeCompletePollers(hub, subscribers, subscription, pollers)
                  val awaitItem = if (shutdownFlag.get) ZIO.interrupt else restore(poller.promise.await)
                  awaitItem.catchAllCause(strategy.unsafeGiveUp(hub, subscribers, subscription, pollers, poller, _))
                }
              case a =>
                strategy.unsafeOnHubEmptySpace(hub, subscribers)
                Exit.succeed(a)
            }
          }
        }
      def takeAll(implicit trace: Trace): ZIO[Any, Nothing, Chunk[A]] =
        ZIO.suspendSucceed {
          if (shutdownFlag.get) ZIO.interrupt
          else {
            val as = if (pollers.isEmpty()) Exit.succeed(unsafePollAll(subscription)) else Exit.emptyChunk
            strategy.unsafeOnHubEmptySpace(hub, subscribers)
            as
          }
        }
      def takeUpTo(max: Int)(implicit trace: Trace): ZIO[Any, Nothing, Chunk[A]] =
        ZIO.suspendSucceed {
          if (shutdownFlag.get) ZIO.interrupt
          else {
            val as = if (pollers.isEmpty()) Exit.succeed(unsafePollN(subscription, max)) else Exit.emptyChunk
            strategy.unsafeOnHubEmptySpace(hub, subscribers)
            as
          }
        }
    }

  /**
   * A `Strategy[A]` describes the protocol for how publishers and subscribers
   * will communicate with each other through the hub.
   */
  private sealed abstract class Strategy[A] {

    /**
     * Describes what happens to the messages that did not fit in the hub: the
     * back pressure strategy suspends the publisher until they are published,
     * the dropping strategy drops them, and the sliding strategy drops older
     * messages to make room for them.
     */
    def handleSurplus(
      hub: internal.Hub[A],
      subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])],
      as: Iterable[A],
      isShutdown: AtomicBoolean
    )(implicit trace: Trace): UIO[Boolean]

    /**
     * Describes any finalization logic associated with this strategy.
     */
    def shutdown(implicit trace: Trace): UIO[Unit]

    /**
     * Describes how subscribers should signal to publishers waiting for space
     * to become available in the hub that space may be available.
     */
    def unsafeOnHubEmptySpace(
      hub: internal.Hub[A],
      subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])]
    ): Unit

    /**
     * Describes how subscribers waiting for additional values from the hub
     * should take those values and signal to publishers that they are no longer
     * waiting for additional values.
     */
    final def unsafeCompletePollers(
      hub: internal.Hub[A],
      subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])],
      subscription: internal.Hub.Subscription[A],
      pollers: MutableConcurrentQueue[Poller[A]]
    ): Unit = {
      var keepPolling = true
      val nullPoller  = null.asInstanceOf[Poller[A]]
      val empty       = null.asInstanceOf[A]

      while (keepPolling && !subscription.isEmpty()) {
        val poller = pollers.poll(nullPoller)
        if (poller eq nullPoller) {
          subscribers.remove(subscription -> pollers)
          if (pollers.isEmpty()) keepPolling = false
          else unsafeRegister(subscribers, subscription, pollers)
        } else if (poller.claim()) {
          subscription.poll(empty) match {
            case null =>
              if (poller.unclaim()) {
                unsafeOfferAll(pollers, poller +: unsafePollAll(pollers))
                unsafeRegister(subscribers, subscription, pollers)
              } else {
                // The subscriber gave up after the claim, and waits for this publisher: without this, it waits forever
                poller.promise.unsafe.done(interruptAsNone)(Unsafe)
              }
            case a =>
              unsafeCompletePromise(poller.promise, a)
              unsafeOnHubEmptySpace(hub, subscribers)
          }
        }
      }
    }

    /**
     * Called when the wait of a subscriber in `take` fails, because it was
     * interrupted or its subscription was shut down. If no publisher has
     * claimed its poller, it fails with `cause`. If one has, it waits for that
     * publisher, which either hands it an item or completes its promise with an
     * interruption. It returns the item, so that the item is not lost, and the
     * interruption takes effect at the next point where it is enabled.
     * Otherwise it fails with `cause`.
     */
    @tailrec
    final def unsafeGiveUp(
      hub: internal.Hub[A],
      subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])],
      subscription: internal.Hub.Subscription[A],
      pollers: MutableConcurrentQueue[Poller[A]],
      poller: Poller[A],
      cause: Cause[Nothing]
    )(implicit trace: Trace): UIO[A] =
      if (poller.giveUpUnclaimed()) {
        unsafeStopWaiting(hub, subscribers, subscription, pollers, poller)
        Exit.failCause(cause)
      } else if (poller.giveUpClaimed()) {
        poller.promise.await.catchAllCause(_ => Exit.failCause(cause))
      } else unsafeGiveUp(hub, subscribers, subscription, pollers, poller, cause)

    /**
     * Removes the poller of a subscriber that stops waiting.
     */
    final def unsafeStopWaiting(
      hub: internal.Hub[A],
      subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])],
      subscription: internal.Hub.Subscription[A],
      pollers: MutableConcurrentQueue[Poller[A]],
      poller: Poller[A]
    ): Unit = {
      val others = unsafePollAll(pollers).filterNot(_ eq poller)
      if (others.nonEmpty) {
        unsafeOfferAll(pollers, others)
        unsafeRegister(subscribers, subscription, pollers)
        // A value published while they were out of `pollers` was not given to them.
        unsafeCompletePollers(hub, subscribers, subscription, pollers)
      }
    }

    /**
     * Adds a subscription to `subscribers`, where publishers look for the ones
     * that wait. Call it each time pollers are added to `pollers`, or put back:
     * a publisher that sees no poller removes the subscription.
     *
     * The subscription can have been shut down in the meantime, which
     * interrupts only the pollers it finds in `pollers`. `shutdown`
     * unsubscribes before it removes the subscription and the pollers, and this
     * checks it after adding them, so at least one of the two removes them.
     */
    final def unsafeRegister(
      subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])],
      subscription: internal.Hub.Subscription[A],
      pollers: MutableConcurrentQueue[Poller[A]]
    ): Unit = {
      // Add first, then check: with the check first, a `shutdown` that runs between the two would leave the
      // subscription in `subscribers` forever.
      subscribers.add(subscription -> pollers)
      if (subscription.isUnsubscribed()) {
        subscribers.remove(subscription -> pollers)
        unsafePollAll(pollers).foreach(_.promise.unsafe.done(interruptAsNone)(Unsafe))
      }
    }

    /**
     * Describes how publishers should signal to subscribers waiting for
     * additional values from the hub that new values are available.
     */
    final def unsafeCompleteSubscribers(
      hub: internal.Hub[A],
      subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])]
    ): Unit = {
      val iterator = subscribers.iterator
      while (iterator.hasNext) {
        val (subscription, pollers) = iterator.next()
        unsafeCompletePollers(hub, subscribers, subscription, pollers)
      }
    }
  }

  private object Strategy {

    /**
     * A strategy that applies back pressure to publishers when the hub is at
     * capacity. This guarantees that all subscribers will receive all messages
     * published to the hub while they are subscribed. However, it creates the
     * risk that a slow subscriber will slow down the rate at which messages are
     * published and received by other subscribers.
     */
    final case class BackPressure[A]() extends Strategy[A] {
      val publishers: MutableConcurrentQueue[(A, Promise[Nothing, Boolean], Boolean)] =
        MutableConcurrentQueue.unbounded[(A, Promise[Nothing, Boolean], Boolean)]

      def handleSurplus(
        hub: internal.Hub[A],
        subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])],
        as: Iterable[A],
        isShutDown: AtomicBoolean
      )(implicit trace: Trace): UIO[Boolean] =
        ZIO.fiberIdWith { fiberId =>
          val promise = Promise.unsafe.make[Nothing, Boolean](fiberId)(Unsafe)
          ZIO.suspendSucceed {
            unsafeOffer(as, promise)
            unsafeOnHubEmptySpace(hub, subscribers)
            unsafeCompleteSubscribers(hub, subscribers)
            if (isShutDown.get) ZIO.interrupt else promise.await
          }.onInterrupt(ZIO.succeed(unsafeRemove(promise)))
        }

      def shutdown(implicit trace: Trace): UIO[Unit] =
        ZIO.fiberIdWith { fiberId =>
          ZIO.foreachParDiscard(unsafePollAll(publishers)) { case (_, promise, last) =>
            if (last) promise.interruptAs(fiberId) else Exit.unit
          }
        }

      def unsafeOnHubEmptySpace(
        hub: internal.Hub[A],
        subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])]
      ): Unit = {
        val empty       = null.asInstanceOf[(A, Promise[Nothing, Boolean], Boolean)]
        var keepPolling = true

        while (keepPolling && !hub.isFull()) {
          val publisher = publishers.poll(empty)
          if (publisher eq null) keepPolling = false
          else {
            val published = hub.publish(publisher._1)
            if (published && publisher._3) {
              unsafeCompletePromise(publisher._2, true)
            } else if (!published) {
              unsafeOfferAll(publishers, publisher +: unsafePollAll(publishers))
            }
            unsafeCompleteSubscribers(hub, subscribers)
          }
        }

      }

      private def unsafeOffer(as: Iterable[A], promise: Promise[Nothing, Boolean]): Unit =
        if (as.nonEmpty) {
          val iterator = as.iterator
          var a        = iterator.next()
          while (iterator.hasNext) {
            publishers.offer((a, promise, false))
            a = iterator.next()
          }
          publishers.offer((a, promise, true))
          ()
        }

      private def unsafeRemove(promise: Promise[Nothing, Boolean]): Unit = {
        unsafeOfferAll(publishers, unsafePollAll(publishers).filterNot(_._2 == promise))
        ()
      }
    }

    /**
     * A strategy that drops new messages when the hub is at capacity. This
     * guarantees that a slow subscriber will not slow down the rate at which
     * messages are published. However, it creates the risk that a slow
     * subscriber will slow down the rate at which messages are received by
     * other subscribers and that subscribers may not receive all messages
     * published to the hub while they are subscribed.
     */
    final case class Dropping[A]() extends Strategy[A] {

      def handleSurplus(
        hub: internal.Hub[A],
        subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])],
        as: Iterable[A],
        isShutdown: AtomicBoolean
      )(implicit trace: Trace): UIO[Boolean] =
        ZIO.succeed(false)

      def shutdown(implicit trace: Trace): UIO[Unit] =
        ZIO.unit

      def unsafeOnHubEmptySpace(
        hub: internal.Hub[A],
        subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])]
      ): Unit =
        ()
    }

    /**
     * A strategy that adds new messages and drops old messages when the hub is
     * at capacity. This guarantees that a slow subscriber will not slow down
     * the rate at which messages are published and received by other
     * subscribers. However, it creates the risk that a slow subscriber will not
     * receive some messages published to the hub while it is subscribed.
     */
    final case class Sliding[A]() extends Strategy[A] {

      def handleSurplus(
        hub: internal.Hub[A],
        subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])],
        as: Iterable[A],
        isShutdown: AtomicBoolean
      )(implicit trace: Trace): UIO[Boolean] = {
        def unsafeSlidingPublish(as: Iterable[A]): Unit =
          if (as.nonEmpty && hub.capacity > 0) {
            val iterator = as.iterator
            var a        = iterator.next()
            var loop     = true
            while (loop) {
              hub.slide()
              val published = hub.publish(a)
              if (published && iterator.hasNext) {
                a = iterator.next()
              } else if (published && !iterator.hasNext) {
                loop = false
              }
            }
          }

        ZIO.succeed {
          unsafeSlidingPublish(as)
          unsafeCompleteSubscribers(hub, subscribers)
          true
        }
      }

      def shutdown(implicit trace: Trace): UIO[Unit] =
        ZIO.unit

      def unsafeOnHubEmptySpace(
        hub: internal.Hub[A],
        subscribers: java.util.Set[(internal.Hub.Subscription[A], MutableConcurrentQueue[Poller[A]])]
      ): Unit =
        ()
    }
  }

  /**
   * A subscriber waiting in `take` for the next item of its subscription. A
   * publisher claims it before taking an item from the subscription for it, so
   * that no item is taken for a subscriber that has given up waiting.
   */
  private final class Poller[A](val promise: Promise[Nothing, A]) extends AtomicInteger(Poller.Waiting) {

    /**
     * Called by a publisher before it takes an item for this poller. Returns
     * `false` when the subscriber has given up.
     */
    def claim(): Boolean = compareAndSet(Poller.Waiting, Poller.Claimed)

    /**
     * Called by a publisher that found no item to hand over after claiming this
     * poller. Returns `false` when the subscriber has given up since.
     */
    def unclaim(): Boolean = compareAndSet(Poller.Claimed, Poller.Waiting)

    /**
     * Called by the subscriber to give up when no publisher has claimed this
     * poller. Returns `false` when one has.
     */
    def giveUpUnclaimed(): Boolean = compareAndSet(Poller.Waiting, Poller.GaveUp)

    /**
     * Called by the subscriber to give up when a publisher has claimed this
     * poller. Returns `false` when it no longer has.
     */
    def giveUpClaimed(): Boolean = compareAndSet(Poller.Claimed, Poller.GaveUp)
  }

  private object Poller {
    final val Waiting = 0
    final val Claimed = 1
    final val GaveUp  = 2
  }

  /**
   * Unsafely completes a promise with the specified value.
   */
  private def unsafeCompletePromise[A](promise: Promise[Nothing, A], a: A): Unit =
    promise.unsafe.done(Exit.succeed(a))(Unsafe)

  /**
   * Unsafely offers the specified values to a queue.
   */
  private def unsafeOfferAll[A](queue: MutableConcurrentQueue[A], as: Iterable[A]): Chunk[A] =
    queue.offerAll(as)

  /**
   * Unsafely polls all values from a queue.
   */
  private def unsafePollAll[A](queue: MutableConcurrentQueue[A]): Chunk[A] =
    queue.pollUpTo(Int.MaxValue)

  /**
   * Unsafely polls all values from a subscription.
   */
  private def unsafePollAll[A](subscription: internal.Hub.Subscription[A]): Chunk[A] =
    subscription.pollUpTo(Int.MaxValue)

  /**
   * Unsafely polls up to the specified number of values from a subscription.
   */
  private def unsafePollN[A](subscription: internal.Hub.Subscription[A], max: Int): Chunk[A] =
    subscription.pollUpTo(max)

  /**
   * Unsafely publishes the specified values to a hub.
   */
  private def unsafePublishAll[A, B <: A](hub: internal.Hub[A], as: Iterable[B]): Chunk[B] =
    hub.publishAll(as)
}
