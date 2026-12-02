---
id: "clock"
title: "Clock"
description: "Provides time-related operations for retrieving current time in various units, accessing date-time information, and non-blocking sleep functionality."
keywords:
  - "Clock Service"
  - "Current Time Operations"
  - "Non-blocking Sleep"
  - "Date-time Information"
  - "Scheduling Operations"
---

Clock service contains some functionality related to time and scheduling. It follows the shared [service pattern](./anatomy.md) common to all of ZIO's built-in services: a `Clock` trait, a `Live` implementation, and a synchronous `UnsafeAPI` for interop.

| Function          | Input Type            | Output Type                     |
|-------------------|------------------------|----------------------------------|
| `currentTime`     | `unit: TimeUnit`       | `UIO[Long]`                       |
| `currentTime`     | `unit: ChronoUnit`     | `UIO[Long]`                       |
| `currentDateTime` |                        | `UIO[OffsetDateTime]`             |
| `instant`         |                        | `UIO[java.time.Instant]`          |
| `javaClock`       |                        | `UIO[java.time.Clock]`            |
| `localDateTime`   |                        | `UIO[java.time.LocalDateTime]`    |
| `nanoTime`        |                        | `UIO[Long]`                       |
| `scheduler`       |                        | `UIO[Scheduler]`                  |
| `sleep`           | `duration: Duration`   | `UIO[Unit]`                       |

To get the current time in a specific time unit, the `currentTime` function takes a unit as `TimeUnit` and returns `UIO[Long]`:

```scala mdoc:compile-only
import zio._
import java.util.concurrent.TimeUnit

val inMilliseconds: UIO[Long] = Clock.currentTime(TimeUnit.MILLISECONDS)
val inDays        : UIO[Long] = Clock.currentTime(TimeUnit.DAYS)
```

`currentTime` also has an overload accepting a `java.time.temporal.ChronoUnit` instead of a `TimeUnit`; the two overloads compile side by side because the `ChronoUnit` version carries an extra `DummyImplicit` parameter:

```scala mdoc:compile-only
import zio._
import java.time.temporal.ChronoUnit

val inSeconds: UIO[Long] = Clock.currentTime(ChronoUnit.SECONDS)
```

`currentTime` counts from the Unix epoch and accepts units from `ChronoUnit.NANOS` up to `ChronoUnit.DAYS`. A larger unit, such as `ChronoUnit.WEEKS` or `ChronoUnit.MONTHS`, ends the fiber with an `UnsupportedTemporalTypeException` defect.

To get current date time in the current timezone the `currentDateTime` function returns a ZIO effect containing `OffsetDateTime`. `instant` and `localDateTime` return the equivalent `java.time.Instant` and `java.time.LocalDateTime` values, and `javaClock` returns a `java.time.Clock` backed by the same source of time, for interop with Java APIs that expect one:

```scala mdoc:compile-only
import zio._

val program: UIO[Unit] =
  for {
    instant   <- Clock.instant
    localDT   <- Clock.localDateTime
    javaClock <- Clock.javaClock
    _         <- ZIO.succeed(javaClock.instant())
  } yield ()
```

:::caution
`nanoTime` does not return wall-clock time. With `ClockLive`, like `System.nanoTime` on the JVM, it returns nanoseconds measured from an arbitrary, unspecified origin, so it's only meaningful for measuring elapsed durations between two calls — never for deriving an actual date or timestamp. `ClockJava#nanoTime` differs: it counts nanoseconds since the epoch.
:::

`scheduler` returns the `Scheduler` that the live clock's `sleep` uses. Non-ZIO code can use it to run a callback after a delay: `Scheduler#schedule(task, duration)` returns a `Scheduler.CancelToken`, a `() => Boolean` that cancels the task and returns `true` if the task had not run yet. `Scheduler.fromScheduledExecutorService` builds a `Scheduler` from a Java `ScheduledExecutorService`, and on the JVM and Scala Native `Scheduler#asScheduledExecutorService` goes the other way. Time-based operators such as `Schedule` and `ZIO#timeout` go through `sleep`, not through `scheduler`.

## How `sleep` Works

