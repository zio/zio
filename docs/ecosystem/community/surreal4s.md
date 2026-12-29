---
id: surreal4s
title: "surreal4s"
---

[surreal4s](https://oss.sendline.now/surreal4s/) is a SurrealDB 4.x client for Scala 3. It speaks the CBOR WebSocket protocol and has a ZIO module, `surreal4s-zio`.

## Introduction

Tables, record ids and graph edges are typed values, so a traversal that does not fit the model does not compile. The core has no third-party runtime dependencies. On ZIO, effects are `Task` and streams are `ZStream`.

Key features of surreal4s:
- **Checked Graph Queries** — `rider -> rode -> machines` is checked hop by hop by the compiler.
- **Live Queries** — Changes arrive as a `ZStream`.
- **Transactions** — A transaction gets its own handle, so an operation cannot leave it by accident.
- **Testing Without a Server** — `ScriptedTransport` answers requests in memory for unit tests.

## Installation

In order to use this library, we need to add the following line to our `build.sbt` file:

```scala
libraryDependencies += "now.sendline" %% "surreal4s-zio" % "0.2.2"
```

## Example

In the following example, we create two records, relate them and follow the edge from one to the other:

```scala
import zio.{Console, ZIO, ZIOAppDefault}

import surreal4s.{ClientSettings, Edge, Table, ===}
import surreal4s.codec.SurrealCodec
import surreal4s.runtime.zio.SurrealClientResource

import surreal4s.runtime.zio.ZioInstances.given

final case class Rider(name: String) derives SurrealCodec
final case class Machine(model: String) derives SurrealCodec
final case class Rode(season: Int) derives SurrealCodec

object Main extends ZIOAppDefault:
  val riders   = Table[Rider]("rider")
  val machines = Table[Machine]("machine")
  val rode     = Edge[Rider, Rode, Machine]("rode")

  def run =
    val settings = ClientSettings
      .of("ws://localhost:8000/ns/main/db/main/rpc")
      .withRootAuth("root", "root")

    ZIO.scoped {
      for
        client <- SurrealClientResource(settings)
        jett   <- client.create(riders.id("jett"), Rider("Jett Lawrence"))
        crf    <- client.create(machines.id("crf450"), Machine("CRF450R"))
        _      <- client.relate(jett.id, rode, crf.id, Rode(season = 2026))
        found  <- client.select(jett.id -> rode.where(_.season === 2026) -> machines).all
        _      <- Console.printLine(found.map(_.value.model))
      yield ()
    }
```

For the full documentation, see the [surreal4s documentation](https://oss.sendline.now/surreal4s/).
