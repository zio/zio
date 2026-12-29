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

import ThemedImage from '@theme/ThemedImage';

A fiber has an identity and a status that we can inspect while it runs. This page covers the two kinds of fiber, `FiberId`, `Fiber.Status`, fiber dumps, how code that is not a ZIO effect finds the fiber that runs it, and two ways to watch fibers across a whole application: runtime metrics and supervisors.

## Runtime and Synthetic Fibers

A `Fiber[E, A]` is one of two kinds. A `Fiber.Runtime` runs an effect on the ZIO runtime: `ZIO#fork` and its variants return one. Only runtime fibers have what the rest of this page inspects: a `FiberId.Runtime`, a status, a trace and a dump. A `Fiber.Synthetic` has no fiber of its own on the runtime. It is made from a value or an `Exit` (`Fiber.succeed`, `Fiber.fail`, `Fiber.done`), from a `Future` (`Fiber.fromFuture`), or by combining other fibers (`Fiber#zip`, `Fiber#orElse`, `Fiber#map`, `Fiber.collectAll`). We join, await and interrupt a synthetic fiber like any other:

```scala mdoc:compile-only
import zio._

val joined: UIO[((Int, Int), Int)] =
  for {
    a     <- ZIO.succeed(1).fork // Fiber.Runtime[Nothing, Int]
    b     <- ZIO.succeed(2).fork
    both   = a.zip(b)             // Fiber.Synthetic[Nothing, (Int, Int)]
    ready  = Fiber.succeed(42)    // Fiber.Synthetic[Nothing, Int]
    pair  <- both.join
    n     <- ready.join
  } yield (pair, n)
```

A synthetic fiber made from a value has the id `FiberId.None`, and one made by combining fibers has the ids of the fibers it combines.

## FiberId

`FiberId` is the identity of a Fiber, described by a number and the time when it began life:
  * `id` — a number that the runtime picks at random when the fiber starts, so it says nothing about the order in which fibers started; `startTimeMillis` does
  * `startTimeMillis` — the time the fiber started, in milliseconds since the epoch, taken from `java.lang.System.currentTimeMillis`
  * `location` — the location (`Trace`) the fiber was forked from

`FiberId` has three cases:

  * `FiberId.Runtime(id, startTimeMillis, location)` — the identity of one runtime fiber
  * `FiberId.None` — the identity of no fiber, as used by fibers made from a value
  * `FiberId.Composite(left, right)` — two identities combined, as made by `<>` and `combine`

## Fiber.Status

`Fiber.Status` describes the current status of a runtime fiber, as `Fiber.Runtime#status` returns it. It has three cases:

| Case                                                      | The fiber...                                                  | Fields                                                                                             |
| --------------------------------------------------------- | ------------------------------------------------------------- | -------------------------------------------------------------------------------------------------- |
| `Fiber.Status.Running(runtimeFlags, trace)`               | is running on a thread, or is queued to get one               | its runtime flags, such as whether it is interruptible, and the location of the last effect it ran |
| `Fiber.Status.Suspended(runtimeFlags, trace, blockingOn)` | is waiting for an event, such as a timer, and holds no thread | the same two fields, and `blockingOn`, the identity of what it waits for                           |
| `Fiber.Status.Done`                                       | has ended, whether it succeeded, failed or was interrupted    | none                                                                                               |

A fiber that is ready to run but waits for a free thread, for example after `ZIO.yieldNow` or when all threads of its executor are busy, is `Running`, not `Suspended`. A fiber becomes `Suspended` only when it waits for an event, such as a timer or another fiber, and becomes `Running` again when that event happens or when it is interrupted. It always reaches `Done` from `Running`: an interrupted fiber that was `Suspended` is first woken up to run its finalizers.

<ThemedImage
  alt="A forked fiber starts as Running. Running covers two situations: the fiber runs on a thread, or it is queued for one, for example after ZIO.yieldNow; the status does not tell them apart. When the fiber waits for an event, such as ZIO.sleep or Fiber#await, it becomes Suspended and holds no thread. When the event happens, or when it is interrupted, it becomes Running again. When its effect ends, by success, failure or interruption, it becomes Done, always from Running."
  sources={{
    light: '/img/fiber-status-light.svg',
    dark: '/img/fiber-status-dark.svg',
  }}
/>

Over time, a fiber that sleeps for a second and then does some work goes through these statuses, and `Fiber.Runtime#status` returns the value shown under each part:

<ThemedImage
  alt="A timeline of one fiber. It is Running on a thread from fork until ZIO.sleep starts, Suspended with blockingOn None while the timer runs, Running again when the timer fires, first queued for a thread and then on one, and Done when its effect ends."
  sources={{
    light: '/img/fiber-status-timeline-light.svg',
    dark: '/img/fiber-status-timeline-dark.svg',
  }}
/>

