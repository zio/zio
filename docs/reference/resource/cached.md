---
id: cached
title: "Cached: Automatic and Manual Resource Caching"
sidebar_label: Cached
description: "Cached provides automatic and manual caching of expensive resourceful values with scheduled refresh policies and graceful error handling."
keywords:
  - Cached
  - "Resource Caching"
  - "Automatic Refresh"
  - "Manual Refresh"
  - "Resource Management"
  - "Cache Invalidation"
  - "Schedule"
---

`Cached[Error, Resource]` is a container for a possibly resourceful value that is loaded into memory and can be refreshed either manually or automatically according to a schedule. It provides a way to cache expensive computations or resource acquisitions with configurable refresh policies.

## Motivation

In many applications, we need to periodically acquire expensive resources or compute costly values. However, doing this on-demand each time can be inefficient:

- **Expensive Resource Acquisition**: Connecting to a database, establishing a network connection, or fetching data from a remote service can be time-consuming.
- **Repetitive Computation**: Some values are expensive to compute and don't change frequently, so recomputing them repeatedly wastes CPU cycles.
- **Unpredictable Latency**: Without caching, every access to a resource introduces unpredictable latency.

The traditional approach is to cache values manually:
- Store the computed value in a mutable reference
- Invalidate it when it becomes stale
- Recompute only when needed

This approach has problems:
- Manual cache invalidation is error-prone
- Refresh timing must be managed explicitly
- Failed refreshes can invalidate previously working cached values
- Coordinating cache updates with resource acquisition is tricky

`Cached` solves these problems by:
- Providing two simple refresh strategies: **manual** (you control when to refresh) and **automatic** (scheduled by a `Schedule`)
- Keeping the previous value when a refresh fails, so `get` keeps returning it (graceful degradation)
- Tying the lifetime of cached resources to a `Scope`
- Supporting both simple values and complex resourceful effects

## Quick Showcase

Here are the two main ways to use `Cached`:

**Manual Refresh** — You control when to refresh:

```scala mdoc:reset:invisible
import zio._
```

Create a cache and manually trigger a refresh:

```scala mdoc:compile-only
import zio._

object ManualRefreshExample extends ZIOAppDefault {
  def run = ZIO.scoped {
    for {
      ref <- Ref.make(0)
      cached <- Cached.manual(ref.get)
      value1 <- cached.get
      _ <- ZIO.debug(s"First value: $value1")
      _ <- ref.set(42)
      _ <- cached.refresh
      value2 <- cached.get
      _ <- ZIO.debug(s"Second value: $value2")
    } yield ()
  }
}
```

**Automatic Refresh** — A schedule controls refresh timing:

```scala mdoc:compile-only
import zio._

object AutoRefreshExample extends ZIOAppDefault {
  def run = ZIO.scoped {
    for {
      ref <- Ref.make(0)
      cached <- Cached.auto(ref.get, Schedule.spaced(1.second))
      value1 <- cached.get
      _ <- ZIO.debug(s"Current value: $value1")
      _ <- ref.set(99)
      _ <- ZIO.sleep(1500.millis)
      value2 <- cached.get
      _ <- ZIO.debug(s"Value after refresh: $value2")
    } yield ()
  }
}
```

The output:

```
Current value: 0
Value after refresh: 99
```

## Construction

`Cached` is created using two companion object methods:

### `Cached.manual`

Creates a cache that must be manually refreshed by calling the `Cached#refresh` method.

**Signature:**
```scala
object Cached {
  def manual[R, Error, Resource](
    acquire: ZIO[R, Error, Resource]
  ): ZIO[R with Scope, Nothing, Cached[Error, Resource]]
}
```

**Parameters:**
- `acquire`: A `ZIO` effect that acquires or computes the resource. It runs once when the `Cached` is created and again on each call to `refresh`.

**Returns:** A scoped effect that produces a `Cached` value.

