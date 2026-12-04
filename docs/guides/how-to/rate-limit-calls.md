---
id: rate-limit-calls
title: "Limit the Rate of Calls to an External Service"
sidebar_label: "Limit the Rate of Calls"
description: "Make at most N calls per second to a remote API: throttle a stream with throttleShape, or share a token-bucket limiter built from Queue and Schedule."
keywords:
  - "Rate Limiting"
  - "Token Bucket"
  - "throttleShape"
  - "throttleEnforce"
  - "Queue"
  - "Schedule"
---

A remote API often allows only a fixed number of calls per second, such as 5, and rejects the rest with "429 Too Many Requests". In this guide we keep a program under such a limit. ZIO has no rate limiter type, so we build the limit from parts you already have: `ZStream#throttleShape` when the calls come from a stream, and a small shared `RateLimiter` made from a `Queue` and a `Schedule` when the calls come from many places in the program.

| Your situation                                               | Use                                                 |
| ------------------------------------------------------------ | --------------------------------------------------- |
| The calls come from a `ZStream`, or a list you can stream    | `rechunk(1).throttleShape(n, interval)(_.size)`     |
| Calls over the limit should be skipped, not delayed          | `rechunk(1).throttleEnforce(n, interval)(_.size)`   |
| The calls come from many fibers or many parts of the program | A shared `RateLimiter` built from `Queue` and `Schedule` |

## The Problem

Suppose a weather API allows 5 calls per second. A first attempt is to wait 200 milliseconds after each call:

```scala mdoc:compile-only
import zio._

def fetchForecast(city: String): UIO[String] = ZIO.succeed(s"sunny in $city")

val cities = List("Berlin", "Lisbon", "Oslo", "Rome", "Tokyo", "Lima")

val forecasts: UIO[List[String]] =
  ZIO.foreach(cities)(city => fetchForecast(city) <* ZIO.sleep(200.millis))
```

This works for one loop, but it has three problems. The calls run one after another, so the time each call takes is added to the 200-millisecond gap and the loop runs slower than the API allows. The limit lives inside this one loop, so a second loop elsewhere in the program can double the rate. And nothing here helps when the calls arrive as a stream or from many fibers.

The rest of this guide fixes all three. Every program below calls a simulated API that prints the time at which each call starts, so no network is needed. A `Timeline` (a small helper in the example project) prints that time in milliseconds since the program started. Times vary by a few milliseconds from run to run, and the first stream in a program starts a little late while the JVM warms up.

## Prerequisites

Add ZIO to your build. The stream sections also need `zio-streams`:

```scala
// ZIO core: Queue, Schedule, Semaphore and ZLayer for the shared limiter
libraryDependencies += "dev.zio" %% "zio"         % "@VERSION@"
// ZIO Streams: throttleShape and throttleEnforce
libraryDependencies += "dev.zio" %% "zio-streams" % "@VERSION@"
```

We assume you know how to fork fibers and how to build a simple `ZStream`. The [Basic Concurrency](../../overview/basic-concurrency.md) overview and the [ZStream reference](../../reference/stream/zstream/index.md) cover both.

## Rate Is Not the Same as Concurrency

A limit on **concurrency** says how many calls may run at the same moment. A limit on **rate** says how many calls may start in a period of time. The guide [Run Many Effects in Parallel with a Concurrency Limit](run-effects-in-parallel-with-a-limit.md) covers the first kind with `withParallelism` and `Semaphore`. A `Semaphore` does not limit the rate: when calls are short, its permits come back quickly and new calls start right away.

The program below makes 15 calls that each take 200 milliseconds, through a `Semaphore` with 5 permits:

```scala mdoc:compile-only
import zio._

def callApi: UIO[Unit] = ZIO.sleep(200.millis)

val program: UIO[Unit] =
  for {
    permits <- Semaphore.make(5)
    _       <- ZIO.foreachParDiscard(1 to 15)(_ => permits.withPermit(callApi))
  } yield ()
```

Output of `RateVsConcurrencyExample`:

```
   37 ms  call starts
   37 ms  call starts
   37 ms  call starts
   37 ms  call starts
   37 ms  call starts
  260 ms  call starts
  260 ms  call starts
  260 ms  call starts
  260 ms  call starts
  260 ms  call starts
  462 ms  call starts
  462 ms  call starts
  462 ms  call starts
  462 ms  call starts
  462 ms  call starts
```

Never more than 5 calls ran at once, yet all 15 started within half a second, a rate of about 30 calls per second. An API that allows 5 calls per second would reject most of them. To limit the rate, we need to control when each call may start.

## Limiting a Stream of Calls with throttleShape

When the calls come from a `ZStream`, such as ids read from a file or jobs taken from a queue, put `ZStream#throttleShape` in front of the call. It delays elements so that they leave the stream no faster than the rate you give it:

