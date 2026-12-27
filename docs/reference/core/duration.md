---
id: duration
title: "Duration"
description: "Duration is ZIO's name for java.time.Duration, with syntax on numbers, saturating arithmetic, rendering, and conversions to and from Scala and Java durations."
keywords:
  - "Duration"
  - "Time"
  - "Timeout"
  - "Infinity"
  - "Scala Duration"
---

Every ZIO operator that waits, delays or times out takes a `Duration`: `ZIO.sleep`, `ZIO#timeout`, `ZIO#delay`, the [`Schedule`](../schedule/index.md) constructors and the [`Clock`](../services/clock.md) service. `Duration` is a type alias for `java.time.Duration`, so every Java duration is a ZIO duration and no conversion is needed between the two. ZIO adds syntax to build durations from numbers, arithmetic that cannot overflow, comparison operators, and a short text rendering.

## Creating Durations

The usual way to build a duration is the syntax on `Int` and `Long` values that `import zio._` brings in:

```scala mdoc
import zio._

val timeout: Duration = 5.seconds
val poll: Duration    = 250.millis
val day: Duration     = 1.day
```

Each unit has a plural name and short aliases: `nanos` (`nanoseconds`, `nano`), `micros` (`microseconds`, `micro`), `millis` (`milliseconds`, `milli`), `seconds` (`second`), `minutes` (`minute`), `hours` (`hour`) and `days` (`day`). A day is exactly 24 hours.

The `Duration` object has constructors for values that come from elsewhere:

| Constructor                         | Returns                                                             |
| ----------------------------------- | ------------------------------------------------------------------- |
| `Duration(amount, unit)`            | `amount` units of a `TimeUnit` or `ChronoUnit`                      |
| `Duration.fromMillis(millis)`       | A duration of `millis` milliseconds                                 |
| `Duration.fromNanos(nanos)`         | A duration of `nanos` nanoseconds                                   |
| `Duration.fromSeconds(seconds)`     | A duration of `seconds` seconds                                     |
| `Duration.fromInterval(start, end)` | The time between two `Instant`s or two `OffsetDateTime`s            |
| `Duration.fromInstant(instant)`     | The time from the Unix epoch to `instant`, in whole milliseconds    |
| `Duration.fromScala(duration)`      | A Scala duration; `Duration.Inf` becomes `Duration.Infinity`        |
| `Duration.fromJava(duration)`       | A Java duration clamped to the range from zero to `Infinity`        |
| `Duration.Finite(nanos)`            | A duration of `nanos` nanoseconds, or zero when `nanos` is negative |

Two constants complete the set: `Duration.Zero` and `Duration.Infinity`.

## Infinity

ZIO treats `Duration.Infinity`, which is `Long.MaxValue` nanoseconds (about 292 years), as "forever". `ZIO.sleep(Duration.Infinity)` never resumes, and arithmetic saturates at it instead of overflowing. `Duration#fold` picks one branch for `Infinity` and another for every finite duration, and the `Duration.Finite` extractor matches only the finite ones:

```scala mdoc
def describe(d: Duration): String =
  d match {
    case Duration.Finite(nanos) => s"$nanos ns"
    case _                      => "forever"
  }

describe(2.seconds)
describe(Duration.Infinity)

Duration.Infinity.fold("forever", d => d.render)
```

## Arithmetic and Comparison

`Duration#+` and `Duration#*` count a negative operand as zero and stop at `Duration.Infinity` instead of overflowing. `Duration#*` takes a `Double` factor, which is how schedules scale delays:

```scala mdoc
1.second + 500.millis

Duration.Infinity + 1.second

2.seconds * 1.5
```

`<`, `<=`, `>`, `>=` and `==` compare lengths, `Duration#min` and `Duration#max` pick the shorter or longer duration, and an implicit `Ordering[Duration]` lets us sort them:

```scala mdoc
2.seconds > 1500.millis

List(3.seconds, 1.second, 2.seconds).sorted

5.seconds.min(10.seconds)
```

All the methods of `java.time.Duration` are available too, such as `toMillis`, `getSeconds`, `plus` and `isZero`.

## Rendering

`Duration#render` returns a short text that uses the largest units, which suits log messages. It keeps milliseconds only for durations under one minute, so `1.hour + 4.millis` renders as `1 h`:

```scala mdoc
90.seconds.render

(1.hour + 2.minutes + 3.seconds + 4.millis).render
```

## Converting to Scala and Java Durations

To pass a duration to code that expects another type, `Duration#asScala` (also `Duration#asFiniteDuration`) returns a Scala `FiniteDuration`, and `Duration#asJava` returns the same value typed as `java.time.Duration`. In the other direction, `Duration.fromScala` and `Duration.fromJava` convert Scala and Java durations:

```scala mdoc
import scala.concurrent.duration.{Duration => ScalaDuration}

3.seconds.asScala

Duration.fromScala(ScalaDuration(2, "minutes"))
Duration.fromScala(ScalaDuration.Inf)
```

## Durations in Config

`Config.duration` reads a duration from configuration. It accepts ISO-8601 text such as `PT5S` and the Scala syntax `5 seconds`; see [Configuration](../configuration/index.md) for loading configs.

## See Also

- [Clock](../services/clock.md) — The service that sleeps for a `Duration` and reads the current time.
- [Schedule](../schedule/index.md) — Recurrence policies whose delays are durations.
