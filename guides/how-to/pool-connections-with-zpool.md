# Pool Connections with ZPool

> Keep a pool of expensive connections with ZPool, borrow one per request, replace broken ones, and share the pool as a layer that closes at shutdown.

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

```scala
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
libraryDependencies += "dev.zio" %% "zio" % "2.1.27"
```

We assume you know how `ZIO.acquireRelease` ties a resource to a `Scope`. The [Scope](../../reference/resource/scope.md) reference covers it.

So that every program runs without a database, the examples use a fake connection. Opening one prints `open connection <id>`, and closing it prints `close connection <id>`:

```scala
import zio._

final case class Connection(id: Int)

object Connection {
  def open(ids: Ref[Int], timeline: Timeline): ZIO[Scope, Nothing, Connection] =
    ZIO.acquireRelease(
      ids.updateAndGet(_ + 1).tap(id => timeline.log(s"open connection $id")).map(Connection(_))
    )(connection => timeline.log(s"close connection ${connection.id}"))
}
```

A `Timeline` (a small helper in the example project) prints each line with the time in milliseconds since the timeline was made, at the start of the program. Times vary by a few milliseconds from run to run, and so does the order of lines printed at the same moment.

## Make a Fixed Pool

`ZPool.make` takes the effect that opens one item and the size of the pool. We pass it `Connection.open`, so the pool opens connections with it:

```scala
def makePool(ids: Ref[Int], timeline: Timeline): ZIO[Scope, Nothing, ZPool[Nothing, Connection]] =
  ZPool.make(Connection.open(ids, timeline), 3)
```

The pool itself needs a `Scope`: when that scope closes, the pool shuts down. Because `Connection.open` uses `ZIO.acquireRelease`, shutting down the pool also closes each connection. The program below makes the pool, runs one query, and closes the pool's scope:

<details>
<summary>FixedPoolExample.scala</summary>

```scala title="zio-examples/zpool/src/main/scala/zpool/FixedPoolExample.scala" showLineNumbers
package zpool

import zio._

/**
 * Makes a pool of 3 connections, uses one, and closes the pool. All 3
 * connections open when the pool is made and close when its scope closes.
 */
object FixedPoolExample extends ZIOAppDefault {

  val run =
    for {
      timeline <- Timeline.make
      ids      <- Ref.make(0)
      _ <- ZIO.scoped {
             for {
               pool <- ZPool.make(Connection.open(ids, timeline), 3)
               _    <- timeline.log("pool ready")
               _ <- ZIO.scoped {
                      pool.get.flatMap(connection => timeline.log(s"query on connection ${connection.id}"))
                    }
               _ <- timeline.log("closing the pool")
             } yield ()
           }
      _ <- timeline.log("pool closed")
    } yield ()
}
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

```scala
def handle(pool: ZPool[Nothing, Connection], timeline: Timeline, request: Int): UIO[Unit] =
  ZIO.scoped {
    pool.get.flatMap { connection =>
      timeline.log(s"request $request uses connection ${connection.id}") *>
        ZIO.sleep(100.millis)
    }
  }
```

When every connection is lent out, `ZPool#get` waits until one comes back. So a pool of 3 connections also lets at most 3 requests talk to the database at the same moment. The program below sends 6 requests at once to a pool of 3, and each request holds its connection for 100 milliseconds:

<details>
<summary>BorrowExample.scala</summary>

```scala title="zio-examples/zpool/src/main/scala/zpool/BorrowExample.scala" showLineNumbers
package zpool

import zio._

/**
 * Sends 6 requests at once to a pool of 3 connections. Each request holds its
 * connection for 100 milliseconds, so requests 4 to 6 wait for a free one.
 */
object BorrowExample extends ZIOAppDefault {

  def handle(pool: ZPool[Nothing, Connection], timeline: Timeline, request: Int): UIO[Unit] =
    ZIO.scoped {
      pool.get.flatMap { connection =>
        timeline.log(s"request $request uses connection ${connection.id}") *>
          ZIO.sleep(100.millis)
      }
    }

  val run =
    for {
      timeline <- Timeline.make
      ids      <- Ref.make(0)
      _ <- ZIO.scoped {
             for {
               pool <- ZPool.make(Connection.open(ids, timeline), 3)
               _    <- ZIO.foreachParDiscard(1 to 6)(request => handle(pool, timeline, request))
               _    <- timeline.log("all requests done")
             } yield ()
           }
    } yield ()
}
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

The connection goes back when the scope around `ZPool#get` closes, however the request ends: with a result, with an error, or by interruption. The scope matters, though. A `ZPool#get` without a `ZIO.scoped` of its own borrows the connection for the enclosing scope, which may live much longer than the request.

