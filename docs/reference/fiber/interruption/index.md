---
id: index
title: "Introduction to ZIO's Interruption Model"
sidebar_label: "Interruption Model"
description: "Guide to ZIO's asynchronous interruption model: when fibers get interrupted, how interruptible and uninterruptible regions work, how finalizers and resource safety survive interruption, and how interruption is attributed in the resulting Cause."
keywords:
  - "Fiber Interruption"
  - "Asynchronous Interruption"
  - "Uninterruptible Regions"
  - "uninterruptibleMask"
  - "Finalizers"
  - "Resource Safety"
  - "Timeout"
  - "Race"
  - "Blocking Operations"
  - "Child Fibers"
  - "Cause"
---

import ThemedImage from '@theme/ThemedImage';

While developing concurrent applications, there are several cases that we need to _interrupt_ the execution of other fibers, for example:

1. A parent [Fiber](../fiber/index.md) might start some child fibers to perform a task, and later the parent might decide that it doesn't need the result of some or all of the child fibers.
2. Two or more fibers start a race with each other. The fiber whose result is computed first wins and all other fibers are no longer needed so they should be interrupted.
3. In interactive applications, a user may want to stop some already running tasks, such as clicking on the "stop" button to prevent downloading more files.
4. Computations that run longer than expected should be aborted by using timeout operations.
5. When we have an application that perform compute-intensive tasks based on the user inputs, if the user changes the input we should cancel the current task and perform another one.

## Polling vs. Asynchronous Interruption

A simple and naive way to implement fiber interruption is to provide a mechanism for one fiber to _kill/terminate_ another fiber. This is not a correct solution because if the target fiber is in the middle of changing a shared state it leads to an inconsistent state. So this solution doesn't guarantee to leave the shared mutable state internally consistent.

Other than the very simple kill solution, there are two popular valid solutions to this problem:

  1. **Semi-asynchronous Interruption (Polling for Interruption)**— Imperative languages such as Java often use polling to implement a semi-asynchronous signaling mechanism. In this model, a fiber sends a request for interruption of other fiber. The target fiber keeps polling the interrupt status, and based on the interrupt status will find out that whether there is an interruption request from other fibers. If so, it should terminate itself as soon as possible.

  Using this solution, the fiber itself takes care of critical sections. So while a fiber is in the middle of a critical section, if it receives an interruption request it should ignore the interruption and postpone the delivery of interruption during the critical section.

  The drawback of this solution is that, if the programmer forgets to poll regularly enough, then the target fiber becomes unresponsive and causes deadlocks. Another problem is that polling a global flag is not a functional operation and doesn't fit with ZIO's paradigm.

  2. **Asynchronous Interruption**— In asynchronous interruption, a fiber is allowed to terminate another fiber. So the target fiber is not responsible for polling the status, instead in critical sections the target fiber disables the interruptibility of these regions. This is a purely-functional solution and doesn't require polling a global state. ZIO uses this solution for its interruption model. It is a fully asynchronous signalling mechanism.

  This mechanism doesn't have the drawback of forgetting to poll regularly and also it's fully compatible with the functional paradigm because in a purely-functional computation, we can abort the computation at any point, except for critical sections.

ZIO deliberately has no notion of _pausing_ a fiber. Stopping a fiber always means unwinding it: the fiber's finalizers run and the fiber dies. A "freeze and resume later" operation was considered and rejected, because a paused fiber holds resources whose finalizers might never run if nobody resumes it. Conflating "stop this fiber" with "run this fiber's finalizers and let it die" is what makes resource safety under interruption mechanical rather than a matter of discipline.

## The Interruption Model in One Page

The rest of this documentation builds on five invariants. If you only remember one section, remember this one.

