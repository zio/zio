---
id: triggering-interruption
title: "Interrupting Fibers"
sidebar_label: "Interrupting Fibers"
description: "How to interrupt a fiber in ZIO: Fiber#interrupt and its fire-and-forget variants, self-interruption, reading the interruptor's FiberId out of a Cause, and ZIO#disconnect."
keywords:
  - "Fiber#interrupt"
  - "interruptFork"
  - "interruptAs"
  - "Self-Interruption"
  - "FiberId"
  - "Cause.Interrupt"
  - "disconnect"
---

Most interruption in a ZIO application happens automatically, as a consequence of structured concurrency. This page is about the cases where we ask for it ourselves: which operator to call, what each one waits for, and how to find out afterwards who interrupted whom.

## `Fiber#interrupt`

`Fiber#interrupt` interrupts a fiber on behalf of the calling fiber and returns the target's `Exit` value. It does not return as soon as the signal has been sent. It returns only after the target fiber has finished running every one of its finalizers.

That guarantee is the whole point — when `Fiber#interrupt` returns, the target's resources are released and its cleanup is done — but it also means a slow finalizer slows down the caller:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val slowToClose: UIO[Nothing] =
    ZIO.never.ensuring(
      ZIO.debug("closing the resource...") *> ZIO.sleep(3.seconds) *> ZIO.debug("closed")
    )

  def run =
    for {
      fiber <- slowToClose.fork
      _     <- ZIO.sleep(1.second)
      _     <- ZIO.debug("interrupting")
      _     <- fiber.interrupt
      _     <- ZIO.debug("interrupt returned")
    } yield ()
}
```

Four seconds pass in total: one before the interrupt, then three more while the caller waits for the finalizer:

```
interrupting
closing the resource...
closed
interrupt returned
```

## Choosing an Interruption Operator

Four operators send an interrupt signal, and they differ along two axes: whether the caller waits for the target's finalizers, and which `FiberId` the interruption is attributed to.

| Operator                            | Returns                | Waits for the Target's Finalizers? | Attributed To         | Use It When                                                             |
| ----------------------------------- | ---------------------- | ---------------------------------- | --------------------- | ----------------------------------------------------------------------- |
| `Fiber#interrupt`                   | `UIO[Exit[E, A]]`      | Yes                                | The calling fiber      | We need the target's result, or need its cleanup finished before moving on. |
| `Fiber#interruptAs(fiberId)`        | `UIO[Exit[E, A]]`      | Yes                                | The given `FiberId`    | A combinator interrupts on behalf of another fiber and wants the `Cause` to say so. |
| `Fiber#interruptFork`               | `UIO[Unit]`            | No                                 | The calling fiber      | We want the fiber gone but must not block on its cleanup.                |
| `Fiber#interruptAsFork(fiberId)`    | `UIO[Unit]`            | No                                 | The given `FiberId`    | Fire-and-forget interruption attributed to another fiber.               |

The fire-and-forget variants do not weaken any guarantee about the target: its finalizers still run, and they still run uninterruptibly. The only thing that changes is that the caller stops waiting for them. Rewriting the previous example with `Fiber#interruptFork` lets the parent continue immediately:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val slowToClose: UIO[Nothing] =
    ZIO.never.ensuring(
      ZIO.debug("closing the resource...") *> ZIO.sleep(3.seconds) *> ZIO.debug("closed")
    )

  def run =
    for {
      fiber <- slowToClose.fork
      _     <- ZIO.sleep(1.second)
      _     <- fiber.interruptFork
      _     <- ZIO.debug("carrying on without waiting")
      _     <- ZIO.sleep(5.seconds)
    } yield ()
}
```

Now the parent prints its message before the target's finalizer has even started:

```
carrying on without waiting
closing the resource...
closed
```

## Self-Interruption

A fiber can interrupt itself. `ZIO.interrupt` fails the current fiber with an interruption cause attributed to the current fiber, and `ZIO.interruptAs` does the same but attributes it to a `FiberId` we supply. Unlike an interruption from another fiber, self-interruption is an ordinary failure: finalizers run, `ZIO#exit` turns it into an `Exit`, and `ZIO#catchAllCause` can recover from it so that the fiber keeps running. Inspecting the `Exit` shows the interruption:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    for {
      exit <- ZIO.interrupt.onInterrupt(ZIO.debug("cleanup ran")).exit
      _    <- ZIO.debug(s"interrupted: ${exit.isInterrupted}")
    } yield ()
}
```

Both the finalizer and the exit inspection run, because `ZIO#exit` converts the interruption into a value rather than letting it propagate:

```
cleanup ran
interrupted: true
```

Recovering from a self-interruption works like recovering from any other failure, which is not possible for an interruption from another fiber (see [Interruption Is Not a Typed Error](interruption-and-finalizers.md#interruption-is-not-a-typed-error)). This effect succeeds with `1`:

```scala mdoc:compile-only
import zio._

val recovered: UIO[Int] =
  ZIO.interrupt.catchAllCause(_ => ZIO.succeed(1))
```

`ZIO.allowInterrupt` is the cooperative version of the same idea. It checks whether anybody has signalled an interrupt to this fiber and, if so, self-interrupts; otherwise it does nothing. It is useful in the middle of a long uninterruptible stretch, at a point where stopping is safe. The interruption it raises names the current fiber; the fibers that sent the interrupt are added to the cause when the surrounding uninterruptible region ends.

## Who Interrupted This Fiber?

An interrupted fiber does not simply fail with "interrupted". It fails with a `Cause` containing `Cause.Interrupt(fiberId, trace)`, where `fiberId` identifies the fiber that *asked* for the interruption. `Cause#interruptors` collects those ids, and `Cause#isInterrupted` and `Cause#isInterruptedOnly` answer whether interruption was involved at all and whether it was the only thing that went wrong.

Reading the interruptor out of an interrupted fiber's `Exit` confirms who is responsible:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    for {
      selfId  <- ZIO.fiberId
      started <- Promise.make[Nothing, Unit]
      fiber   <- (started.succeed(()) *> ZIO.never).fork
      _       <- started.await
      exit    <- fiber.interrupt
      _ <- exit.foldExit(
             cause =>
               ZIO.debug(s"interruptors: ${cause.interruptors}") *>
                 ZIO.debug(s"that includes us: ${cause.interruptors.contains(selfId)}"),
             _ => ZIO.debug("the fiber completed normally")
           )
    } yield ()
}
```

The interruptor is whichever fiber invokes `Fiber#interrupt`, which here is the main fiber. Its id is a random number that differs on every run:

```
interruptors: Set(Runtime(1248866842,...))
that includes us: true
```

More than one fiber can interrupt the same workflow, and ZIO never drops an interruptor: every fiber that signalled an interrupt appears in the final `Cause`, because new interruption causes are accumulated onto the existing ones rather than replacing them. Each `Cause.Interrupt` names one `FiberId`, and `Cause#interruptors` collects those ids into a set. A `FiberId.Composite`, such as the id of a fiber built with `Fiber#zip`, stays one element of that set; `FiberId#toSet` lists the fibers inside it. Combining two interruption causes keeps both interruptors:

```scala mdoc:compile-only
import zio._

val alice: FiberId = FiberId(1, 0, Trace.empty)
val bob: FiberId   = FiberId(2, 0, Trace.empty)

val cause: Cause[Nothing]  = Cause.interrupt(alice) ++ Cause.interrupt(bob)
val interruptors: Set[FiberId] = cause.interruptors
```

