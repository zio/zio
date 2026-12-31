---
id: error-handling
title: "Error Handling"
---

## Recovering from Failure

If we have a stream that may fail, we might need to recover from the failure and run another stream, the `ZStream#orElse` takes another stream, so when the failure occurs it will switch over to the provided stream:

```scala mdoc:invisible
import java.net.URL
import scala.concurrent.TimeoutException
import java.io.{BufferedReader, FileReader, FileInputStream, IOException}
```

```scala mdoc:silent:nest
import zio.stream._

val s1 = ZStream(1, 2, 3) ++ ZStream.fail("Oh! Error!") ++ ZStream(4, 5)
val s2 = ZStream(6, 7, 8)

val stream = s1.orElse(s2)
// Output: 1, 2, 3, 6, 7, 8
```

Another variant of `orElse` is `ZStream#orElseEither`, which distinguishes elements of the two streams using the `Either` data type. Using this operator, the result of the previous example should be `Left(1), Left(2), Left(3), Right(6), Right(7), Right(8)`.

To replace the failure with a fixed value or error instead of a stream, `ZStream#orElseSucceed` emits the given value and ends, and `ZStream#orElseFail` fails with the given error. In both cases the elements emitted before the failure stay in the output.

ZIO stream has `ZStream#catchAll` which is a more powerful version of `ZStream#orElse`. By using `catchAll` we can decide what to do based on the type and value of the failure:

```scala mdoc:silent:nest
val first =
  ZStream(1, 2, 3) ++
    ZStream.fail("Uh Oh!") ++
    ZStream(4, 5) ++
    ZStream.fail("Ouch")

val second = ZStream(6, 7, 8)
val third = ZStream(9, 10, 11)

val stream = first.catchAll {
  case "Uh Oh!" => second
  case "Ouch"   => third
}
// Output: 1, 2, 3, 6, 7, 8
```

After the first failure, `first` does not continue, so the `"Ouch"` case is never used here.

## Recovering from Defects

If we need to recover from all causes of failures including defects we should use the `ZStream#catchAllCause` method:

```scala mdoc:silent:nest
val s1 = ZStream(1, 2, 3) ++ ZStream.dieMessage("Oh! Boom!") ++ ZStream(4, 5)
val s2 = ZStream(7, 8, 9)

val stream = s1.catchAllCause(_ => s2)
// Output: 1, 2, 3, 7, 8, 9
```

## Recovery from Some Errors

If we need to recover from specific failure we should use `ZStream#catchSome`:

```scala mdoc:silent:nest
val s1 = ZStream(1, 2, 3) ++ ZStream.fail("Oh! Error!") ++ ZStream(4, 5)
val s2 = ZStream(7, 8, 9)
val stream = s1.catchSome {
  case "Oh! Error!" => s2
}
// Output: 1, 2, 3, 7, 8, 9
```

And, to recover from a specific cause, we should use `ZStream#catchSomeCause` method:

```scala mdoc:silent:nest
import zio._
import zio.Cause._
import zio.stream._

val s1 = ZStream(1, 2, 3) ++ ZStream.dieMessage("Oh! Boom!") ++ ZStream(4, 5)
val s2 = ZStream(7, 8, 9)
val stream = s1.catchSomeCause { case Die(value, _) => s2 }
```

## Running an Effect on Failure

To run an effect when the stream fails, for example to log the failure or to clean up, we can use the `ZStream#onError` method:

```scala mdoc:silent:nest
import zio._
import zio.stream._

val stream = 
  (ZStream(1, 2, 3) ++ ZStream.dieMessage("Oh! Boom!") ++ ZStream(4, 5))
    .onError(_ => Console.printLine("Stream application closed! We are doing some cleanup jobs.").orDie)
```

`ZStream#onError` runs the given effect with the failure's `Cause` and then fails the stream with that same cause, so the stream is not recovered. The effect runs once when the stream fails, dies or is interrupted, and it can't be interrupted. Like the cleanup of `ZIO#onError`, it does not run for a failure of an operator applied to the result. It does not run either when such an operator ends the stream early, as `ZStream#take` and `ZStream#interruptWhen` do. Some operators, such as `ZStream#buffer` and `ZStream#zip`, run the stream on another fiber, and interrupt that fiber when the result ends or fails before the stream does. The effect then runs. To run an effect however the stream ends, use `ZStream#ensuring`.