**Description:**
The `Cached.manual` constructor creates a cache that stores the result of the `acquire` effect. The value is acquired when the cache is created; after that, it changes only when we call `Cached#refresh`. When that first acquisition fails, the constructor still succeeds, and `get` fails with the error until a `refresh` succeeds. This is useful when:
- Refresh timing is event-driven (e.g., triggered by user action)
- You need fine-grained control over when refreshes happen
- The refresh pattern is irregular or unpredictable

To create a manual cache that you can refresh on demand:

```scala mdoc:compile-only
import zio._

object ManualCacheExample extends ZIOAppDefault {
  def run = ZIO.scoped {
    for {
      ref <- Ref.make("initial")
      cached <- Cached.manual(ref.get)
      v1 <- cached.get
      _ <- ZIO.debug(s"Value: $v1")
      _ <- ref.set("updated")
      _ <- cached.refresh
      v2 <- cached.get
      _ <- ZIO.debug(s"Value after refresh: $v2")
    } yield ()
  }
}
```

### `Cached.auto`

Creates a cache that is automatically refreshed according to a schedule policy.

**Signature:**
```scala
object Cached {
  def auto[R, Error, Resource](
    acquire: ZIO[R, Error, Resource], 
    policy: Schedule[Any, Any, Any]
  ): ZIO[R with Scope, Nothing, Cached[Error, Resource]]
}
```

**Parameters:**
- `acquire`: A `ZIO` effect that acquires or computes the resource.
- `policy`: A `Schedule` that determines when refreshes occur. The schedule is run in a daemon fiber spawned by the auto cache.

**Returns:** A scoped effect that produces a `Cached` value.

**Description:**
The `Cached.auto` constructor creates a cache that refreshes automatically according to the provided schedule. This is useful when:
- Refresh timing is regular and predictable (e.g., every N seconds)
- You want the cache to stay fresh without manual intervention
- The resource should be periodically reloaded (e.g., configuration, slowly-changing data)

**Important Notes:**
- The acquisition runs once when the cache is created. The first scheduled refresh happens after the first delay of the policy.
- Error retrying is NOT performed automatically. If you need retry logic, apply retry policies to the `acquire` effect before passing it to `Cached.auto`.
- A failed refresh leaves the previous value in the cache, but it ends automatic refreshing: no more scheduled refreshes run. A later call to `refresh` still works.
- The refreshes run in a daemon fiber, which stops when the scope is closed, when the schedule is done, or at the first failed refresh.

To create an automatic cache that refreshes on a fixed schedule:

```scala mdoc:compile-only
import zio._

object AutoCacheExample extends ZIOAppDefault {
  def run = ZIO.scoped {
    for {
      cached <- Cached.auto(
        Clock.instant.map(now => s"Timestamp: $now"),
        Schedule.spaced(1.second)
      )
      value1 <- cached.get
      _ <- ZIO.debug(value1)
      _ <- ZIO.sleep(1500.millis)
      value2 <- cached.get
      _ <- ZIO.debug(value2)
    } yield ()
  }
}
```

The second timestamp is about one second later than the first, because the scheduled refresh ran in between.

### Auto Cache with Retry Policy

If you need automatic refresh with error recovery, apply retry policies to the `acquire` effect:

```scala mdoc:compile-only
import zio._

object AutoCacheWithRetryExample extends ZIOAppDefault {
  def run = ZIO.scoped {
    for {
      ref <- Ref.make[Either[String, Int]](Right(42))
      acquire = ref.get.absolve.retry(Schedule.recurs(3))
      cached <- Cached.auto(acquire, Schedule.spaced(5.seconds))
      value1 <- cached.get
      _ <- ZIO.debug(s"Value: $value1")
    } yield ()
  }
}
```

## Core Operations

The core operations of `Cached` provide simple methods to retrieve and update cached values.

### `Cached#get`

Retrieves the currently cached value.

**Signature:**
```scala
sealed trait Cached[+Error, +Resource] {
  def get: IO[Error, Resource]
}
```

