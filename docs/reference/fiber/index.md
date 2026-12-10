---
id: "index"
title: "Introduction to ZIO Fibers"
description: "ZIO fibers: lightweight threads of execution managed by the ZIO runtime, with typed errors and results, safe interruption and structured concurrency."
keywords:
  - "Fibers"
  - "Virtual Threads"
  - "Concurrency"
  - "Lightweight"
  - "Structured Concurrency"
  - "Asynchronous"
  - "Lightweight Fibers"
  - "Fiber Interruption"
  - "Fiber Supervision"
  - "Non-blocking Execution"
  - "Parallel Operators"
---

A fiber is a lightweight thread of execution that the ZIO runtime manages. It plays the role of a Java thread (`java.lang.Thread`), but costs far less: one JVM thread runs many fibers, so we can think of fibers as threads with no practical limit on their number.

:::caution
If you are not an experienced ZIO programmer, avoid using fibers directly. ZIO gives you [many concurrent operators](../../overview/basic-concurrency.md), such as `ZIO#zipPar`, `ZIO.foreachPar` and `ZIO#raceWith`, that use fibers under the hood without any manual effort. Fibers, like threads, are low-level constructs, and it is easy to make mistakes or cause performance problems with them.
:::

## Where to Read What

This page introduces fibers and why ZIO uses them. The other pages of the Fibers section, and a few pages elsewhere, cover the rest of the fiber story:

