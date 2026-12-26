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

To start a fiber, we fork an effect with `ZIO#fork`, much as Java code calls `Thread#start` or submits a task to a thread pool. Joining a fiber with `Fiber#join` waits until the fiber is done and gives us its result.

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

To find out whether a fiber succeeded or failed, we call `Fiber#await`. It waits for the fiber to end and returns how it ended as an `Exit`, a success or a failure:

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

`Fiber#await` is similar to `Fiber#join`, but the two react differently to errors and interruption. `Fiber#await` always succeeds with the `Exit`, even when the fiber fails or is interrupted. Joining a fiber that fails with `Fiber#join` fails with the same error, and joining a fiber that is interrupted is interrupted too.

The two also differ in fiber-local state. When the child succeeds, `Fiber#join` merges the child's `FiberRef` values into the joining fiber; `Fiber#await` never merges them. [FiberRef Propagation](fiber-local-state/fiberref.md#propagation) explains how the values are copied on fork and merged on join.

## Interrupting a Fiber

To stop a fiber whose result we no longer need, we call `Fiber#interrupt`. It does not return until the fiber has ended and all its finalizers have run, which is what keeps programs from leaking resources. [Interrupting Fibers](interruption/triggering-interruption.md) covers the other interruption operators.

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

## Composing Fibers

A fiber is a value, so fibers that we already hold can be combined into a new fiber without forking anything. The combined fiber is a synthetic fiber (see [Runtime and Synthetic Fibers](observing.md#runtime-and-synthetic-fibers)), and joining, awaiting or interrupting it acts on the fibers it was made from. The `Fiber` operators that combine fibers are:

- `Fiber#map` transforms the result of a fiber.
- `Fiber#zip` and `Fiber#zipWith` combine the results of two fibers, and fail if either fiber fails.
- `Fiber#orElse` takes the result of the first fiber if it succeeds, and otherwise the exit value of the second one, success or failure.
- `Fiber#orElseEither` works like `Fiber#orElse`, with the result of the first fiber in a `Left` and that of the second in a `Right`.
- `Fiber#mapFiber` waits for a fiber and passes its result to a function that returns the next fiber.

For example, the following effect forks two effects, zips their fibers, and joins the zipped fiber:

```scala mdoc:compile-only
import zio._

val both: UIO[(String, Int)] =
  for {
    name  <- ZIO.succeed("Ada").fork
    age   <- ZIO.succeed(36).fork
    tuple <- name.zip(age).join
  } yield tuple
```

Unlike the parallel operators below, a combined fiber always waits for both of its fibers. When the first fiber of a `Fiber#zip` fails at once and the second one takes a second, joining the zipped fiber fails after a second, not at once. When the first fiber of a `Fiber#orElse` succeeds at once, joining still waits for the second fiber, although its result is not used. Interrupting the combined fiber interrupts both fibers. To stop the other fiber as soon as the result is known, use `ZIO#zipPar` or `ZIO#race` on the effects instead of forking them.

## Parallel Operators and Racing

Most code does not fork and join fibers by hand. Operators such as `ZIO#zipPar`, `ZIO.foreachPar`, `ZIO#race` and `ZIO#timeout` fork the fibers they need, join them, and interrupt the ones whose results are no longer needed. [Basic Concurrency](../../overview/basic-concurrency.md#parallelism) introduces them, and [Timeouts and Races](interruption/index.md#timeouts-and-races) explains which of them wait for the interrupted fibers to finish.

## Error Model

The `ZIO` error model is simple, consistent, permits both typed errors and termination, and does not violate any laws in the `Functor` hierarchy.

A `ZIO[R, E, A]` value may only raise errors of type `E`. We can recover from them, for example with `ZIO#either`: the resulting effect cannot fail, because the failure becomes the `Left` case of its `Either` result:

```scala mdoc:silent
val error: Task[String] = ZIO.fail(new RuntimeException("Some Error"))
val errorEither: ZIO[Any, Nothing, Either[Throwable, String]] = error.either
```

Separately from errors of type `E`, a fiber may be terminated for the following reasons:

- **The fiber interrupted itself, or another fiber interrupted it.** On the JVM, the main fiber of a `ZIOApp` is interrupted when the process receives a shutdown signal such as SIGINT; see [Graceful Shutdown Timeout](../core/zioapp.md#graceful-shutdown-timeout).
- **The fiber did not handle an error of type `E`.** This happens when a typed failure, such as one from `ZIO.fail` or `ZIO.attempt`, is never handled. A `UIO[A]` cannot fail this way.
- **The fiber has a defect, an error it cannot recover from.** `ZIO.die` and `ZIO#orDie` create defects on purpose. Otherwise a defect usually comes from one of two mistakes:
  1. A function that throws is passed to an operator such as `ZIO#map` or `ZIO#flatMap`, for example `io.map(_ => throw e)`. Functions passed to ZIO operators must not throw.
  2. Code that throws is wrapped in `ZIO.succeed`, which assumes that it cannot fail. Code that may throw belongs in `ZIO.attempt`, which turns exceptions into typed failures.

When a fiber ends, its `Exit` value holds the full `Cause` of any failure: `Fiber#await` returns that `Exit`, and `Fiber#join` fails with the same `Cause`. When the failure is anything other than an interruption, the runtime also logs it, at the debug level by default; `Runtime.setUnhandledErrorLogLevel` changes the level. A [`Supervisor`](supervisor.md) added with `ZIO#supervised` or `Runtime.addSupervisor` receives the same `Exit` through `Supervisor#onEnd`, so it can observe how the fiber ended, for example to record the failure, but it cannot restart the fiber.

A fiber cannot stop an interruption that comes from outside, from another fiber. All finalizers are run during termination, even when some finalizers throw non-recoverable errors, and a defect thrown by a finalizer is added to the fiber's `Cause`.

No error is ever "lost", which makes the `ZIO` error model more diagnostic-friendly than the `try`/`catch`/`finally` construct that is baked into both Scala and Java, which can easily lose errors.
