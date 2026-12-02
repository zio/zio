---
id: "anatomy"
title: "Anatomy of a Built-in Service"
description: "How Clock, Console, Random, and System share one design: a service trait, a companion object with a Tag and accessors, a Live implementation, and a synchronous UnsafeAPI."
keywords:
  - "Built-in Services"
  - "Service Pattern"
  - "ZIO Environment"
  - "UnsafeAPI"
  - "Live Environment"
  - "Test Environment"
---

Clock, Console, Random, and System are ZIO's four built-in services. Despite covering unrelated concerns — time, console I/O, randomness, and system access — all four are built from the same handful of pieces: a service trait, a companion object exposing a `Tag` and accessor methods, a `Live` implementation, and a synchronous `UnsafeAPI`. This page explains that shared design once; the [Clock](clock.md), [Console](console.md), [Random](random.md), and [System](system.md) pages each build on it for their own APIs.

## The Service Trait and Its Accessors

Each service starts as a plain trait describing its operations. Every method returns `UIO[A]` when it cannot fail, or an `IO[E, A]`/`Task[A]` when it can — `Console#printLine`, for example, returns `IO[IOException, Unit]` because writing to the console can fail. The trait itself is otherwise a normal Scala interface. Simplified (by-name parameters and the implicit `Trace` parameter omitted), `Clock` starts like this:

```scala
trait Clock extends Serializable {
  def currentTime(unit: TimeUnit): UIO[Long]
  def currentDateTime: UIO[OffsetDateTime]
  def sleep(duration: Duration): UIO[Unit]
}
```

The companion object identifies the trait to ZIO's environment with an implicit `Tag`, then republishes each trait method as a top-level accessor built from a shared helper — `ZIO.clockWith` for `Clock`, `ZIO.consoleWith` for `Console`, `ZIO.randomWith` for `Random`, and `ZIO.systemWith` for `System`. Each accessor is a one-line delegation:

- `Clock.currentTime(unit) = ZIO.clockWith(_.currentTime(unit))`
- `Console.printLine(line) = ZIO.consoleWith(_.printLine(line))`
- `Random.nextInt = ZIO.randomWith(_.nextInt)`
- `System.env(variable) = ZIO.systemWith(_.env(variable))`

`ZIO.clockWith` and its three siblings read the current `Clock` from the fiber's default services, not from the environment type `R`, and pass it to the given function, so we never fetch the service ourselves before calling `Clock.currentTime`:

```scala mdoc:compile-only
import zio._
import java.util.concurrent.TimeUnit

val millisSinceEpoch: UIO[Long] =
  ZIO.clockWith(_.currentTime(TimeUnit.MILLISECONDS))
```

To get the current service itself as a value, use `ZIO.clock`, `ZIO.console`, `ZIO.random`, or `ZIO.system`:

```scala mdoc:compile-only
import zio._

val currentClock: UIO[Clock] = ZIO.clock
```

## The `Live` Implementation

Each service ships one singleton implementation of its trait — `Clock.ClockLive`, `Console.ConsoleLive`, `Random.RandomLive`, `System.SystemLive` — that performs the real work. A `Live` implementation wraps the underlying platform call in one of three ways: in `ZIO.succeed` when it cannot fail (every `Clock` and `Random` method, and `System#lineSeparator`), in `ZIO.attempt` when it can fail without blocking (the other `System` methods), or in a blocking constructor such as `ZIO.attemptBlockingIO` when it wraps a real blocking system call (every `Console` method). `Clock` and `Random` also ship a second implementation, `Clock.ClockJava` and `Random.RandomScala`, covered on the [Clock](clock.md) and [Random](random.md) pages.

## Synchronous Access: The `UnsafeAPI`

Every service trait also nests a `UnsafeAPI` trait, exposed through a `def unsafe: UnsafeAPI` member, with a synchronous counterpart to each method that returns a value; `Clock.UnsafeAPI` has no `sleep`, `scheduler`, or `javaClock`. Simplified, for `Clock`:

```scala
trait Clock {
  trait UnsafeAPI extends Serializable {
    def currentTime(unit: TimeUnit)(implicit unsafe: Unsafe): Long
  }
  def unsafe: UnsafeAPI
}
```

The default `unsafe` falls back to `Runtime.default.unsafe.run(...).getOrThrowFiberFailure()`, but each `Live` implementation (and `ClockJava` and `RandomScala`) overrides it to call straight through to the underlying platform API instead of round-tripping through the ZIO runtime. You rarely call `unsafe` directly — it exists for synchronous interop with non-ZIO code that cannot await an effect; prefer the ordinary accessor (`Clock.currentTime`, `Console.printLine`, and so on) everywhere else.

