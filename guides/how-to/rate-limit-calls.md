# Limit the Rate of Calls to an External Service

> Make at most N calls per second to a remote API: throttle a stream with throttleShape, or share a token-bucket limiter built from Queue and Schedule.

A remote API often allows only a fixed number of calls per second, such as 5, and rejects the rest with "429 Too Many Requests". In this guide we keep a program under such a limit. ZIO has no rate limiter type, so we build the limit from parts you already have: `ZStream#throttleShape` when the calls come from a stream, and a small shared `RateLimiter` made from a `Queue` and a `Schedule` when the calls come from many places in the program.

| Your situation                                               | Use                                                      |
| ------------------------------------------------------------ | -------------------------------------------------------- |
| The calls come from a `ZStream`, or a list you can stream    | `rechunk(1).throttleShape(n, interval)(_.size)`          |
| Calls over the limit should be skipped, not delayed          | `rechunk(1).throttleEnforce(n, interval)(_.size)`        |
| The calls come from many fibers or many parts of the program | A shared `RateLimiter` built from `Queue` and `Schedule` |

## The Problem

Suppose a weather API allows 5 calls per second. A first attempt is to wait 200 milliseconds after each call:

```scala
import zio._

def fetchForecast(city: String): UIO[String] = ZIO.succeed(s"sunny in $city")

val cities = List("Berlin", "Lisbon", "Oslo", "Rome", "Tokyo", "Lima")

val forecasts: UIO[List[String]] =
  ZIO.foreach(cities)(city => fetchForecast(city) <* ZIO.sleep(200.millis))
```

This works for one loop, but it has three problems. The calls run one after another, so the time each call takes is added to the 200-millisecond gap and the loop runs slower than the API allows. The limit lives inside this one loop, so a second loop elsewhere in the program can double the rate. And nothing here helps when the calls arrive as a stream or from many fibers.

The rest of this guide fixes all three. Every program below calls a simulated API that prints the time at which each call starts, so no network is needed. A `Timeline` (a small helper in the example project) prints that time in milliseconds since the program started. Times vary by a few milliseconds from run to run, and the first stream in a program starts a little later than the others.

## Prerequisites

Add ZIO to your build. The stream sections also need `zio-streams`:

```scala
// ZIO core: Queue, Schedule, Semaphore and ZLayer for the shared limiter
libraryDependencies += "dev.zio" %% "zio"         % "2.1.27"
// ZIO Streams: throttleShape and throttleEnforce
libraryDependencies += "dev.zio" %% "zio-streams" % "2.1.27"
```

We assume you know how to fork fibers and how to build a simple `ZStream`. The [Basic Concurrency](../../overview/basic-concurrency.md) overview and the [ZStream reference](../../reference/stream/zstream/index.md) cover both.

## Rate Is Not the Same as Concurrency

A limit on **concurrency** says how many calls may run at the same moment. A limit on **rate** says how many calls may start in a period of time. The guide [Run Many Effects in Parallel with a Concurrency Limit](run-effects-in-parallel-with-a-limit.md) covers the first kind with `withParallelism` and `Semaphore`. A `Semaphore` does not limit the rate: when calls are short, its permits come back quickly and new calls start right away.

The program below makes 15 calls that each take 200 milliseconds, through a `Semaphore` with 5 permits:

```scala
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

```scala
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

The rate is 5 calls per second on average, but the full bucket let 9 calls start before the 1000 ms mark in this run. If the API counts calls in fixed one-second windows and allows no burst at all, give the bucket room for one token and refill it more often. `throttleShape(1, 200.millis)` spaces the calls evenly, one every 200 milliseconds:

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
Use `ZStream#mapZIOPar(n)` after the throttle, not `ZStream#mapZIO`. `ZStream#mapZIO` waits for each call to finish before it takes the next element, so when a call takes longer than the gap, the calls start less often than the limit allows. With `mapZIO` and 300-millisecond calls, the same stream started one call every 300 milliseconds:

