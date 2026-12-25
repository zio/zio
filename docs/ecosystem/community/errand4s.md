---
id: errand4s
title: "errand4s"
---

[errand4s](https://oss.sendline.now/errand4s/) is a library for durable jobs and a transactional outbox on MongoDB for Scala 3. It has a ZIO module, `errand4s-zio`.

## Introduction

A job is one MongoDB document. Enqueued inside a transaction, it commits or rolls back together with our data. Runners on any number of nodes take the jobs, renew their leases and retry the failed ones. On ZIO, handlers are functions that return a `Task`.

Key features of errand4s:
- **Outbox and Jobs Together** — `enqueue` writes the job in our transaction, and `enqueueAuto` commits it on its own.
- **Typed Payloads** — An `Errand[Letter]` accepts a `Letter`, and its handler receives a `Run[Letter]`.
- **Leases With Fencing Tokens** — A worker that finishes after its job was taken over is rejected.
- **Retries and Schedules** — Backoff with jitter, dead letters, cron and fixed intervals.
- **Testing Without a Server** — `InMemoryErrands` is a second implementation of the store with a manual clock.

## Installation

In order to use this library, we need to add the following lines to our `build.sbt` file:

```scala
libraryDependencies ++= Seq(
  "now.sendline" %% "errand4s-zio"     % "0.4.0",
  "now.sendline" %% "errand4s-mongo4s" % "0.4.0",
  "now.sendline" %% "mongo4s-zio"      % "7.2.1"
)
```

## Example

In the following example, we enqueue a letter and start a runner that sends it. The runner works until the application stops:

```scala
import scala.concurrent.duration.*

import zio.{Console, Task, ZIO, ZIOAppDefault}
import mongo4s.bson.direct.WireCodec
import mongo4s.zio.{MongoClientResource, ZioStream}

import errand4s.{Backoff, Errand, Runner}
import errand4s.mongo.MongoErrands

import mongo4s.zio.ZioInstances.given
import errand4s.mongo.MongoInstances.given
import errand4s.runtime.zio.ZioInstances.given

final case class Letter(to: String, template: String) derives WireCodec

object Main extends ZIOAppDefault:
  val sendLetter = Errand[Letter]("send-letter")
    .retry(Backoff.exponential(1.minute, max = 6.hours), attempts = 8)

  def run =
    ZIO.scoped {
      for
        client   <- MongoClientResource.fromConnectionString("mongodb://localhost:27017")
        database <- client.getDatabase("mail")
        errands  <- MongoErrands.create[Task, ZioStream](database)
        runner    = Runner(errands)
                      .handle(sendLetter)(run => Console.printLine(s"sending ${run.payload.template} to ${run.payload.to}"))
                      .pollEvery(1.second)
        _        <- errands.enqueueAuto(sendLetter(Letter("alice@example.com", "welcome")))
        _        <- runner.run
      yield ()
    }
```

For the full documentation, see the [errand4s documentation](https://oss.sendline.now/errand4s/).
