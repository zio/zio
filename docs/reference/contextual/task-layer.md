---
id: tasklayer
title: "TaskLayer"
description: "TaskLayer[ROut] is a ZLayer that needs no input and may fail with a Throwable."
keywords:
  - TaskLayer
  - ZLayer
  - "Type Alias"
---

`TaskLayer[+ROut]` is a type alias for `ZLayer[Any, Throwable, ROut]`, which represents a layer that doesn't require any services as its input, it may fail with `Throwable` value, and returns `ROut` as its output. Its definition is:

```scala
type TaskLayer[+ROut] = ZLayer[Any, Throwable, ROut]
```

A layer that loads properties from a file, which may throw, is a `TaskLayer`:

```scala mdoc:compile-only
import zio._

import java.io.FileInputStream
import java.util.Properties

val properties: TaskLayer[Properties] =
  ZLayer.scoped {
    ZIO.fromAutoCloseable(ZIO.attempt(new FileInputStream("app.properties"))).flatMap { in =>
      ZIO.attempt {
        val props = new Properties()
        props.load(in)
        props
      }
    }
  }
```
