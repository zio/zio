---
id: exit
title: Exit
description: "Exit type represents ZIO fiber outcomes as either Success with a value or Failure with a typed error Cause."
keywords:
  - "Exit Type"
  - "Fiber Outcomes"
  - "Success Values"
  - "Failure Causes"
  - "Typed Error Handling"
  - "Effect Results"
---

An `Exit[E, A]` value describes [how fibers end life](../fiber/fiber.md). It has two possible values:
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

```scala mdoc:silent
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

```scala mdoc:silent
import zio._

// Using Exit.unit for effects that only care about success or failure
val unitExit: Exit[String, Unit] = Exit.unit

// Using Exit.none for optional values
val noneExit: Exit[String, Option[Nothing]] = Exit.none
```

## See Also

- [Cause](cause.md) — The full description of why a fiber failed, carried by `Exit.Failure`.
- [Error Management](../error-management/index.md) — How ZIO represents and recovers from failures, defects, and interruptions.
