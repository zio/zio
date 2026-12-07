---
id: pool-connections-with-zpool
title: "Pool Connections with ZPool"
sidebar_label: "Pool Connections"
description: "Keep a pool of expensive connections with ZPool, borrow one per request, replace broken ones, and share the pool as a layer that closes at shutdown."
keywords:
  - "Connection pool"
  - "ZPool"
  - "Resource management"
  - "ZLayer.scoped"
  - "Bounded concurrency"
---

Opening a connection to a database or a remote service takes time, so a service should open a few connections once and reuse them. In this guide we keep a pool of connections with `ZPool`, borrow one connection for each request and get it back automatically, size the pool, replace a connection that breaks, and share the pool across the application as a layer that closes every connection at shutdown.

| Your situation                                          | Use                                                        |
| ------------------------------------------------------- | ---------------------------------------------------------- |
| A fixed number of connections, opened at start          | `ZPool.make(open, n)`                                      |
| Borrow a connection for one request                     | `ZIO.scoped(pool.get.flatMap(use))`                        |
| A connection failed and must not be reused              | `ZPool#invalidate`, then retry the request                 |
| More connections under load, fewer when idle            | `ZPool.make(open, min to max, timeToLive)`                 |
| One pool for the whole application                      | `ZLayer.scoped(ZPool.make(...))`                           |

## The Problem

A first attempt often opens a connection for each request and closes it when the request ends:

```scala mdoc:compile-only
import zio._

final case class Connection(id: Int)

def openConnection: UIO[Connection]          = ZIO.succeed(Connection(1))
def closeConnection(c: Connection): UIO[Unit] = ZIO.unit
def query(c: Connection, request: Int): UIO[Unit] = ZIO.unit

def handle(request: Int): UIO[Unit] =
  ZIO.acquireReleaseWith(openConnection)(closeConnection)(query(_, request))
```

