---
id: promise
title: Promise
description: "A purely functional synchronization primitive that enables fiber coordination through a single value set exactly once."
keywords:
  - "Synchronization Primitive"
  - "Fiber Coordination"
  - "Promise Completion"
  - "IO Concurrency"
  - "Concurrent Primitives"
  - "Fiber Suspension"
---

import ThemedImage from '@theme/ThemedImage';

A `Promise[E, A]` is a variable of `IO[E, A]` type that can be set exactly once.

Promise is a **purely functional synchronization primitive** which represents a single value that may not yet be available. When we create a Promise, it always starts empty, then it can be completed exactly once at some point, and then it will never become empty or modified again.

Promise is a synchronization primitive. So, it is useful whenever we want to wait for something to happen. Whenever we need to synchronize a fiber with another fiber, we can use Promise. It allows us to have fibers waiting for other fibers to do things. Any time we want to hand over work from one fiber to another fiber or anytime we want to suspend a fiber until some other fiber does a certain amount of work, we may want to use a Promise. Also, we can use `Promise` with `Ref` to build other concurrent primitives, like `Semaphore`.

By calling `await` on the Promise, the current fiber blocks until that event happens. As we know, blocking fibers in ZIO don't actually block kernel threads. They are just blocking semantically, so when a fiber is blocked the underlying thread is free to run all other fibers.

Promise is the equivalent of Scala's Promise. It's almost the same, except it has two type parameters, instead of one. Also instead of calling `future`, we need to call `await` on ZIO Promise to wait for the Promise to be completed.

Promises can be failed with a value of type `E` or succeeded with a value of type `A`. So there are two ways we can complete a Promise, with failure or success, and whoever is waiting on the Promise will get back that failure or success. 


## Operations

### Creation

Promises can be created using `Promise.make[E, A]`, which returns `UIO[Promise[E, A]]`. This is a description of creating a promise, but not the actual promise. Create promises inside an effect, because creating one allocates mutable memory, which is an effect and must be safely captured in `ZIO`. `Promise.unsafe.make` exists for code that runs outside of ZIO; it needs an implicit `Unsafe` and the `FiberId` to record as the fiber that waiters are blocked on. `Promise.makeAs(fiberId)` sets that fiber inside an effect.

### Completing

You can complete a `Promise[E, A]` in different ways:
* successfully with a value of type `A` using `succeed`
* with `Exit[E, A]` using `done` - each `await` will get this exit propagated
* with result of effect `IO[E, A]` using `complete` - the effect will be executed once, in the calling fiber, and the result will be propagated to all waiting fibers. `complete` runs the effect even when the promise is already completed, and if the calling fiber is interrupted while the effect runs, the promise is completed with that interruption
* with effect `IO[E, A]` using `completeWith` - first fiber that calls `completeWith` wins and sets the effect that **will be executed by each `await`ing fiber**, so be careful when using `p.completeWith(someEffect)` and rather use `p.complete(someEffect)` unless executing `someEffect` by each `await`ing fiber is intended
* simply fail with `E` using `fail`
* simply defect with `Throwable` using `die`
* fail or defect with `Cause[E]` using `failCause`, which attaches the stack trace of each waiting fiber, or `refailCause`, which attaches no new stack trace
* interrupt with `interrupt`, which completes the promise with an interruption cause that holds the id of the calling fiber, or `interruptAs(fiberId)` for another fiber id. Waiting fibers that do not handle the cause end as interrupted

The following example shows most of them:
```scala mdoc:silent
import zio._

val completions: IO[String, Int] = for {
    p     <- Promise.make[String, Int]
    _     <- p.succeed(1).fork
    _     <- p.complete(ZIO.succeed(2)).fork
    _     <- p.completeWith(ZIO.succeed(3)).fork
    _     <- p.done(Exit.succeed(4)).fork
    _     <- p.fail("5")
    _     <- p.failCause(Cause.die(new Error("6")))
    _     <- p.die(new Error("7"))
    _     <- p.interrupt.fork
    value <- p.await
  } yield value
```

The act of completing a Promise results in an `UIO[Boolean]`, where the `Boolean` represents whether the Promise value has been set (`true`) or whether it was already set (`false`). This is demonstrated below:

```scala mdoc:silent
val ioPromise1: UIO[Promise[Exception, String]] = Promise.make[Exception, String]
val ioBooleanSucceeded: UIO[Boolean] = ioPromise1.flatMap(promise => promise.succeed("I'm done"))
```

Another example with `fail(...)`:

```scala mdoc:silent
val ioPromise2: UIO[Promise[Exception, Nothing]] = Promise.make[Exception, Nothing]
val ioBooleanFailed: UIO[Boolean] = ioPromise2.flatMap(promise => promise.fail(new Exception("boom")))
```

To re-iterate, the `Boolean` tells us whether or not the operation took place successfully (`true`) i.e. the Promise
was set with the value or the error.

### Awaiting
We can get a value from a Promise using `await`. The calling fiber will suspend until Promise is completed with a value or an error. `await` then ends as the promise was completed: it succeeds, fails, dies or is interrupted. Interrupting a fiber that waits in `await` does not complete the promise. To wait for a promise of a `String`:

```scala mdoc:silent
val ioPromise3: UIO[Promise[Exception, String]] = Promise.make[Exception, String]
val ioGet: IO[Exception, String] = ioPromise3.flatMap(promise => promise.await)
```

<ThemedImage
  alt="A Promise made with Promise.make[Nothing, Int], time going from left to right. Fibers B and C call await and wait while the promise is not completed. Fiber A calls succeed(1): the promise is completed with 1, and B and C both wake and get 1. A second succeed or fail returns false, and the promise keeps its first value. Interrupting a fiber that waits in await does not complete the promise. poll never waits: it gives None until the promise is completed."
  sources={{
    light: '/img/promise-await-light.svg',
    dark: '/img/promise-await-dark.svg',
  }}
/>

Fibers B and C wait in `await` until fiber A completes the promise; then both wake at once with its value.

### Polling
If we don't want to suspend the fiber, but we only want to query the state of whether or not the Promise has been completed, we can use `poll`:

```scala mdoc:silent
val ioPromise4: UIO[Promise[Exception, String]] = Promise.make[Exception, String]
val ioIsItDone: UIO[Option[IO[Exception, String]]] = ioPromise4.flatMap(p => p.poll)
val ioIsItDone2: IO[Option[Nothing], IO[Exception, String]] = ioPromise4.flatMap(p => p.poll.some)
```

`poll` does not wait. It succeeds with `None` when the Promise is not completed yet, and with `Some(io)` otherwise, where `io` is an `IO[E, A]` that fails with `E` if the Promise completed with an error and succeeds with `A` if it completed with a value. With `ZIO#some`, as in `ioIsItDone2`, the effect fails with `None` instead when the Promise is not completed.

`isDone` returns `UIO[Boolean]` that evaluates to `true` if Promise is already completed.

## Example Usage
Here is a scenario where we use a `Promise` to hand over a value between two `Fiber`s:

```scala mdoc:silent
import java.io.IOException

val program: ZIO[Any, IOException, Unit] = 
  for {
    promise         <-  Promise.make[Nothing, String]
    sendHelloWorld  =   (ZIO.succeed("hello world") <* ZIO.sleep(1.second)).flatMap(promise.succeed)
    getAndPrint     =   promise.await.flatMap(Console.printLine(_))
    fiberA          <-  sendHelloWorld.fork
    fiberB          <-  getAndPrint.fork
    _               <-  (fiberA zip fiberB).join
  } yield ()
```

In the example above, we create a Promise and a Fiber (`fiberA`) that completes the Promise after 1 second, and a second Fiber (`fiberB`) that will call `await` on that Promise to obtain a `String` and then print it to screen. The example prints `hello world` to the screen after 1 second. Remember, this is just a description of the program and not the execution
itself.

## See Also

- [Fiber](../../fiber/index.md) — Lightweight concurrency primitives for non-blocking, structured execution of ZIO effects with automatic supervision and interruption.
- [Semaphore](./semaphore.md) — A synchronization primitive that safely manages permit-based fiber coordination with automatic release guarantees.
- [Migrate from Cats Effect to ZIO](../../../guides/migrate/from-cats-effect.md) — shows how `Deferred[IO, A]` maps to `Promise[E, A]` and how the typed error channel (`promise.fail(e)`) eliminates the `Ref[Option[Either[E, A]]]` workaround.
