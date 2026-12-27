---
id: interruption-and-finalizers
title: "Interruption, Finalizers, and Resource Safety"
sidebar_label: "Finalizers and Resource Safety"
description: "How ZIO guarantees resource safety under interruption: ensuring, onExit and onInterrupt finalizers, the acquireReleaseWith contract, why interruption is not a typed error, and interrupting asynchronous effects."
keywords:
  - "ensuring"
  - "onExit"
  - "onInterrupt"
  - "acquireReleaseWith"
  - "Scope"
  - "Resource Safety"
  - "catchAllCause"
  - "asyncInterrupt"
---

import ThemedImage from '@theme/ThemedImage';

Interruption is only safe because of what happens on the way out. A fiber that is interrupted does not vanish: it unwinds, running every finalizer that was installed along the way, and it runs them in a region where interruption cannot be delivered. This page covers the operators that install those finalizers, the contract `ZIO.acquireReleaseWith` builds from them, and the two places where interruption interacts with the error channel and with callback-based APIs.

## Finalizers Always Run, and Run Uninterruptibly

`ZIO#ensuring` attaches a finalizer that runs on every exit — success, typed failure, defect, or interruption. `ZIO#onExit` is the same operator, except that it hands the `Exit` value to the finalizer, so the cleanup can branch on how the effect ends.

`ZIO#onExit` is built on `ZIO.uninterruptibleMask`, and `ZIO#ensuring` is built on `ZIO#onExit`. The effect itself is `restore`d so that it stays as interruptible as its caller made it, while the finalizer runs in the surrounding uninterruptible region. A finalizer therefore cannot be interrupted away, which is what allows ZIO to promise that cleanup happens even when the interrupt arrives in the middle of the work:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    for {
      started <- Promise.make[Nothing, Unit]
      fiber <- (started.succeed(()) *> ZIO.never)
                 .onExit(exit => ZIO.debug(s"finalizer sees: $exit"))
                 .fork
      _ <- started.await
      _ <- fiber.interrupt
    } yield ()
}
```

The finalizer receives the interrupted `Exit` and runs to completion before `Fiber#interrupt` returns:

```
finalizer sees: Failure(Interrupt(Runtime(522231216,...),Stack trace for thread "zio-fiber-1348226817":
	at ...))
```

The `FiberId` inside `Interrupt` is the fiber that sent the interrupt, here the main fiber, while the stack trace names the interrupted fiber. Fiber ids are random numbers, so they differ on every run.

A finalizer that itself takes a long time therefore delays the fiber's death, and with it every caller waiting on `Fiber#interrupt`. Keep finalizers short, and use `ZIO#disconnect` when a slow cleanup must not hold up a race or a timeout.

## `onInterrupt`

`ZIO#onInterrupt` installs a finalizer that runs only when the effect ends because of interruption. It builds on `ZIO#onExit`, and its condition is `Cause#isInterruptedOnly` — the finalizer fires when the cause consists of interruption and nothing else.

Comparing it with `ZIO#ensuring` on both paths makes the difference concrete:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def instrument[A](label: String)(effect: UIO[A]): UIO[A] =
    effect
      .onInterrupt(ZIO.debug(s"$label: onInterrupt"))
      .ensuring(ZIO.debug(s"$label: ensuring"))

  def run =
    for {
      _       <- instrument("completed")(ZIO.unit)
      started <- Promise.make[Nothing, Unit]
      fiber   <- instrument("interrupted")(started.succeed(()) *> ZIO.never).fork
      _       <- started.await
      _       <- fiber.interrupt
    } yield ()
}
```

The `ZIO#ensuring` finalizer fires on both paths; the `ZIO#onInterrupt` finalizer fires only on the interrupted one:

```
completed: ensuring
interrupted: onInterrupt
interrupted: ensuring
```

`ZIO#onInterrupt` also has an overload whose finalizer receives the `Set[FiberId]` of the fibers that requested the interruption, which is useful for logging who tore the workflow down.