This is safe, because the connection always closes, but it is slow and wasteful. Every request pays for a new connection: a network round trip, often a TLS handshake and a login. Under load the service opens hundreds of connections at once, and the database may refuse the extra ones. The opposite choice, one connection shared by every request, makes the requests queue behind each other. The [Motivation](../../reference/resource/zpool.md#motivation) section of the `ZPool` reference describes the trade-off in more detail.

A pool sits between the two: it opens a few connections, lends one to each request, and takes it back when the request ends.

## Prerequisites

Add ZIO to your build:

```scala
// ZIO core: ZPool, Scope and ZLayer
libraryDependencies += "dev.zio" %% "zio" % "@VERSION@"
```

We assume you know how `ZIO.acquireRelease` ties a resource to a `Scope`. The [Scope](../../reference/resource/scope.md) reference covers it.

So that every program runs without a database, the examples use a fake connection. Opening one prints `open connection <id>`, and closing it prints `close connection <id>`:

```scala mdoc:invisible
import zio._

final class Timeline private (start: Long) {
  def log(message: String): UIO[Unit] =
    Clock.nanoTime.flatMap { now =>
      Console.printLine(f"${(now - start) / 1000000}%5d ms  $message").orDie
    }
}

object Timeline {
  val make: UIO[Timeline] = Clock.nanoTime.map(new Timeline(_))

  val layer: ULayer[Timeline] = ZLayer(make)
}
```

```scala mdoc:silent
import zio._

final case class Connection(id: Int)

object Connection {
  def open(ids: Ref[Int], timeline: Timeline): ZIO[Scope, Nothing, Connection] =
    ZIO.acquireRelease(
      ids.updateAndGet(_ + 1).tap(id => timeline.log(s"open connection $id")).map(Connection(_))
    )(connection => timeline.log(s"close connection ${connection.id}"))
}
```

A `Timeline` (a small helper in the example project) prints each line with the time in milliseconds since the program started. Times vary by a few milliseconds from run to run, and so does the order of lines printed at the same moment.

## Make a Fixed Pool

`ZPool.make` takes the effect that opens one item and the size of the pool. We pass it `Connection.open`, so the pool opens connections with it:

```scala mdoc:compile-only
def makePool(ids: Ref[Int], timeline: Timeline): ZIO[Scope, Nothing, ZPool[Nothing, Connection]] =
  ZPool.make(Connection.open(ids, timeline), 3)
```

The pool itself needs a `Scope`: when that scope closes, the pool shuts down. Because `Connection.open` uses `ZIO.acquireRelease`, shutting down the pool also closes each connection. The program below makes the pool, runs one query, and closes the pool's scope:

<details>
<summary>FixedPoolExample.scala</summary>

```scala mdoc:embed:zio-examples/zpool/src/main/scala/zpool/FixedPoolExample.scala:show-line-numbers
```

</details>

Output:

```
   35 ms  open connection 1
   57 ms  open connection 2
   58 ms  open connection 3
   60 ms  pool ready
   68 ms  query on connection 1
   73 ms  closing the pool
   77 ms  close connection 2
   78 ms  close connection 3
   79 ms  close connection 1
   84 ms  pool closed
```

All three connections open before `ZPool.make` returns, even though the program uses only one. When the scope closes, all three close before the program goes on. They close in no particular order.

## Borrow One Connection per Request

`ZPool#get` lends a connection until the scope it runs in closes. Give each request its own scope with `ZIO.scoped`, and the connection goes back to the pool when the request ends:

```scala mdoc:compile-only
def handle(pool: ZPool[Nothing, Connection], timeline: Timeline, request: Int): UIO[Unit] =
  ZIO.scoped {
    pool.get.flatMap { connection =>
      timeline.log(s"request $request uses connection ${connection.id}") *>
        ZIO.sleep(100.millis)
    }
  }
```

When every connection is lent out, `get` waits until one comes back. So a pool of 3 connections also lets at most 3 requests talk to the database at the same moment. The program below sends 6 requests at once to a pool of 3, and each request holds its connection for 100 milliseconds:

<details>
<summary>BorrowExample.scala</summary>

```scala mdoc:embed:zio-examples/zpool/src/main/scala/zpool/BorrowExample.scala:show-line-numbers
```

</details>

Output:

```
   31 ms  open connection 1
   49 ms  open connection 2
   49 ms  open connection 3
   75 ms  request 5 uses connection 3
   75 ms  request 1 uses connection 1
   75 ms  request 6 uses connection 2
  183 ms  request 2 uses connection 2
  183 ms  request 4 uses connection 1
  183 ms  request 3 uses connection 3
  285 ms  all requests done
  289 ms  close connection 3
  290 ms  close connection 1
  290 ms  close connection 2
```

Three requests start at 75 ms. The other three wait for a free connection and start about 100 milliseconds later, when the first three return theirs. No request opened a connection of its own: the six requests shared the three connections. Which requests go first changes from run to run. To limit concurrency without a pool, see [Run Many Effects in Parallel with a Concurrency Limit](run-effects-in-parallel-with-a-limit.md).

## Make Sure Every Connection Comes Back

The connection goes back when the scope around `get` closes, however the request ends: with a result, with an error, or by interruption. The scope matters, though. A `get` without a `ZIO.scoped` of its own borrows the connection for the enclosing scope, which may live much longer than the request.

The program below uses a pool of one connection. Request 1 fails, request 2 is interrupted by a timeout, and request 3 calls `get` without its own scope. Request 4 then waits 300 milliseconds for a connection:

<details>
<summary>ReturnExample.scala</summary>

```scala mdoc:embed:zio-examples/zpool/src/main/scala/zpool/ReturnExample.scala:show-line-numbers
```

</details>

Output:

```
   28 ms  open connection 1
   55 ms  request 1 uses connection 1
   69 ms  request 1 ended with Left(query failed)
   76 ms  request 2 uses connection 1
  181 ms  request 2 ended with None
  182 ms  request 3 uses connection 1 and never gives it back
  485 ms  request 4 ended with None
  491 ms  close connection 1
  493 ms  pool closed
```

Request 2 got connection 1 after request 1 failed, and request 3 got it after request 2 was interrupted, so both returned it. Request 3 kept it, because its `get` ran in the scope of the whole program: request 4 timed out without getting a connection. Connection 1 came back only when the program's scope closed, just before the pool closed it.

:::warning
Wrap each `pool.get` in its own `ZIO.scoped`, as small as the work that needs the connection. A `get` that borrows for a long-lived scope, such as the scope of a layer or of the whole application, keeps the connection out of the pool for that long.
:::
