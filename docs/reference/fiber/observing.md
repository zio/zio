---
id: observing
title: "Observing Fibers"
description: "How to inspect ZIO fibers while they run: FiberId, Fiber.Status, fiber dumps, and finding the current fiber from non-ZIO code."
keywords:
  - "FiberId"
  - "Fiber.Status"
  - "Fiber Dump"
  - "Fiber.dumpAll"
  - "Fiber.currentFiber"
---

A fiber has an identity and a status that we can inspect while it runs. This page covers `FiberId`, `Fiber.Status`, fiber dumps, and how code that is not a ZIO effect finds the fiber that runs it.

## FiberId

`FiberId` is the identity of a Fiber, described by a globally unique sequence number and the time when it began life:
  * `id` — unique monotonically increasing sequence number `0,1,2,...`, derived from an atomic counter
  * `startTimeMillis` — the time the fiber started, in milliseconds since the epoch, taken from `java.lang.System.currentTimeMillis`
  * `location` — the location (`Trace`) the fiber was forked from

`FiberId` has three cases:

  * `FiberId.Runtime(id, startTimeMillis, location)` — the identity of one runtime fiber
  * `FiberId.None` — the identity of no fiber, as used by fibers made from a value
  * `FiberId.Composite(left, right)` — two identities combined, as made by `<>` and `combine`

## Fiber.Status

`Fiber.Status` describes the current status of a Fiber.

Each fiber can be in one of the following status:

- Done
- Running
- Suspended

In the following example, we are going to `await` on a never-ending fiber and determine the id of that fiber, which we are blocking on:

```scala mdoc:silent
import zio._

for {
  f1 <- ZIO.never.fork
  f2 <- f1.await.fork
  blockingOn <- f2.status
    .collect(()) { case Fiber.Status.Suspended(_, _, blockingOn) =>
      blockingOn
    }
    .eventually
} yield (assert(blockingOn == f1.id))
```


## Dumping Fibers

To see what all fibers of an application are doing, for example when it hangs, `Fiber.dumpAll` prints a dump of every fiber to the standard error of the console: its id, status, and the trace of where it is suspended. `Fiber.dumpAllWith` passes each `Fiber.Dump` to a function instead, so we can log the dumps. Both start from `Fiber.roots`, the fibers with no parent such as the main fiber and the fibers started with `ZIO#forkDaemon`, which the runtime records while the `FiberRoots` runtime flag is enabled (it is by default):

```scala mdoc:compile-only
import zio._

val dumpOnDemand: ZIO[Any, Nothing, Unit] =
  Fiber.dumpAllWith(dump => dump.prettyPrint.flatMap(text => ZIO.logInfo(text)))
```

## The Current Fiber

Code that is not a ZIO effect, such as a callback from a Java library, sometimes needs to know which fiber is running it. `Fiber.currentFiber()` returns that fiber, or `None`. It needs an implicit `Unsafe`, and it returns `None` unless the `CurrentFiber` runtime flag is enabled with `Runtime.enableCurrentFiber`, because storing the fiber in a `ThreadLocal` on every step has a cost.