```
throttleShape(5, 1.second) then mapZIO:
    5 ms  call 1
  308 ms  call 2
  610 ms  call 3
  911 ms  call 4
 1213 ms  call 5
...
```

The `n` of `mapZIOPar` caps the calls in flight, so set it high enough that the throttle, not `n`, decides when calls start. Above, at most 6 calls of 300 milliseconds overlap, so 8 is enough.
:::

<details>
<summary>ThrottleShapeExample.scala</summary>

```scala title="zio-examples/rate-limit/src/main/scala/ratelimit/ThrottleShapeExample.scala" showLineNumbers
package ratelimit

import zio._
import zio.stream._

/**
 * Limits a stream of calls to 5 per second with `throttleShape`, first with
 * `mapZIOPar` and then with `mapZIO`, when each call takes 300 milliseconds.
 * The last run spaces the calls evenly, one every 200 milliseconds.
 */
object ThrottleShapeExample extends ZIOAppDefault {

  def callApi(timeline: Timeline, id: Int): UIO[String] =
    timeline.log(s"call $id") *> ZIO.sleep(300.millis).as(s"result $id")

  val ids: ZStream[Any, Nothing, Int] = ZStream.fromIterable(1 to 10)

  val run =
    for {
      _        <- Console.printLine("throttleShape(5, 1.second) then mapZIOPar(8):")
      timeline <- Timeline.make
      _ <- ids
             .rechunk(1)
             .throttleShape(5, 1.second)(_.size.toLong)
             .mapZIOPar(8)(callApi(timeline, _))
             .runDrain
      _        <- Console.printLine("throttleShape(5, 1.second) then mapZIO:")
      timeline <- Timeline.make
      _ <- ids
             .rechunk(1)
             .throttleShape(5, 1.second)(_.size.toLong)
             .mapZIO(callApi(timeline, _))
             .runDrain
      _        <- Console.printLine("throttleShape(1, 200.millis) then mapZIOPar(8):")
      timeline <- Timeline.make
      _ <- ids
             .rechunk(1)
             .throttleShape(1, 200.millis)(_.size.toLong)
             .mapZIOPar(8)(callApi(timeline, _))
             .runDrain
    } yield ()
}
```

</details>

### Allowing Short Bursts

The third parameter, `burst`, lets the bucket hold more than `units` tokens. It still starts with `units` tokens, but while the stream is idle it fills up to `units + burst`. A stream that has been quiet can then start a few extra calls at once:

```scala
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

A `ZStream` moves elements in chunks, and the throttle charges each chunk, not each element. `ZStream.fromIterable` emits a collection in chunks of up to `DefaultChunkSize` elements, so a small collection such as these 10 ids arrives as one chunk, and without `rechunk(1)` the cost function sees one chunk of 10 ids. See [Streams Are Chunked by Default](../../reference/stream/zstream/streams-are-chunked-by-default.md) for more on chunks. The program below applies the throttle with two different cost functions to the same stream:

```scala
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

`ZStream#throttleEnforce` takes the same parameters as `ZStream#throttleShape`, but it drops a chunk that costs more than the tokens in the bucket, instead of waiting. Use it when an old element is worth nothing, such as a price update that a newer one replaces. The program below receives 10 ids per second and lets 5 per second through:

```scala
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

## Sharing One Limit Across the Program

A throttle limits one stream. When several fibers or several parts of the program call the same API, they must all draw from one limit. We build a small `RateLimiter` service for that. It is the same token bucket, made from core parts:

- A `Queue` holds the tokens. `Queue.dropping(calls)` makes a queue with room for `calls` tokens that silently drops any token offered while it is full, so the bucket never holds more than `calls`.
- A background fiber adds one token every `interval / calls`, repeated with `Schedule.fixed`.
- Each call first takes a token with `Queue#take`, which waits while the queue is empty.

The service has one class and one companion object:

```scala
import zio._

final class RateLimiter private (tokens: Queue[Unit]) {

  /** Waits for a token, then runs `call`. */
  def apply[R, E, A](call: ZIO[R, E, A]): ZIO[R, E, A] =
    tokens.take *> call
}

object RateLimiter {

  def make(calls: Int, interval: Duration): ZIO[Scope, Nothing, RateLimiter] =
    for {
      tokens <- Queue.dropping[Unit](calls)
      _      <- tokens.offerAll(List.fill(calls)(()))
      _      <- tokens.offer(()).repeat(Schedule.fixed(interval.dividedBy(calls.toLong))).forkScoped
      _      <- ZIO.addFinalizer(tokens.shutdown)
    } yield new RateLimiter(tokens)

  def layer(calls: Int, interval: Duration): ULayer[RateLimiter] =
    ZLayer.scoped(make(calls, interval))
}
```

`RateLimiter.make` fills the bucket, starts the refill fiber with `ZIO#forkScoped`, and registers a finalizer (an effect that runs when the scope closes) that shuts the queue down. `RateLimiter.layer` wraps it in `ZLayer.scoped`, so the refill fiber lives exactly as long as the layer. This is the pattern from [Run a Background Job for the Lifetime of the Application](run-a-background-job.md).

Every part of the program that calls the API asks for the `RateLimiter` and wraps its call with it. The program below loads users, orders and invoices at the same time, 4 calls each, through one shared limiter:

```scala
def callApi(caller: String, n: Int): UIO[Unit] = ZIO.unit

def loadAll(caller: String): ZIO[RateLimiter, Nothing, Unit] =
  ZIO.serviceWithZIO[RateLimiter] { limiter =>
    ZIO.foreachDiscard(1 to 4)(n => limiter(callApi(caller, n)))
  }

val program: ZIO[RateLimiter, Nothing, Unit] =
  ZIO.foreachParDiscard(List("users", "orders", "invoices"))(loadAll)

val run = program.provide(RateLimiter.layer(5, 1.second))
```

Output of the first two runs of `SharedLimiterExample`, with `RateLimiter.layer(5, 1.second)` and then `RateLimiter.layer(1, 200.millis)`:

```
RateLimiter.layer(5, 1.second):
   12 ms  orders call 1
   12 ms  invoices call 1
   13 ms  orders call 2
   12 ms  users call 1
   14 ms  invoices call 2
  219 ms  orders call 3
  408 ms  users call 2
  608 ms  invoices call 3
  808 ms  orders call 4
 1008 ms  users call 3
 1208 ms  invoices call 4
 1408 ms  users call 4
RateLimiter.layer(1, 200.millis):
    0 ms  users call 1
  200 ms  orders call 1
  400 ms  invoices call 1
  600 ms  users call 2
  800 ms  orders call 2
 1000 ms  invoices call 2
 1200 ms  users call 3
 1400 ms  orders call 3
 1600 ms  invoices call 3
 1800 ms  users call 4
 2000 ms  orders call 4
 2200 ms  invoices call 4
```

The three callers together stayed under the limit. Here is exactly what this limiter does:

- **It starts full.** `RateLimiter.make(5, 1.second)` lets the first 5 calls start at once, then one more every 200 milliseconds. As with `ZStream#throttleShape`, 9 calls started before the 1000 ms mark in this run. `RateLimiter.make(1, 200.millis)` has room for one token, so it spaces the calls evenly, one every 200 milliseconds.
- **It saves at most `calls` tokens.** Tokens added while the bucket is full are dropped, so a long quiet period never allows more than `calls` calls at once.
- **Waiting callers take turns.** `Queue#take` serves waiting fibers in the order they arrived, so no caller is starved. In the output, `users`, `orders` and `invoices` took turns.
- **It limits when calls start, not how long they run.** A slow call keeps running while the next calls start. To also cap the calls in flight, add a `Semaphore`, as the next section shows.
- **A call uses its token even if it fails.** The token is taken before the call runs and is never given back.
- **Shutdown interrupts waiting callers.** When the layer's scope closes, the refill fiber stops and the queue shuts down. A fiber still waiting for a token is interrupted rather than left waiting forever.

