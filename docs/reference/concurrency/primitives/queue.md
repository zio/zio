---
id: queue
title: Queue
description: "Lightweight, fully asynchronous in-memory queue with composable back-pressure for fiber coordination."
keywords:
  - "Bounded Queue"
  - "Back-pressure Support"
  - "Asynchronous Queue"
  - "Producer-Consumer Pattern"
  - "Non-blocking Queue"
  - "Fiber Coordination"
---

import ThemedImage from '@theme/ThemedImage';

`Queue` is a lightweight in-memory queue built on ZIO with composable and transparent back-pressure. It is fully asynchronous (no locks or blocking), purely-functional and type-safe.

A `Queue[A]` contains values of type `A` and has two basic operations: `offer`, which places an `A` in the `Queue`, and `take` which removes and returns the oldest value in the `Queue`.

```scala mdoc:silent
import zio._

val res: UIO[Int] = for {
  queue <- Queue.bounded[Int](100)
  _ <- queue.offer(1)
  v1 <- queue.take
} yield v1
```

## Creating a queue

A `Queue` can be bounded (with a limited capacity) or unbounded.

There are several strategies to process new values when the queue is full:

- The default `bounded` queue is back-pressured: when full, any offering [fiber](../../fiber/index.md) will be suspended until the queue is able to add the item
- A `dropping` queue will drop new items when the queue is full
- A `sliding` queue will drop old items when the queue is full

<ThemedImage
  alt="queue.offer(a) checks whether there is room in the queue. If there is, a is added and offer returns true; if a take is waiting on an empty queue, a goes straight to it. If the queue is full, it depends on how the queue was made: Queue.bounded makes the offer wait for space, then returns true; Queue.dropping drops a and returns false; Queue.sliding drops the oldest value, adds a and returns true. Queue.unbounded always has room, so its offer always returns true. An empty queue suspends take until an offer arrives. After shutdown, offer and take are interrupted."
  sources={{
    light: '/img/queue-offer-light.svg',
    dark: '/img/queue-offer-dark.svg',
  }}
/>

Only a full queue tells the three strategies apart: a bounded queue makes the offering fiber wait, while a dropping or a sliding queue answers at once and loses a value.

To create a back-pressured bounded queue:
```scala mdoc:silent
val boundedQueue: UIO[Queue[Int]] = Queue.bounded[Int](100)
```

To create a dropping queue:
```scala mdoc:silent
val droppingQueue: UIO[Queue[Int]] = Queue.dropping[Int](100)
```

To create a sliding queue:
```scala mdoc:silent
val slidingQueue: UIO[Queue[Int]] = Queue.sliding[Int](100)
```

To create an unbounded queue:
```scala mdoc:silent
val unboundedQueue: UIO[Queue[Int]] = Queue.unbounded[Int]
```

The capacity of a bounded, dropping or sliding queue is used as given, without rounding, and the effect that creates the queue dies when the capacity is less than 1. Capacities that are powers of two give better performance. An unbounded queue has a `Queue#capacity` of `Int.MaxValue`.

## Adding items to a queue

The simplest way to add a value to the queue is `offer`:

```scala mdoc:silent
val res1: UIO[Unit] = for {
  queue <- Queue.bounded[Int](100)
  _ <- queue.offer(1)
} yield ()
```

When using a back-pressured queue, offer might suspend if the queue is full: you can use `fork` to wait in a different fiber.

```scala mdoc:silent
val res2: UIO[Unit] = for {
  queue <- Queue.bounded[Int](1)
  _ <- queue.offer(1)
  f <- queue.offer(1).fork // will be suspended because the queue is full
  _ <- queue.take
  _ <- f.join
} yield ()
```

It is also possible to add multiple values at once with `offerAll`:

```scala mdoc:silent
val res3: UIO[Unit] = for {
  queue <- Queue.bounded[Int](100)
  items = Range.inclusive(1, 10).toList
  _ <- queue.offerAll(items)
} yield ()
```

`Queue#offer` returns `true` when it places the value and `false` when a dropping queue drops it. `Queue#offerAll` returns the values it did not place, and only a dropping queue returns any: a bounded queue suspends until every value is placed, and a sliding queue given more values than its capacity keeps the last ones. When a fiber suspended in `Queue#offerAll` on a bounded queue is interrupted, the values it already placed stay in the queue. On a dropping queue of capacity 2, `Queue#offerAll` returns the two values that did not fit:

```scala mdoc:silent
val leftovers: UIO[Chunk[Int]] = for {
  queue <- Queue.dropping[Int](2)
  rest  <- queue.offerAll(List(1, 2, 3, 4))
} yield rest
```

## Consuming Items from a Queue

The `take` operation removes the oldest item from the queue and returns it. If the queue is empty, this will suspend, and resume only when an item has been added to the queue. As with `offer`, you can use `fork` to wait for the value in a different fiber.

```scala mdoc:silent
val oldestItem: UIO[String] = for {
  queue <- Queue.bounded[String](100)
  f <- queue.take.fork // will be suspended because the queue is empty
  _ <- queue.offer("something")
  v <- f.join
} yield v
```

You can consume the first item with `poll`. If the queue is empty you will get `None`, otherwise the top item will be returned wrapped in `Some`.

