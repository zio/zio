---
id: concepts
title: "Concepts"
sidebar_label: "Concepts"
description: "The core ideas behind ZIO in plain words: effects as descriptions, fibers, asynchronous vs concurrent vs parallel, structured concurrency and interruption."
keywords:
  - "ZIO Concepts"
  - "Effect"
  - "Fiber"
  - "Asynchronous"
  - "Concurrent"
  - "Parallel"
  - "Structured Concurrency"
  - "Interruption"
---

ZIO programs use a handful of words again and again: effect, fiber, asynchronous, concurrent, parallel, interruption. This page defines each one in plain words, shows the smallest example that makes the idea concrete, and links to the page that covers it in full. The words are easy to mix up, and the rest of the documentation assumes the meanings given here.

## Effects Are Descriptions

An effect is a description of a computation. Building a `ZIO` value does nothing; the computation happens only when the runtime runs the value, and it happens again every time the runtime runs it. [Summary](summary.md) introduces the `ZIO` type, and [Running Effects](running-effects.md) shows how to run one.

Scala's `Future` works the other way: it starts running when we create it, and its result is stored, so the work happens once. To see the difference, we create one value of each type:

```scala mdoc:compile-only
import zio._
import scala.concurrent.Future
import scala.concurrent.ExecutionContext.Implicits.global

// Prints right away, once, even if nobody uses `eager`.
val eager: Future[Unit] = Future(println("Future: runs when it is created"))

// Prints nothing yet. Each time the runtime runs `lazyEffect`, it prints again.
val lazyEffect: UIO[Unit] = ZIO.debug("ZIO: runs each time it is run")

object Main extends ZIOAppDefault {
  def run = lazyEffect *> lazyEffect
}
```

The program prints the `ZIO` message twice, because `Main` runs the same description twice. Since a description is just a value, we can pass it around, combine it with other descriptions, retry it, or run it in parallel before anything happens. The following table summarizes the differences:

