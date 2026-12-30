---
id: diagnose-a-slow-application
title: "Diagnose a Slow or Stalled ZIO Application"
sidebar_label: "Diagnose a Slow Application"
description: "Why fibers wait for a thread, how to tell blocking calls and long CPU work from a healthy load, and how to fix a ZIO application that stalls or answers slowly."
keywords:
  - "Starvation"
  - "Blocking"
  - "Thread Pool"
  - "Executor"
  - "Slow Application"
  - "Diagnosis"
---

A ZIO application can be slow or can stall without any error: requests wait, timers fire late, and the CPU looks idle or busy for no clear reason. In ZIO this nearly always means that fibers are waiting for a thread. This page explains why that happens, how to recognize each cause, and which change fixes it. It covers the JVM and Scala Native; Scala.js has a single thread, so these causes do not apply there.

For how fibers move between threads, read [Fibers and Threads](../../reference/fiber/fibers-and-threads.md) first. For the runtime settings that this page changes, see [Runtime](../../reference/core/runtime.md).

## How the Default Executor Works

Every fiber runs on an executor, and two of them matter for performance. The facts below come from the ZIO source (`Runtime.defaultExecutor`, `Runtime.defaultBlockingExecutor` and the `ZScheduler` class).

| Executor            | Runs                                                              | Threads                                                                                                              |
| ------------------- | ----------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------- |
| Default executor    | Ordinary effects: `ZIO.succeed`, `ZIO.attempt`, `flatMap`, `fork` | A fixed number: one worker per processor that the JVM reports (`java.lang.Runtime#availableProcessors`), started with the scheduler |
| Blocking executor   | `ZIO.attemptBlocking`, `ZIO.blocking` and the other blocking effects | Daemon threads named `zio-default-blocking-N`: a new thread starts whenever none is idle, with no upper limit, and a thread that stays idle for 60 seconds stops |

A fiber that suspends, for example in `ZIO.sleep` or when it waits on a `Promise`, gives its thread back at once, so a small number of threads can serve a very large number of fibers. A fiber that does not suspend keeps its thread. The runtime also makes a running fiber yield after it has run more than 10,240 operations in a row (while the `CooperativeYielding` flag is on, which is the default), but a single call that never returns to the runtime, such as `Thread.sleep` or a long loop inside `ZIO.attempt`, cannot be interrupted by the runtime in the middle.

## Recognizing the Symptoms

When all workers of the default executor are busy, every other fiber waits in a queue, whatever work it has to do. This is why one slow call can make unrelated requests slow. The table maps what we observe to the likely cause.

