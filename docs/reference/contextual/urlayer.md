---
id: urlayer
title: "URLayer"
description: "URLayer[RIn, ROut] is a ZLayer that needs RIn and cannot fail."
keywords:
  - URLayer
  - ZLayer
  - "Type Alias"
---

`URLayer[-RIn, +ROut]` is a type alias for `ZLayer[RIn, Nothing, ROut]`, which represents a layer that requires `RIn` as its input, it can't fail, and returns `ROut` as its output. Its definition is:

```scala
type URLayer[-RIn, +ROut] = ZLayer[RIn, Nothing, ROut]
```

A layer made from a constructor with `ZLayer.fromFunction` is a `URLayer` from the constructor's parameters to the class:

```scala mdoc:compile-only
import zio._

trait Database
final case class UserRepo(database: Database)

val userRepo: URLayer[Database, UserRepo] = ZLayer.fromFunction(UserRepo.apply _)
```