```scala mdoc:compile-only
import zio._
import zio.stream._

def callApi(id: Int): UIO[String] = ZIO.sleep(300.millis).as(s"result $id")

val calls: UIO[Unit] =
  ZStream
    .fromIterable(1 to 10)
    .rechunk(1)
    .throttleShape(5, 1.second)(_.size.toLong)
    .mapZIOPar(8)(callApi)
    .runDrain
```

`throttleShape(units, duration)(costFn)` uses a **token bucket**: a counter of tokens that refills at `units` tokens per `duration`. Each chunk of the stream costs `costFn(chunk)` tokens, and a chunk that costs more than the tokens in the bucket waits until enough have come in. Nothing is dropped. Here the cost of a chunk is its size, and `rechunk(1)` makes every chunk hold one element, so each call costs one token. The next section shows why `rechunk(1)` matters.

The bucket starts full, with `units` tokens. So the first 5 calls start at once, and after that one call starts every 200 milliseconds. Output of the first run of `ThrottleShapeExample`, where each call takes 300 milliseconds:

```
throttleShape(5, 1.second) then mapZIOPar(8):
  153 ms  call 1
  160 ms  call 2
  163 ms  call 3
  164 ms  call 4
  166 ms  call 5
  371 ms  call 6
  574 ms  call 7
  776 ms  call 8
  979 ms  call 9
 1182 ms  call 10
```

The rate is 5 calls per second on average, but the full bucket lets 9 calls start within the first second of this run. If the API counts calls in fixed one-second windows and allows no burst at all, give the bucket room for one token and refill it more often. `throttleShape(1, 200.millis)` spaces the calls evenly, one every 200 milliseconds:

```
throttleShape(1, 200.millis) then mapZIOPar(8):
    3 ms  call 1
  205 ms  call 2
  407 ms  call 3
  609 ms  call 4
  811 ms  call 5
 1013 ms  call 6
 1215 ms  call 7
 1417 ms  call 8
 1619 ms  call 9
 1821 ms  call 10
```

:::tip
Use `mapZIOPar(n)` after the throttle, not `mapZIO`. `ZStream#mapZIO` waits for each call to finish before it takes the next element, so when a call takes longer than the gap, the calls start less often than the limit allows. With `mapZIO` and 300-millisecond calls, the same stream started one call every 300 milliseconds:

```
throttleShape(5, 1.second) then mapZIO:
    5 ms  call 1
  308 ms  call 2
  610 ms  call 3
  911 ms  call 4
 1213 ms  call 5
...
```

The `n` of `mapZIOPar` caps the calls in flight, so set it high enough that the throttle, not `n`, decides when calls start. Above, at most 5 calls of 300 milliseconds overlap, so 8 is enough.
:::

<details>
<summary>ThrottleShapeExample.scala</summary>

```scala mdoc:embed:zio-examples/rate-limit/src/main/scala/ratelimit/ThrottleShapeExample.scala:show-line-numbers
```

</details>

### Allowing Short Bursts

The third parameter, `burst`, lets the bucket hold more than `units` tokens. It still starts with `units` tokens, but while the stream is idle it fills up to `units + burst`. A stream that has been quiet can then start a few extra calls at once:

```scala mdoc:compile-only
import zio._
import zio.stream._

def callApi(id: Int): UIO[Unit] = ZIO.unit

// The first ids arrive after two quiet seconds.
val ids: ZStream[Any, Nothing, Int] =
  ZStream.fromZIO(ZIO.sleep(2.seconds)).drain ++ ZStream.fromIterable(1 to 14)

val calls: UIO[Unit] =
  ids
    .rechunk(1)
    .throttleShape(5, 1.second, burst = 5)(_.size.toLong)
    .mapZIO(callApi)
    .runDrain
```

Output of `BurstExample`:

```
throttleShape(5, 1.second, burst = 5):
 2075 ms  call 1
 2077 ms  call 2
 2078 ms  call 3
 2078 ms  call 4
 2078 ms  call 5
 2079 ms  call 6
 2079 ms  call 7
 2079 ms  call 8
 2080 ms  call 9
 2080 ms  call 10
 2282 ms  call 11
 2483 ms  call 12
 2685 ms  call 13
 2886 ms  call 14
```

After two quiet seconds the bucket held 10 tokens, so 10 calls started at once. Then the calls went back to one every 200 milliseconds. Leave `burst` at its default of 0 unless the API documents that it accepts bursts.

## Why the Stream Needs rechunk(1)

A `ZStream` moves elements in chunks, and the throttle charges each chunk, not each element. `ZStream.fromIterable` puts the whole collection into one chunk, so without `rechunk(1)` the cost function sees one chunk of 10 ids. See [Streams Are Chunked by Default](../../reference/stream/zstream/streams-are-chunked-by-default.md) for more on chunks.