The program below uses a pool of one connection. Request 1 fails, request 2 is interrupted by a timeout, and request 3 calls `ZPool#get` without its own scope. Request 4 then waits 300 milliseconds for a connection:

<details>
<summary>ReturnExample.scala</summary>

```scala title="zio-examples/zpool/src/main/scala/zpool/ReturnExample.scala" showLineNumbers
package zpool

import zio._

/**
 * Shows when a borrowed connection goes back to a pool of 1: when the request
 * succeeds, fails or is interrupted, and not before its scope closes.
 */
object ReturnExample extends ZIOAppDefault {

  val run =
    for {
      timeline <- Timeline.make
      ids      <- Ref.make(0)
      _ <- ZIO.scoped {
             for {
               pool <- ZPool.make(Connection.open(ids, timeline), 1)

               // A request that fails: the connection still goes back.
               failed <- ZIO.scoped {
                           pool.get.flatMap { connection =>
                             timeline.log(s"request 1 uses connection ${connection.id}") *>
                               ZIO.fail("query failed")
                           }
                         }.either
               _ <- timeline.log(s"request 1 ended with $failed")

               // A request that is interrupted by a timeout: the connection still goes back.
               timedOut <- ZIO.scoped {
                             pool.get.flatMap { connection =>
                               timeline.log(s"request 2 uses connection ${connection.id}") *>
                                 ZIO.never
                             }
                           }.timeout(100.millis)
               _ <- timeline.log(s"request 2 ended with $timedOut")

               // A get without its own scope keeps the connection until the outer scope closes.
               connection <- pool.get
               _          <- timeline.log(s"request 3 uses connection ${connection.id} and never gives it back")
               waited <- ZIO.scoped {
                           pool.get.flatMap(connection => timeline.log(s"request 4 uses connection ${connection.id}"))
                         }.timeout(300.millis)
               _ <- timeline.log(s"request 4 ended with $waited")
             } yield ()
           }
      _ <- timeline.log("pool closed")
    } yield ()
}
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

Request 2 got connection 1 after request 1 failed, and request 3 got it after request 2 was interrupted, so both returned it. Request 3 kept it, because its `ZPool#get` ran in the scope of the whole program: request 4 timed out without getting a connection. Connection 1 came back only when the program's scope closed, just before the pool closed it.

:::warning
Wrap each `ZPool#get` in its own `ZIO.scoped`, as small as the work that needs the connection. A `ZPool#get` that borrows for a long-lived scope, such as the scope of a layer or of the whole application, keeps the connection out of the pool for that long.
:::

## Replace a Broken Connection

A connection can break while it sits in the pool: the server restarts, or a firewall drops an idle socket. If a request returns a broken connection, the pool lends it to the next request, which fails too. `ZPool#invalidate` tells the pool not to reuse a connection. Call it when a query fails with a connection error, then retry the request so that it borrows another connection:

```scala
final case class ConnectionLost(id: Int)

def query(connection: Connection, timeline: Timeline, request: Int): IO[ConnectionLost, Unit] =
  if (connection.id == 1)
    timeline.log(s"request $request: connection 1 is broken") *> ZIO.fail(ConnectionLost(1))
  else timeline.log(s"request $request: query on connection ${connection.id}")

def handle(pool: ZPool[Nothing, Connection], timeline: Timeline, request: Int): IO[ConnectionLost, Unit] =
  ZIO.scoped {
    pool.get.flatMap { connection =>
      query(connection, timeline, request).tapError(_ => pool.invalidate(connection))
    }
  }.retry(Schedule.recurs(1))
```

The fake `query` fails on connection 1, as if the server had dropped it. The program below sends three requests, one after another, to a pool of 2:

<details>
<summary>InvalidateExample.scala</summary>

```scala title="zio-examples/zpool/src/main/scala/zpool/InvalidateExample.scala" showLineNumbers
package zpool

import zio._

/**
 * Connection 1 is broken. A request that hits the broken connection invalidates
 * it and tries again; the pool closes connection 1 and opens a replacement.
 */
object InvalidateExample extends ZIOAppDefault {

  final case class ConnectionLost(id: Int)

  /** Every query on connection 1 fails, as if the server had dropped it. */
  def query(connection: Connection, timeline: Timeline, request: Int): IO[ConnectionLost, Unit] =
    if (connection.id == 1)
      timeline.log(s"request $request: connection 1 is broken") *> ZIO.fail(ConnectionLost(1))
    else timeline.log(s"request $request: query on connection ${connection.id}")

  def handle(pool: ZPool[Nothing, Connection], timeline: Timeline, request: Int): IO[ConnectionLost, Unit] =
    ZIO.scoped {
      pool.get.flatMap { connection =>
        query(connection, timeline, request).tapError(_ => pool.invalidate(connection))
      }
    }.retry(Schedule.recurs(1))

  val run =
    for {
      timeline <- Timeline.make
      ids      <- Ref.make(0)
      _ <- ZIO.scoped {
             for {
               pool <- ZPool.make(Connection.open(ids, timeline), 2)
               _    <- ZIO.foreachDiscard(1 to 3)(request => handle(pool, timeline, request))
               _    <- timeline.log("closing the pool")
             } yield ()
           }
    } yield ()
}
```

</details>

Output:

```
   30 ms  open connection 1
   47 ms  open connection 2
   71 ms  request 1: connection 1 is broken
   76 ms  close connection 1
   77 ms  open connection 3
   87 ms  request 1: query on connection 2
   91 ms  request 2: query on connection 3
   92 ms  request 3: query on connection 2
   93 ms  closing the pool
   96 ms  close connection 3
   97 ms  close connection 2
```

`ZPool#invalidate` only marks the connection. The pool closed connection 1 when the failed request's scope closed and the connection came back, and it opened connection 3 right away to keep 2 connections. The retry of request 1 borrowed connection 2, the free one at that moment, and connection 1 never served another request.

:::tip
Invalidate only on errors that mean the connection itself is broken, such as a closed socket. A query that fails because of bad input or a missing row leaves the connection healthy, and replacing it would only cost a new connection.
:::