| What we observe                                                              | Likely cause                                                   | Section                                                         |
| ---------------------------------------------------------------------------- | -------------------------------------------------------------- | --------------------------------------------------------------- |
| Only a few of many parallel tasks make progress; the rest wait               | Blocking calls on the default executor                         | [Blocking Calls on the Default Executor](#blocking-calls-on-the-default-executor) |
| CPU is at 100% on every core and unrelated requests are slow                 | Long computations that never yield                             | [Long Computations](#long-computations)                         |
| Thousands of threads named `zio-default-blocking-N`; memory grows            | Too many concurrent blocking calls                             | [Too Many Blocking Threads](#too-many-blocking-threads)         |
| `ZIO.sleep` or `Schedule` wake-ups run late while the CPU is low             | Workers are parked in blocking calls                           | [Blocking Calls on the Default Executor](#blocking-calls-on-the-default-executor) |
| The application stops completely and the CPU is idle                         | A deadlock between fibers, not starvation                      | [Measuring Before Changing](#measuring-before-changing)         |

## Why Fibers Wait

The next sections describe the three ways in which an application keeps threads busy. Each ends with the plain fact about what ZIO does.

### Blocking Calls on the Default Executor

A call that blocks the thread it runs on, such as `Thread.sleep`, a JDBC query or a blocking socket read, keeps one worker busy for as long as it lasts. With a fixed number of workers, a few such calls at once leave no worker for anything else. To see it, we start 100 effects that each block a thread for ten seconds:

```scala mdoc:compile-only
import zio._

object StarveThyself extends ZIOAppDefault {
  val run =
    ZIO.foreachParDiscard(1 to 100) { i =>
      ZIO.attempt {
        println(s"running #$i")
        Thread.sleep(10000)
      }
    }
}
```

All 100 effects run on the default executor, so at any moment at most as many of them are running as the executor has workers. The rest wait for a worker, and so does every other fiber in the application, including the ones that only need a timer or a queue.

### Long Computations

A computation that is made of ZIO operations (`map`, `flatMap`, `ZIO.foreach` and so on) lets the runtime interleave other fibers, because the runtime can switch fibers between operations. A computation inside one `ZIO.succeed` or `ZIO.attempt` is a single operation: the runtime cannot switch fibers until it returns. A long loop in such a call holds its worker for the whole loop, exactly as a blocking call does, only with the CPU busy instead of idle.

### Too Many Blocking Threads

The blocking executor does not limit its threads. When the default executor is starved by blocking calls, moving them to the blocking executor fixes the starvation, but each concurrent blocking call now holds its own thread. A program that starts ten thousand blocking calls at once starts up to ten thousand threads, and each thread reserves stack memory and adds work for the operating system scheduler.

## Fixes

Each fix below addresses one cause from the previous section. The fixes apply on the JVM and Scala Native. Measure first (see [Measuring Before Changing](#measuring-before-changing)), because a fix for the wrong cause changes nothing.

### Run Blocking Calls on the Blocking Executor

`ZIO.attemptBlocking` runs its effect on the blocking executor, so the default executor stays free. This is the first fix to try for the example above:

```scala mdoc:compile-only
import zio._

object DoNotStarve extends ZIOAppDefault {
  val run =
    ZIO.foreachParDiscard(1 to 100) { i =>
      ZIO.attemptBlocking {
        println(s"running #$i")
        Thread.sleep(10000)
      }
    }
}
```

All 100 calls now run at the same time, each on its own `zio-default-blocking-N` thread. Interrupting the fiber of a `ZIO.attemptBlocking` effect does not guarantee that the blocking call stops; [Blocking Operations](../../reference/fiber/interruption/blocking-operations.md) covers `ZIO.attemptBlockingInterrupt` and how interruption interacts with blocking calls.

### Limit the Number of Concurrent Blocking Calls

To keep the blocking executor from creating thousands of threads, we limit how many calls run at the same time. `ZIO.foreachPar` combined with `ZIO#withParallelism` limits the fibers of one operation, and a shared [`Semaphore`](../../reference/concurrency/primitives/semaphore.md) limits the calls across the whole application. [Run Many Effects in Parallel with a Concurrency Limit](run-effects-in-parallel-with-a-limit.md) shows both.

### Split Long Computations

To make a computation yield, we split it into steps with ZIO operations and put [`ZIO.yieldNow`](../../reference/fiber/fibers-and-threads.md#yielding-with-zioyieldnow) between the expensive steps. For a computation that cannot be split, such as a call into a library, we run it on a separate executor with `ZIO#onExecutor`, as in [Running Effects on an Executor](../../reference/core/runtime.md#running-effects-on-an-executor). This keeps the default executor free for other fibers.

### Use Virtual Threads

On Java 21 and later, `Runtime.enableLoomBasedBlockingExecutor` runs blocking effects on virtual threads, which are much cheaper than the platform threads of the default blocking executor. [Enabling Virtual Threads](../../reference/core/runtime.md#enabling-virtual-threads) shows how.

## Measuring Before Changing

Three tools tell the causes apart.

A thread dump from the JVM (for example with `jstack`) shows what each thread is doing. Threads named `ZScheduler-Worker-N` (the default executor's workers) that all stand in a blocking call confirm blocking on the default executor. Workers that all stand in the same computation confirm a long computation.

A fiber dump shows what each fiber is waiting for, which a thread dump cannot, because suspended fibers have no thread. [Dumping Fibers](../../reference/fiber/observing.md#dumping-fibers) shows how to print one. It is also the tool for the "everything stopped and the CPU is idle" symptom, which is usually a deadlock between fibers.

The metrics of the default executor show how much work is waiting. `Executor#metrics` returns a sample, and `size` is the number of queued tasks that no worker has started yet. A value that stays high while the application is slow means that the workers are all busy:

```scala mdoc:compile-only
import zio._

val queuedTasks: UIO[Option[Int]] =
  ZIO.executor.map { executor =>
    Unsafe.unsafe { implicit unsafe =>
      executor.metrics.map(_.size)
    }
  }
```

`Executor#metrics` returns `None` for executors built from an `ExecutionContext` or a `java.util.concurrent.Executor`.

## The Number of Workers

The default executor has one worker per processor that the JVM reports. The scheduler reads the count once, when it starts, and the default executor has no setting to change it. An application that the JVM sees as one processor therefore has one worker, and a single blocking call on it stalls every fiber.

To use a different thread count for ordinary effects, we build an executor with `Executor.fromJavaExecutor` or `Executor.fromThreadPoolExecutor` and install it with `Runtime.setExecutor`, as [Running Effects on an Executor](../../reference/core/runtime.md#running-effects-on-an-executor) describes. A bigger pool does not fix blocking calls: it only delays the point at which they starve it, and more threads than processors add context switches.

## Summary

The default executor has a fixed number of workers, and a fiber that does not return to the runtime keeps its worker. Run blocking calls with `ZIO.attemptBlocking`, limit how many run at once, and keep long computations in steps or on their own executor. Before changing anything, confirm the cause with a thread dump, a fiber dump or `Executor#metrics`.