- **Interruption is delivered asynchronously, between steps.** A fiber does not poll. An interruptible fiber checks for a pending interrupt before each step of its run loop and stops at the next step. The body of a single `ZIO.succeed` or `ZIO.attempt` always runs to its end.
- **Inside an uninterruptible region an interrupt is recorded and deferred, never discarded.** It fires the moment the region ends. If the region never ends, the interrupt never fires — see [Interruptible and Uninterruptible Regions](interruptible-regions.md).
- **Finalizers always run, and they run uninterruptibly.** `ZIO#ensuring`, `ZIO#onExit`, `ZIO#onInterrupt` and `ZIO.acquireReleaseWith` cannot themselves be interrupted away — see [Interruption, Finalizers, and Resource Safety](interruption-and-finalizers.md).
- **Interruption is not a typed error.** `ZIO#catchAll` never sees it. When a fiber is interrupted from outside while it is interruptible, error handlers such as `ZIO#catchAllCause`, `ZIO#foldCauseZIO` and `ZIO#sandbox` do not run either; only finalizers run, and the caller reads the interruption from the fiber's `Exit` — see [Interruption Is Not a Typed Error](interruption-and-finalizers.md#interruption-is-not-a-typed-error).
- **`Fiber#interrupt` does not return until the target has finished running all of its finalizers.** That is what makes interruption safe, and it is also why an interrupt can appear to hang — see [Interrupting Fibers](triggering-interruption.md).

<ThemedImage
  alt="Two lanes, the caller fiber on the left and the target fiber on the right. The caller's fiber.interrupt sends the signal to the target and waits. The target signals its children at once, stops before its next step, then runs its finalizers and waits for its children. Then the target's Exit goes back to the caller, and interrupt returns it."
  sources={{
    light: '/img/fiber-interruption-light.svg',
    dark: '/img/fiber-interruption-dark.svg',
  }}
/>

`Fiber#interrupt` signals the target, then waits until the target has stopped, run its finalizers and seen its children end.

## When Does a Fiber Get Interrupted?

A fiber is interrupted because some other fiber explicitly asked for it, because ZIO's structured concurrency decided the fiber's work is no longer needed, or because a signal from outside ZIO reached it. The five situations below cover these cases, and each of them is shown in turn.

### Calling `Fiber#interrupt` Explicitly

A fiber can be interrupted by calling [`Fiber#interrupt`](../fiber/index.md#fiber-interruption) on that fiber.

Let's try to make a fiber and then interrupt it:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def task = {
    for {
      fn <- ZIO.fiberId.map(_.threadName)
      _ <- ZIO.debug(s"$fn starts a long running task")
      _ <- ZIO.sleep(1.minute)
      _ <- ZIO.debug("done!")
    } yield ()
  }

  def run =
    for {
      f <-
        task.onInterrupt(
          ZIO.debug(s"Task interrupted while running")
        ).fork
      _ <- f.interrupt
    } yield ()
}
```

Here is the output of running this piece of code, which denotes that the task was interrupted:

```
Task interrupted while running
```

`Fiber#interrupt` returns the target fiber's `Exit` value, and it does not return until the target has finished running every one of its finalizers. When the target's cleanup is slow, the caller waits with it. [Interrupting Fibers](triggering-interruption.md) covers the fire-and-forget alternatives, `Fiber#interruptFork` and `ZIO#disconnect`.

### Interruption of Parallel Effects

When we compose effects in parallel, the combinator is responsible for all of the fibers it started. If either side fails or is interrupted, the other side is interrupted too, so that no fiber outlives the operation that forked it:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def task[R, E, A](name: String)(zio: ZIO[R, E, A]): ZIO[R, E, A] =
    zio.onInterrupt(ZIO.debug(s"the $name task was interrupted"))

  def run = {
    // A fiber that interrupts itself as soon as it starts
    val first = task("first")(ZIO.interrupt)

    // A fiber that never completes on its own
    val second = task("second")(ZIO.never)

    first <&> second
  }
}
```

Running this program prints two lines, in an order that depends on scheduling:

```
the first task was interrupted
the second task was interrupted
```

The `ZIO#zipPar`/`<&>` operator runs both tasks in two parallel fibers. The `first` task interrupts itself, `ZIO#zipPar` interrupts the loser, and `second` — which would otherwise run forever — is torn down. The combinator does not complete until the interrupted side has finished finalizing, which is why the loser's `ZIO#onInterrupt` handler is guaranteed to have run by the time the program exits.

The same rule applies to `ZIO.foreachPar`, `ZIO.collectAllPar`, `ZIO#race` and `ZIO#raceFirst`. `ZIO#raceAll` is the exception: it returns the first success without waiting for the losers to finish, and it runs every input interruptibly. One consequence surprises almost everyone the first time: a healthy branch's `ZIO#onInterrupt` fires when a *sibling* branch dies, because the healthy branch really was interrupted. [Common Pitfalls](common-pitfalls.md#oninterrupt-can-fire-when-your-effect-was-not-the-one-interrupted) explains how to tell the two cases apart.

