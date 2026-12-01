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
