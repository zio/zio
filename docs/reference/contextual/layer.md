---
id: layer
title: "Layer"
description: "Layer[E, ROut] is a ZLayer that needs no input and may fail with an error of type E."
keywords:
  - Layer
  - ZLayer
  - "Type Alias"
---

`Layer[+E, +ROut]` is a type alias for `ZLayer[Any, E, ROut]`, which represents a layer that doesn't require any services, it may fail with an error type of `E`, and returns `ROut` as its output. Its definition is:

```scala
type Layer[+E, +ROut] = ZLayer[Any, E, ROut]
```

A layer that reads a port number and fails with a `String` when it is invalid is a `Layer[String, Int]`:

```scala mdoc:compile-only
import zio._

val port: Layer[String, Int] =
  ZLayer.fromZIO(ZIO.fromOption("8080".toIntOption).orElseFail("invalid port"))
```