| Question                     | `Future`                                      | `ZIO`                                 |
| ---------------------------- | --------------------------------------------- | ------------------------------------- |
| When does the work start?    | As soon as the value exists                   | When the runtime runs the value       |
| How often does the work run? | Once; the result is cached                    | Once per run                          |
| Can we cancel it?            | The standard `Future` has no cancel operation | Yes, by [interruption](#interruption) |

[From Future](../guides/migrate/from-future.md), [From Akka](../guides/migrate/from-akka.md), [From Cats Effect](../guides/migrate/from-cats-effect.md) and [From Monix](../guides/migrate/from-monix.md) compare ZIO with the other libraries in more detail.

## Fibers

Every effect runs on a fiber. A fiber is a lightweight, runtime-managed unit of execution, similar to a thread but much cheaper to create, so an application can run hundreds of thousands of fibers at once. Even a program without any concurrency has one fiber: the main fiber that runs the program.

A fiber is not a thread. The runtime schedules fibers onto a small pool of threads, and a fiber can continue on a different thread after it suspends. [Basic Concurrency](basic-concurrency.md) introduces fibers, and [Fibers and Threads](../reference/fiber/fibers-and-threads.md) explains how the runtime schedules them.

## Asynchronous, Concurrent, and Parallel

These three words describe different things, and a program can have any combination of them. Asynchronous describes how a single effect waits for its result. Concurrent describes how several effects relate in control flow. Parallel describes whether they actually run at the same moment.

### Asynchronous

A synchronous effect produces its result by returning from a call: the thread that runs it stays busy until the call returns. An asynchronous effect starts some work and hands the runtime a callback, which the work calls when it finishes. While the effect waits, its fiber is suspended and the thread is free to run other fibers. To wrap a callback-based API, we use `ZIO.async`:

```scala mdoc:compile-only
import zio._
import java.util.concurrent.{Executors, TimeUnit}

val scheduler = Executors.newScheduledThreadPool(1)

val wakeUpLater: UIO[Unit] =
  ZIO.async[Any, Nothing, Unit] { callback =>
    scheduler.schedule(
      new Runnable { def run(): Unit = callback(ZIO.unit) },
      1,
      TimeUnit.SECONDS
    )
  }
```

`ZIO.sleep` is asynchronous in this sense. A thousand fibers that each call `ZIO.sleep(1.second)` finish after about a second even when the runtime has a single thread, because a sleeping fiber does not hold a thread. Calling `Thread.sleep` inside `ZIO.attempt` does hold the thread for the whole time, which is why blocking code needs `ZIO.attemptBlocking`. [Diagnose a Slow or Stalled ZIO Application](../guides/how-to/diagnose-a-slow-application.md) explains what happens when it does not get it.

Asynchrony says nothing about concurrency or parallelism. It describes one effect, and it is mostly an implementation detail: the code that runs an effect looks the same whether the effect is synchronous or asynchronous.

### Concurrent

Two effects are concurrent when they are independent in control flow: neither one has to wait for the other to finish before it can start. We state this by running them on separate fibers, for example with `ZIO#zipPar`, `ZIO#fork` or `ZIO.foreachPar`. Concurrency is a statement about the program's structure, not about timing. The runtime may interleave the two effects on a single thread.

In the following program, two workers record the name of their thread and then yield to the other fiber three times:

```scala mdoc:compile-only
import zio._

val program: UIO[Chunk[String]] =
  for {
    log   <- Ref.make(Chunk.empty[String])
    worker = (name: String) =>
               ZIO.foreachDiscard(1 to 3) { i =>
                 log.update(_ :+ s"$name$i on ${Thread.currentThread.getName}") *> ZIO.yieldNow
               }
    _     <- worker("A").zipPar(worker("B"))
    steps <- log.get
  } yield steps
```

When the runtime has a single thread, the steps come out as `A1`, `B1`, `A2`, `B2`, `A3`, `B3`, all on the same thread. The two workers are concurrent, since each one makes progress while the other is unfinished, but they are not parallel. [Basic Concurrency](basic-concurrency.md) lists the operators that create concurrent effects.

### Parallel

Two effects run in parallel when they run at the same moment on different processor cores. Parallelism is a property of the execution, and the runtime decides it, not the program. The program only says that the effects are concurrent; the default executor runs them in parallel when it has more than one worker thread and the machine has cores to spare. With eight effects that each sleep for one second, `ZIO.foreach` finishes after about eight seconds and `ZIO.foreachPar` after about one.

The `Par` suffix in operator names such as `ZIO.foreachPar` and `ZIO#zipPar` marks operators that run their effects concurrently, which allows parallel execution. [Basic Concurrency](basic-concurrency.md#parallelism) lists them, and [The Number of Workers](../guides/how-to/diagnose-a-slow-application.md#the-number-of-workers) explains how many fibers can run at once.

## Structured Concurrency

When a fiber forks another fiber, the new fiber becomes its child, and the lifetime of a child is tied to the lifetime of its parent: when the parent ends, the runtime interrupts the children that are still running. No fiber outlives the code that started it, so a forgotten background task cannot leak. In the following program, the parent forks a child that never ends, waits a little, and finishes:

```scala mdoc:compile-only
import zio._

val program: UIO[Chunk[String]] =
  for {
    events <- Ref.make(Chunk.empty[String])
    child   = ZIO.never.onInterrupt(events.update(_ :+ "child interrupted"))
    parent  = child.fork *> ZIO.sleep(100.millis) *> events.update(_ :+ "parent done")
    _      <- parent.fork.flatMap(_.join)
    _      <- ZIO.sleep(100.millis)
    log    <- events.get
  } yield log
```

The log reads `parent done` and then `child interrupted`: the child ends because its parent ended, and nobody had to stop it by hand. Operators such as `ZIO.foreachPar` and `ZIO#zipPar` follow the same rule: they return only after every fiber they started has ended, and if one of them fails, they interrupt the others. When a child needs a different lifetime, `ZIO#forkDaemon`, `ZIO#forkScoped` and `ZIO#forkIn` give it one. [Forking and Fiber Lifetimes](../reference/fiber/forking.md#lifetime-of-child-fibers) covers all of them.

## Interruption

Interruption is how one fiber asks another to stop. It is cooperative: the target fiber stops at its next interruptible point, runs its finalizers, and only then ends. `Fiber#interrupt` waits for all of this before it returns, so after the call the target is gone and its cleanup is complete. A fiber can also be interrupted by the runtime, as in the structured concurrency example above, or by an operator such as `ZIO#timeout` or `ZIO#race`.

In the following program, the cleanup of the forked fiber takes half a second:

```scala mdoc:compile-only
import zio._

val program: UIO[Unit] =
  for {
    fiber <- ZIO.never.onInterrupt(ZIO.sleep(500.millis)).fork
    _     <- ZIO.sleep(100.millis)
    _     <- fiber.interrupt
  } yield ()
```

The call to `Fiber#interrupt` returns after about half a second, not at once, because it waits for the finalizer. [Interruption](../reference/fiber/interruption/index.md) explains the rules, including how to protect a critical section from interruption, and [Common Pitfalls](../reference/fiber/interruption/common-pitfalls.md) lists the traps.

## Next Steps

With these terms in hand, the next step is to learn how to [create effects](creating-effects.md).