The last run of `SharedLimiterExample` closes the scope of a `make(2, 1.second)` limiter while calls 3 and 4 still wait for a token:

```
Scope closes while calls 3 and 4 wait:
    2 ms  call 1
    2 ms  call 2
call 1: done, call 2: done, call 3: interrupted, call 4: interrupted
```

<details>
<summary>SharedLimiterExample.scala</summary>

```scala title="zio-examples/rate-limit/src/main/scala/ratelimit/SharedLimiterExample.scala" showLineNumbers
package ratelimit

import zio._

/**
 * Three parts of a program call the same service through one shared
 * `RateLimiter`. The last part shows what a waiting caller sees when the
 * limiter's scope closes.
 */
object SharedLimiterExample extends ZIOAppDefault {

  def callApi(timeline: Timeline, caller: String, n: Int): UIO[Unit] =
    timeline.log(s"$caller call $n")

  def loadAll(timeline: Timeline, caller: String): ZIO[RateLimiter, Nothing, Unit] =
    ZIO.serviceWithZIO[RateLimiter] { limiter =>
      ZIO.foreachDiscard(1 to 4)(n => limiter(callApi(timeline, caller, n)))
    }

  val program: ZIO[RateLimiter, Nothing, Unit] =
    for {
      timeline <- Timeline.make
      _        <- ZIO.foreachParDiscard(List("users", "orders", "invoices"))(loadAll(timeline, _))
    } yield ()

  val shutdown =
    for {
      timeline <- Timeline.make
      callers <- ZIO.scoped {
                   for {
                     limiter <- RateLimiter.make(2, 1.second)
                     callers <- ZIO.foreach(1 to 4)(n => limiter(timeline.log(s"call $n")).fork)
                     _       <- ZIO.sleep(100.millis)
                   } yield callers
                 }
      exits <- ZIO.foreach(callers)(_.await)
      _ <- Console.printLine(
             exits.zipWithIndex.map { case (exit, i) =>
               s"call ${i + 1}: ${if (exit.isInterrupted) "interrupted" else "done"}"
             }.mkString(", ")
           )
    } yield ()

  val run =
    for {
      _ <- Console.printLine("RateLimiter.layer(5, 1.second):")
      _ <- program.provide(RateLimiter.layer(5, 1.second))
      _ <- Console.printLine("RateLimiter.layer(1, 200.millis):")
      _ <- program.provide(RateLimiter.layer(1, 200.millis))
      _ <- Console.printLine("Scope closes while calls 3 and 4 wait:")
      _ <- shutdown
    } yield ()
}
```

</details>

## Combining a Rate Limit with a Concurrency Limit

Some APIs limit both: at most 5 calls per second and at most 2 at once. Use the `RateLimiter` for the first and a `Semaphore` for the second. Take the permit first and the token second, so that a call takes its token only when it is ready to start:

```scala
def callApi(id: Int): UIO[Unit] = ZIO.sleep(100.millis)

val program: UIO[Unit] =
  ZIO.scoped {
    for {
      limiter <- RateLimiter.make(5, 1.second)
      permits <- Semaphore.make(2)
      _       <- ZIO.foreachParDiscard(1 to 10)(id => permits.withPermit(limiter(callApi(id))))
    } yield ()
  }
```

Output of `CombinedLimitsExample`, with calls that take 100 milliseconds:

```
   51 ms  call 7 starts
   51 ms  call 10 starts
  164 ms  call 9 starts
  164 ms  call 8 starts
  266 ms  call 3 starts
  266 ms  call 4 starts
  429 ms  call 5 starts
  629 ms  call 6 starts
  829 ms  call 2 starts
 1029 ms  call 1 starts
```