**Returns:** An effect that produces the cached resource, or fails with the error of the acquisition when no acquisition has succeeded yet.

**Description:**
The `Cached#get` method returns the value of the last successful acquisition. The acquisition already runs when the `Cached` is created, so `get` works without calling `refresh` first. It fails only when that first acquisition failed and no `refresh` has succeeded since. After a refresh fails, `get` still returns the value from before that refresh.

**Behavior:**
- Returns the value of the last successful acquisition
- Fails with the acquisition's error only when the first acquisition, at creation, failed and no `refresh` has succeeded since
- Does not trigger a refresh (see `Cached#refresh` for that)
- Does not wait for a refresh in progress: it returns the value from before that refresh

To retrieve the cached value right after the cache is created:

```scala mdoc:compile-only
import zio._

object GetExample extends ZIOAppDefault {
  def run = ZIO.scoped {
    for {
      ref <- Ref.make(100)
      cached <- Cached.manual(ref.get)
      value <- cached.get
      _ <- ZIO.debug(s"Cached value: $value")
    } yield ()
  }
}
```

### `Cached#refresh`

Manually refreshes the cached value by re-executing the `acquire` effect.

**Signature:**
```scala
sealed trait Cached[+Error, +Resource] {
  def refresh: IO[Error, Unit]
}
```

**Returns:** An effect that completes when the refresh is done, or fails if the refresh fails.

**Description:**
The `Cached#refresh` method releases the resources of the current value, then runs the `acquire` effect again, and returns when that acquisition has finished. On success, the new value replaces the old one. On failure, `refresh` fails with the error and the cache keeps the previous value, whose resources have already been released. Scheduled refreshes in `auto` caches call the same `refresh`, so they follow the same rules.

**Behavior:**
- Releases the resources of the current value, then re-executes the `acquire` effect
- Updates the cache on success
- Keeps the previous value on failure
- Returns when the refresh completes; the acquisition runs uninterruptibly
- In `auto` caches, refreshes also happen automatically according to the schedule

To manually refresh a cache and retrieve the updated value:

```scala mdoc:compile-only
import zio._

object RefreshExample extends ZIOAppDefault {
  def run = ZIO.scoped {
    for {
      ref <- Ref.make("data-v1")
      cached <- Cached.manual(ref.get)
      v1 <- cached.get
      _ <- ZIO.debug(s"First version: $v1")
      _ <- ref.set("data-v2")
      _ <- cached.refresh
      v2 <- cached.get
      _ <- ZIO.debug(s"Second version: $v2")
    } yield ()
  }
}
```

## Graceful Error Handling

When a refresh fails, `Cached` keeps the value from before that refresh, so `get` keeps returning it. Two things change, though:

- In an `auto` cache, the failed refresh ends automatic refreshing. No more scheduled refreshes run, but a later call to `refresh` still works.
- The resources of the previous value were released before the failed acquisition started, so for a resourceful value, `get` returns a value whose resources are already released.

To observe how a cache keeps the previous value when a refresh fails, and how automatic refreshing stops:

```scala mdoc:compile-only
import zio._

object GracefulDegradationExample extends ZIOAppDefault {
  def run = ZIO.scoped {
    for {
      ref <- Ref.make[Either[String, String]](Right("initial-data"))
      acquire = ref.get.absolve
      cached <- Cached.auto(acquire, Schedule.spaced(1.second))
      v1 <- cached.get
      _ <- ZIO.debug(s"Initial value: $v1")
      _ <- ref.set(Left("error"))
      _ <- ZIO.sleep(1500.millis) // the scheduled refresh fails
      v2 <- cached.get
      _ <- ZIO.debug(s"Value despite refresh failure: $v2")
      _ <- ref.set(Right("new-data"))
      _ <- ZIO.sleep(1500.millis) // no scheduled refresh runs any more
      v3 <- cached.get
      _ <- ZIO.debug(s"Value after the source recovered: $v3")
      _ <- cached.refresh
      v4 <- cached.get
      _ <- ZIO.debug(s"Value after a manual refresh: $v4")
    } yield ()
  }
}
```