## Retry a Failing Stream

`ZStream#retry(schedule)` re-runs the whole stream it is applied to when it fails with a typed error, re-acquiring its resources; the schedule receives that error. Elements emitted before a failure stay in the output and are emitted again by the re-run. Defects are not retried, and when the schedule is done the stream fails with the last error. The schedule restarts after every emitted element, so a stream that emits an element before each failure is retried without limit.

In the example below, `ZStream#retry` applies only to the `ZStream.fromZIO(...)` part, so `1, 2, 3` are emitted once and only the prompt is repeated:

```scala mdoc:silent:nest
val numbers = ZStream(1, 2, 3) ++ 
  ZStream
    .fromZIO(
      Console.print("Enter a number: ") *> Console.readLine
        .flatMap(x =>
          x.toIntOption match {
            case Some(value) => ZIO.succeed(value)
            case None        => ZIO.fail("NaN")
          }
        )
    )
    .retry(Schedule.exponential(1.second))
```

## From/To Either

Sometimes, we might be working with legacy API which does error handling with the `Either` data type. We can _absolve_ their error types into the ZStream effect using `ZStream.absolve`:

```scala mdoc:silent:nest
def legacyFetchUrlAPI(url: URL): Either[Throwable, String] = ???

def fetchUrl(
    url: URL
): ZStream[Any, Throwable, String] = 
  ZStream.fromZIO(
    ZIO.attemptBlocking(legacyFetchUrlAPI(url))
  ).absolve
```

The type of this stream before absolving is `ZStream[Any, Throwable, Either[Throwable, String]]`, this operation let us submerge the error case of an `Either` into the `ZStream` error type.

We can do the opposite by exposing the error of a `ZStream[R, E, A]` as a part of the `Either` by using `ZStream#either`:

```scala mdoc:silent:nest
val inputs: ZStream[Any, Nothing, Either[IOException, String]] = 
  ZStream.fromZIO(Console.readLine).either
```

The resulting stream emits the error as a `Left` and then ends; it does not continue after the first error.

When we are working with streams of `Either` values, we might want to fail the stream as soon as the emission of the first `Left` value:

```scala mdoc:silent:nest
// Stream of Either values that cannot fail
val eitherStream: ZStream[Any, Nothing, Either[String, Int]] =
  ZStream(Right(1), Right(2), Left("failed to parse"), Right(4))

// Fails with the first emission of the left value
val stream: ZStream[Any, String, Int] = eitherStream.rightOrFail("fail")
```

## Refining Errors

We can keep one or some errors and turn the rest into defects that end the stream by using `ZStream#refineOrDie`:

```scala mdoc:silent:nest
val stream: ZStream[Any, Throwable, Int] =
  ZStream.fail(new Throwable)

val res: ZStream[Any, IllegalArgumentException, Int] =
  stream.refineOrDie { case e: IllegalArgumentException => e }
```

## Timing Out

We can time out a stream that takes too long to produce its next chunk. The limit applies to each pull of the next chunk, not to the whole stream or to each element, and elements emitted before the timeout stay in the output. `ZStream#timeout(d)` ends the stream successfully when a pull takes longer than `d`; `ZStream#timeoutFail(e)(d)` fails it with `e`; `ZStream#timeoutFailCause(cause)(d)` fails it with `cause`:

```scala mdoc:silent:nest
stream.timeoutFail(new TimeoutException)(10.seconds)
```

Or we can switch to another stream with `ZStream#timeoutTo` if the first stream does not produce its next chunk within the duration; no time limit applies to the stream we switch to. With any of these operators, a duration that is zero or negative times out at once, and the first stream doesn't run, except in an uninterruptible region:

```scala mdoc:silent:nest
val alternative = ZStream.fromZIO(ZIO.attempt(???))
stream.timeoutTo(10.seconds)(alternative)
```