While the bucket still had tokens, the `Semaphore` was the limit: calls started two at a time, as soon as the previous two finished. Once the bucket was empty, the rate was the limit: one call every 200 milliseconds.

## Retrying When the Server Still Says 429

Even under your own limit, the server can reject a call, for example when another client shares the same API key. Retry those calls with a `Schedule`, and put the retry outside the limiter, so that every attempt waits for its own token:

```scala
sealed trait ApiError
object ApiError {
  case object TooManyRequests          extends ApiError
  final case class Failed(status: Int) extends ApiError
}

def callApi: IO[ApiError, String] = ZIO.fail(ApiError.TooManyRequests)

val retryOn429: Schedule[Any, ApiError, Any] =
  Schedule.exponential(100.millis).whileInput[ApiError](_ == ApiError.TooManyRequests) &&
    Schedule.recurs(5)

def callWithRetry(limiter: RateLimiter): IO[ApiError, String] =
  limiter(callApi).retry(retryOn429)
```

The schedule waits 100 milliseconds, then 200, then 400, and so on, retries only on `TooManyRequests`, and gives up after 5 retries. Output of `RetryExample`, where the simulated server rejects the first two attempts and the limiter is `RateLimiter.make(1, 500.millis)`:

```
   18 ms  attempt 1
  523 ms  attempt 2
 1018 ms  attempt 3
 1019 ms  result: 200 OK
```

Each retry waited for its back-off delay and then for the next token, so the attempts were about 500 milliseconds apart. [Schedule Step by Step](../tutorials/retry-and-repeat-policies-with-schedule.md) explains `Schedule.exponential`, `Schedule#whileInput` and how to combine schedules.

## Choosing Between Them

| Tool                                           | Limits                              | Calls over the limit | Use it when                                      |
| ---------------------------------------------- | ----------------------------------- | -------------------- | ------------------------------------------------ |
| `Semaphore#withPermit`                         | Calls in flight                     | Wait                 | The API limits concurrent calls, not their rate  |
| `rechunk(1).throttleShape(n, interval)`        | Calls started by one stream         | Wait                 | The calls come from one stream                   |
| `rechunk(1).throttleEnforce(n, interval)`      | Calls started by one stream         | Dropped              | Late calls are worth nothing                     |
| Shared `RateLimiter`                           | Calls started by the whole program  | Wait, in turn        | Many fibers or parts of the program call the API |
| `RateLimiter` inside `Semaphore#withPermit`    | Both rate and calls in flight       | Wait                 | The API limits both                              |

## Running the Examples

The companion source files for this guide live in the `zio-examples/rate-limit` directory of the ZIO repository. Clone the repository and run any program with sbt:

```bash
git clone https://github.com/zio/zio.git
cd zio/zio-examples/rate-limit
sbt "runMain ratelimit.ThrottleShapeExample"
```

The other programs are `RateVsConcurrencyExample`, `BurstExample`, `ChunkCostExample`, `ThrottleEnforceExample`, `SharedLimiterExample`, `CombinedLimitsExample` and `RetryExample`. All of them live in the `ratelimit` package, next to `RateLimiter.scala` and the `Timeline.scala` helper.

## Going Further

- [Run Many Effects in Parallel with a Concurrency Limit](run-effects-in-parallel-with-a-limit.md) covers limits on calls in flight.
- The [Throttling](../../reference/stream/zstream/operations.md#throttling) section of the stream reference lists every throttle operator.
- The [Queue reference](../../reference/concurrency/primitives/queue.md) covers the dropping and sliding strategies.
- [Run a Background Job for the Lifetime of the Application](run-a-background-job.md) explains why the refill fiber uses `forkScoped` inside `ZLayer.scoped`.
- [Schedule Step by Step](../tutorials/retry-and-repeat-policies-with-schedule.md) shows the other schedules, including `Schedule.fixed` and `Schedule.exponential`.