:::warning[`onInterrupt` is about the cause, not about the interruptor]
`ZIO#onInterrupt` fires whenever the effect's cause is interruption, including when the effect was interrupted as collateral damage from a sibling failing in a parallel operator. It does not mean "somebody deliberately cancelled *this* effect". See [Common Pitfalls](common-pitfalls.md#oninterrupt-can-fire-when-your-effect-was-not-the-one-interrupted).
:::

## `acquireReleaseWith` and `Scope`

`ZIO.acquireReleaseWith` is the operator that makes resource acquisition safe under interruption, and it does so by placing three regions for us:

1. **`acquire` runs uninterruptibly.** An interrupt cannot land between "the resource was opened" and "the release finalizer was registered", which is the window in which a resource would leak.
2. **`use` runs interruptibly** — more precisely, it is `restore`d to whatever interruptibility the caller had. This is the part we want to be able to cancel.
3. **`release` runs uninterruptibly.** It runs whether `use` succeeded, failed, died, or was interrupted, and it cannot itself be interrupted away.

<ThemedImage
  alt="Three bands, top to bottom. acquire runs uninterruptibly. When it succeeds with r, use(r) runs, as interruptible as the caller was. However use ends, release(r) runs uninterruptibly, and the result is the Exit of use. If acquire fails or dies, release never runs. An interrupt during acquire waits; then use is skipped and release still runs. If release dies, the result fails with that defect too."
  sources={{
    light: '/img/acquire-release-regions-light.svg',
    dark: '/img/acquire-release-regions-dark.svg',
  }}
/>

`ZIO.acquireReleaseWith` runs `acquire` and `release` uninterruptibly, and runs `release` however `use` ends.

Interrupting a fiber in the middle of `use` therefore still releases the resource:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    for {
      started <- Promise.make[Nothing, Unit]
      fiber <- ZIO
                 .acquireReleaseWith(ZIO.debug("acquire").as("resource"))(_ => ZIO.debug("release")) { _ =>
                   started.succeed(()) *> ZIO.debug("use") *> ZIO.never
                 }
                 .fork
      _ <- started.await
      _ <- fiber.interrupt
      _ <- ZIO.debug("interrupt returned")
    } yield ()
}
```

The release action runs before the interrupt is reported to the caller:

```
acquire
use
release
interrupt returned
```

`ZIO.acquireRelease` and `Scope` give the same three-part contract with the lifetime detached from a single `use` block, and finalizers added to a `Scope` are released in reverse order when the scope closes. The [Resource Management](../../resource/index.md#acquire-release) page documents those APIs from the resource-safety side; what matters here is that every one of them is already correct with respect to interruption, so hand-written `ZIO.uninterruptibleMask` code is rarely needed in application code.

A few variants change which exits trigger the cleanup, what the cleanup receives, or whether the acquisition can be interrupted:

| Operator                              | Cleanup Runs When                                                    | Interruption and Arguments                                                      |
| ------------------------------------- | -------------------------------------------------------------------- | ------------------------------------------------------------------------------- |
| `ZIO#onError`                         | The effect fails, dies or is interrupted.                            | The finalizer receives the full `Cause`.                                        |
| `ZIO#onTermination`                   | The effect dies or is interrupted, and the cause has no typed error. | The finalizer receives the `Cause`.                                             |
| `ZIO.acquireReleaseExitWith`          | `use` ends in any way.                                               | Same three regions as `ZIO.acquireReleaseWith`; `release` also gets the `Exit`. |
| `ZIO.acquireReleaseExit`              | The `Scope` closes.                                                  | `acquire` is uninterruptible; `release` gets the scope's `Exit`.                |
| `ZIO.acquireReleaseInterruptible`     | The `Scope` closes, even when `acquire` failed or was interrupted.   | `acquire` is interruptible; `release` does not get the resource.                |
| `ZIO.acquireReleaseInterruptibleExit` | Same as `ZIO.acquireReleaseInterruptible`.                           | Same, and `release` gets the scope's `Exit`.                                    |

`ZIO.acquireReleaseInterruptible` fits an acquisition that can take long, such as waiting for a connection: the wait can be interrupted, and because `acquire` may stop halfway, `release` has to find out for itself what to clean up, for example from a `Ref` that `acquire` updates.

## Interruption Is Not a Typed Error