The [Resource Invalidation](../../reference/resource/zpool.md#resource-invalidation) section of the reference describes when the pool opens a replacement and when it shrinks instead.

## Grow and Shrink with Load

A fixed pool holds its connections all the time, even at night when no one uses them. `ZPool.make` also takes a range and a time to live. The pool opens the minimum number of connections at start, opens more on demand up to the maximum, and closes the extra ones when no connection has been opened or returned for the time to live:

```scala
def makePool(ids: Ref[Int], timeline: Timeline): ZIO[Scope, Nothing, ZPool[Nothing, Connection]] =
  ZPool.make(Connection.open(ids, timeline), 2 to 4, 500.millis)
```

The program below makes a pool of 2 to 4 connections with a time to live of 500 milliseconds. It sends a burst of 6 requests that take 200 milliseconds each, then light traffic: one request at a time, with a pause of 200 milliseconds before each. Then it waits 2 seconds:

<details>
<summary>GrowShrinkExample.scala</summary>

```scala title="zio-examples/zpool/src/main/scala/zpool/GrowShrinkExample.scala" showLineNumbers
package zpool

import zio._

/**
 * A pool of 2 to 4 connections with a time to live of 500 milliseconds. Six
 * requests at once make it open 2 more connections. Light traffic, one request
 * at a time with a 200-millisecond pause before each, keeps them open; when the
 * traffic stops, the pool closes the extra ones.
 */
object GrowShrinkExample extends ZIOAppDefault {

  def handle(pool: ZPool[Nothing, Connection], timeline: Timeline, request: Int): UIO[Unit] =
    ZIO.scoped {
      pool.get.flatMap { connection =>
        timeline.log(s"request $request uses connection ${connection.id}") *>
          ZIO.sleep(200.millis)
      }
    }

  val run =
    for {
      timeline <- Timeline.make
      ids      <- Ref.make(0)
      _ <- ZIO.scoped {
             for {
               pool <- ZPool.make(Connection.open(ids, timeline), 2 to 4, 500.millis)
               _    <- timeline.log("pool ready")
               _    <- ZIO.foreachParDiscard(1 to 6)(request => handle(pool, timeline, request))
               _    <- timeline.log("burst over, light traffic starts")
               _ <- ZIO
                      .foreachDiscard(7 to 12)(request => handle(pool, timeline, request).delay(200.millis))
               _ <- timeline.log("traffic over")
               _ <- ZIO.sleep(2.seconds)
               _ <- timeline.log("closing the pool")
             } yield ()
           }
    } yield ()
}
```

</details>

Output:

```
   36 ms  open connection 1
   60 ms  open connection 2
   63 ms  pool ready
   84 ms  open connection 3
   85 ms  open connection 4
   86 ms  request 1 uses connection 2
   86 ms  request 3 uses connection 3
   87 ms  request 4 uses connection 4
   86 ms  request 5 uses connection 1
  293 ms  request 6 uses connection 1
  293 ms  request 2 uses connection 4
  496 ms  burst over, light traffic starts
  699 ms  request 7 uses connection 3
 1102 ms  request 8 uses connection 2
 1504 ms  request 9 uses connection 1
 1907 ms  request 10 uses connection 4
 2310 ms  request 11 uses connection 3
 2712 ms  request 12 uses connection 2
 2914 ms  traffic over
 3573 ms  close connection 1
 3574 ms  close connection 4
 4916 ms  closing the pool
 4920 ms  close connection 3
 4921 ms  close connection 2
```

Here is what happened:

- The pool opened 2 connections at start, and 2 more when the burst arrived. Requests 6 and 2 found all 4 in use and waited.
- During the light traffic only one connection was in use at a time, yet no connection closed. The pool lent its 4 connections in turn, and every returned connection resets the time to live.
- About 0.66 seconds after the traffic ended, the pool closed 2 idle connections and went back to its minimum of 2. It closed connections 1 and 4, the two that had been returned longest ago. Which ones close depends on the order in which requests returned them, not on when they were opened.
- The last 2 connections stayed open until the pool's scope closed.

The time to live is measured for the whole pool, not for each connection: it counts from the last time a connection is opened or returned. The pool checks it once every `timeToLive`, so when no connection is in use, the extra connections close one right after the other, between one and two `timeToLive` after the last return. The [Dynamically-sized Pools](../../reference/resource/zpool.md#dynamically-sized-pools) section of the reference describes how many idle connections the pool keeps while others are lent out. Choose a time to live longer than the usual gap between requests, or the pool closes connections that the next burst opens again.

## Share the Pool as a Layer

A real application makes one pool at start and uses it everywhere. Build the pool inside `ZLayer.scoped`: the layer opens the connections when it is built and closes them when it is released, which for a layer you pass to `provide` is when the effect ends. Services that need a connection take the pool as a dependency:

```scala
type ConnectionPool = ZPool[Nothing, Connection]

object ConnectionPool {
  val live: ZLayer[Timeline, Nothing, ConnectionPool] =
    ZLayer.scoped {
      for {
        timeline <- ZIO.service[Timeline]
        ids      <- Ref.make(0)
        pool     <- ZPool.make(Connection.open(ids, timeline), 2)
      } yield pool
    }
}

trait UserRepo {
  def findName(userId: Int): UIO[String]
}

final case class UserRepoLive(pool: ConnectionPool, timeline: Timeline) extends UserRepo {
  def findName(userId: Int): UIO[String] =
    ZIO.scoped {
      pool.get.flatMap { connection =>
        timeline.log(s"find user $userId on connection ${connection.id}") *>
          ZIO.sleep(50.millis).as(s"user-$userId")
      }
    }
}
```

`UserRepoLive` borrows a connection inside each call, never in its constructor, so the connection goes back as soon as the call ends. The program below looks up 4 users at once through the repository, with a pool of 2:

<details>
<summary>LayerExample.scala</summary>

```scala title="zio-examples/zpool/src/main/scala/zpool/LayerExample.scala" showLineNumbers
package zpool

import zio._

/**
 * Shares one pool across the application as a layer. A `UserRepo` service
 * borrows a connection for each lookup, and the connections close when the
 * application ends.
 */
object LayerExample extends ZIOAppDefault {

  type ConnectionPool = ZPool[Nothing, Connection]

  object ConnectionPool {

    /**
     * Opens 2 connections when the layer is built; closes them when it is
     * released.
     */
    val live: ZLayer[Timeline, Nothing, ConnectionPool] =
      ZLayer.scoped {
        for {
          timeline <- ZIO.service[Timeline]
          ids      <- Ref.make(0)
          pool     <- ZPool.make(Connection.open(ids, timeline), 2)
        } yield pool
      }
  }

  trait UserRepo {
    def findName(userId: Int): UIO[String]
  }

  object UserRepo {
    val live: ZLayer[ConnectionPool with Timeline, Nothing, UserRepo] =
      ZLayer.fromFunction(UserRepoLive(_, _))
  }

  final case class UserRepoLive(pool: ConnectionPool, timeline: Timeline) extends UserRepo {
    def findName(userId: Int): UIO[String] =
      ZIO.scoped {
        pool.get.flatMap { connection =>
          timeline.log(s"find user $userId on connection ${connection.id}") *>
            ZIO.sleep(50.millis).as(s"user-$userId")
        }
      }
  }

  val program: ZIO[UserRepo with Timeline, Nothing, Unit] =
    for {
      repo     <- ZIO.service[UserRepo]
      timeline <- ZIO.service[Timeline]
      names    <- ZIO.foreachPar(1 to 4)(repo.findName)
      _        <- timeline.log(s"found ${names.mkString(", ")}")
    } yield ()

  val run =
    program.provide(Timeline.layer, ConnectionPool.live, UserRepo.live) *>
      Console.printLine("application ended")
}
```

</details>

Output:

```
   32 ms  open connection 1
   48 ms  open connection 2
   75 ms  find user 4 on connection 1
   75 ms  find user 3 on connection 2
  131 ms  find user 1 on connection 2
  132 ms  find user 2 on connection 1
  184 ms  found user-1, user-2, user-3, user-4
  192 ms  close connection 2
  193 ms  close connection 1
application ended
```

The connections opened while the layers were built, before the first lookup. When the program finished, the layer was released and both connections closed before `application ended` was printed. [Run a Background Job for the Lifetime of the Application](run-a-background-job.md) uses the same pattern for a background fiber, and explains when the layer's scope closes in an application that extends `ZIOAppDefault`.

## When Not to Use ZPool

Most database libraries already pool their connections. A JDBC connection pool, or a library built on one, opens, checks and replaces connections itself, and adds features such as health checks and a maximum connection age. If your library has a pool, configure it and use it, and do not wrap its connections in a second pool. `ZPool` fits clients that have no pool of their own, such as a socket to a legacy service, a client for a protocol with no pooling library, or any other object that is expensive to create and safe to reuse.

## Running the Examples

The companion source files for this guide live in the `zio-examples/zpool` directory of the ZIO repository. Clone the repository and run any program with sbt:

```bash
git clone https://github.com/zio/zio.git
cd zio/zio-examples/zpool
sbt "runMain zpool.BorrowExample"
```

The other programs are `FixedPoolExample`, `ReturnExample`, `InvalidateExample`, `GrowShrinkExample` and `LayerExample`. All of them live in the `zpool` package, next to the `Connection.scala` and `Timeline.scala` helpers.

## Going Further

- The [ZPool reference](../../reference/resource/zpool.md) lists the constructors, including `ZPool.fromIterable` for items that need no cleanup.
- [ZKeyedPool](../../reference/resource/zkeyedpool.md) keeps a separate pool for each key, such as one pool per host.
- [Scope](../../reference/resource/scope.md) explains how scopes open and close.
- [Run Many Effects in Parallel with a Concurrency Limit](run-effects-in-parallel-with-a-limit.md) limits concurrency when there is no resource to pool.