```scala mdoc:silent
val polled: UIO[Option[Int]] = for {
  queue <- Queue.bounded[Int](100)
  _ <- queue.offer(10)
  _ <- queue.offer(20)
  head <- queue.poll
} yield head
```

You can consume multiple items at once with `takeUpTo`. If the queue doesn't have enough items to return, it will return all the items without waiting for more offers.

```scala mdoc:silent
val taken: UIO[Chunk[Int]] = for {
  queue <- Queue.bounded[Int](100)
  _ <- queue.offer(10)
  _ <- queue.offer(20)
  chunk  <- queue.takeUpTo(5)
} yield chunk
```

Similarly, you can get all items at once with `takeAll`. It also returns without waiting (an empty collection if the queue is empty).

```scala mdoc:silent
val all: UIO[Chunk[Int]] = for {
  queue <- Queue.bounded[Int](100)
  _ <- queue.offer(10)
  _ <- queue.offer(20)
  chunk  <- queue.takeAll
} yield chunk
```

To wait for a number of items, use `Queue#takeN(n)`, which suspends until `n` items are available, or `Queue#takeBetween(min, max)`, which suspends until at least `min` items are available and takes at most `max`. Here the forked `Queue#takeN` waits for both offers:

```scala mdoc:silent
val firstTwo: UIO[Chunk[Int]] = for {
  queue <- Queue.bounded[Int](100)
  f     <- queue.takeN(2).fork // suspends until two items are available
  _     <- queue.offer(10)
  _     <- queue.offer(20)
  chunk <- f.join
} yield chunk
```

## Shutting Down a Queue

It is possible with `Queue#shutdown` to interrupt all the fibers that are suspended on `offer*` or `take*`. After `Queue#shutdown`, calls to `offer*`, `take*`, `poll` and `Queue#size` are interrupted, so the values left in the queue can no longer be taken; `Queue#isShutdown`, `Queue#awaitShutdown` and `Queue#shutdown` still succeed. In the following example, joining the interrupted taker interrupts the joining effect too:

```scala mdoc:silent
val takeFromShutdownQueue: UIO[Unit] = for {
  queue <- Queue.bounded[Int](3)
  f <- queue.take.fork
  _ <- queue.shutdown // will interrupt f
  _ <- f.join // f was interrupted, so this effect is interrupted too
} yield ()
```

You can use `Queue#awaitShutdown` to execute an effect when the queue is shut down. This will wait until the queue is shut down. If the queue is already shut down, it will resume right away:

```scala mdoc:silent
val awaitShutdown: UIO[Unit] = for {
  queue <- Queue.bounded[Int](3)
  f <- queue.awaitShutdown.fork
  _ <- queue.shutdown
  _ <- f.join
} yield ()
```

## Inspecting a Queue

To check the state of a queue without changing it, use these operations:

| Operation          | What it returns                                                                                                                    |
| ------------------ | ---------------------------------------------------------------------------------------------------------------------------------- |
| `Queue#size`       | The number of values in the queue: negative while fibers wait in `take`, above `Queue#capacity` while fibers wait in `Queue#offer` |
| `Queue#capacity`   | The capacity set at creation, as an `Int` rather than an effect; `Int.MaxValue` for an unbounded queue                             |
| `Queue#isEmpty`    | `true` when `Queue#size` is 0 or less                                                                                              |
| `Queue#isFull`     | `true` when `Queue#size` is `Queue#capacity` or more                                                                               |
| `Queue#isShutdown` | `true` once `Queue#shutdown` has been called                                                                                       |

## Offer-Only and Take-Only Views

A `Queue[A]` is both an `Enqueue[A]`, the offering side, and a `Dequeue[A]`, the taking side. Passing only the side a component needs keeps a consumer from offering and a producer from taking:

```scala mdoc:silent
def producer(queue: Enqueue[Int]): UIO[Unit] =
  queue.offerAll(1 to 3).unit

def consumer(queue: Dequeue[Int]): UIO[Chunk[Int]] =
  queue.takeN(3)

val handedOver: UIO[Chunk[Int]] = for {
  queue <- Queue.bounded[Int](10)
  _     <- producer(queue)
  items <- consumer(queue)
} yield items
```

`Queue.unsafe.bounded`, `Queue.unsafe.dropping`, `Queue.unsafe.sliding` and `Queue.unsafe.unbounded` create a queue outside of a ZIO effect; they need an implicit `Unsafe` and the `FiberId` that `Queue#awaitShutdown` waits on.

## Additional Resources

- [ZIO Queue Talk by John De Goes @ ScalaWave 2018](https://www.slideshare.net/jdegoes/zio-queue)
- [ZIO Queue Talk by Wiem Zine El Abidine @ PSUG 2018](https://www.slideshare.net/wiemzin/psug-zio-queue)
- [Elevator Control System using ZIO](https://medium.com/@wiemzin/elevator-control-system-using-zio-c718ae423c58)
- [Scalaz 8 IO vs Akka (typed) actors vs Monix](https://blog.softwaremill.com/scalaz-8-io-vs-akka-typed-actors-vs-monix-part-1-5672657169e1)
- [Migrate from Cats Effect to ZIO](../../../guides/migrate/from-cats-effect.md) — shows how `cats.effect.std.Queue` maps directly to `zio.Queue`, and where the rest of `cats.effect.std` lands in ZIO.