The error channel `E` of `ZIO[R, E, A]` models expected failures. Interruption is not one of them, so `ZIO#catchAll` and `ZIO#catchSome` never see it — they operate on `E`, and an interrupted effect does not fail with an `E` at all. Only the operators that expose the full `Cause` can observe interruption:

```scala mdoc:compile-only
import zio._

val request: IO[String, Int] = ZIO.fail("boom")

// `ZIO#catchAll` only ever sees the typed error channel.
val recovered: UIO[Int] =
  request.catchAll(message => ZIO.debug(s"recovered from $message").as(0))

// `ZIO#catchAllCause` sees the full `Cause`, so it can inspect it (here
// `isInterrupted` is false, because the effect failed with a typed error).
val inspected: UIO[Int] =
  request.catchAllCause(cause => ZIO.debug(s"interrupted: ${cause.isInterrupted}").as(0))
```

An interruption from another fiber never reaches these handlers. When a fiber is interrupted from outside while it is interruptible, the runtime skips every error handler on the way out — `ZIO#catchAllCause`, `ZIO#foldCauseZIO`, `ZIO#sandbox`, `ZIO#orElse` and `ZIO#exit` included — and runs only the finalizers. The handler below is never called:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    for {
      started   <- Promise.make[Nothing, Unit]
      recovered <- Ref.make(false)
      fiber <- (started.succeed(()) *> ZIO.never)
                 .catchAllCause(_ => recovered.set(true))
                 .fork
      _    <- started.await
      _    <- fiber.interrupt
      seen <- recovered.get
      _    <- ZIO.debug(s"handler completed: $seen")
    } yield ()
}
```

The handler never runs, so the flag is still `false` when the interrupt returns:

```
handler completed: false
```

A handler does receive an interruption cause in three cases. When the effect raises the interruption itself with `ZIO.interrupt` (see [Self-Interruption](triggering-interruption.md#self-interruption)), or when it joins an interrupted fiber with `Fiber#join`, the interruption is an ordinary failure: the handler can recover and the fiber keeps running. When the fiber is uninterruptible as the failure reaches the handler, for example a handler installed inside `ZIO.uninterruptibleMask` around a `restore`d effect, the handler runs, but the interrupt still takes effect when the uninterruptible region ends.

The practical rule follows from this: use finalizers such as `ZIO#onExit` and `ZIO#onInterrupt` to *act* on or *log* an interruption from inside the fiber, and read `Cause#isInterrupted` off the fiber's `Exit` — from `Fiber#await` or `Fiber#interrupt` — when a caller needs to distinguish "cancelled" from "failed". The [Typed Errors Guarantees](../../error-management/typed-errors-guarantees.md) page covers the same boundary from the error-management side.

## Joining an Interrupted Fiber

Joining an interrupted fiber fails our fiber with the same interruption cause. Unlike an interruption that comes from outside, this is an ordinary failure, so `ZIO#catchAllCause` can recover from it. If we do not recover, our fiber fails and its finalizers run. So, **ZIO's concurrency model respects brackets even when we _join_ an interrupted fiber**:

```scala mdoc:compile-only
import zio._
import zio.Console._

val myApp =
  (
    for {
      fiber <- printLine("Running a job").delay(1.seconds).forever.fork
      _     <- fiber.interrupt.delay(3.seconds)
      _     <- fiber.join // Joining an interrupted fiber
    } yield ()
  ).ensuring(
    printLine(
      "This finalizer will be executed without occurring any deadlock"
    ).orDie
  )
```

## Interrupting Asynchronous Effects

