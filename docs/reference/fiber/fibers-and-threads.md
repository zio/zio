---
id: fibers-and-threads
title: "Fibers and Threads"
description: "How ZIO fibers run on threads: thread shifting, yielding, executors, and how to run CPU work, blocking I/O and asynchronous I/O."
keywords:
  - "Thread Shifting"
  - "Executor"
  - "Blocking"
  - "CPU Work"
  - "Asynchronous I/O"
  - "Virtual Threads"
---

Fibers run on threads that the ZIO runtime manages. This page explains how a fiber moves between threads, how to make a fiber yield its thread, how ZIO runs each type of workload: CPU work, blocking I/O and asynchronous I/O, and how fibers compare with Java virtual threads.

## Thread Shifting - JVM
A fiber is not tied to one thread. The runtime runs fibers on an executor, by default a thread pool that all fibers share, and a fiber may continue on a different thread each time it resumes.

A running fiber keeps its thread until it suspends, for example in `ZIO.sleep`, `Promise#await` or an asynchronous effect that waits for a callback, or until it has run a fixed number of steps. At that point the runtime makes it yield, so that other fibers get a turn on the thread; [`ZIO.yieldNow`](#yielding-with-zioyieldnow) yields at a point of our choosing. When a suspended fiber resumes, for example because the callback of an asynchronous effect was invoked, the runtime submits it to its executor again: the fiber does not continue on the thread that invoked the callback.

`ZIO#onExecutor` and `ZIO.blocking` run part of an effect on another executor. When that part ends, the fiber shifts back to the enclosing executor at its next yield, or at once when the `EagerShiftBack` runtime flag is enabled or the part runs inside an enclosing `onExecutor`. The [Runtime](../core/runtime.md#executors) page covers executors, the [runtime flags](../core/runtime.md#runtime-flags) that control yielding, and how to [run fibers on virtual threads](../core/runtime.md#enabling-virtual-threads). When fibers wait too long for a thread, [Diagnose a Slow or Stalled ZIO Application](../../guides/how-to/diagnose-a-slow-application.md) explains how to find the cause and fix it.

## Yielding With `ZIO.yieldNow`

While the `CooperativeYielding` runtime flag is on, which it is by default, the runtime makes a running fiber yield after it has run a fixed number of steps. `ZIO.yieldNow` yields at once: the runtime submits the fiber to its executor again, so fibers that are waiting for a thread run before it continues; if none are waiting, it continues at once. A loop whose steps each do a lot of work holds its thread for a long time before it reaches that number of steps, so it can yield after each step:

```scala mdoc:compile-only
import zio._

def checksum(chunks: List[Array[Byte]]): UIO[Long] =
  ZIO.foldLeft(chunks)(0L) { (sum, chunk) =>
    ZIO.succeed(sum + chunk.foldLeft(0L)(_ + _)) <* ZIO.yieldNow
  }
```

Each yield has a cost, so it pays off only around work that holds the thread for a long time. Work that does not use ZIO operators at all cannot yield in the middle; the [CPU Work](#cpu-work) section below covers where to run it.

## Types of Workloads

A fiber can do three kinds of work, and each kind runs best in a different place:

1. **CPU work** is pure computation with no I/O, such as a complex numerical calculation.
2. **Blocking I/O** is work that waits by parking its thread, such as a read from a `java.io.InputStream`, a JDBC call or `Thread.sleep`.
3. **Asynchronous I/O** is work that waits by registering a callback and returning at once, so no thread waits with it.

### CPU Work

CPU work does not read from or write to anything outside the program: no file, socket or web API.

Fibers are cooperative: they yield to each other so that every fiber gets a turn on the threads. When a fiber's CPU work is made of many ZIO operations, such as `ZIO#flatMap` and `ZIO#map`, the runtime can make the fiber yield between them, so many fibers doing CPU work can share one thread.

A single long computation inside one effect, for example 30 seconds of work inside one `ZIO.attempt`, gives the runtime no such chance. The fiber keeps its thread until the computation ends, and the fibers that would use that thread wait. Whether CPU work can yield depends on how it is written:

- If the work is made of many ZIO operations, the runtime can make it yield between them, and it does not monopolize a thread.
- If the work makes no ZIO calls, for example a function from a library that does not use ZIO, the runtime cannot make it yield, and it holds its thread until it ends.

Long CPU work that cannot yield belongs on the blocking executor, a separate thread pool, so that it does not hold up the fibers on the default executor. `ZIO.attemptBlocking` runs a computation there (see [Blocking Synchronous Side-Effects](../core/zio/zio.md#blocking-synchronous-side-effects) for the other blocking constructors):

```scala mdoc:compile-only
import zio._

def sumTo(n: Long): Long = (1L to n).foldLeft(0L)(_ + _)

val total: Task[Long] = ZIO.attemptBlocking(sumTo(1000000000L))
```

### Blocking I/O

Many Java APIs park their thread while they wait. A `read` on a socket that has no bytes yet parks the thread until data arrives, and `InputStream`, `OutputStream`, `Reader`, `Writer`, JDBC and the locks in `java.util.concurrent.locks` work the same way. They are called blocking because they park the thread that runs them.

:::note
Blocking is not only about I/O. Code that waits for a lock from `java.util.concurrent.locks` parks its thread too, so these pages count it as blocking I/O as well.
:::

A parked thread still has costs:

1. It keeps its stack, the objects it refers to and the JVM's data about the thread.
2. Each platform thread is an operating system thread with memory reserved for its stack, even while it does no work.
3. Parking a thread and waking it up again takes time.

This is why scalable applications prefer asynchronous I/O: they cannot afford thousands of parked threads. Many Java libraries offer only blocking APIs, though, JDBC among them, so a ZIO application often has to call blocking code.

When a fiber runs blocking code, its thread is parked, and ZIO cannot prevent that: the API is designed to park the thread. While it is parked, the thread runs no other fiber.

ZIO's default executor runs as many worker threads as `java.lang.Runtime#availableProcessors` reports, usually the number of CPU cores. More threads would not make CPU work faster: the operating system would switch the cores between the threads, and each switch costs time. However many fibers we create, even a hundred thousand, they share these few threads. If blocking code parks all of them, for example eight fibers that each wait for a socket read on an eight-core machine, every other fiber waits until one of those reads returns.

The fix is the same as for long CPU work: run blocking code on the blocking executor, with `ZIO.attemptBlocking` or `ZIO.blocking`. The blocking executor starts a new thread whenever all its threads are busy, and stops a thread that has been idle for 60 seconds, so blocking code never takes a thread away from the default executor. [Blocking Operations](interruption/blocking-operations.md) shows how to make blocking code interruptible. On Java 21 and later, the runtime can also run fibers on virtual threads, as [Enabling Virtual Threads](../core/runtime.md#enabling-virtual-threads) describes.

### Asynchronous I/O

Asynchronous code waits without parking its thread: it registers a callback and returns at once. When the result is ready, for example when bytes arrive on a socket, a lock is acquired or a timer fires, the callback runs. Callbacks are the basic way in which code on the JVM waits without blocking a thread. Since Java 21, the JVM also has virtual threads, lightweight threads that the JVM schedules itself; on Java 21 and later, ZIO can run fibers on them, as described in [Enabling Virtual Threads](../core/runtime.md#enabling-virtual-threads).

Callbacks are efficient, but they are hard to work with: they do not compose with `try`/`finally`, and each callback has to pass its errors on by hand. Data types like `Future` and `ZIO` hide the callbacks: they wrap a callback-based API in a value that composes with `flatMap` and for-comprehensions. ZIO code rarely sees a callback. When it has to call a callback-based API, [`ZIO.async`](../core/zio/zio.md#asynchronous) turns that API into an effect.

ZIO's own waiting operations are asynchronous too. `ZIO.sleep`, `Queue#take`, `Queue#offer` on a full bounded queue, `Semaphore#withPermit` and `Promise#await` suspend the fiber without blocking a thread: they block the fiber, not the thread. `Thread.sleep` and the locks of `java.util.concurrent.locks` block the thread instead. Because asynchronous work holds no thread while it waits, it runs on the default executor.

## Fibers and Virtual Threads

Java 21 added virtual threads: threads that the JVM schedules itself, on a small pool of platform threads called carrier threads. Like fibers, virtual threads are cheap to create, and an application can run millions of them. When a virtual thread calls blocking code, such as `Thread.sleep` or a read from a socket, the JVM usually unmounts it from its carrier thread, so the carrier thread can run another virtual thread while it waits.

Fibers and virtual threads solve the same scaling problem, but fibers add more on top:

| Aspect                      | ZIO fiber                                                 | Virtual thread                                                |
| --------------------------- | --------------------------------------------------------- | ------------------------------------------------------------- |
| Scheduled by                | the ZIO runtime, on its executor                          | the JVM, on carrier threads                                   |
| Result                      | an `Exit[E, A]`: a typed value or a typed error           | none: a `Runnable` returns nothing, and errors are exceptions |
| Stopping it                 | safe interruption, which runs the fiber's finalizers      | `Thread#interrupt`, which the code may ignore                 |
| Lifetime                    | a child fiber is scoped to its parent                     | not tied to the thread that started it                        |
| When it calls blocking code | its thread is blocked, unless it runs on a virtual thread | its carrier thread is usually freed                           |

ZIO's own waiting operations, such as `ZIO.sleep` and `Queue#take`, never needed a thread: they suspend the fiber on any executor. Only code that blocks a thread gains from virtual threads, and the two work together: ZIO can run fibers on virtual threads. `Runtime.enableLoomBasedExecutor` replaces the default executor with one that runs each task on a new virtual thread, and `Runtime.enableLoomBasedBlockingExecutor` does the same for the blocking executor. Both layers fail with `LoomSupport.LoomNotAvailableException` on Java versions before 21. The following application runs its fibers on virtual threads:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  override val bootstrap = Runtime.enableLoomBasedExecutor

  def run =
    ZIO.foreachParDiscard(1 to 200)(_ => ZIO.succeed(Thread.sleep(1000)))
}
```

Each of the 200 fibers blocks its thread for a second with `Thread.sleep`. On a 16-core machine with Java 21, this program ends after about one second, because each blocked virtual thread frees its carrier thread. Without the `bootstrap` layer, the 200 fibers share the 16 worker threads of the default executor, and the program takes about 13 seconds. On virtual threads, code that blocks no longer needs `ZIO.attemptBlocking` to keep the default executor free, but the fibers keep their typed errors, interruption and structured concurrency. [Enabling Virtual Threads](../core/runtime.md#enabling-virtual-threads) has more on both layers.