When reading a fiber dump or a failure log, this is the field that answers "who killed this fiber". A `Cause` that contains both a defect and an interruption almost always means the interruption was collateral damage from a parallel operator, which is covered in [Common Pitfalls](common-pitfalls.md#oninterrupt-can-fire-when-your-effect-was-not-the-one-interrupted).

A fiber can also see an interrupt that has not been delivered yet. `ZIO.descriptor` returns the current fiber's `Fiber.Descriptor`, whose `interrupters` field holds the ids of the fibers that sent it an interrupt, for example while the fiber is inside an uninterruptible region; `ZIO.descriptorWith` passes the descriptor to a function, and `ZIO.allowInterrupt` is built on the same field. A long uninterruptible job can read it to stop at a safe point:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    for {
      started <- Promise.make[Nothing, Unit]
      fiber <- ZIO.uninterruptible(
                 started.succeed(()) *> ZIO.sleep(1.second) *>
                   ZIO.descriptor.flatMap(d => ZIO.debug(s"pending interrupt: ${d.interrupters.nonEmpty}"))
               ).fork
      _ <- started.await
      _ <- fiber.interrupt
    } yield ()
}
```

The interrupt arrives during the sleep, so the descriptor reports it before the region ends:

```
pending interrupt: true
```

On the result side, `Cause#interruptOption` returns the `FiberId` of the first interruption in a cause, and `Exit#isInterrupted` and `Exit#isInterruptedOnly` answer the same questions as their `Cause` counterparts directly on an `Exit`. For tests, `Exit.interrupt(fiberId)` builds an interrupted `Exit`, and `Fiber.interruptAs(fiberId)` builds a fiber that has already ended with that interruption.

## Interrupting on Behalf of Another Fiber

`Fiber#interrupt` names the fiber that runs it, which is not always the fiber that decided to interrupt. Suppose a request handler cancels a slow database query and does not want to wait for the cleanup, so it forks the call. The forked fiber now runs `Fiber#interrupt`, so logs and `ZIO#onInterrupt` handlers show the id of a short-lived fiber instead of the id of the request handler.

`Fiber#interruptAs` fixes this. Read the id of the current fiber before forking, and pass it on:

```scala mdoc:compile-only
import zio._

def stopInBackground[E, A](fiber: Fiber[E, A])(cleanUp: Exit[E, A] => UIO[Any]): UIO[Any] =
  ZIO.fiberIdWith { callerId =>
    fiber.interruptAs(callerId).flatMap(cleanUp).forkDaemon
  }
```

The program below cancels the query in three ways, and the query reports whether it was cancelled by the request handler:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  // Stands in for a slow database query that reports who cancelled it
  def query(name: String, handler: FiberId, started: Promise[Nothing, Unit]): UIO[Nothing] =
    (started.succeed(()) *> ZIO.never).onInterrupt { (interruptors: Set[FiberId]) =>
      ZIO.debug(s"$name: cancelled by the request handler: ${interruptors.contains(handler)}")
    }

  def cancel(name: String)(stop: (Fiber[Nothing, Nothing], FiberId) => UIO[Any]): UIO[Unit] =
    for {
      handler <- ZIO.fiberId
      started <- Promise.make[Nothing, Unit]
      fiber   <- query(name, handler, started).fork
      _       <- started.await
      _       <- stop(fiber, handler)
      _       <- fiber.await
    } yield ()

  val cleanUp: UIO[Unit] = ZIO.unit

  def run =
    cancel("interrupt, forked  ")((fiber, _) => (fiber.interrupt *> cleanUp).forkDaemon) *>
      cancel("interruptAs, forked")((fiber, handler) => (fiber.interruptAs(handler) *> cleanUp).forkDaemon) *>
      cancel("interruptFork      ")((fiber, _) => fiber.interruptFork)
}
```

Only the forked `Fiber#interrupt` loses the id of the request handler:

```
interrupt, forked  : cancelled by the request handler: false
interruptAs, forked: cancelled by the request handler: true
interruptFork      : cancelled by the request handler: true
```

`Fiber#interruptFork` keeps the id of its caller, so prefer it when there is nothing to do after the fiber ends. Use `Fiber#interruptAs` in a forked fiber when there is.

