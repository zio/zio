---
id: mvar
title: MVar
description: "A single-element mutable buffer that synchronizes concurrent fibers, enabling semaphores, latches, and producer-consumer patterns."
keywords:
  - "Mutable buffer"
  - "Fiber synchronization"
  - "Binary semaphore"
  - "Producer consumer pattern"
  - "Concurrent primitives"
  - "ZIO concurrency"
---

import ThemedImage from '@theme/ThemedImage';

An `MVar[A]` is a mutable location that is either empty or contains a value of type `A`. So the `MVar` acts like a _single-element buffer_.

`MVar` can be used in multiple different ways:
- As a simple on/off latch
- As a [binary semaphore](../concurrency/primitives/semaphore.md) `MVar[Unit]`, with `take` and `put` as `acquire` and `release`
- As a synchronized mutable variable
- As a channel, with `take` and `put` as `receive` and `send`

They were introduced in the paper [Concurrent Haskell](http://research.microsoft.com/~simonpj/papers/concurrent-haskell.ps.gz) by Simon Peyton Jones, Andrew Gordon and, Sigbjorn Finne.

## Creation

There are two ways to create an `MVar`:

1. **`MVar.empty[A]`**— To create an `MVar` of type `A` that is _initially empty_, for example:

```scala mdoc:compile-only
import zio.concurrent.MVar

val empty = MVar.empty[Int]
```

2. **`MVar.make[A]`**— To create an `MVar` of type `A` that is _initially full_, for example:

```scala mdoc:compile-only
import zio.concurrent.MVar

val full = MVar.make(42)
```

## Operations

<ThemedImage
  alt="An MVar is either empty, holding no value, or full, holding one value v. put(v) takes it from empty to full; take returns v and leaves it empty. read, update, modify and swap leave a full MVar full. On an empty MVar, take, read, update, modify and swap wait; on a full MVar, put waits. tryPut, tryTake and tryRead never wait: they return false or None instead. Fibers waiting on the same MVar are not guaranteed to be served in the order they started waiting. take then put leaves the MVar empty in between; update and modify are one step."
  sources={{
    light: '/img/mvar-states-light.svg',
    dark: '/img/mvar-states-dark.svg',
  }}
/>

An `MVar` is either empty or full; each call either moves it to the other state, keeps it full, or waits until it can.

### Blocking `put` and `take`

`MVar` has two fundamental operations:

- `MVar#put` which fills an `MVar` if it is empty and blocks otherwise.
- `MVar#take` which empties an `MVar` if it is full and blocks otherwise.

```scala mdoc:invisible
import zio._
```

```scala mdoc:compile-only
class MVar[A] {
  def put(a: A): UIO[Unit] = ???
  def take: UIO[A] = ???
}
```

```scala mdoc:invisible:reset

```

So we can put something into it, making it full, or take something out, making it empty, and in two cases, it will block the calling fiber:
- If it is full and the calling fiber tries to put something in it.
- If it is empty and the calling fiber tries to take something out of it.

These two features of `MVar` make it possible to synchronize multiple [fibers](../fiber/index.md).

<ThemedImage
  alt="A producer and a consumer share an MVar created with MVar.empty, time going from left to right. The consumer calls take on the empty MVar and waits. The producer calls put(1): the consumer wakes and gets 1, and the MVar is empty again. The producer calls put(2): the MVar is full with 2. The producer calls put(3) and waits, because the MVar is full. The consumer calls take and gets 2; the producer's put(3) lands, and the MVar is full with 3. put waits while the MVar is full, and take waits while it is empty: one value at a time. So the producer is never more than one value ahead of the consumer. With several consumers, each value goes to exactly one of them."
  sources={{
    light: '/img/mvar-handoff-light.svg',
    dark: '/img/mvar-handoff-dark.svg',
  }}
/>

The consumer's `take` waits until the producer's `put(1)` fills the `MVar`; later the producer's `put(3)` waits until the consumer's `take` empties it.

Two more operations also wait while the `MVar` is empty and leave it full: `MVar#read` returns the current value without emptying the `MVar`, and `MVar#swap` replaces the value and returns the previous one in a single step. If a `take` is waiting too, it can empty the `MVar` before a waiting `read` sees it, so `read` does not always receive the next `put`. Fibers waiting on the same `MVar` are not guaranteed to be served in the order they started waiting.

### Nonblocking `tryPut` and `tryTake`

While `put` and `take` are blocking operations, there are also non-blocking versions of these operations:
- `MVar#tryPut` which tries to fill an `MVar` and returns `true` if successful or `false` if it is full.
- `MVar#tryTake` which tries to empty an `MVar` and returns `Some(x)` if it is full of `x` or `None` if it is empty.
- `MVar#tryRead` which returns `Some(x)` if the `MVar` is full of `x`, leaving it full, or `None` if it is empty.

To check the state, `MVar#isEmpty` returns whether the `MVar` is empty. The result is only a snapshot, because another fiber can fill or empty the `MVar` right after the check, so prefer `tryTake` when we want to act on the content.

```scala mdoc:invisible
import zio._
```

```scala mdoc:compile-only
class MVar[A] {
  def tryPut(x: A): UIO[Boolean] = ???
  def tryTake: UIO[Option[A]] = ???
  def tryRead: UIO[Option[A]] = ???
  def isEmpty: UIO[Boolean] = ???
}
```

```scala mdoc:invisible:reset

```

### Blocking `update`, and `modify`

Using `update` and `modify` we can update the value of an `MVar`. The `update` doesn't return the updated value, but the `modify` does:

```scala mdoc:invisible
import zio._
```

```scala mdoc:compile-only
class MVar[A] {
  def update(f: A => A): UIO[Unit] = ???
  def modify[B](f: A => (B, A)): UIO[B] = ???
}
```

```scala mdoc:invisible:reset

```

Like the `put` and `take` operations, the `update` and `modify` operations are blocking, this means if the `MVar` is empty, they will block the calling fiber until the `MVar` becomes full.

## Use Cases

The use cases below all rest on the same two rules, `put` waits while the `MVar` is full and `take` waits while it is empty; they differ in what `put` and `take` stand for:

<ThemedImage
  alt="A table of four uses of MVar. Channel: create with MVar.empty[A]; put sends a value, take receives it. On/off latch: create with MVar.empty[Unit]; put signals done, take waits for the signal. Binary semaphore: create with MVar.make(()); put releases, take acquires. Shared variable: create with MVar.make(v); change it with update or modify, in one step. Every use rests on one rule: put waits while the MVar is full, take waits while it is empty. As a semaphore, take then put must be paired: use ZIO.acquireReleaseWith, as BinarySemaphore does. For a buffer of more than one value, use Queue; for a shared value that never waits, use Ref."
  sources={{
    light: '/img/mvar-uses-light.svg',
    dark: '/img/mvar-uses-dark.svg',
  }}
/>

One `MVar`, four uses: as a channel, an on/off latch, a binary semaphore, or a shared variable.

### Simple On/Off Latch

We can use an `MVar` to implement a simple on/off latch:

```scala mdoc:compile-only
import zio._
import zio.concurrent.MVar

object MainApp extends ZIOAppDefault {

  def job1(latch: MVar[Unit]) =
    for {
      _ <- ZIO.debug("Job 1: I started my work")
      _ <- ZIO.sleep(5.second)
      _ <- ZIO.debug("Job 1: I finished my work")
      _ <- latch.put(())
    } yield ()

  def job2(latch: MVar[Unit]) = for {
    _ <- ZIO.debug("Job 2: I'm waiting for job 1 to finish its work")
    _ <- latch.take
    _ <- ZIO.debug("Job 2: I'm starting my work")
    _ <- ZIO.sleep(4.second)
    _ <- ZIO.debug("Job 2: I finished my work")
  } yield ()

  def run =
    MVar.empty[Unit].flatMap { latch =>
      job1(latch) <&> job2(latch)
    }
}
```

In the above example, we created an empty `MVar`, and then we created two `ZIO` workflows that will be executed concurrently. The first one (`job1`) does its work and then puts the unit value into the `MVar`. The second one (`job2`) starts by waiting in `take` until the first one has done that, so it makes sure that the first one has finished its work before it continues its own work.

### Binary Semaphore

Assume we have a function `inc` that takes a `Ref[Int]` and increments its value by one as below:

```scala mdoc:compile-only
import zio._
import zio.concurrent.MVar

object MainApp extends ZIOAppDefault {

  def inc(ref: Ref[Int]) =
    for {
      v <- ref.get
      result = v + 1
      _ <- ref.set(result)
    } yield ()
    
  def run =
    for {
      ref <- Ref.make(0)
      _ <- ZIO.foreachParDiscard(1 to 100)(_ => inc(ref))
      _ <- ref.get.debug("result")
    } yield ()

}
```

When we perform the `inc` function, 100 times, we expect the final value of the `ref` to be 100. But if we run the program multiple times, we will get different results. This is because the `inc` function is not atomic, and the `ref` may be updated by another thread between the time we read it and the time we write it.

So we need a way to ensure that between the time we read the ref and the time we write to it, no other threads will be able to make changes to it.

We know that `Ref` has the `update` operation that is atomic. So if we rewrite the `inc` as below, our program will work as expected:

```scala mdoc:invisible
import zio._
```

```scala mdoc:compile-only
def inc(ref: Ref[Int]) =
  ref.update(_ + 1)
```

```scala mdoc:invisible:reset

```

Although the solution to this problem is `Ref#update`, we want to use `MVar` to implement the same functionality for pedagogical purposes. So let's see how we can do that using `MVar`:

```scala mdoc:compile-only
import zio._
import zio.concurrent.MVar

object MainApp extends ZIOAppDefault {

  def inc(ref: Ref[Int]) =
    for {
      v <- ref.get
      result = v + 1
      _ <- ref.set(result)
    } yield ()
    
  def run =
    for {
      semaphore <- MVar.make[Unit](())
      ref <- Ref.make(0)
      _ <- ZIO.foreachParDiscard(1 to 100) { _ =>
          for {
            _ <- semaphore.take     // acquire
            _ <- inc(ref)
            _ <- semaphore.put(())  // release
          } yield ()
      }
      _ <- ref.get.debug("result")
    } yield ()

}
```

So we used the `take` as `acquire` and the `put` as the `release` operation of the binary semaphore.

Note that, in the above solution, if any interruption occurs while we have acquired the semaphore (between `acquire` and `release` operations), the semaphore will not be released. So to prevent such a situation, we need to make sure that we always release the semaphore whether the critical section runs successfully or not. Let's model the whole solution in a new data type called `BinarySemaphore`:

```scala mdoc:silent
import zio._
import zio.concurrent.MVar

class BinarySemaphore private (mvar: MVar[Unit]) {
  def acquire: ZIO[Any, Nothing, Unit] = mvar.take

  def release: ZIO[Any, Nothing, Unit] = mvar.put(())

  def guard[R, E, A](
      region: ZIO[R, E, A]
  ): ZIO[R, E, A] =
    ZIO.acquireReleaseWith(acquire)(_ => release)(_ => region)
}

object BinarySemaphore {
  def make(): ZIO[Any, Nothing, BinarySemaphore] =
    MVar.make(()).map(new BinarySemaphore(_))
}
```

Now we can apply the `guard` function to the `inc` function of the previous example:

```scala mdoc:compile-only
import zio._
import zio.concurrent.MVar

object MainApp extends ZIOAppDefault {

  def inc(ref: Ref[Int]) =
    for {
      v <- ref.get
      result = v + 1
      _ <- ref.set(result)
    } yield ()

  def run =
    for {
      semaphore <- BinarySemaphore.make()
      ref <- Ref.make(0)
      _ <- ZIO.foreachParDiscard(1 to 100) { _ =>
        semaphore.guard(inc(ref))
      }
      _ <- ref.get.debug("result")
    } yield ()

}
```

```scala mdoc:invisible:reset

```

### Synchronized Mutable Variable

We can have synchronized mutable variables using the `MVar` data type:

```scala mdoc:compile-only
import zio._
import zio.concurrent.MVar

object MainApp extends ZIOAppDefault {
  def inc(state: MVar[Int]) =
    state.update(_ + 1)

  def run =
    MVar
      .make(0)
      .flatMap(s => ZIO.foreachParDiscard(1 to 100)(_ => inc(s)) *> s.take)
      .debug("result")
}
```

In this case, we executed the same `inc` workflow 100 times concurrently. All the concurrent fibers access the same shared mutable variable called `state` in a synchronized way. In this case, we used the `update`, a safe operation that will atomically update the value of `MVar`.

A question that may be raised is that can we compose `take` and `put` to implement the same functionality for the `inc` workflow as below?

```scala mdoc:invisible
import zio._
import zio.concurrent.MVar
```

```scala mdoc:compile-only
def inc(state: MVar[Int]) =
  state.take.flatMap(s => state.put(s + 1))
```

```scala mdoc:invisible:reset

```

Can we say this is the same as the previous `inc` function? Not quite. While a fiber is between its `take` and its `put`, the `MVar` is empty, so the `take` calls of the other fibers wait, and no update is lost. But `take` and `put` are two separate steps:
- If the fiber is interrupted after its `take` and before its `put`, nothing fills the `MVar` again, and every later `take` waits forever.
- If another fiber calls `put` (or `tryPut`) without taking first, it can fill the `MVar` in between, and then this fiber's `put` waits.

The `update` operation changes the value in a single step, with no empty gap, so it has neither problem. This is why we used it instead.

<ThemedImage
  alt="An MVar created with MVar.make(0), and two fibers that each run take, then put(v + 1), time going from left to right. Fiber A calls take and gets 0: the MVar is empty. Fiber B calls take and waits. A computes v + 1 but is interrupted before its put. The MVar stays empty, A never puts, and B waits forever. Between take and put the MVar is empty, so other takes wait: no update is lost. But if A is interrupted before its put, nothing fills the MVar again, and B waits forever. update and modify change the value in one step, with no empty gap in between."
  sources={{
    light: '/img/mvar-take-put-light.svg',
    dark: '/img/mvar-take-put-dark.svg',
  }}
/>

Fiber A is interrupted between its `take` and its `put`, so the `MVar` stays empty and fiber B's `take` waits forever.

### Producer/Consumer Channel

We can use an `MVar` to implement a [producer/consumer](../concurrency/primitives/queue.md) channel:

```scala mdoc:compile-only
import zio._
import zio.concurrent.MVar

object MainApp extends ZIOAppDefault {
  def producer(state: MVar[Int]) =
    Random.nextIntBounded(100)
      .flatMap(state.put)
      .forever
 
  def consumer(state: MVar[Int]) =
    state.take
      .flatMap(i => ZIO.debug(s"$i consumed!"))
      .delay(1.second)
      .forever

  def run =
    MVar.empty[Int].flatMap { s =>
      producer(s) <&> consumer(s)
    }
}
```

In such a case we want to model a producer/consumer channel to make sure the producer doesn't produce any value unless the consumer is ready to consume it. So in this example, `MVar` acts as one element size channel that handles backpressure. 

If we add more consumers, the speed of consuming elements will be increased. Note that, by having multiple consumers, the data will not be duplicated through the consumers. If we have three consumers, each piece of data will be consumed only by one of the consumers:

```scala mdoc:compile-only
import zio._
import zio.concurrent.MVar

object MainApp extends ZIOAppDefault {
  def producer(state: MVar[Int]) =
    ZIO.foreachDiscard(1 to Int.MaxValue)(state.put)

  def consumer(state: MVar[Int])(name: String) =
    state.take
      .flatMap(i => ZIO.debug(s"Consumer $name: $i consumed!"))
      .delay(1.second)
      .forever

  def run =
    MVar.empty[Int].flatMap { s =>
      producer(s) <&>
        consumer(s)("A") <&> consumer(s)("B") <&> consumer(s)("C")
    }
}
```

## See Also

- [Ref](../concurrency/primitives/ref.md) — A related mutable reference primitive for managing shared state atomically; discussed extensively as an alternative solution in the page.
