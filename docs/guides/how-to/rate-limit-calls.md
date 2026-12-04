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