Also, the Clock service has a very useful functionality for sleeping and creating a delay between jobs. The `sleep` takes a `Duration` and sleeps for the specified duration. It is analogous to `java.lang.Thread.sleep` function, but it doesn't block any underlying thread. It's completely non-blocking.

`ClockLive` implements `sleep` with `ZIO.asyncInterrupt`, registering a callback with a global scheduler rather than parking a fiber's thread. On the JVM and Scala Native, that scheduler is one `ScheduledThreadPoolExecutor` with a single daemon thread named `zio-timer`; on Scala.js it is `setTimeout`. When the scheduled duration elapses, the scheduler invokes the callback, which resumes the fiber; if the fiber is interrupted first, the scheduled task is cancelled. This is why an arbitrary number of sleeping fibers costs one scheduler thread, not one thread per fiber, unlike `Thread.sleep`.

A zero or negative duration resumes the fiber immediately without scheduling anything. `ZIO.sleep(Duration.Infinity)` never resumes on its own; only interruption ends it.

To print the current time every second, we place a one-second `sleep` between print calls:

```scala mdoc:compile-only
import zio._
import java.io.IOException

def printTimeForever: ZIO[Any, IOException, Nothing] =
  Clock.currentDateTime.flatMap(Console.printLine(_)) *>
    ZIO.sleep(1.seconds) *> printTimeForever
```

The same loop written with a [Schedule](../schedule.md), which handles the repetition and the delay:

```scala mdoc:compile-only
import zio._
import java.io.IOException

val printTimeEverySecond: ZIO[Any, IOException, Long] =
  Clock.currentDateTime.flatMap(Console.printLine(_)).repeat(Schedule.spaced(1.second))
```

## `ClockJava`

Besides `ClockLive`, `Clock.ClockJava` implements `Clock` on top of a caller-supplied `java.time.Clock`. Its `currentTime`, `currentDateTime`, `instant`, `localDateTime`, and `javaClock` read that Java clock, which helps when code needs a fixed or shifted time outside ZIO Test. Its `sleep` and `scheduler` still use real time, and its `nanoTime` counts nanoseconds since the epoch. Creating a `ClockJava` does not change `Clock.instant` and the other accessors; install it with `ZIO.withClock`, as [Replacing a Built-in Service](anatomy.md#replacing-a-built-in-service) shows. To run an effect one hour ahead of the system clock:

```scala mdoc:compile-only
import zio._

val oneHourAhead: Clock =
  Clock.ClockJava(java.time.Clock.offset(java.time.Clock.systemUTC(), java.time.Duration.ofHours(1)))

val later: UIO[java.time.Instant] =
  ZIO.withClock(oneHourAhead)(Clock.instant)
```

## Synchronous Access (`unsafe`)

`Clock` also exposes a synchronous `UnsafeAPI`, following the pattern described in [Anatomy of a Built-in Service](./anatomy.md#synchronous-access-the-unsafeapi). `ClockLive`'s `unsafe` implementation calls straight through to `System.nanoTime`, `Instant.now()`, `LocalDateTime.now()`, and `OffsetDateTime.now()` instead of running an effect, which is useful when interoperating with non-ZIO code that cannot await a `ZIO` value:

```scala mdoc:compile-only
import zio._

Unsafe.unsafe { implicit unsafe =>
  val now: Long = Clock.ClockLive.unsafe.currentTime(java.util.concurrent.TimeUnit.MILLISECONDS)
}
```

Prefer the ordinary `Clock.currentTime` accessor everywhere else.

## Testing Time-Dependent Code

`TestClock` lets tests advance time deterministically instead of waiting on real sleeps. See [Testing Clock](../test/services/clock.md#controlling-the-clock) for its `adjust`, `setTime`, and `sleeps` API. To use the real clock inside a test, apply `TestAspect.withLiveClock` (see [Live](../test/services/live.md#live-aspects)).

For scheduling purposes like retry and repeats, ZIO has a great data type called [Schedule](../schedule.md).

Scala 2 and Scala 3 expose an identical `Clock` API; the `currentTime(ChronoUnit)` overload's `DummyImplicit` disambiguation trick works the same way in both versions.