A fiber that is parked on a callback-based API is suspended, which makes it a natural place to deliver an interrupt. What the runtime can do about the *underlying* operation depends on the constructor we choose. `ZIO.async`, `ZIO.asyncMaybe`, `ZIO.asyncZIO` and `ZIO.asyncInterrupt` all appear with their signatures on the [ZIO data type](../../core/zio/zio.md#asynchronous) page; the difference that matters for interruption is whether the registration function can hand the runtime a canceler.

With `ZIO.async`, it cannot. Interrupting a fiber parked in `ZIO.async` unparks the fiber and unwinds it promptly, but nothing tells the third-party API to stop, so its callback may still fire later into a fiber that no longer exists. `ZIO.never` is exactly this: an async suspension with no canceler, which is why a fiber blocked on `ZIO.never` is interrupted immediately and cleanly.

`ZIO.asyncInterrupt` closes that gap. Its registration function returns an `Either`: a `Right` carries a result that was available synchronously, while a `Left` carries a canceler effect that the runtime runs when the fiber is interrupted while parked.

Both behaviours apply to a fiber that is interruptible when it parks. Inside an uninterruptible region, an interrupt does not wake a parked fiber and the canceler is not run: the fiber stays parked until the callback fires, and the interrupt takes effect when the region ends.

Wrapping a subscription-style API with `ZIO.asyncInterrupt` starts from two small interfaces:

```scala mdoc:silent
import zio._

trait Subscription {
  def cancel(): Unit
}

trait Feed {
  def subscribe(onEvent: String => Unit): Subscription
}
```

The canceler in the `Left` unsubscribes, so an interrupted fiber leaves no dangling registration behind:

```scala mdoc:compile-only
import zio._

def nextEvent(feed: Feed): UIO[String] =
  ZIO.asyncInterrupt[Any, Nothing, String] { callback =>
    val subscription = feed.subscribe(event => callback(ZIO.succeed(event)))
    Left(ZIO.succeed(subscription.cancel()))
  }
```

Prefer an effect for the canceler, as above, over a pure `Exit` value such as `Left(Exit.unit)`. With a pure `Exit` value, interruption stays disabled after the canceler runs — see [Canceler Shape in `ZIO.asyncInterrupt`](common-pitfalls.md#canceler-shape-in-zioasyncinterrupt).

## Interrupting Futures and Promises

Two more async constructors follow the same rules. `ZIO.asyncZIO` runs its registration effect in a child fiber, so interrupting the waiting fiber also interrupts the registration; `ZIO.asyncInterruptUnsafe` is the variant of `ZIO.asyncInterrupt` that gives the registration function an `Unsafe` value.

A Scala `Future` cannot be stopped from outside, so the converters differ in what interruption does to the computation behind it:

| Operator                                   | What Interruption Does                                                                                   |
| ------------------------------------------ | -------------------------------------------------------------------------------------------------------- |
| `ZIO.fromFuture` over a plain `Future`     | Stops waiting at once; the `Future` keeps running.                                                       |
| `ZIO.fromFuture` over a `CancelableFuture` | Cancels it, and the interruption completes when the cancellation does.                                   |
| `ZIO.fromFutureInterrupt`                  | Stops the `Future` before its next step on the given `ExecutionContext`; waits for the running step.     |
| `Fiber.fromFuture`                         | `Fiber#interrupt` cancels a `CancelableFuture`, and waits for a plain `Future` to complete.              |
| `ZIO#toFuture`                             | Returns a `CancelableFuture`, whose `CancelableFuture#cancel` interrupts the fiber that runs the effect. |

`ZIO.fromFuture` over a plain `Future` that has not completed yet is subject to [zio/zio#11115](https://github.com/zio/zio/issues/11115); see [Canceler Shape in `ZIO.asyncInterrupt`](common-pitfalls.md#canceler-shape-in-zioasyncinterrupt).

A ZIO `Promise` can also end in interruption. `Promise#interrupt` completes the promise with an interruption by the calling fiber, and `Promise#interruptAs` with an interruption by a given `FiberId`; every fiber that awaits the promise, now or later, then fails with that interruption. Both return `false` when the promise is already completed. In the other direction, `ZIO#intoPromise` completes a promise with the result of an effect, and when the effect is interrupted, it interrupts the promise:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    for {
      started <- Promise.make[Nothing, Unit]
      result  <- Promise.make[Nothing, Int]
      fiber   <- (started.succeed(()) *> ZIO.never).intoPromise(result).fork
      _       <- started.await
      _       <- fiber.interrupt
      exit    <- result.await.exit
      _       <- ZIO.debug(s"promise interrupted: ${exit.isInterrupted}")
    } yield ()
}
```

The promise reports the interruption to the fiber that awaits it:

```
promise interrupted: true
```
