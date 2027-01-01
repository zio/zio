---
id: mongo4s
title: "mongo4s"
---

[mongo4s](https://oss.sendline.now/mongo4s/) is an effect-agnostic MongoDB client and repository layer for Scala 3. It is built on top of the official MongoDB Java driver and has a ZIO module, `mongo4s-zio`.

## Introduction

The runtime and the BSON codec are separate modules, each wired in through a `given` import, so the same code runs on ZIO, cats-effect, Kyo, rapid or ox. On ZIO, effects are `Task` and streams are `ZStream`.

Key features of mongo4s:
- **Typed Queries** — Fields, filters, updates, projections and aggregation pipelines are checked against the model at compile time.
- **AST-Free Codecs** — `derives WireCodec` encodes a case class straight to BSON, with no intermediate tree and no third-party codec library. Bridges for `zio-bson`, medeia and calypso are available as well.
- **Repositories** — `BaseMongoRepository` gives CRUD operations for a model with a primary key, plus counters and leases.
- **Change Streams, Sessions and Transactions** — Change streams arrive as a `ZStream`, and `withTransaction` closes its session on every path.
- **Testing Without a Server** — `FakeMongoCollection` runs the same queries in memory for unit tests.

## Installation

In order to use this library, we need to add the following lines to our `build.sbt` file:

```scala
libraryDependencies ++= Seq(
  "now.sendline" %% "mongo4s-zio"          % "8.0.1",
  "now.sendline" %% "mongo4s-repositories" % "8.0.1"
)
```

## Example

In the following example, we open a client, insert a user and read it back by its key and by a filter:

```scala
import zio.*

import mongo4s.{Field, PrimaryKey}
import mongo4s.bson.direct.WireCodec
import mongo4s.repositories.BaseMongoRepository
import mongo4s.zio.MongoClientResource

import mongo4s.zio.ZioInstances.given

final case class User(id: String, name: String, age: Int) derives WireCodec

object User:
  given PrimaryKey[User, String] = PrimaryKey.single("id")(_.id)

object Main extends ZIOAppDefault:
  def run =
    ZIO.scoped {
      for
        client     <- MongoClientResource.fromConnectionString("mongodb://localhost:27017")
        db         <- client.getDatabase("myapp")
        collection <- db.getDirectCollection[User]("users")
        users       = BaseMongoRepository(collection)
        _          <- users.insertOne(User("1", "Alice", 30))
        alice      <- users.findOne("1")
        adults     <- users.findByFilter(Field.of[User, Int](_.age).gte(18))
        _          <- Console.printLine(s"$alice, ${adults.size} adults")
      yield ()
    }
```

For the full documentation, see the [mongo4s documentation](https://oss.sendline.now/mongo4s/).
