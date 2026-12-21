---
id: "handling-errors"
title: "Handling Errors"
description: "Error handling tools for catching, recovering, and retrying ZIO effects with safe fallback strategies and robust error management."
keywords:
  - "Error Handling"
  - "Catching"
  - "Fallback"
  - "Folding"
  - "Retrying"
  - "Recovery"
---

ZIO effects may fail due to foreseen or unforeseen problems. In order to help you build robust applications, ZIO tracks foreseen errors at compile-time, letting you know which effects can fail, and how they can fail. For non-recoverable problems, ZIO gives you full insight into the cause of failures (even if unexpected), preserving all information and automatically logging unhandled errors.

In this section, you will learn about some of the tools ZIO gives you to build applications with robust error management.

```scala mdoc:invisible
import zio._
```

## Either

With the `ZIO#either` method, you can transform an effect that fails into an infallible effect that places both failure and success into Scala's `Either` type. This brings the error from the error channel to the success channel, which is useful because many ZIO operators work on the success channel, not the error channel.

```scala mdoc:silent
val zeither: ZIO[Any, Nothing, Either[String, Nothing]] = 
  ZIO.fail("Uh oh!").either
```

## Catching All Errors

If you want to catch and recover from all types of recoverable errors and effectfully attempt recovery, then you can use the `catchAll` method, which lets you specify an error handler that returns the effect to execute in the event of an error:

```scala mdoc:invisible
import java.io.{ FileNotFoundException, IOException }

def openFile(s: String): ZIO[Any, IOException, Array[Byte]] = 
  ZIO.attempt(???).refineToOrDie[IOException]
```

```scala mdoc:silent
val z: ZIO[Any, IOException, Array[Byte]] = 
  openFile("primary.json").catchAll { error => 
    for {
      _    <- ZIO.logErrorCause("Could not open primary file", Cause.fail(error))
      file <- openFile("backup.json")
    } yield file 
  }
```

In the error handler passed to `catchAll`, you may return an effect with a _different_ error type (perhaps `Nothing`, if the error handler cannot fail), which is then reflected in the type of effect returned by `catchAll`.

## Catching Some Errors

If you want to catch and recover from only some types of recoverable errors and effectfully attempt recovery, then you can use the `catchSome` method:

```scala mdoc:silent
val data: ZIO[Any, IOException, Array[Byte]] = 
  openFile("primary.data").catchSome {
    case _ : FileNotFoundException => 
      openFile("backup.data")
  }
```

Unlike `catchAll`, `catchSome` cannot reduce or eliminate the error type, although it can widen the error type to a broader class of errors.

## Fallback

You can try one effect or if it fails, try another effect with the `ZIO#orElse` combinator. The fallback runs when the first effect fails with an error of its error type; it does not run when the first effect dies with a defect (see [Failures and Defects](#failures-and-defects) below):

```scala mdoc:silent
val primaryOrBackupData: ZIO[Any, IOException, Array[Byte]] = 
  openFile("primary.data").orElse(openFile("backup.data"))
```

## Folding

In the Scala standard library, the data types `Option` and `Either` have a `fold` method, which lets you handle both failure and success cases at the same time.

In a similar fashion, `ZIO` effects also have several methods that allow you to handle both failure and success at the same time.

The first fold method, `fold`, lets you separately convert both failure and success into some common type:

```scala mdoc:silent
lazy val DefaultData: Array[Byte] = Array(0, 0)

val primaryOrDefaultData: ZIO[Any, Nothing, Array[Byte]] = 
  openFile("primary.data").fold(
    _    => DefaultData, // Failure case
    data => data)        // Success case
```

The second fold method, `foldZIO`, lets you separately handle both failure and success by specifying effects that will be executed in each respective case:

```scala mdoc:silent
val primaryOrSecondaryData: ZIO[Any, IOException, Array[Byte]] = 
  openFile("primary.data").foldZIO(
    _    => openFile("secondary.data"), // Error handler
    data => ZIO.succeed(data))          // Success handler
```

The `foldZIO` method is almost the most powerful error recovery method in ZIO, with only `foldCauseZIO` being more powerful, because it also sees defects and interruption. Many other operators are built on these two methods: `ZIO#either`, for example, is `foldZIO` with handlers that put the error in a `Left` and the value in a `Right`.

In the following additional example, `foldZIO` is used to handle both the failure and the success of the `readUrls` method:

```scala mdoc:invisible
sealed trait Content

object Content {
  case class NoContent(t: Throwable) extends Content
  case class OkContent(s: String)    extends Content
}

def readUrls(file: String): Task[List[String]]     = ZIO.succeed("Hello" :: Nil)
def fetchContent(urls: List[String]): UIO[Content] = ZIO.succeed(Content.OkContent("Roger"))
```
```scala mdoc:silent
val urls: ZIO[Any, Nothing, Content] =
  readUrls("urls.json").foldZIO(
    error   => ZIO.succeed(Content.NoContent(error)), 
    success => fetchContent(success)
  )
```

## Retrying

In order to deal with transient errors, which are the norm when interacting with external cloud systems, ZIO provides very powerful retry mechanisms.

One of these mechanisms is the `ZIO#retry` method, which takes a `Schedule`, and returns a new effect that will retry the original effect if it fails, according to the specified schedule. `Schedule.recurs(5)` allows five retries, so the original effect runs at most six times; if the last attempt also fails, the retried effect fails with that error:

```scala mdoc:silent
val retriedOpenFile: ZIO[Any, IOException, Array[Byte]] = 
  openFile("primary.data")
      .retry(Schedule.recurs(5))
```

The next most powerful function is `ZIO#retryOrElse`, which allows specification of a fallback to use if the effect does not succeed with the specified policy. The fallback receives the last error and the last output of the schedule, which for `Schedule.recurs` is the number of retries so far:

```scala mdoc:silent
val retryOrElseOpenFile: ZIO[Any, IOException, Array[Byte]] = 
  openFile("primary.data")
      .retryOrElse(Schedule.recurs(5), (_: IOException, _: Long) => ZIO.succeed(DefaultData))
```

For more information on how to build schedules, see the documentation on [Schedule](../reference/schedule/index.md).

## Failures and Defects

ZIO separates two kinds of errors. A _failure_ is an expected error, such as a missing file or a refused connection: it has the type `E` of `ZIO[R, E, A]`, and the operators on this page handle it. A _defect_ is an unexpected error that the code does not plan to recover from, such as a bug that throws an exception inside `ZIO.succeed`: it does not appear in the type `E`, and `catchAll`, `orElse`, `either`, `fold` and `retry` do not see it.

`ZIO.die` creates an effect that dies with a defect, and `ZIO#orDie` turns the failures of an effect whose error type is a `Throwable` into defects, which removes them from the error type:

```scala mdoc:silent
val boom: UIO[Nothing] =
  ZIO.die(new IllegalStateException("unreachable state"))

val primaryOrDie: UIO[Array[Byte]] =
  openFile("primary.data").orDie
```

Use `ZIO#orDie` when a failure means the program cannot continue in any useful way, for example a missing configuration file at startup. `ZIO#catchAllCause` and `ZIO#foldCauseZIO` see both failures and defects, through the [`Cause`](../reference/core/cause.md) data type.

For the full error model (failures, defects, fatal errors, and `Cause`), see [Error Management](../reference/error-management/index.md).

## Next Steps

If you are comfortable with basic error handling, including applying simple retry logic to effects, the next step is to learn about safe [resource handling](handling-resources.md).
