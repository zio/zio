---
id: clickhouse4s
title: "clickhouse4s"
---

[clickhouse4s](https://oss.sendline.now/clickhouse4s/) is a ClickHouse client for Scala 3 over the native TCP protocol or HTTP. It has a ZIO module, `clickhouse4s-zio`.

## Introduction

We write ClickHouse SQL, bind Scala values to it and read rows into case classes. The transport and the runtime are separate modules, so the same queries run over native TCP, Apache HttpClient, http4s or sttp. On ZIO, effects are `Task` and streams are `ZStream`.

Key features of clickhouse4s:
- **Typed Parameters** — `sql"... WHERE path = $path"` sends the value separately from the SQL text.
- **Derived Row Codecs** — `derives RowDecoder` reads a case class, and the header of the result is checked before the first row.
- **Streaming Reads** — A large result arrives as a `ZStream`, or is folded row by row.
- **Streaming Inserts** — Batches are bounded by rows and bytes, and a failed write tells whether data may have reached the server.

## Installation

In order to use this library, we need to add the following lines to our `build.sbt` file:

```scala
libraryDependencies ++= Seq(
  "now.sendline" %% "clickhouse4s-zio"    % "0.2.3",
  "now.sendline" %% "clickhouse4s-native" % "0.2.3"
)
```

## Example

In the following example, we read five numbers from a local ClickHouse server as a stream:

```scala
import zio.{Console, ZIO, ZIOAppDefault}

import clickhouse4s.sql.*
import clickhouse4s.codec.{RowDecoder, UInt64}
import clickhouse4s.runtime.zio.ClickHouseClientResource
import clickhouse4s.backend.native.{Native, NativeSettings}

import clickhouse4s.runtime.zio.ZioInstances.given

final case class NumberRow(number: UInt64) derives RowDecoder

object Main extends ZIOAppDefault:
  def run =
    val settings = NativeSettings("127.0.0.1", port = 9000, tls = false)
    val size     = UInt64(5)

    ZIO.scoped {
      ClickHouseClientResource.fromBackend(Native(settings)).flatMap { client =>
        client
          .query[NumberRow](sql"SELECT number FROM numbers($size) ORDER BY number")
          .stream
          .foreach(row => Console.printLine(row.number.decimalString))
      }
    }
```

For the full documentation, see the [clickhouse4s documentation](https://oss.sendline.now/clickhouse4s/).