The output:

```
Initial value: initial-data
Value despite refresh failure: initial-data
Value after the source recovered: initial-data
Value after a manual refresh: new-data
```

Even though the refresh fails (because the ref contains a `Left`), `Cached#get` still returns `"initial-data"`, so the application continues with the stale value instead of failing. The failed refresh also ended automatic refreshing, so the cache does not pick up `"new-data"` until we call `refresh` ourselves.

## Scoped Resource Management

`Cached` uses ZIO's resource system to manage its lifetime. Both `Cached.manual` and `Cached.auto` return a scoped effect:

```scala mdoc:compile-only
import zio._

object ScopedCacheExample extends ZIOAppDefault {
  def run = ZIO.scoped {
    for {
      cached <- Cached.manual(ZIO.succeed(42))
      value <- cached.get
      _ <- ZIO.debug(value)
    } yield ()
  }
}
```

The `ZIO.scoped` combinator creates a `Scope`, passes it to the cache creation, and ensures cleanup when the scope exits: the resources of the current value are released, and for `auto` caches, the daemon fiber that runs the scheduled refreshes is interrupted.

## Behavior Details

- **Environment**: the constructors read the environment of `acquire` once, when the cache is created, and every refresh runs `acquire` with that environment.
- **First scheduled refresh**: in an `auto` cache, the first scheduled refresh runs after the first delay of the policy, not at creation.
- **Concurrent reads**: `get` does not wait for a refresh in progress; it returns the value from before that refresh.
- **Interruption**: interrupting `refresh` while `acquire` runs takes effect after `acquire` finishes. The cache then keeps the previous value, whose resources were already released, and the resources of the new value stay acquired until the enclosing `Scope` closes.
- **Implementation**: `Cached` is a sealed trait, created only by `Cached.manual` and `Cached.auto`, and it is built on [`ScopedRef`](scopedref.md).

## Integration with Schedule

The `Schedule` type provides powerful timing policies for `auto` caches. Here are some common patterns:

To wait a fixed delay after each refresh ends before the next one starts, use `Schedule.spaced`. A refresh that takes longer does not shorten the delay:

```scala mdoc:compile-only
import zio._

val acquire = ZIO.succeed(42)
val cache = Cached.auto(acquire, Schedule.spaced(5.seconds))
```

To start a refresh at a fixed interval, measured from the start of each refresh, use `Schedule.fixed`. When a refresh takes longer than the interval, the next one starts right away, and missed refreshes do not pile up:

```scala mdoc:compile-only
import zio._

val acquire = ZIO.succeed(42)
val cache = Cached.auto(acquire, Schedule.fixed(5.seconds))
```

To limit automatic refreshes to a maximum number of times, combine a delay with `Schedule.recurs`. This cache refreshes every 5 seconds, at most 10 times:

```scala mdoc:compile-only
import zio._

val acquire = ZIO.succeed(42)
val cache = Cached.auto(acquire, Schedule.spaced(5.seconds) && Schedule.recurs(10))
```

`Schedule.recurs(10)` alone has no delay, so it would refresh 10 times in a row right after the cache is created and then stop.

**Exponential Backoff (for retrying):**
Apply retry to the acquire effect:
```scala mdoc:compile-only
import zio._

val acquire: ZIO[Any, String, Int] = ZIO.succeed(42)
val acquireWithRetry = acquire.retry(Schedule.exponential(100.millis))
val cache = Cached.auto(acquireWithRetry, Schedule.spaced(5.seconds))
```

## Common Patterns

Here are some practical examples of using `Cached` for common scenarios:

### Caching with Resource Acquisition

The `acquire` effect can be a scoped resource, built with `ZIO.acquireRelease`. Its release runs at a different time for the first value than for the values that `refresh` acquires:

- The resources of the value acquired when the cache is created are released at the next refresh.
- The resources of every value acquired by `refresh`, including scheduled refreshes in `auto` caches, stay acquired until the `Scope` in which the `Cached` was created closes, even after a later refresh has replaced the value.

```scala mdoc:compile-only
import zio._

object ResourceCacheExample extends ZIOAppDefault {
  final case class Connection(id: Int)

  def acquireConnection(ids: Ref[Int]): ZIO[Scope, Nothing, Connection] =
    ZIO.acquireRelease(
      ids.updateAndGet(_ + 1).map(Connection(_)).tap(c => ZIO.debug(s"Opening connection ${c.id}"))
    )(c => ZIO.debug(s"Closing connection ${c.id}"))

  def run = ZIO.scoped {
    for {
      ids    <- Ref.make(0)
      cached <- Cached.manual(acquireConnection(ids))
      _      <- cached.refresh
      _      <- cached.refresh
      conn   <- cached.get
      _      <- ZIO.debug(s"Using connection ${conn.id}")
    } yield ()
  }
}
```

The output:

```
Opening connection 1
Closing connection 1
Opening connection 2
Opening connection 3
Using connection 3
Closing connection 3
Closing connection 2
```

Connection 2 stays open after the second refresh has replaced it, until the scope closes. With `Cached.auto`, each scheduled refresh of such a resource keeps one more value acquired until the scope closes. When the previous value must be released at every refresh, a [`ScopedRef`](scopedref.md) updated with `set` releases the old resources before it acquires the new ones.

### Caching with Fallback

Combine `Cached` with error handling for resilient systems:

```scala mdoc:compile-only
import zio._

object CacheWithFallbackExample extends ZIOAppDefault {
  def run = ZIO.scoped {
    for {
      ref <- Ref.make[Either[String, Int]](Right(1))
      cached <- Cached.auto(ref.get.absolve, Schedule.spaced(5.seconds))
      value <- cached.get.catchAll(_ => ZIO.succeed(0))
      _ <- ZIO.debug(s"Value (with fallback): $value")
    } yield ()
  }
}
```

### Manual Cache for Event-Driven Refresh

When refreshes are triggered by external events:

```scala mdoc:compile-only
import zio._

object EventDrivenCacheExample extends ZIOAppDefault {
  def run = ZIO.scoped {
    for {
      ref <- Ref.make("config-v1")
      cached <- Cached.manual(ref.get)
      v1 <- cached.get
      _ <- ZIO.debug(s"Initial config: $v1")
      _ <- ref.set("config-v2")
      _ <- cached.refresh
      v2 <- cached.get
      _ <- ZIO.debug(s"Updated config: $v2")
    } yield ()
  }
}
```

## Comparison with ZIO.cached()

ZIO provides a time-based caching method directly on effects:

```scala
def cached(timeToLive: => Duration): ZIO[R, Nothing, IO[E, A]]
def cachedInvalidate(timeToLive: => Duration): ZIO[R, Nothing, (IO[E, A], UIO[Unit])]
```

**Differences from `Cached`:**

| Feature | `Cached` | `ZIO#cached` |
|---------|----------|---|
| Refresh Strategy | Manual or Scheduled | Time-based expiration only |
| Failures | A failed refresh keeps the previous value | A failure is cached like a success until `timeToLive` passes |
| Resources | The current value's resources are tied to the enclosing `Scope` | No resource handling; only the result is kept |
| Refresh Control | Explicit `refresh` method | The effect runs again on the first access after `timeToLive` |
| Error Retrying | Must apply to acquire | Must apply to the effect |

Use `Cached` when you need:
- Scheduled (not just time-based) refresh patterns
- Graceful degradation on refresh failures
- Explicit refresh control
- Fine-grained resource lifecycle management

Use `ZIO#cached` when you need:
- Simple time-based caching without complexity
- Automatic cache invalidation after a duration
- Minimal overhead and configuration
