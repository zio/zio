---
id: logging4s
title: "logging4s"
---

[logging4s](https://oss.sendline.now/logging4s/) is a structured logging library for Scala 3 built around one type class, `Loggable`. It has a ZIO module, `logging4s-zio`.

## Introduction

A `Loggable[A]` says once how a type renders, and every log call that takes a value of that type gets a structured JSON field and a readable message from it. The backend (Logback, Log4j2, SLF4J or a standalone console), the runtime and the JSON library are separate modules, each wired in through a `given` import.

Key features of logging4s:
- **Values, Not Strings** — `derives Loggable` builds the JSON field and the plain rendering from a case class, with no JSON library involved.
- **ZIO Integration** — Logs in `Task` or `UIO`, with plain renderings from `zio.prelude.Debug` and JSON from `zio-json` if you want it.
- **Fiber-Local Context** — `ZioLoggingContext.scoped` attaches values, such as a request id, to everything logged while an effect runs, through a `FiberRef`.
- **Safe by Default** — A value that fails to render never costs you the record, and control characters in values cannot forge a log line.

## Installation

In order to use this library, we need to add the following lines to our `build.sbt` file:

```scala
libraryDependencies ++= Seq(
  "now.sendline" %% "logging4s-zio"     % "7.0.3",
  "now.sendline" %% "logging4s-logback" % "7.0.3"
)
```

## Example

In the following example, we log a user inside a scope that carries a request id. With the Logback backend, both are written as JSON fields of the record:

```scala
import zio.*

import logging4s.core.{Loggable, Logging}
import logging4s.core.syntax.all.*
import logging4s.zio.ZioLoggingContext

import logging4s.zio.ZioInstances.given
import logging4s.logback.LogbackInstances.given

final case class User(id: Int, name: String) derives Loggable

object Main extends ZIOAppDefault:
  def run =
    for
      base <- Logging.create[Task]("Main")
      log   = Logging.contextual(base)
      _    <- ZioLoggingContext.scoped("req-1".asLogValue("request_id")) {
                log.info("user created", User(1, "John"))
              }
    yield ()
```

For the full documentation, see the [logging4s documentation](https://oss.sendline.now/logging4s/).
