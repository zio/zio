---
id: rlayer
title: "RLayer"
description: "RLayer[RIn, ROut] is a ZLayer that needs RIn and may fail with a Throwable."
keywords:
  - RLayer
  - ZLayer
  - "Type Alias"
---

`RLayer[-RIn, +ROut]` is a type alias for `ZLayer[RIn, Throwable, ROut]`, which represents a layer that requires `RIn` as its input, it may fail with `Throwable` value, or returns `ROut` as its output. Its definition is:

```scala
type RLayer[-RIn, +ROut] = ZLayer[RIn, Throwable, ROut]
```

A layer that opens a database from an `AppConfig` service, and may throw while doing so, is an `RLayer[AppConfig, Database]`:

```scala mdoc:compile-only
import zio._

final case class AppConfig(url: String)
final class Database(url: String)

val database: RLayer[AppConfig, Database] =
  ZLayer.fromZIO(ZIO.serviceWithZIO[AppConfig](config => ZIO.attempt(new Database(config.url))))
```
