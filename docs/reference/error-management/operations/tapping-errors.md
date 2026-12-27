---
id: tapping-errors
title: "Tapping Errors"
description: "Inspect ZIO failure values, defects, and Cause graphs as a side effect without altering the error channel, using tapError, tapErrorCause, tapDefect, tapBoth, and tapEither."
keywords:
  - "tapError"
  - "tapErrorCause"
  - "tapErrorTrace"
  - "tapDefect"
  - "tapBoth"
  - "tapEither"
  - "tapSomeError"
  - "onError"
  - "onTermination"
  - "onDoneCause"
  - "error inspection"
---

Like [tapping for success values](../../core/zio/zio.md#tapping) ZIO has several operators for tapping error values. So we can peek into failures or underlying defects or causes:

```scala
trait ZIO[-R, +E, +A] {
  def tapError[R1 <: R, E1 >: E](f: E => ZIO[R1, E1, Any]): ZIO[R1, E1, A]
  def tapErrorCause[R1 <: R, E1 >: E](f: Cause[E] => ZIO[R1, E1, Any]): ZIO[R1, E1, A]
  def tapErrorTrace[R1 <: R, E1 >: E](f: ((E, StackTrace)) => ZIO[R1, E1, Any]): ZIO[R1, E1, A]
  def tapDefect[R1 <: R, E1 >: E](f: Cause[Nothing] => ZIO[R1, E1, Any]): ZIO[R1, E1, A]
  def tapBoth[R1 <: R, E1 >: E](f: E => ZIO[R1, E1, Any], g: A => ZIO[R1, E1, Any]): ZIO[R1, E1, A]
  def tapEither[R1 <: R, E1 >: E](f: Either[E, A] => ZIO[R1, E1, Any]): ZIO[R1, E1, A]
  def tapSomeError[R1 <: R, E1 >: E](f: PartialFunction[E, ZIO[R1, E1, Any]]): ZIO[R1, E1, A]
}
```

When the tap effect succeeds, the original failure or success is kept unchanged. When the tap effect itself fails, its failure replaces the original one.

## `ZIO#tapError`

`ZIO#tapError` runs an effect on the typed failure:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val myApp: ZIO[Any, NumberFormatException, Int] =
    Console.readLine
      .mapAttempt(_.toInt)
      .refineToOrDie[NumberFormatException]
      .tapError { e =>
        ZIO.debug(s"user entered an invalid input: ${e}")
      }

  def run = myApp
}
```

`ZIO#tapSomeError` takes a partial function and runs it only for the failures it matches:

```scala mdoc:compile-only
import zio._

val request: ZIO[Any, String, String] = ZIO.fail("timeout")

val logged: ZIO[Any, String, String] =
  request.tapSomeError { case "timeout" =>
    ZIO.logWarning("request timed out")
  }
```

## `ZIO#tapErrorCause` and `ZIO#tapDefect`

`ZIO#tapError` does not run when the effect dies. To also see defects, use `ZIO#tapErrorCause`, which receives the full `Cause`, or `ZIO#tapDefect`, which runs only when the cause contains a defect and receives only the `Die` parts of it:

```scala mdoc:compile-only
import zio._

val effect: ZIO[Any, String, Int] =
  ZIO.die(new IllegalStateException("disk unavailable"))

val withCause: ZIO[Any, String, Int] =
  effect.tapErrorCause(cause => ZIO.logErrorCause("effect failed", cause))

val withDefect: ZIO[Any, String, Int] =
  effect.tapDefect(defect => ZIO.logErrorCause("effect died", defect))
```

## `ZIO#tapBoth` and `ZIO#tapEither`

`ZIO#tapBoth` takes one function for the typed failure and one for the success value. `ZIO#tapEither` takes a single function that receives the result as an `Either`:

```scala mdoc:compile-only
import zio._

val parsed: ZIO[Any, Throwable, Int] =
  ZIO.attempt("42".toInt)

val withBoth: ZIO[Any, Throwable, Int] =
  parsed.tapBoth(
    e => ZIO.logError(s"parse failed: $e"),
    n => ZIO.logInfo(s"parsed $n")
  )

val withEither: ZIO[Any, Throwable, Int] =
  parsed.tapEither(result => ZIO.logInfo(s"parse result: $result"))
```

Like `ZIO#tapError`, both operators see typed failures only; they do not run when the effect dies.

## Running Cleanup on Failure

A tap is an error handler: it runs inside the effect, its own failure replaces the original one, and, like `ZIO#catchAllCause`, it does not run when another fiber interrupts the effect. To run cleanup whenever the effect ends badly, interruption included, ZIO has finalizers: their cleanup cannot fail with a typed error, and the effect keeps its outcome. They are built on `ZIO#onExit`, so they run uninterruptibly, as [Interruption, Finalizers, and Resource Safety](../../fiber/interruption/interruption-and-finalizers.md#finalizers-always-run-and-run-uninterruptibly) describes:

| Operator            | Cleanup Runs When                                                      | Cleanup Receives                        |
| ------------------- | ---------------------------------------------------------------------- | --------------------------------------- |
| `ZIO#onError`       | The effect fails, dies or is interrupted.                              | The full `Cause[E]`.                    |
| `ZIO#onTermination` | The effect dies or is interrupted, and the cause has no typed failure. | The `Cause[Nothing]`.                   |
| `ZIO#onExit`        | The effect ends in any way.                                            | The `Exit[E, A]`.                       |
| `ZIO#onInterrupt`   | The effect is interrupted, and nothing else.                           | Nothing, or the interrupting fiber ids. |

When the cleanup itself dies after a failure, the returned effect ends with the original cause followed by that defect. The interruption pages describe [`ZIO#onInterrupt`](../../fiber/interruption/interruption-and-finalizers.md#oninterrupt) in detail.

In the following example, `ZIO#onError` removes a partial file when the upload fails for any reason, while the upload keeps its `String` error:

```scala mdoc:compile-only
import zio._

def upload(name: String): ZIO[Any, String, Unit] =
  ZIO.fail(s"disk full while writing $name")

def removePartial(name: String): UIO[Unit] =
  ZIO.debug(s"removing partial $name")

val safeUpload: ZIO[Any, String, Unit] =
  upload("report.csv").onError(cause =>
    ZIO.logErrorCause("upload failed", cause) *> removePartial("report.csv")
  )
```

`ZIO#onDoneCause` takes two hooks, `error` for the `Cause` and `success` for the value, and returns `ZIO[R, Nothing, Unit]`. When the cause holds a typed failure, the returned effect succeeds with `()`, dropping any defect in the same cause. When the cause holds no typed failure, only defects or interruptions, `error` runs and the returned effect then fails with that cause:

```scala mdoc:compile-only
import zio._

val job: ZIO[Any, String, Int] = ZIO.fail("quota exceeded")

val reported: ZIO[Any, Nothing, Unit] =
  job.onDoneCause(
    error = cause => ZIO.logErrorCause("job failed", cause),
    success = n => ZIO.logInfo(s"job produced $n")
  )
```