In a web server, the id tells us which request cancelled a query. The handler below must answer within one second. When the query is too slow, the handler answers `504 Gateway Timeout` at once, while the query closes its cursor and gives back its slot in the background. The query runs in a daemon fiber, because a handler that forks it with `ZIO#fork` completes only after the query has ended:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  // A slow report query. When it is cancelled, it logs by whom, and closes its cursor
  def query(report: Int): UIO[String] =
    ZIO.sleep(5.seconds).as(s"rows of report $report").onInterrupt { (interruptors: Set[FiberId]) =>
      ZIO.debug(s"query $report: cancelled by ${interruptors.map(_.threadName).mkString(", ")}") *>
        ZIO.sleep(500.millis) *>
        ZIO.debug(s"query $report: cursor closed")
    }

  def cancelInBackground(fiber: Fiber[Nothing, String], report: Int): UIO[Any] =
    ZIO.fiberIdWith { handlerId =>
      (fiber.interruptAs(handlerId) *> ZIO.debug(s"query $report: slot is free again")).forkDaemon
    }

  // Answers within one second, with the report or with an error
  def handle(report: Int): UIO[String] =
    for {
      handlerId <- ZIO.fiberId
      _         <- ZIO.debug(s"GET /reports/$report: handled by ${handlerId.threadName}")
      fiber     <- query(report).forkDaemon
      result    <- fiber.join.timeout(1.second)
      response <- result match {
                    case Some(rows) => ZIO.succeed(s"200 OK, $rows")
                    case None       => cancelInBackground(fiber, report).as("504 Gateway Timeout")
                  }
      _ <- ZIO.debug(s"GET /reports/$report: $response")
    } yield response

  def run =
    ZIO.foreachPar(1 to 2)(handle) *> ZIO.sleep(1.second)
}
```

Two requests arrive at the same time, and both queries are too slow. Each query names the fiber that handled its request:

```
GET /reports/1: handled by zio-fiber-293078687
GET /reports/2: handled by zio-fiber-1186860297
GET /reports/1: 504 Gateway Timeout
GET /reports/2: 504 Gateway Timeout
query 2: cancelled by zio-fiber-1186860297
query 1: cancelled by zio-fiber-293078687
query 1: cursor closed
query 2: cursor closed
query 2: slot is free again
query 1: slot is free again
```

With `fiber.interrupt` instead of `fiber.interruptAs(handlerId)`, the server answers the same, but the ids in the `cancelled by` lines belong to no request:

```
GET /reports/1: handled by zio-fiber-1988400168
GET /reports/2: handled by zio-fiber-800490924
query 1: cancelled by zio-fiber-2136475012
query 2: cancelled by zio-fiber-1564566523
```

This example leaves out one case: a production handler also has to cancel the query when the handler itself is interrupted, for example because the client disconnects.

## Interrupting a Fiber That Has Already Finished

Interrupting a fiber that has already completed is a no-op, not an error. The fiber already holds its `Exit` value, so `Fiber#interrupt` returns that value immediately and does not turn a success into an interruption:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    for {
      fiber <- ZIO.succeed(42).fork
      _     <- fiber.await
      exit  <- fiber.interrupt
      _     <- ZIO.debug(s"exit: $exit")
    } yield ()
}
```

The already-finished fiber reports its original success:

```
exit: Success(42)
```

The same holds for a fiber that is currently winding down. Once a fiber has begun running its finalizers, it cannot be interrupted again, so a second `Fiber#interrupt` does not shorten or abort the cleanup — it simply waits for it like the first one.

## Disconnecting a Fiber

`ZIO#disconnect` runs an effect in its own daemon fiber and waits for that fiber's result, forwarding interruption to it in the background rather than waiting for it. The effect's finalizers still run in full; what changes is that whoever interrupts the *caller* no longer has to wait for them.

That makes it the right tool when a slow finalizer must not stall a race or a timeout:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val slowToClose: UIO[Nothing] =
    ZIO.never.ensuring(ZIO.debug("closing...") *> ZIO.sleep(5.seconds) *> ZIO.debug("closed"))

  def run =
    for {
      result <- slowToClose.disconnect.timeout(1.second)
      _      <- ZIO.debug(s"timed out promptly: ${result.isEmpty}")
      _      <- ZIO.sleep(6.seconds)
    } yield ()
}
```

The timeout is honoured after one second, while the finalizer keeps running on its own fiber (the first two lines appear at about the same moment, in either order):

```
closing...
timed out promptly: true
closed
```

What `ZIO#disconnect` does *not* do is change the interruptibility of the effect it wraps. If the effect is uninterruptible, disconnecting it does not make the interrupt land any sooner, because the interrupt still cannot be delivered. See [Timeouts and Races Do Not Work Inside Uninterruptible Regions](common-pitfalls.md#timeouts-and-races-do-not-work-inside-uninterruptible-regions).