| Topic                                                                               | Page                                                                                                                                                                                               |
| ----------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Forking an effect, and how long a child fiber lives                                 | [Forking and Fiber Lifetimes](forking.md)                                                                                                                                                          |
| Waiting for or interrupting all the children of an effect                           | [Managing Child Fibers](forking.md#managing-child-fibers)                                                                                                                                          |
| Changing which fiber supervises the fibers an effect forks                          | [Supervising Child Fibers](forking.md#supervising-child-fibers)                                                                                                                                    |
| Joining and awaiting fibers, and what a failed fiber's result holds                 | [Joining, Awaiting and Results](joining.md)                                                                                                                                                        |
| Combining fibers with `Fiber#zip` and `Fiber#orElse`                                | [Composing Fibers](joining.md#composing-fibers)                                                                                                                                                    |
| How interruption works, and when a fiber is interrupted                             | [Interruption Model](interruption/index.md)                                                                                                                                                        |
| Interrupting a fiber, and finding out who interrupted it                            | [Interrupting Fibers](interruption/triggering-interruption.md)                                                                                                                                     |
| Uninterruptible regions and `ZIO.uninterruptibleMask`                               | [Interruptible Regions](interruption/interruptible-regions.md)                                                                                                                                     |
| Finalizers and resources under interruption                                         | [Finalizers and Resource Safety](interruption/interruption-and-finalizers.md)                                                                                                                      |
| Interrupting blocking code                                                          | [Blocking Operations](interruption/blocking-operations.md)                                                                                                                                         |
| Interruption behaviour that surprises people                                        | [Common Pitfalls](interruption/common-pitfalls.md)                                                                                                                                                 |
| Values local to a fiber, copied on fork and merged on join                          | [Fiber-local State](fiber-local-state/index.md): [FiberRef](fiber-local-state/fiberref.md), [ZState](fiber-local-state/zstate.md) and [ThreadLocalBridge](fiber-local-state/threadlocal-bridge.md) |
| How fibers use threads, `ZIO.yieldNow`, and where to run blocking or CPU-heavy work | [Fibers and Threads](fibers-and-threads.md)                                                                                                                                                        |
| How fibers compare with Java virtual threads, and running fibers on them            | [Fibers and Virtual Threads](fibers-and-threads.md#fibers-and-virtual-threads)                                                                                                                     |
| Runtime and synthetic fibers, fiber ids, status, descriptors and dumps              | [Observing Fibers](observing.md)                                                                                                                                                                   |
| Observing fibers as they start and end                                              | [Supervisor](supervisor.md)                                                                                                                                                                        |
| A first tour of fibers, parallel operators, racing and timeouts                     | [Basic Concurrency](../../overview/basic-concurrency.md)                                                                                                                                           |
| Forking a fiber into a `Scope`                                                      | [Scope](../resource/scope.md)                                                                                                                                                                      |
| Executors, runtime flags and virtual threads                                        | [Runtime](../core/runtime.md)                                                                                                                                                                      |
| Metrics about the fibers an application runs                                        | [Runtime Metrics](../observability/metrics/index.md#runtime-metrics)                                                                                                                               |
| Testing effects that fork fibers and sleep                                          | [TestClock](../test/services/clock.md)                                                                                                                                                             |
| Running a background fiber for the lifetime of an application                       | [Run a Background Job](../../guides/how-to/run-a-background-job.md)                                                                                                                                |
| Coming from Cats Effect, Monix or `Future`                                          | [From Cats Effect](../../guides/migrate/from-cats-effect.md), [From Monix](../../guides/migrate/from-monix.md) and [From Future](../../guides/migrate/from-future.md)                              |

## Why Fibers?

Platform threads, the threads the JVM has always had, have limits:

1. **Threads are scarce.** Each platform thread is an operating system thread, which caps how many threads an application can have.
2. **Threads are expensive to create.** Creating a thread takes time and memory.
3. **Switching between threads is slow.** Moving a CPU core from one thread to another has a significant cost.
4. **Threads do not compose.** A `java.lang.Thread` runs a `Runnable`, whose `run` method returns `void` and declares no error type: a thread cannot end with a typed value or a typed error, so threads cannot be combined like values.

The following sections describe the features of fibers and how they overcome these limits.

### Unbounded Size

Platform threads map one-to-one to operating system threads, while **fibers map many-to-one to threads**. Each thread runs hundreds, thousands or even tens of thousands of fibers, switching between them as they wait. This gives us the benefits of threads at a far larger scale.

As a rule of thumb, an application can run a thousand platform threads, but not a hundred thousand: neither the JVM nor the operating system can support that many. A Scala application with a hundred thousand fibers, on the other hand, still performs well.

### Lightweight

Platform threads are expensive to create and to switch between. Fibers live inside the JVM: creating one allocates a small object, and the runtime switches between fibers without involving the operating system. Fibers are **cooperative**: instead of being preempted by the operating system, a fiber yields its thread at points the runtime chooses, as [Fibers and Threads](fibers-and-threads.md) explains.

### Asynchronous

A fiber that waits, for example in `ZIO.sleep` or `Queue#take`, is suspended and holds no thread, while a platform thread that waits in a blocking call stays parked and can do nothing else. That is why fibers scale better than threads; [Types of Workloads](fibers-and-threads.md#types-of-workloads) covers what happens when a fiber does call blocking code.

### Typed and Composable

**Fibers have typed error and success values**. A `Fiber[E, A]` has two type parameters:

- The `E` is the error type with which the fiber can fail.
- The `A` is the type of the value with which the fiber can succeed.

Because fibers are typed, we can wait for a fiber to finish and receive a value of type `A`, and we can combine fibers into new ones, which makes programs both more type-safe and more compositional.

### Interrupt Safe

Java once let one thread kill another with `Thread#stop`, but that was unsafe, and the method was [deprecated](https://docs.oracle.com/javase/1.5.0/docs/guide/misc/threadPrimitiveDeprecation.html). Today we can only ask a thread to stop with `Thread#interrupt`, and **the thread may ignore the request and run forever**.

**Fibers can be interrupted safely and reliably.** An [interrupted fiber](interruption/index.md) stops as soon as it leaves any region marked uninterruptible, and it runs its finalizers on the way out.

### Structured Concurrency

An application can run hundreds of thousands or even millions of fibers. Some are top-level fibers, and others are forked from them and become their children. To keep track of them all, and to keep them from leaking, the lifetime of a child fiber should follow the lifetime of its parent. This is what structured concurrency provides.

:::note
In ZIO, all code runs on fibers. When the `run` method of a ZIO application returns an effect, that effect runs on the main fiber, a top-level fiber, even if we never fork a fiber ourselves. In the same way, the `main` method of a Java program runs on the main thread.
:::

In ZIO, **a child fiber is scoped to its parent**: when the parent finishes, whether it succeeds, fails or is interrupted, it interrupts every child forked with `ZIO#fork` that is still running, and it waits for them to finish before it ends. Such a child cannot leak, and we can tell how long it lives just by reading the code that forks it, without code of our own to track and stop child fibers.

[Forking and Fiber Lifetimes](forking.md#lifetime-of-child-fibers) explains each way of forking a child fiber, and how the child's lifetime follows from it.

## See Also

- **[The Differ Data Type](../../guides/compositional-fiberref-updates-with-differ.md)** — Learn how `Differ[Value, Patch]` enables ZIO's runtime to merge concurrent fiber updates on `FiberRef` in a compositional way; understanding how `combine` is called at fiber join time deepens intuition about the fiber lifecycle.
- [Migrate from Cats Effect to ZIO](../../guides/migrate/from-cats-effect.md) — contrasts cats-effect `fiber.cancel` with ZIO `fiber.interrupt` and explains why every ZIO fiber is interruptible by default.