```scala mdoc:compile-only
import zio._
import zio.stream._

def callApi(id: Int): UIO[Unit] = ZIO.unit

val ids: ZStream[Any, Nothing, Int] = ZStream.fromIterable(1 to 10)

// The cost is the chunk size, but there is one chunk of 10.
val sizeCost: UIO[Unit] =
  ids.throttleShape(5, 1.second)(_.size.toLong).mapZIO(callApi).runDrain

// The cost is 1 per chunk, so all 10 ids cost 1 token.
val oneCost: UIO[Unit] =
  ids.throttleShape(5, 1.second)(_ => 1L).mapZIO(callApi).runDrain
```

Output of `ChunkCostExample`:

```
Chunk sizes: 10
No rechunk, cost = chunk size:
 1029 ms  call 1
 1032 ms  call 2
 1032 ms  call 3
 1032 ms  call 4
 1033 ms  call 5
 1033 ms  call 6
 1034 ms  call 7
 1034 ms  call 8
 1034 ms  call 9
 1034 ms  call 10
No rechunk, cost = 1 per chunk:
    2 ms  call 1
    2 ms  call 2
    3 ms  call 3
    3 ms  call 4
    3 ms  call 5
    3 ms  call 6
    4 ms  call 7
    4 ms  call 8
    4 ms  call 9
    4 ms  call 10
```

With the size as the cost, the chunk of 10 waited one second until the bucket could pay for it, and then all 10 calls started at once. With a cost of 1, the chunk passed at once and the throttle limited nothing. Put `rechunk(1)` right before the throttle whenever you mean "per element".

## Dropping Calls Instead of Delaying Them with throttleEnforce

`ZStream#throttleEnforce` takes the same parameters as `throttleShape`, but it drops a chunk that costs more than the tokens in the bucket, instead of waiting. Use it when an old element is worth nothing, such as a price update that a newer one replaces. The program below receives 10 ids per second and lets 5 per second through:

```scala mdoc:compile-only
import zio._
import zio.stream._

def callApi(id: Int): UIO[Int] = ZIO.succeed(id)

// One id every 100 milliseconds: 10 per second.
val ids: ZStream[Any, Nothing, Int] =
  ZStream.fromIterable(1 to 20).schedule(Schedule.spaced(100.millis))

val called: UIO[Chunk[Int]] =
  ids
    .rechunk(1)
    .throttleEnforce(5, 1.second)(_.size.toLong)
    .mapZIO(callApi)
    .runCollect
```

Output of `ThrottleEnforceExample`:

```
  193 ms  call 1
  307 ms  call 2
  409 ms  call 3
  511 ms  call 4
  612 ms  call 5
  816 ms  call 7
 1019 ms  call 9
 1222 ms  call 11
 1425 ms  call 13
 1627 ms  call 15
 1830 ms  call 17
 2033 ms  call 19
Called 12 of 20: 1, 2, 3, 4, 5, 7, 9, 11, 13, 15, 17, 19
```

The first 5 ids used the full bucket. After that, the bucket refilled one token every 200 milliseconds while ids arrived every 100 milliseconds, so every other id was dropped. The stream did not slow down, and 8 of the 20 ids were never sent.

The [Throttling](../../reference/stream/zstream/operations.md#throttling) section of the stream reference also covers `throttleShapeZIO` and `throttleEnforceZIO`, which take an effectful cost function.

<!-- Outline (to be replaced section by section):

Intro: goal (at most N calls per interval), three situations, decision table.

## The Problem
- A remote API allows N calls per second and answers 429 above that.
- "Before": ZIO.foreach with ZIO.sleep between calls: serial, adds call time to the gap, not shared.

## Prerequisites
- zio + zio-streams, links to Semaphore / ZStream / Schedule references.

## Rate Is Not the Same as Concurrency
- Semaphore(5) with 200 ms calls: 15 calls start within 0.4 s. Link H-2.

## Limiting a Stream of Calls with throttleShape
- rechunk(1).throttleShape(5, 1.second)(_.size).mapZIOPar(n)(call): timestamps.
- Token bucket: starts with `units` tokens, refills `units` per `duration`.
- mapZIO vs mapZIOPar when calls are slower than the gap.
- burst: tokens saved while idle.

## Why the Stream Needs rechunk(1)
- Cost is per chunk. Without rechunk: `_.size` waits then sends all; `_ => 1` limits nothing.

## Dropping Calls Instead of Delaying Them with throttleEnforce

## Sharing One Limit Across the Program
- RateLimiter built from Queue.dropping + refill fiber (forkScoped) inside ZLayer.scoped.
- Exact semantics: full bucket at start, one token per interval/n, FIFO waiters, counts starts,
  shutdown interrupts waiters. No-burst setting: make(1, interval / n).

## Combining a Rate Limit with a Concurrency Limit
- permits.withPermit(limiter(call)).

## Retrying When the Server Still Says 429
- limiter(call).retry(...) so each retry takes a new token. Link Schedule tutorial.

## Choosing Between Them (table)
## Running the Examples
## Going Further
-->
