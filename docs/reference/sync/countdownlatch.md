---
id: countdownlatch
title: CountdownLatch
description: "A synchronization primitive that allows fibers to wait until a set of operations in other fibers complete."
keywords:
  - "Synchronization Primitive"
  - "Countdown Latch"
  - "Fiber Coordination"
  - "Concurrency Control"
---

import ThemedImage from '@theme/ThemedImage';

A synchronization aid that allows one or more fibers to wait until a set of operations being performed in other fibers completes.

A `CountdownLatch` is initialized with a given count. The `await` method block until the current count reaches zero due to invocations of the `countDown` method, after which all waiting fibers are released and any subsequent invocations of `await` return immediately. This is a one-shot phenomenon -- the count cannot be reset. If you need a version that
resets the count, consider using a [`CyclicBarrier`](cyclicbarrier.md).

A `CountdownLatch` is a versatile synchronization tool and can be used for a number of purposes. A `CountdownLatch` initialized with a count of one serves as a simple on/off latch, or gate: all fibers invoking `await` wait at the gate until it is opened by a fiber invoking `countDown`. A `CountdownLatch` initialized to N can be used to make one fiber wait until N fibers have completed some action, or some action has been completed N times.

A useful property of a `CountdownLatch` is that it doesn't require that fibers calling `countDown` wait for the count to reach zero before proceeding, it simply prevents any fiber from proceeding past an `await` until all fibers could pass.

<ThemedImage
  alt="A table of three gates. Promise opens when one fiber calls succeed, and stays open: await returns at once. CountdownLatch.make(n) opens at the n-th countDown call, and stays open: await returns at once. CyclicBarrier.make(n) opens when the n-th fiber calls await, and closes again for the next n fibers. A CountdownLatch.make(1) is the same one-time gate as a Promise[Nothing, Unit]. In a latch, the fibers that call countDown never wait; in a barrier, the fibers that open it are the ones waiting. Neither a latch nor a promise can be reset; a barrier resets itself after each round."
  sources={{
    light: '/img/countdownlatch-compare-light.svg',
    dark: '/img/countdownlatch-compare-dark.svg',
  }}
/>

A `CountdownLatch` opens once, like a `Promise`, but only after n `countDown` calls; a `CyclicBarrier` closes again after each round.

## Creation

To create a `CountdownLatch` we can simply use the `make` constructor. It takes an initial number, for the countdown counter:

```scala
object CountdownLatch {
  def make(n: Int): UIO[CountdownLatch]
}
```

The count must be positive: `CountdownLatch.make` dies with an `IllegalArgumentException` ("n must be positive") when `n` is zero or negative.

## Operations

There are two important operations defined on `CountdownLatch`, plus an accessor for the current count:

```scala
class CountdownLatch {
  val countDown: UIO[Unit]
  val await: UIO[Unit]
  val count: UIO[Int]
}
```

The **`countDown`** operation decrements the count of the latch, releasing all waiting fibers if the count reaches zero, and the **`await`** operation causes the current fiber to wait until the latch has counted down to zero. The **`count`** accessor returns the current count. Once the count is zero, `countDown` does nothing and `await` returns immediately.

<ThemedImage
  alt="A CountdownLatch made with count 2, time going from left to right. Fiber A calls await and waits; fiber B calls await and waits; the latch is closed at count 2. Worker 1 calls countDown: count 1, and worker 1 keeps running. Worker 2 calls countDown: count 0, the latch opens, and both A and B wake at the same moment. countDown never waits. At count 0 it does nothing, and a later await returns at once. The count never goes back up; for a gate that closes again, see CyclicBarrier. CountdownLatch.make(0), or a negative count, dies with an IllegalArgumentException."
  sources={{
    light: '/img/countdownlatch-open-light.svg',
    dark: '/img/countdownlatch-open-dark.svg',
  }}
/>

Two fibers wait in `await`; the `countDown` that brings the count to 0 releases both at once, and the fibers calling `countDown` never wait.

## Examples

### Simple on/off Latch

We can simply create an on/off latch using `Promise`. In the following example, we don't want to start the `consume` process before the first `50` number appears in the queue. As it requires a simple on/of latch we can implement that using the `Promise` data type:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {

  def consume(queue: Queue[Int]): UIO[Nothing] =
    queue.take
      .flatMap(i => ZIO.debug(s"consumed: $i"))
      .forever

  def produce(queue: Queue[Int], latch: Promise[Nothing, Unit]): UIO[Nothing] =
    (Random
      .nextIntBounded(100)
      .tap(i => queue.offer(i))
      .tap(i => ZIO.when(i == 50)(latch.succeed(()))) *> ZIO.sleep(500.millis)).forever

  def run =
    for {
      latch <- Promise.make[Nothing, Unit]
      queue <- Queue.unbounded[Int]
      _     <- produce(queue, latch) <&> (latch.await *> consume(queue))
    } yield ()
}
```

Alternatively, we can have an on/off latch using `CountdownLatch` with an initial count of _one_:

```scala mdoc:compile-only
import zio._
import zio.concurrent._

object MainApp extends ZIOAppDefault {

  def consume(queue: Queue[Int]): UIO[Nothing] =
    queue.take
      .flatMap(i => ZIO.debug(s"consumed: $i"))
      .forever

  def produce(queue: Queue[Int], latch: CountdownLatch): UIO[Nothing] =
    (Random
      .nextIntBounded(100)
      .tap(i => queue.offer(i))
      .tap(i => ZIO.when(i == 50)(latch.countDown)) *> ZIO.sleep(500.millis)).forever

  def run =
    for {
      latch <- CountdownLatch.make(1)
      queue <- Queue.unbounded[Int]
      _     <- produce(queue, latch) <&> (latch.await *> consume(queue))
    } yield ()
}
```

### Advanced Latches

We can solve more advanced problems by increasing the initial count of `CountdownLatch`.

Assume we had several producers concurrently in the previous example and the consumer was required to wait until at least five 50 numbers were added to the queue before they were allowed to consume. We can do this as follows:

```scala mdoc:compile-only
import zio._
import zio.concurrent._

object MainApp extends ZIOAppDefault {

  def consume(queue: Queue[Int]): UIO[Nothing] =
    queue.take
      .flatMap(i => ZIO.debug(s"consumed: $i"))
      .forever

  def produce(queue: Queue[Int], latch: CountdownLatch): UIO[Nothing] =
    (Random
      .nextIntBounded(100)
      .tap(i => queue.offer(i))
      .tap(i => ZIO.when(i == 50)(latch.countDown)) *> ZIO.sleep(500.millis)).forever

  def run =
    for {
      latch <- CountdownLatch.make(5)
      queue <- Queue.unbounded[Int]
      p = ZIO.collectAllParDiscard(ZIO.replicate(10)(produce(queue, latch)))
      c = latch.await *> consume(queue)
      _     <-  p <&> c
    } yield ()
}
```

In this example, 10 producers are producing numbers concurrently, and the consumer is waiting for its condition to be fulfilled to start the consumption process.

## See Also

- [Migrate from Cats Effect to ZIO](../../guides/migrate/from-cats-effect.md) — shows how `cats.effect.std.CountDownLatch` maps to `zio.concurrent.CountdownLatch`, part of the `zio-concurrent` module.
