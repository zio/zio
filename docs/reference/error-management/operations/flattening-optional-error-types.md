---
id: flattening-optional-error-types
title: "Flattening Optional Error Types"
description: "Flatten Option[E] error types into plain E using ZIO#flattenErrorOption, providing a default error value for the None case."
keywords:
  - "flattenErrorOption"
  - "Option error"
  - "optional error"
  - "error flattening"
  - "None error"
---

If we have an optional error of type `E` in the error channel, we can flatten it to the `E` type using the `ZIO#flattenErrorOption` operator:

```scala mdoc:compile-only
import zio._

def parseInt(input: String): ZIO[Any, Option[String], Int] =
  if (input.isEmpty)
    ZIO.fail(Some("empty input"))
  else
    ZIO.attempt(input.toInt).refineOrDie { case _: NumberFormatException =>
      None
    }

def flattenedParseInt(input: String): ZIO[Any, String, Int] =
  parseInt(input).flattenErrorOption("non-numeric input")

val r1: ZIO[Any, String, Int] = flattenedParseInt("zero")
val r2: ZIO[Any, String, Int] = flattenedParseInt("")
val r3: ZIO[Any, String, Int] = flattenedParseInt("123")
```

`ZIO.attempt` captures the `NumberFormatException` thrown by `toInt` as a typed failure, and `refineOrDie` maps it to `None`. So `r1` fails with `"non-numeric input"`, `r2` fails with `"empty input"`, and `r3` succeeds with `123`.