## How These Services Reach Your Program

A ZIO effect never provides `Clock`, `Console`, `Random`, or `System`, and they never appear in its environment type. ZIO keeps them in a fiber-local value (a `FiberRef`) whose initial contents are `DefaultServices.live`: the `Live` implementations of the four services plus a default `ConfigProvider`. Every `ZIO.clockWith`-style accessor reads from that value. Providing a `Clock` with `ZIO#provideEnvironment` or a `ZLayer` does not change what `Clock.currentTime` and the other accessors use; only `ZIO.withClock` and its siblings do, as [Replacing a Built-in Service](#replacing-a-built-in-service) shows.

Core exposes these defaults as the `ZEnvironment` value `DefaultServices.live`. ZIO Test packages the same four `Live` instances as a layer, `zio.test.liveEnvironment`, which zio-test defines as:

```scala mdoc:compile-only
import zio._

val liveEnvironment: Layer[Nothing, Clock with Console with System with Random] =
  ZLayer.succeedEnvironment(
    ZEnvironment[Clock, Console, System, Random](
      Clock.ClockLive,
      Console.ConsoleLive,
      System.SystemLive,
      Random.RandomLive
    )
  )
```

ZIO Test's `testEnvironment` layer builds on `liveEnvironment` and installs `TestClock`, `TestConsole`, `TestRandom`, and `TestSystem` as the fiber's default services, which has the same effect as `ZIO.withClockScoped` and its siblings (see [Replacing a Built-in Service](#replacing-a-built-in-service)). The live services stay reachable through the [`Live`](../test/services/live.md) service for tests that need them. Because the test doubles implement the same traits, code written against `Clock`, `Console`, `Random`, and `System` needs no changes to become testable: in a test, `Clock.currentTime` reads `TestClock`. See [Testing These Services](../test/services/index.md) for how each test double behaves.

## Replacing a Built-in Service

Because the accessors read the fiber's default services, replacing a built-in service means changing those default services, not the environment. ZIO has one pair of operators per service:

| Service   | For one effect    | Until the scope closes   |
| --------- | ----------------- | ------------------------ |
| `Clock`   | `ZIO.withClock`   | `ZIO.withClockScoped`    |
| `Console` | `ZIO.withConsole` | `ZIO.withConsoleScoped`  |
| `Random`  | `ZIO.withRandom`  | `ZIO.withRandomScoped`   |
| `System`  | `ZIO.withSystem`  | `ZIO.withSystemScoped`   |

`ZIO.withClock(clock)(effect)` runs `effect` with `clock` as the current `Clock` and restores the previous one when `effect` ends; `ZIO#withClock` is the same operator in method form. The change is fiber-local: fibers that `effect` forks inherit the replacement, and other fibers keep their own `Clock`. To read the time from a fixed `java.time.Clock` for one effect:

```scala mdoc:compile-only
import zio._
import java.time.{Instant, OffsetDateTime, ZoneOffset}

val fixedClock: Clock =
  Clock.ClockJava(java.time.Clock.fixed(Instant.parse("2024-01-01T00:00:00Z"), ZoneOffset.UTC))

val newYear: UIO[OffsetDateTime] =
  ZIO.withClock(fixedClock)(Clock.currentDateTime)
```

`ZIO.withClockScoped(clock)` sets the service for the rest of the enclosing `Scope` and restores the previous one when the scope closes. To use a seeded `Random` for every later step of a scoped workflow:

```scala mdoc:compile-only
import zio._

val seeded: UIO[(Int, Int)] =
  ZIO.scoped {
    for {
      _ <- ZIO.withRandomScoped(Random.RandomScala(new scala.util.Random(42L)))
      a <- Random.nextInt
      b <- Random.nextInt
    } yield (a, b)
  }
```

Your own services, unlike these four, do live in the environment type. There, `A & B` and `A with B` name the same type in Scala 2 and Scala 3, because ZIO defines `&` for Scala 2 as an alias of `with`; see [Writing ZIO Services](../service-pattern/index.md).

## See Also

- [Testing These Services](../test/services/index.md) — the `TestClock`, `TestConsole`, `TestRandom`, and `TestSystem` doubles that replace the live implementations in tests.
- [Writing ZIO Services](../service-pattern/index.md) — the general trait/companion/`ZLayer` pattern this design follows, for services you write yourself.
