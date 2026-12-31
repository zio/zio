# Exit

> Exit type represents ZIO fiber outcomes as either Success with a value or Failure with a typed error Cause.

An `Exit[E, A]` value describes [how fibers end life](../fiber/joining.md). It has two possible values:
- `Exit.Success` contains a success value of type `A`. 
- `Exit.Failure` contains a failure [Cause](cause.md) of type `E`.

This is how the `Exit` data type is defined:

```scala
sealed trait Exit[+E, +A] extends ZIO[Any, E, A] { self =>
  // Exit operators
}
object Exit {
  final case class Success[+A](value: A)        extends Exit[Nothing, A]
  final case class Failure[+E](cause: Cause[E]) extends Exit[E, Nothing]
}
```

We can call `ZIO#exit` on our effect to determine the Success or Failure of our fiber:

```scala
import zio._
import zio.Console._

import java.io.IOException

val result: ZIO[Any, IOException, Unit] = 
  for {
    successExit <- ZIO.succeed(1).exit
    _ <- successExit match {
      case Exit.Success(value) =>
        printLine(s"exited with success value: ${value}")
      case Exit.Failure(cause) =>
        printLine(s"exited with failure state: $cause")
    }
  } yield ()
```

## Pre-constructed Exit Values

ZIO provides several pre-constructed `Exit` values for common cases:

- `Exit.unit` — A success exit with a `Unit` value
- `Exit.none` — A success exit with a `None` value (type: `Exit[Nothing, Option[Nothing]]`)

These values are useful when you need to return a pre-made exit without constructing it manually:

```scala
import zio._

// Using Exit.unit for effects that only care about success or failure
val unitExit: Exit[String, Unit] = Exit.unit

// Using Exit.none for optional values
val noneExit: Exit[String, Option[Nothing]] = Exit.none
```

## Operations

An `Exit` is a value we already have, so its operators work on it directly instead of building a new effect. Most of them end in `Exit` to tell them apart from the `ZIO` operators of the same name, because `Exit` extends `ZIO`.

### Transforming an Exit

`Exit#mapExit`, `Exit#mapErrorExit`, `Exit#mapBothExit` and `Exit#mapErrorCauseExit` change the value, the error, both, or the whole cause. `Exit#asExit` replaces the value, `Exit#orElseFailExit` replaces the error, `Exit#flatMapExit` chains another `Exit`, and `Exit#flattenExit` flattens an `Exit` of an `Exit`:

```scala
val parsed: Exit[String, Int] = Exit.succeed("42").flatMapExit { s =>
  s.toIntOption.fold[Exit[String, Int]](Exit.fail(s"not a number: $s"))(Exit.succeed(_))
}
// parsed: Exit[String, Int] = Success(value = 42)

parsed.mapExit(_ * 2)
// res0: Exit[String, Int] = Success(value = 84)

Exit.fail("boom").mapErrorExit(_.length)
// res1: Exit[Int, Nothing] = Failure(
//   cause = Fail(
//     value = 4,
//     trace = StackTrace(fiberId = None, stackTrace = IndexedSeq())
//   )
// )
```

### Reading the Result

`Exit#foldExit` turns both cases into one value, and `Exit#foldExitZIO` does the same with effects. `Exit#getOrElse` returns the value or computes one from the cause, `Exit#causeOption` returns the cause of a failure, and `Exit#exists` tests the value. `Exit#isSuccess`, `Exit#isFailure`, `Exit#isInterrupted` and `Exit#isInterruptedOnly` tell the cases apart:

```scala
parsed.foldExit(cause => s"failed: ${cause.failureOption}", n => s"got $n")
// res2: String = "got 42"

Exit.fail("boom").causeOption.flatMap(_.failureOption)
// res3: Option[String] = Some(value = "boom")
```

To leave the world of ZIO, `Exit#toEither` returns an `Either[Throwable, A]` (a failure becomes a [`FiberFailure`](cause.md#converting-to-a-throwable)), and `Exit#toTry` returns a `Try` when the error type is a `Throwable`. `Exit#getOrThrow` and `Exit#getOrThrowFiberFailure` return the value or throw, and both need an implicit `Unsafe`.

### Combining Exits

`Exit#zip` (`<*>`), `Exit#zipLeft`, `Exit#zipRight` and `Exit#zipWith` combine two exits sequentially, and their `Par` variants combine the causes of two failures in parallel. For many exits, `Exit.collectAll` and `Exit.collectAllPar` return `None` for an empty collection and otherwise one `Exit` of a `List`:

```scala
Exit.collectAll(List(Exit.succeed(1), Exit.succeed(2)))
// res4: Option[Exit[Nothing, List[Int]]] = Some(
//   value = Success(value = List(1, 2))
// )

Exit.collectAll(List(Exit.succeed(1), Exit.fail("boom")))
// res5: Option[Exit[String, List[Int]]] = Some(
//   value = Failure(
//     cause = Fail(
//       value = "boom",
//       trace = StackTrace(fiberId = None, stackTrace = IndexedSeq())
//     )
//   )
// )
```

## See Also

- [Cause](cause.md) — The full description of why a fiber failed, carried by `Exit.Failure`.
- [Error Management](../error-management/index.md) — How ZIO represents and recovers from failures, defects, and interruptions.