### Child Fibers Are Scoped to Their Parents

A fiber forked with `ZIO#fork` belongs to the scope of the fiber that forked it. If the parent finishes — normally or by being interrupted — its children are interrupted:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    for {
      fn <- ZIO.fiberId.map(_.threadName)
      _  <- ZIO.debug(s"$fn starts working.")
      child =
        for {
          cfn <- ZIO.fiberId.map(_.threadName)
          _   <- ZIO.debug(s"$cfn starts working by forking from its parent ($fn)")
          _   <- ZIO.never
        } yield ()
      _  <- child.onInterrupt(ZIO.debug("the child task was interrupted")).fork
      _  <- ZIO.sleep(1.second)
      _  <- ZIO.debug(s"$fn finishes its job and is going to exit.")
    } yield ()
}
```

Here is the result of one of the executions of this sample code:

```
zio-fiber-2 starts working.
zio-fiber-7 starts working by forking from its parent (zio-fiber-2)
zio-fiber-2 finishes its job and is going to exit.
the child task was interrupted
```

If the parent has *already* been interrupted at the moment it forks, the child is interrupted at birth and its body may never run at all. That is the usual explanation for "my forked fiber printed nothing".

`ZIO#forkDaemon`, `ZIO#forkScoped` and `ZIO#forkIn` attach the child to a different scope and therefore change this lifetime. The [Lifetime of Child Fibers](../fiber/index.md#lifetime-of-child-fibers) section documents each of them in depth. Note that changing a child's *scope* does not change its *interruptibility*: a fiber forked inside `ZIO.uninterruptible` is born uninterruptible even when it is a daemon.

A parent's lifetime is often longer than we want for its helpers. `ZIO#interruptAllChildren` interrupts every fiber that an effect forked before the effect returns, whether it succeeds or fails, and waits for their finalizers. `ZIO#awaitAllChildren` waits for those fibers to finish instead, and `ZIO#ensuringChildren` passes them to a finalizer of our own:

```scala mdoc:compile-only
import zio._

val helper: UIO[Nothing] =
  ZIO.never.onInterrupt(ZIO.debug("helper interrupted"))

// Succeeds with 42 only after both helpers have been interrupted.
val withHelpers: UIO[Int] =
  (helper.fork *> helper.fork *> ZIO.succeed(42)).interruptAllChildren
```

To stop a collection of fibers that we hold ourselves, `Fiber.interruptAll` sends the interrupt to every fiber first and then waits for each of them, so their finalizers run at the same time rather than one after another. `Fiber.interruptAllAs` does the same on behalf of a given `FiberId`.

### Timeouts and Races

`ZIO#timeout` is a race between the effect and a sleep, so it is interruption in disguise. When the sleep wins, the effect's fiber is interrupted and the result is `None` rather than a failure:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    for {
      result <- ZIO.sleep(5.seconds).as("finished").timeout(1.second)
      _      <- ZIO.debug(s"result: $result")
    } yield ()
}
```

The program prints the timed-out result after one second:

```
result: None
```

Because the loser is interrupted and interruption waits for finalizers, `ZIO#timeout` returns only after the timed-out effect has finished cleaning up. An effect with a slow finalizer therefore overruns its own time bound. Use `ZIO#disconnect` to hand the cleanup to a separate fiber and get a prompt bound:

```scala mdoc:compile-only
import zio._

val promptlyBounded: ZIO[Any, Nothing, Option[Nothing]] =
  ZIO.never
    .ensuring(ZIO.sleep(10.seconds))
    .disconnect
    .timeout(1.second)
```

