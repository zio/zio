---
id: ulayer
title: "ULayer"
description: "ULayer[ROut] is a ZLayer that needs no input and cannot fail."
keywords:
  - ULayer
  - ZLayer
  - "Type Alias"
---

`ULayer[+ROut]` is a type alias for `ZLayer[Any, Nothing, ROut]`, which represents a layer that doesn't require any services as its input, it can't fail, and returns `ROut` as its output. Its definition is:

```scala
type ULayer[+ROut] = ZLayer[Any, Nothing, ROut]
```

A layer built from a plain value with `ZLayer.succeed` is a `ULayer`:

```scala mdoc:compile-only
import zio._

final case class AppConfig(host: String, port: Int)

val config: ULayer[AppConfig] = ZLayer.succeed(AppConfig("localhost", 8080))
```
