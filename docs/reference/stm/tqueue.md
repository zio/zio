---
id: tqueue
title: TQueue
description: "Mutable queue for STM transactions with bounded/unbounded capacity and blocking operations for safe concurrent data sharing."
keywords:
  - "Transactional Queue"
  - "STM Collections"
  - "Bounded Queue"
  - "Queue Operations"
  - "Blocking Semantics"
  - "Concurrent Data Sharing"
---

A `TQueue[A]` is a mutable queue that can participate in transactions in STM.

## Create a TQueue

Creating an empty bounded `TQueue` with specified capacity:

```scala mdoc:silent
import zio._
import zio.stm._

val tQueueBounded: STM[Nothing, TQueue[Int]] = TQueue.bounded[Int](5)
```

Creating an empty unbounded `TQueue`:

```scala mdoc:silent
import zio._
import zio.stm._

val tQueueUnbounded: STM[Nothing, TQueue[Int]] = TQueue.unbounded[Int]
```

## Put element(s) in a TQueue

In order to put an element to a `TQueue`:

```scala mdoc:silent
import zio._
import zio.stm._

val tQueueOffer: UIO[TQueue[Int]] = (for {
  tQueue <- TQueue.bounded[Int](3)
  _      <- tQueue.offer(1)
} yield tQueue).commit
```

The specified element will be successfully added to a queue if the queue is not full.
It will wait for an empty slot in the queue otherwise.

Alternatively, you can provide a list of elements:

```scala mdoc:silent
import zio._
import zio.stm._

val tQueueOfferAll: UIO[TQueue[Int]] = (for {
  tQueue <- TQueue.bounded[Int](3)
  _      <- tQueue.offerAll(List(1, 2))
} yield tQueue).commit
```

## Retrieve element(s) from a TQueue

The first element of the queue can be obtained as follows:

```scala mdoc:silent
import zio._
import zio.stm._

val tQueueTake: UIO[Int] = (for {
  tQueue <- TQueue.bounded[Int](3)
  _      <- tQueue.offerAll(List(1, 2))
  res    <- tQueue.take
} yield res).commit
```

In case the queue is empty it will block execution waiting for the element you're asking for.

This behavior can be avoided by using `poll` method that will return an element if exists or `None` otherwise:

```scala mdoc:silent
import zio._
import zio.stm._

val tQueuePoll: UIO[Option[Int]] = (for {
  tQueue <- TQueue.bounded[Int](3)
  res    <- tQueue.poll
} yield res).commit
```

Retrieving first `n` elements of the queue:

```scala mdoc:silent
import zio._
import zio.stm._

val tQueueTakeUpTo: UIO[Chunk[Int]] = (for {
  tQueue <- TQueue.bounded[Int](4)
  _      <- tQueue.offerAll(List(1, 2))
  res    <- tQueue.takeUpTo(3)
} yield res).commit
```

All elements of the queue can be obtained as follows:

```scala mdoc:silent
import zio._
import zio.stm._

val tQueueTakeAll: UIO[Chunk[Int]] = (for {
  tQueue <- TQueue.bounded[Int](4)
  _      <- tQueue.offerAll(List(1, 2))
  res    <- tQueue.takeAll
} yield res).commit
```

A few more methods cover the cases between taking one element and taking all of them. `TQueue#takeN` waits until `n` elements are in the queue and takes them, and `TQueue#takeBetween(min, max)` waits for at least `min` and takes at most `max`; neither takes anything while it waits. `TQueue#seek` drops elements until one satisfies a predicate and takes that one; when none does, the transaction retries, which also undoes the drops. `TQueue#peek`, `TQueue#peekOption` and `TQueue#peekAll` read the first element, or all of them, without removing anything:

```scala mdoc
def runSTM[E, A](stm: STM[E, A]): A =
  Unsafe.unsafe { implicit unsafe =>
    Runtime.default.unsafe.run(stm.commit).getOrThrowFiberFailure()
  }

runSTM(for {
  tQueue <- TQueue.unbounded[Int]
  _      <- tQueue.offerAll(List(1, 2, 3, 4, 5))
  pair   <- tQueue.takeN(2)
  even   <- tQueue.seek(_ % 2 == 0)
  rest   <- tQueue.peekAll
} yield (pair, even, rest))
```

## Size of a TQueue

The number of elements in the queue can be obtained as follows:

```scala mdoc:silent
import zio._
import zio.stm._

val tQueueSize: UIO[Int] = (for {
  tQueue <- TQueue.bounded[Int](3)
  _      <- tQueue.offerAll(List(1, 2))
  size   <- tQueue.size
} yield size).commit
```

## Producer and Consumer Views

A `TQueue[A]` is both a `TEnqueue[A]`, which has the methods that offer elements, and a `TDequeue[A]`, which has the methods that take and peek at them. Both views can also report the size and capacity of the queue and shut it down. Passing only one view to a component limits what it can do: a producer that receives a `TEnqueue` cannot take elements, and a consumer that receives a `TDequeue` cannot offer them. A [`THub`](thub.md) uses the same types, since it is a `TEnqueue` and each subscription is a `TDequeue`.

To give a producer and a consumer one side each of the same queue:

```scala mdoc:silent
def producer(out: TEnqueue[Int]): UIO[Unit] =
  out.offerAll(List(1, 2, 3)).commit.unit

def consumer(in: TDequeue[Int]): UIO[Chunk[Int]] =
  in.takeN(3).commit

val pipeline: UIO[Chunk[Int]] =
  for {
    queue  <- TQueue.bounded[Int](8).commit
    _      <- producer(queue)
    result <- consumer(queue)
  } yield result
```