`blockingOn` is the identity that the operation the fiber waits in records: the awaited fiber for `Fiber#await`, the fiber that created the promise for `Promise#await`, and `FiberId.None` for `ZIO.sleep` and `ZIO.never`. `Fiber.Status#isRunning`, `Fiber.Status#isSuspended` and `Fiber.Status#isDone` test for each case. For example, the `waiter` fiber of the [dump example](#dumping-fibers) below waits in `Fiber#await` for the `worker` fiber, and has this status; its last field is the identity of `worker`:

```
Suspended(RuntimeFlags(Interruption, CooperativeYielding, FiberRoots), <empty>.MainApp.run(MainApp.scala:7), Runtime(580306965,1796789563520,<empty>.MainApp.run(MainApp.scala:6)))
```

In the following example, a fiber waits with `Fiber#await` for a fiber that never ends, and we read the id of the fiber it waits for from its status:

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

To see what all fibers of an application are doing, for example when it hangs, `Fiber.dumpAll` prints a dump of every fiber to the standard error of the console: its id, status, and the trace of where it is suspended. `Fiber.dumpAllWith` passes each `Fiber.Dump` to a function instead, so we can log the dumps. Both start from `Fiber.roots`, then go down through the children of each fiber. The roots are the fibers with no parent such as the main fiber and the fibers started with `ZIO#forkDaemon`, which the runtime records while the `FiberRoots` runtime flag is enabled (it is by default):

```scala mdoc:compile-only
import zio._

val dumpOnDemand: ZIO[Any, Nothing, Unit] =
  Fiber.dumpAllWith(dump => dump.prettyPrint.flatMap(text => ZIO.logInfo(text)))
```

A running [`ZIOApp`](../core/zioapp.md) can be dumped without any change to its code. On the JVM, except on Windows, it calls `Fiber.dumpAll` when the process receives the SIGUSR1 signal, or SIGINFO on systems that have it, such as macOS (Ctrl+T). The application keeps running after the dump. To send the signal, we pass the process id to `kill`:

```bash
kill -USR1 <pid>
```

`Fiber.Runtime#dump` makes the dump of one fiber. The following program prints the dump of a fiber that waits for another one:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    for {
      worker <- ZIO.never.fork
      waiter <- worker.await.fork
      _      <- waiter.status.repeatUntil(_.isSuspended)
      dump   <- waiter.dump
      text   <- dump.prettyPrint
      _      <- ZIO.debug(text)
      _      <- worker.interrupt
    } yield ()
}
```

The dump names the fiber, says how long it has been running and which fiber it waits on, and shows its status and the trace of where it is suspended. The numbers differ on every run:

```
"zio-fiber-930780033" (10ms) waiting on #580306965
	Status: Suspended((Interruption, CooperativeYielding, FiberRoots), <empty>.MainApp.run(MainApp.scala:7))
	at <empty>.MainApp.run(MainApp.scala:7)
```

## The Current Fiber

Inside a ZIO effect, `ZIO.descriptor` returns a `Fiber.Descriptor` of the fiber that runs the effect, and `ZIO.descriptorWith` passes it to a function. The descriptor has these fields:

| Field          | What it holds                                                                                                                      |
| -------------- | ---------------------------------------------------------------------------------------------------------------------------------- |
| `id`           | the fiber's `FiberId.Runtime`                                                                                                      |
| `status`       | its status, always `Fiber.Status.Running`, since the fiber is running when it reads its own descriptor                             |
| `interrupters` | the fibers that have asked to interrupt it; a fiber usually sees them only in an uninterruptible region, where the interrupt waits |
| `executor`     | the executor that runs it now                                                                                                      |
| `isLocked`     | whether it is locked to that executor, for example inside `ZIO#onExecutor`, so that it does not shift back                         |

`Fiber.Descriptor#interruptStatus` reads from the runtime flags whether the fiber is in an interruptible region. The following effect prints the descriptor in three places:

```scala mdoc:compile-only
import zio._

def describe(label: String): UIO[Unit] =
  ZIO.descriptorWith { d =>
    ZIO.debug(s"$label: ${d.interruptStatus}, locked = ${d.isLocked}, interrupters = ${d.interrupters}")
  }

val program: UIO[Unit] =
  describe("default") *>
    describe("uninterruptible").uninterruptible *>
    describe("on the blocking executor").onExecutor(Runtime.defaultBlockingExecutor)
```

Running `program` prints:

```
default: Interruptible, locked = false, interrupters = Set()
uninterruptible: Uninterruptible, locked = false, interrupters = Set()
on the blocking executor: Interruptible, locked = true, interrupters = Set()
```

[Triggering Interruption](interruption/triggering-interruption.md) shows `interrupters` holding an interrupt that has not been delivered yet.

Code that is not a ZIO effect, such as a callback from a Java library, sometimes needs to know which fiber is running it. `Fiber.currentFiber()` returns that fiber, or `None`. It needs an implicit `Unsafe`, and it returns `None` unless the `CurrentFiber` runtime flag is enabled with `Runtime.enableCurrentFiber`, because storing the fiber in a `ThreadLocal` on every step has a cost.

## Runtime Metrics

The ZIO runtime can record metrics about the fibers it runs, such as `Metric.runtime.fibersStarted`, `Metric.runtime.fiberFailures` and `Metric.runtime.fiberLifetimes`. It updates them only while the `RuntimeMetrics` runtime flag is on, and it is off by default. [Runtime Metrics](../observability/metrics/index.md#runtime-metrics) lists every metric and shows how to turn the flag on with `Runtime.enableRuntimeMetrics`.

## Supervisors

A [`Supervisor`](supervisor.md) is notified when each fiber under it starts and ends, and produces a value from what it sees, such as the set of fibers that are still running. `ZIO#supervised` reports the fibers that an effect forks to a supervisor, and the `Runtime.addSupervisor` layer adds one for every fiber of the runtime.
