---
id: joining
title: "Joining, Awaiting and Results"
description: "How to wait for a ZIO fiber with join and await, interrupt it, work with many fibers at once, and what a fiber's result holds when it fails."
keywords:
  - "join"
  - "await"
  - "Exit"
  - "Fiber.joinAll"
  - "Fiber.awaitAll"
  - "Error Model"
---

After forking a fiber, we can wait for its result, find out how it ended, or stop it. This page covers `Fiber#join`, `Fiber#await` and `Fiber#interrupt`, the operators that work on many fibers at once, and what a fiber's result holds when it fails.

## Joining a Fiber
Whenever we need to start a fiber, we have to `fork` an effect to get a new fiber. This is similar to the `start` method on Java thread or submitting a new thread to the thread pool in Java, it is the same idea. Also, joining is a way of waiting for that fiber to compute its value. We are going to wait until it's done and receive its result.

In the following example, we create a separate fiber to output a delayed print message and then wait for that fiber to succeed with a value:

```scala mdoc:silent
import zio._
import zio.Console._
for {
  fiber <- (ZIO.sleep(3.seconds) *>
    printLine("Hello, after 3 second") *>
    ZIO.succeed(10)).fork
  _ <- printLine(s"Hello, World!")
  res <- fiber.join
  _ <- printLine(s"Our fiber succeeded with $res")
} yield ()
```

## Awaiting a Fiber
To inspect whether our fiber succeeded or failed, we can call `await` on that fiber. This call will wait for that fiber to terminate, and it will give us back the fiber's value as an `Exit`. That exit value could be failure or success:

```scala mdoc:silent
import zio.Console._

for {
  b <- Random.nextBoolean
  fiber <- (if (b) ZIO.succeed(10) else ZIO.fail("The boolean was not true")).fork
  exitValue <- fiber.await
  _ <- exitValue match {
    case Exit.Success(value) => printLine(s"Fiber succeeded with $value")
    case Exit.Failure(cause) => printLine(s"Fiber failed")
  }
} yield ()
```

`await` is similar to `join`, but they react differently to errors and interruption: `await` always succeeds with `Exit` information, even if the fiber fails or is interrupted. In contrast to that, `join` on a fiber that fails will itself fail with the same error as the fiber, and `join` on a fiber that is interrupted will itself become interrupted.

## Interrupting a Fiber
Whenever we want to get rid of our fiber, we can simply call `interrupt` on that. The interrupt operation does not resume until the fiber has completed or has been interrupted and all its finalizers have been run. These precise semantics allow construction of programs that do not leak resources.

## Working With Many Fibers

When we fork a group of fibers ourselves, the companion object of `Fiber` handles them as one. `Fiber.joinAll` joins them all and fails if any of them fails, `Fiber.awaitAll` waits for all of them without failing, `Fiber.interruptAll` interrupts them all, and `Fiber.collectAll` turns them into one fiber whose result is the collection of their results. `ZIO.forkAll` forks a collection of effects and returns that combined fiber directly:

```scala mdoc:compile-only
import zio._

def download(url: String): Task[String] = ZIO.succeed(s"content of $url")

val urls = List("a.example.com", "b.example.com", "c.example.com")

val all: Task[List[String]] =
  for {
    fiber    <- ZIO.forkAll(urls.map(download))
    contents <- fiber.join
  } yield contents

val fireAndWait: UIO[Unit] =
  ZIO.foreach(urls)(url => download(url).fork).flatMap(Fiber.awaitAll(_))
```

To stop a collection of fibers that we hold ourselves, `Fiber.interruptAll` sends the interrupt to every fiber first and then waits for each of them, so their finalizers run at the same time rather than one after another. `Fiber.interruptAllAs` does the same on behalf of a given `FiberId`.

A fiber can also be continued by another one. `Fiber#mapFiber` takes a function from the result of the fiber to a new fiber, and returns that new fiber once the first one has finished.

## Parallelism
To execute actions in parallel, the `zipPar` method can be used:

```scala mdoc:invisible
case class Matrix()
def computeInverse(m: Matrix): UIO[Matrix] = ZIO.succeed(m)
def applyMatrices(m1: Matrix, m2: Matrix, m3: Matrix): UIO[Matrix] = ZIO.succeed(m1)
```

```scala mdoc:silent
def bigCompute(m1: Matrix, m2: Matrix, v: Matrix): UIO[Matrix] =
  for {
    t <- computeInverse(m1).zipPar(computeInverse(m2))
    (i1, i2) = t
    r <- applyMatrices(i1, i2, v)
  } yield r
```

The `zipPar` combinator has resource-safe semantics. If one computation fails, the other computation will be interrupted, to prevent wasting resources.

## Racing

Two actions can be *raced*, which means they will be executed in parallel, and the value of the first action that completes successfully will be returned.

```scala
fib(100) race fib(200)
```

The `race` combinator is resource-safe, which means that if one of the two actions returns a value, the other one will be interrupted, to prevent wasting resources.

The `race` combinator is a specialization of a much-more powerful combinator called `raceWith`, which allows executing user-defined logic when the first of two actions completes.

On the JVM, fibers will use threads, but will not consume *unlimited* threads. Instead, fibers yield cooperatively during periods of high-contention.

```scala mdoc:silent
def fib(n: Int): UIO[Int] =
  if (n <= 1) {
    ZIO.succeed(1)
  } else {
    for {
      fiber1 <- fib(n - 2).fork
      fiber2 <- fib(n - 1).fork
      v2     <- fiber2.join
      v1     <- fiber1.join
    } yield v1 + v2
  }
```

## Error Model
The `ZIO` error model is simple, consistent, permits both typed errors and termination, and does not violate any laws in the `Functor` hierarchy.

A `ZIO[R, E, A]` value may only raise errors of type `E`. These errors are recoverable by using the `either` method.  The resulting effect cannot fail, because the failure case has been exposed as part of the `Either` success case.  

```scala mdoc:silent
val error: Task[String] = ZIO.fail(new RuntimeException("Some Error"))
val errorEither: ZIO[Any, Nothing, Either[Throwable, String]] = error.either
```

Separately from errors of type `E`, a fiber may be terminated for the following reasons:

* **The fiber self-terminated or was interrupted by another fiber**. On the JVM, the main fiber of a `ZIOApp` is interrupted when the process receives a shutdown signal such as SIGINT; see [Graceful Shutdown Timeout](../core/zioapp.md#graceful-shutdown-timeout).

* **The fiber failed to handle some error of type `E`**. This can happen only when an `ZIO.fail` is not handled. For values of type `UIO[A]`, this type of failure is impossible.

* **The fiber has a defect that leads to a non-recoverable error**. There are only two ways this can happen:

     1. A partial function is passed to a higher-order function such as `map` or `flatMap`. For example, `io.map(_ => throw e)`, or `io.flatMap(a => throw e)`. The solution to this problem is to not to pass impure functions to purely functional libraries like ZIO, because doing so leads to violations of laws and destruction of equational reasoning.
     2. Error-throwing code was embedded into some value via `ZIO.succeed`, etc. For importing partial effects into `ZIO`, the proper solution is to use a method such as `ZIO.attempt`, which safely translates exceptions into values.

When a fiber ends, its `Exit` value holds the full `Cause` of any failure: `Fiber#await` returns that `Exit`, and `Fiber#join` fails with the same `Cause`. When the failure is anything other than an interruption, the runtime also logs it, at the debug level by default; `Runtime.setUnhandledErrorLogLevel` changes the level. A [`Supervisor`](supervisor.md) added with `ZIO#supervised` or `Runtime.addSupervisor` receives the same `Exit` through `Supervisor#onEnd`, so it can observe how the fiber ended, for example to record the failure, but it cannot restart the fiber.

A fiber cannot stop an interruption that comes from outside, from another fiber. All finalizers are run during termination, even when some finalizers throw non-recoverable errors, and a defect thrown by a finalizer is added to the fiber's `Cause`.

There are no circumstances in which any errors will be "lost", which makes the `ZIO` error model more diagnostic-friendly than the `try`/`catch`/`finally` construct that is baked into both Scala and Java, which can easily lose errors.