An effect that is *uninterruptible* cannot be timed out at all, and `ZIO#disconnect` does not change that. This follows from the region rules; see [Common Pitfalls](common-pitfalls.md#timeouts-and-races-do-not-work-inside-uninterruptible-regions).

`ZIO#timeout` has three variants that differ only in what they produce when the time runs out: `ZIO#timeoutFail` fails with a given error, `ZIO#timeoutFailCause` fails with a given `Cause`, and `ZIO#timeoutTo` returns a fallback value and maps a result that arrives in time. Like `ZIO#timeout`, all three wait for the timed-out effect's finalizers. The race operators differ in which result wins and in whether they wait for the losers:

| Operator                     | Result                                                        | Waits for the Losers' Finalizers?                    |
| ---------------------------- | ------------------------------------------------------------- | ---------------------------------------------------- |
| `ZIO#race`                   | The first success; fails only when both sides fail.           | Yes                                                  |
| `ZIO#raceEither`             | The first success, as `Left` or `Right`.                      | Yes                                                  |
| `ZIO#raceFirst`              | The first result, success or failure.                         | Yes                                                  |
| `ZIO#raceAll`, `ZIO.raceAll` | The first success; fails with the last failure when all fail. | No: the losers are interrupted in a background fiber |
| `ZIO.raceFirst`              | The first result, success or failure.                         | No                                                   |
| `ZIO#raceWith`               | Whatever the callbacks return; each callback gets the loser.  | No: it does not interrupt the loser                  |

`ZIO#raceAll`, and with it `ZIO.raceAll` and `ZIO.raceFirst`, also runs every input in an interruptible region, even when the race itself runs inside `ZIO.uninterruptible`. `ZIO#race`, `ZIO#raceEither`, `ZIO#raceFirst` and the timeout operators run their inputs with the caller's interruptibility.

### Application Shutdown and Thread Interrupts

Some interrupts come from outside ZIO. On the JVM, when a `ZIOAppDefault` application receives a shutdown signal such as SIGINT (Ctrl+C), the runtime interrupts the main fiber, so `run` unwinds and its finalizers run; `ZIOApp#gracefulShutdownTimeout` sets how long the process waits for them, as described in [Graceful Shutdown Timeout](../core/zioapp.md#graceful-shutdown-timeout). When `run` ends, the application also interrupts the root fibers that are still running, such as fibers started with `ZIO#forkDaemon`.

Java thread interrupts are translated as well. When a thread that waits in `Runtime#unsafe.run` is interrupted with `Thread#interrupt`, the runtime interrupts the fiber, waits for its finalizers, and then throws `InterruptedException` to the caller. When code inside `ZIO.succeed` throws `InterruptedException`, the fiber ends with a cause that holds both an interruption by `FiberId.None` and the exception as a defect. `ZIO.attempt` and `ZIO.attemptBlocking` turn the same exception into an ordinary typed failure.

## Interruption Operators at a Glance

The operators below are the core interruption operators of `ZIO` and `Fiber`. Follow the link in the last column for the section that explains each group and its related variants.

| Operator                        | Signature (abbreviated)                                             | What It Does                                                                          | Details                                                                  |
| ------------------------------- | ------------------------------------------------------------------- | ------------------------------------------------------------------------------------- | ------------------------------------------------------------------------ |
| `Fiber#interrupt`               | `UIO[Exit[E, A]]`                                                    | Interrupts the fiber as the current fiber, waits for all of its finalizers, returns its `Exit`. | [Interrupting Fibers](triggering-interruption.md#fiberinterrupt)          |
| `Fiber#interruptAs`             | `FiberId => UIO[Exit[E, A]]`                                         | Same, but attributes the interruption to the given `FiberId`.                          | [Interrupting Fibers](triggering-interruption.md#choosing-an-interruption-operator) |
| `Fiber#interruptFork`           | `UIO[Unit]`                                                          | Sends the interrupt signal and returns immediately without waiting.                     | [Interrupting Fibers](triggering-interruption.md#choosing-an-interruption-operator) |
| `Fiber#interruptAsFork`         | `FiberId => UIO[Unit]`                                               | Fire-and-forget interruption attributed to the given `FiberId`.                         | [Interrupting Fibers](triggering-interruption.md#choosing-an-interruption-operator) |
| `ZIO.interrupt`                 | `UIO[Nothing]`                                                       | Fails the current fiber with an interruption cause; `ZIO#catchAllCause` can recover from it. | [Interrupting Fibers](triggering-interruption.md#self-interruption)       |
| `ZIO.interruptAs`               | `FiberId => UIO[Nothing]`                                            | Same as `ZIO.interrupt`, attributed to the given `FiberId`.                             | [Interrupting Fibers](triggering-interruption.md#self-interruption)       |
| `ZIO.allowInterrupt`            | `UIO[Unit]`                                                          | Checks for a pending interrupt and self-interrupts if there is one.                      | [Interrupting Fibers](triggering-interruption.md#self-interruption)       |
| `Fiber.interruptAll`            | `Iterable[Fiber[Any, Any]] => UIO[Unit]`                             | Interrupts every fiber, then waits for all of them; their finalizers run concurrently.  | [Child Fibers](#child-fibers-are-scoped-to-their-parents)                |
| `Fiber.interruptAllAs`          | `FiberId => Iterable[Fiber[Any, Any]] => UIO[Unit]`                  | Same, attributed to the given `FiberId`.                                                | [Child Fibers](#child-fibers-are-scoped-to-their-parents)                |
| `ZIO#interruptAllChildren`      | `ZIO[R, E, A]`                                                       | Interrupts the fibers the effect forked before the effect returns.                      | [Child Fibers](#child-fibers-are-scoped-to-their-parents)                |
| `ZIO#awaitAllChildren`          | `ZIO[R, E, A]`                                                       | Waits for the fibers the effect forked before the effect returns.                       | [Child Fibers](#child-fibers-are-scoped-to-their-parents)                |
| `ZIO#ensuringChildren`          | `(Chunk[Fiber.Runtime[Any, Any]] => URIO[R, Any]) => ZIO[R, E, A]`   | Passes the fibers the effect forked to a finalizer.                                     | [Child Fibers](#child-fibers-are-scoped-to-their-parents)                |
| `ZIO#uninterruptible`           | `ZIO[R, E, A]`                                                       | Runs the effect in a region where interruption is deferred.                             | [Regions](interruptible-regions.md#making-a-region-uninterruptible)       |
| `ZIO#interruptible`             | `ZIO[R, E, A]`                                                       | Runs the effect in an interruptible region, whatever the enclosing region is.            | [Regions](interruptible-regions.md#making-a-region-uninterruptible)       |
| `ZIO.uninterruptible`           | `ZIO[R, E, A] => ZIO[R, E, A]`                                       | Prefix form of `ZIO#uninterruptible`.                                                    | [Regions](interruptible-regions.md#making-a-region-uninterruptible)       |
| `ZIO.interruptible`             | `ZIO[R, E, A] => ZIO[R, E, A]`                                       | Prefix form of `ZIO#interruptible`.                                                      | [Regions](interruptible-regions.md#making-a-region-uninterruptible)       |
| `ZIO#interruptStatus`           | `InterruptStatus => ZIO[R, E, A]`                                    | Runs the effect with the given interruptibility, chosen at runtime.                     | [Regions](interruptible-regions.md#every-fiber-is-interruptible-by-default) |
| `ZIO.uninterruptibleMask`       | `(InterruptibilityRestorer => ZIO[R, E, A]) => ZIO[R, E, A]`         | Uninterruptible region plus a `restore` that returns to the *enclosing* status.          | [Regions](interruptible-regions.md#uninterruptiblemask-and-restore)       |
| `ZIO.interruptibleMask`         | `(InterruptibilityRestorer => ZIO[R, E, A]) => ZIO[R, E, A]`         | The mirror image: interruptible region plus a `restore` to the enclosing status.         | [Regions](interruptible-regions.md#uninterruptiblemask-and-restore)       |
| `ZIO.checkInterruptible`        | `(InterruptStatus => ZIO[R, E, A]) => ZIO[R, E, A]`                  | Reads the current region's interruptibility.                                            | [Regions](interruptible-regions.md#every-fiber-is-interruptible-by-default) |
| `ZIO.InterruptibilityRestorer.make` | `UIO[InterruptibilityRestorer]`                                      | A `restore` function for the current region, usable later in another region.            | [Regions](interruptible-regions.md#uninterruptiblemask-and-restore)      |
| `ZIO#ensuring`                  | `URIO[R, Any] => ZIO[R, E, A]`                                       | Runs a finalizer on every exit, uninterruptibly.                                         | [Finalizers](interruption-and-finalizers.md#finalizers-always-run-and-run-uninterruptibly) |
| `ZIO#onExit`                    | `(Exit[E, A] => URIO[R, Any]) => ZIO[R, E, A]`                       | Like `ZIO#ensuring`, but the finalizer sees the `Exit`.                                  | [Finalizers](interruption-and-finalizers.md#finalizers-always-run-and-run-uninterruptibly) |
| `ZIO#onInterrupt`               | `URIO[R, Any] => ZIO[R, E, A]`                                       | Runs a finalizer only when the cause is purely interruption (`Cause#isInterruptedOnly`).  | [Finalizers](interruption-and-finalizers.md#oninterrupt)                  |
| `ZIO.acquireReleaseWith`        | `acquire => release => use`                                          | Acquire uninterruptibly, use interruptibly, release uninterruptibly.                     | [Finalizers](interruption-and-finalizers.md#acquirereleasewith-and-scope) |
| `ZIO#onError`                   | `(Cause[E] => URIO[R, Any]) => ZIO[R, E, A]`                         | Runs a finalizer on failure, defect or interruption.                                    | [Finalizers](interruption-and-finalizers.md#acquirereleasewith-and-scope) |
| `ZIO#onTermination`             | `(Cause[Nothing] => URIO[R, Any]) => ZIO[R, E, A]`                   | Runs a finalizer on defect or interruption, but not on a typed error.                   | [Finalizers](interruption-and-finalizers.md#acquirereleasewith-and-scope) |
| `ZIO.acquireReleaseExitWith`    | `acquire => (A, Exit) => release => use`                             | Like `ZIO.acquireReleaseWith`; `release` also gets the `Exit` of `use`.                 | [Finalizers](interruption-and-finalizers.md#acquirereleasewith-and-scope) |
| `ZIO.acquireReleaseExit`        | `acquire => ((A, Exit[Any, Any]) => URIO[R, Any]) => ZIO[R with Scope, E, A]` | Scoped resource; `release` gets the `Exit` the scope closes with.                       | [Finalizers](interruption-and-finalizers.md#acquirereleasewith-and-scope) |
| `ZIO.acquireReleaseInterruptible` | `acquire => URIO[R, Any] => ZIO[R with Scope, E, A]`                 | Scoped resource with an interruptible `acquire`; `release` always runs.                 | [Finalizers](interruption-and-finalizers.md#acquirereleasewith-and-scope) |
| `ZIO.acquireReleaseInterruptibleExit` | `acquire => (Exit[Any, Any] => URIO[R, Any]) => ZIO[R with Scope, E, A]` | Same, and `release` gets the scope's `Exit`.                                            | [Finalizers](interruption-and-finalizers.md#acquirereleasewith-and-scope) |
| `ZIO#disconnect`                | `ZIO[R, E, A]`                                                       | Severs the supervision link so the caller need not wait for the effect's finalizers.     | [Interrupting Fibers](triggering-interruption.md#disconnecting-a-fiber)   |
| `ZIO#timeout`                   | `Duration => ZIO[R, E, Option[A]]`                                   | Races against a sleep; interrupts the effect and yields `None` on timeout.               | [Timeouts and Races](#timeouts-and-races)                                 |
| `ZIO#timeoutFail`               | `E => Duration => ZIO[R, E, A]`                                      | Like `ZIO#timeout`, but fails with the given error on timeout.                          | [Timeouts and Races](#timeouts-and-races)                                |
| `ZIO#timeoutFailCause`          | `Cause[E] => Duration => ZIO[R, E, A]`                               | Like `ZIO#timeout`, but fails with the given `Cause` on timeout.                        | [Timeouts and Races](#timeouts-and-races)                                |
| `ZIO#timeoutTo`                 | `B => (A => B) => Duration => ZIO[R, E, B]`                          | Like `ZIO#timeout`, with a fallback value and a mapping of the result.                  | [Timeouts and Races](#timeouts-and-races)                                |
| `ZIO#race`                      | `ZIO[R, E, A] => ZIO[R, E, A]`                                       | First success wins; waits for the loser's finalizers.                                   | [Timeouts and Races](#timeouts-and-races)                                |
| `ZIO#raceEither`                | `ZIO[R, E, B] => ZIO[R, E, Either[A, B]]`                            | Like `ZIO#race`, with the winner as `Left` or `Right`.                                  | [Timeouts and Races](#timeouts-and-races)                                |
| `ZIO#raceFirst`                 | `ZIO[R, E, A] => ZIO[R, E, A]`                                       | First result wins, success or failure; waits for the loser's finalizers.                | [Timeouts and Races](#timeouts-and-races)                                |
| `ZIO#raceAll`                   | `Iterable[ZIO[R, E, A]] => ZIO[R, E, A]`                             | First success wins; does not wait for the losers; inputs run interruptibly.             | [Timeouts and Races](#timeouts-and-races)                                |
| `ZIO.raceAll`                   | `(ZIO[R, E, A], Iterable[ZIO[R, E, A]]) => ZIO[R, E, A]`             | The same as `ZIO#raceAll`.                                                              | [Timeouts and Races](#timeouts-and-races)                                |
| `ZIO.raceFirst`                 | `(ZIO[R, E, A], Iterable[ZIO[R, E, A]]) => ZIO[R, E, A]`             | First result wins, success or failure; does not wait for the losers.                    | [Timeouts and Races](#timeouts-and-races)                                |
| `ZIO#raceWith`                  | `ZIO[R, E1, B] => leftDone => rightDone => ZIO[R, E2, C]`            | Low-level race; the callbacks decide what happens to the loser.                         | [Timeouts and Races](#timeouts-and-races)                                |
| `ZIO.async`                     | `((ZIO[R, E, A] => Unit) => Unit) => ZIO[R, E, A]`                   | Parks the fiber on a callback. Interruptible if parked in an interruptible region; the operation is not cancelled. | [Async Effects](interruption-and-finalizers.md#interrupting-asynchronous-effects) |
| `ZIO.asyncInterrupt`            | `((ZIO[R, E, A] => Unit) => Either[URIO[R, Any], ZIO[R, E, A]]) => ZIO[R, E, A]` | Parks the fiber on a callback; the canceler in the `Left` runs if the fiber is interrupted while parked in an interruptible region. | [Async Effects](interruption-and-finalizers.md#interrupting-asynchronous-effects) |
| `ZIO.never`                     | `UIO[Nothing]`                                                       | An async suspension that never completes; promptly interruptible.                        | [Async Effects](interruption-and-finalizers.md#interrupting-asynchronous-effects) |
| `ZIO.asyncZIO`                  | `((ZIO[R, E, A] => Unit) => ZIO[R, E, Any]) => ZIO[R, E, A]`         | Registers with an effect that runs in a child fiber, interrupted with the waiter.       | [Futures and Promises](interruption-and-finalizers.md#interrupting-futures-and-promises) |
| `ZIO.fromFuture`                | `(ExecutionContext => Future[A]) => Task[A]`                         | Cancels a `CancelableFuture`; stops waiting for a plain `Future`.                       | [Futures and Promises](interruption-and-finalizers.md#interrupting-futures-and-promises) |
| `ZIO.fromFutureInterrupt`       | `(ExecutionContext => Future[A]) => Task[A]`                         | Stops the `Future` between steps on the `ExecutionContext` it passes in.                | [Futures and Promises](interruption-and-finalizers.md#interrupting-futures-and-promises) |
| `Fiber.fromFuture`              | `(=> Future[A]) => Fiber[Throwable, A]`                              | Interrupting it cancels a `CancelableFuture`, or waits for a plain `Future`.            | [Futures and Promises](interruption-and-finalizers.md#interrupting-futures-and-promises) |
| `ZIO#toFuture`                  | `URIO[R, CancelableFuture[A]]`                                       | Runs the effect as a `CancelableFuture`; cancelling it interrupts the fiber.            | [Futures and Promises](interruption-and-finalizers.md#interrupting-futures-and-promises) |
| `Promise#interrupt`             | `UIO[Boolean]`                                                       | Completes the promise with an interruption by the current fiber.                        | [Futures and Promises](interruption-and-finalizers.md#interrupting-futures-and-promises) |
| `Promise#interruptAs`           | `FiberId => UIO[Boolean]`                                            | Completes the promise with an interruption by the given `FiberId`.                      | [Futures and Promises](interruption-and-finalizers.md#interrupting-futures-and-promises) |
| `ZIO#intoPromise`               | `Promise[E, A] => URIO[R, Boolean]`                                  | Completes the promise with the effect's result, interruption included.                  | [Futures and Promises](interruption-and-finalizers.md#interrupting-futures-and-promises) |
| `ZIO.attemptBlockingInterrupt`  | `(=> A) => Task[A]`                                                  | Translates ZIO interruption into `Thread#interrupt`.                                     | [Blocking Operations](blocking-operations.md)                            |
| `ZIO.attemptBlockingCancelable` | `(=> A) => (=> URIO[R, Any]) => RIO[R, A]`                           | Translates ZIO interruption into a custom cancel action.                                 | [Blocking Operations](blocking-operations.md)                            |
| `Cause#isInterrupted`           | `Boolean`                                                            | Whether the cause contains interruption anywhere.                                        | [Who Interrupted This Fiber?](triggering-interruption.md#who-interrupted-this-fiber) |
| `Cause#isInterruptedOnly`       | `Boolean`                                                            | Whether interruption is the *only* thing in the cause.                                   | [Who Interrupted This Fiber?](triggering-interruption.md#who-interrupted-this-fiber) |
| `Cause#interruptors`            | `Set[FiberId]`                                                       | Every fiber that signalled an interrupt to this workflow.                                | [Who Interrupted This Fiber?](triggering-interruption.md#who-interrupted-this-fiber) |
| `Cause#interruptOption`         | `Option[FiberId]`                                                    | The `FiberId` of the first interruption in the cause, if any.                           | [Who Interrupted This Fiber?](triggering-interruption.md#who-interrupted-this-fiber) |
| `Exit#isInterrupted`            | `Boolean`                                                            | Whether the exit is a failure whose cause contains interruption.                        | [Who Interrupted This Fiber?](triggering-interruption.md#who-interrupted-this-fiber) |
| `Exit#isInterruptedOnly`        | `Boolean`                                                            | Whether the exit is a failure whose cause is only interruption.                         | [Who Interrupted This Fiber?](triggering-interruption.md#who-interrupted-this-fiber) |
| `ZIO.descriptor`                | `UIO[Fiber.Descriptor]`                                              | The current fiber's descriptor; `interrupters` lists interrupts not delivered yet.      | [Who Interrupted This Fiber?](triggering-interruption.md#who-interrupted-this-fiber) |
| `FiberId#toSet`                 | `Set[FiberId.Runtime]`                                               | The fiber ids inside a composite `FiberId`.                                             | [Who Interrupted This Fiber?](triggering-interruption.md#who-interrupted-this-fiber) |
| `Exit.interrupt`                | `FiberId => Exit[Nothing, Nothing]`                                  | An `Exit` interrupted by the given fiber.                                               | [Who Interrupted This Fiber?](triggering-interruption.md#who-interrupted-this-fiber) |
| `Fiber.interruptAs`             | `FiberId => Fiber[Nothing, Nothing]`                                 | A fiber that has already ended, interrupted by the given fiber.                         | [Who Interrupted This Fiber?](triggering-interruption.md#who-interrupted-this-fiber) |
| `ZIOApp#gracefulShutdownTimeout` | `Duration`                                                           | How long the app waits for finalizers after a shutdown signal interrupts `run`.         | [Application Shutdown](#application-shutdown-and-thread-interrupts)      |

## See Also

The rest of this section goes into depth on each part of the model:

- [Interruptible and Uninterruptible Regions](interruptible-regions.md) — `ZIO#uninterruptible`, `ZIO.uninterruptibleMask` and what `restore` really restores.
- [Interrupting Fibers](triggering-interruption.md) — `Fiber#interrupt` and its variants, self-interruption, reading the interruptor out of a `Cause`, and `ZIO#disconnect`.
- [Interruption, Finalizers, and Resource Safety](interruption-and-finalizers.md) — `ZIO#ensuring`, `ZIO#onInterrupt`, `ZIO.acquireReleaseWith`, and interrupting asynchronous effects.
- [Interrupting Blocking Operations](blocking-operations.md) — `ZIO.attemptBlockingInterrupt` and `ZIO.attemptBlockingCancelable`.
- [Common Pitfalls](common-pitfalls.md) — the interactions that surprise people, and the shape of a `ZIO.asyncInterrupt` canceler.

Related pages elsewhere in the documentation:

- [Fiber](../fiber/index.md) — fiber lifetimes, forking strategies, and the `Fiber` API.
- [Resource Management](../resource/index.md#acquire-release) — `ZIO.acquireRelease` and `Scope` from the resource-safety side.
- [Typed Errors Guarantees](../error-management/typed-errors-guarantees.md) — why the typed error channel does not model interruption.
