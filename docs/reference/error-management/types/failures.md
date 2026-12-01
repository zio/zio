---
id: failures
title: Failures
description: "Model expected typed errors in ZIO using ZIO.fail, including custom domain error types for better error handling and type safety."
keywords:
  - "ZIO.fail Constructor"
  - "Typed Errors"
  - "Expected Errors"
  - "Domain Errors"
  - "Error Type Parameter"
  - "User-defined Exceptions"
  - "Error Handling"
  - "ZIO.failCause"
  - "ZIO.refailCause"
  - "ZIO.fromEitherCause"
---

When writing ZIO application, we can model a failure, using the `ZIO.fail` constructor:

```scala
object ZIO {
  def fail[E](error: => E): IO[E, Nothing]
}
```

Let's try to model some failures using this constructor:

```scala mdoc:silent
import zio._

val f1: ZIO[Any, String, Nothing] = ZIO.fail("Oh uh!")
val f2: ZIO[Any, String, Int]     = ZIO.succeed(5) *> ZIO.fail("Oh uh!")
```

Now, let's try to run a failing effect and see what happens:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run = ZIO.succeed(5) *> ZIO.fail("Oh uh!")
}
```

This will crash the application and print the following stack trace:

```scala
timestamp=2022-03-08T17:55:50.002161369Z level=ERROR thread=#zio-fiber-0 message="Exception in thread "zio-fiber-2" java.lang.String: Oh uh!
	at <empty>.MainApp.run(MainApp.scala:4)"
```

We can also model a failure using `Exception`:

```scala
val f3: ZIO[Any, Exception, Nothing] =
  ZIO.fail(new Exception("Oh uh!"))
```

Or using user-defined failure types (domain errors):

```scala mdoc:compile-only
import zio._

case class NegativeNumberException(msg: String) extends Exception(msg)

def validateNonNegative(input: Int): ZIO[Any, NegativeNumberException, Int] =
  if (input < 0)
    ZIO.fail(NegativeNumberException(s"entered negative number: $input"))
  else
    ZIO.succeed(input)
```

In the above examples, we can see that the type of the `validateNonNegative` function is `ZIO[Any, NegativeNumberException, Int]`. It means this is an exceptional effect, which may fail with the type of `NegativeNumberException`.

The `ZIO.fail` constructor is somehow the moral equivalent of `throw` for pure codes. We will discuss this [further](../declarative.md).

## Failing From a `Cause`, an `Either` or an `Option`

`ZIO.fail` takes a single error value. When the error already exists as a `Cause`, an `Either` or an `Option`, these constructors build the failing effect from it:

| Constructor                                               | Input                 | The Effect Fails With                                                                        |
| --------------------------------------------------------- | --------------------- | -------------------------------------------------------------------------------------------- |
| `ZIO.failCause`                                           | `Cause[E]`            | The cause, with the current stack trace, log spans and log annotations added.                |
| `ZIO.refailCause`                                         | `Cause[E]`            | The cause as it is, the same as `Exit.failCause`.                                            |
| `ZIO.fromEither`                                          | `Either[E, A]`        | The `Left` value.                                                                            |
| `ZIO.fromEitherCause`                                     | `Either[Cause[E], A]` | The cause in the `Left`.                                                                     |
| `ZIO.fromOption`                                          | `Option[A]`           | `None`, when the option is empty.                                                            |
| `ZIO.getOrFail`, `ZIO.getOrFailUnit`, `ZIO.getOrFailWith` | `Option[A]`           | A `NoSuchElementException`, `()`, or the given error, when the option is empty.              |
| `ZIO.noneOrFail`, `ZIO.noneOrFailWith`                    | `Option[E]`           | The value in the option, or the error a function makes from it, when the option is a `Some`. |

The [`Option`](../../core/zio/zio.md#option) and [`Either`](../../core/zio/zio.md#either) sections of the `ZIO` page show the `Option` and `Either` constructors with examples.

A handler that receives a `Cause` and fails with it again uses `ZIO.refailCause`, so the cause keeps the trace it already has. `ZIO.fromEitherCause` turns an `Either` whose `Left` holds a `Cause` into an effect:

```scala mdoc:compile-only
import zio._

val loadConfig: ZIO[Any, String, Int] = ZIO.fail("config not found")

val logged: ZIO[Any, String, Int] =
  loadConfig.catchAllCause { cause =>
    ZIO.logErrorCause("loading the config failed", cause) *> ZIO.refailCause(cause)
  }

def parse(input: String): Either[Cause[String], Int] =
  input.toIntOption.toRight(Cause.fail(s"not a number: $input"))

val parsed: ZIO[Any, String, Int] = ZIO.fromEitherCause(parse("42"))
```
