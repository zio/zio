---
id: nested-types
title: "Schedule Nested Types"
sidebar_label: "Nested Types"
description: "The types nested in the ZIO Schedule companion object: WithState, Decision, Interval, Intervals and Driver."
keywords:
  - "Schedule.WithState"
  - "Schedule.Decision"
  - "Schedule.Interval"
  - "Schedule.Intervals"
  - "Schedule.Driver"
---

`Schedule` defines five nested types that appear throughout its API: `WithState`, `Decision`, `Interval`, `Intervals`, and `Driver`.

## `WithState` Type Alias

`WithState` makes the abstract `State` type member visible as a type-level argument:

```scala
object Schedule {
  type WithState[State0, -Env, -In0, +Out0] = Schedule[Env, In0, Out0] { type State = State0 }
}
```

Every companion-object factory and every instance combinator returns a `WithState[S, ...]` where `S` is the concrete state type for that particular schedule. For example, `Schedule.recurs(5)` returns `WithState[Long, Any, Any, Long]` — a `Long` counter is the state. When two schedules are combined, the state becomes a product: `Schedule.recurs(5) && Schedule.spaced(1.second)` returns `WithState[(Long, Long), Any, Any, (Long, Long)]`.

Retaining `WithState` in type signatures lets the compiler verify state compatibility — for example when providing a schedule to `driver` and then reading its state via `driver.state`.

## `Decision`

`Decision` is the type returned (as part of a triple) by `step`. It signals whether the schedule should continue or stop:

```scala
object Schedule {
  sealed trait Decision

  object Decision {
    final case class Continue(interval: Intervals) extends Decision
    object Continue {
      def apply(interval: Interval): Decision = Continue(Intervals(interval))
    }
    case object Done extends Decision
  }
}
```

### `Decision.Continue`

`Continue(interval: Intervals)` instructs the runtime to sleep until `interval.start` before running the next step. The companion `apply(interval: Interval)` wraps a single `Interval` in an `Intervals` automatically, making it convenient to return a single time window.

### `Decision.Done`

`Done` stops the loop immediately. `ZIO#repeat` and `ZIO#schedule` return the most recent output; `ZIO#retry` fails with the last error; `ZIO#retryOrElse` passes the last error and the most recent output to its `orElse` function.

We can pattern-match on a `Decision` to implement custom logic:

```scala mdoc:compile-only
import zio._
import zio.Schedule.Decision

def describeDecision(d: Decision): String = d match {
  case Decision.Continue(interval) =>
    s"Continue; next step starts at ${interval.start}"
  case Decision.Done =>
    "Finished"
}
```

A realistic use is turning [`onDecision`](./inspecting-and-controlling.md#observing-decisions)'s raw `Decision` into an actionable log line — a different message, and a different log level, for each case:

```scala mdoc:compile-only
import zio._
import zio.Schedule.Decision

def logDecision(decision: Decision): UIO[Unit] = decision match {
  case Decision.Continue(interval) => ZIO.logInfo(s"retrying at ${interval.start}")
  case Decision.Done                => ZIO.logWarning("giving up, no more retries")
}

val loggedRetry: Schedule[Any, Any, Duration] =
  Schedule.exponential(100.millis).onDecision((_, _, decision) => logDecision(decision))
```

Without pattern-matching, `onDecision` can only log the whole `Decision` as-is (as in its own example above) — matching on `Continue`/`Done` is what lets the log line say something a reader can act on, like the exact next-retry time or a distinct warning when a retry loop gives up.

## `Interval`

`Interval` represents a half-open time interval `[start, end)`:

```scala
object Schedule {
  sealed abstract class Interval private (val start: OffsetDateTime, val end: OffsetDateTime) {
    final def <(that: Interval): Boolean
    final def isEmpty: Boolean
    final def intersect(that: Interval): Interval
    final def max(that: Interval): Interval
    final def min(that: Interval): Interval
    final def nonEmpty: Boolean
    final def size: Duration
  }

  object Interval {
    def apply(start: OffsetDateTime, end: OffsetDateTime): Interval
    def after(start: OffsetDateTime): Interval
    def before(end: OffsetDateTime): Interval
    val empty: Interval
  }
}
```

`Interval.after(start)` creates an interval with no upper bound — used by schedules that always continue. `Interval.before(end)` creates an interval with no lower bound. `Interval.empty` has `start == end`. The `Interval.apply` constructor canonicalises: if `start > end`, the result is `Interval.empty`. A zero-width interval (`start == end`) is a distinct object from `Interval.empty`. `Interval#isEmpty` is `true` for both (it is defined as `start.compareTo(end) >= 0`), but only the zero-width interval has a useful start: a set of intervals keeps it, and a schedule that continues with it runs at that moment. `Interval.empty` is never added to a set.

| Method                 | Description                                                                  |
|------------------------|-------------------------------------------------------------------------------|
| `size: Duration`       | Width of the interval as a nanosecond-precise `Duration`; `Duration.Infinity` for intervals over about 292 years, such as `Interval.after(t)` |
| `intersect(that)`      | Overlapping sub-interval; an empty interval (`Interval#isEmpty` is `true`) if the two intervals do not overlap |
| `min(that)`            | The interval `min` selects — see the note below for the exact rule           |
| `max(that)`            | The other interval — whichever one `min` did not select                      |
| `<(that): Boolean`     | `true` if `self` would be selected by `min`                                  |

The companion also has `Schedule.minOffsetDateTime(l, r)` and `Schedule.maxOffsetDateTime(l, r)`, which return the earlier or the later of two date-times (`l` when they are equal).

:::note
`min`/`<` mean "ends first" only for genuinely disjoint intervals. For overlapping intervals, the
tie-break is by **start**, not end: `Interval(0, 20).min(Interval(5, 10))` returns `Interval(0, 20)`
even though `Interval(5, 10)` actually ends first, because `0 < 5`. Only when both intervals start at
the same instant does `min` fall back to comparing ends.
:::

## `Intervals`

`Intervals` is a sorted, non-overlapping set of `Interval` values. `Decision.Continue` carries an `Intervals` rather than a bare `Interval` to support schedules that identify multiple valid recurrence windows simultaneously:

```scala
object Schedule {
  sealed abstract case class Intervals private (intervals: List[Interval]) {
    def &&(that: Intervals): Intervals
    def ||(that: Intervals): Intervals
    def union(that: Intervals): Intervals
    def intersect(that: Intervals): Intervals
    def start: OffsetDateTime
    def end: OffsetDateTime
    def <(that: Intervals): Boolean
    def nonEmpty: Boolean
    def max(that: Intervals): Intervals
  }

  object Intervals {
    def apply(intervals: Interval*): Intervals
    val empty: Intervals
  }
}
```

`Intervals.start` returns the start of the earliest contained interval; `Intervals.end` returns the end of the earliest contained interval. `nonEmpty` is `true` when the set holds at least one interval; `Interval.empty` is never added to a set. `Schedule#&&` and `Schedule#||` call `intersectWith` and `unionWith` with `Intervals#intersect` and `Intervals#union`; pass another function to those methods to merge the windows differently.

`Intervals#union` (alias `||`) keeps the time that is in either set, and merges overlapping and touching intervals into one. `Intervals#intersect` (alias `&&`) keeps the time that is in both sets. One interval can overlap several intervals of the other set, and the result holds each of these overlaps. To see this, we define one hour and three one-minute windows inside it:

```scala mdoc:silent
import zio.Schedule.{Interval, Intervals}
import java.time.OffsetDateTime

val nine = OffsetDateTime.parse("2026-01-05T09:00Z")

def minutes(from: Int, to: Int): Interval =
  Interval(nine.plusMinutes(from.toLong), nine.plusMinutes(to.toLong))

val hour    = Intervals(minutes(0, 60))
val windows = Intervals(minutes(15, 16), minutes(30, 31), minutes(45, 46))
```

The intersection holds all three windows:

```scala mdoc
hour.intersect(windows).intervals.map(i => s"${i.start.toLocalTime} to ${i.end.toLocalTime}")
```

## `Driver`

`Driver` is the low-level handle returned by `schedule.driver`. It lets you advance the schedule one step at a time:

```scala
object Schedule {
  final case class Driver[+State, -Env, -In, +Out](
    next: In => ZIO[Env, None.type, Out],
    last: IO[NoSuchElementException, Out],
    reset: UIO[Unit],
    state: UIO[State]
  )
}
```

Each field serves a distinct role:

- `next(in)` — advance the schedule by one step for the given input. Fails with `None` (type `None.type`) when the schedule is done.
- `last` — retrieve the most recent output produced by `next`. Fails with `NoSuchElementException` before the first `next` and after `reset`; otherwise it succeeds, whether the latest `next` continued or hit `Done`.
- `reset` — return the schedule to its `initial` state, discarding all accumulated state.
- `state` — read the current internal state as a `UIO[State]` without advancing the schedule.

We can use a `Driver` to build a custom retry loop:

```scala mdoc:compile-only
import zio._

def customRetryLoop[R, E, A](
  effect: ZIO[R, E, A],
  schedule: Schedule[R, E, Long]
): ZIO[R, E, A] =
  schedule.driver.flatMap { driver =>
    def loop: ZIO[R, E, A] =
      effect.foldZIO(
        failure = e =>
          driver.next(e).foldZIO(
            _ => ZIO.fail(e),   // schedule done — re-raise the last error
            _ => loop           // schedule continues — retry
          ),
        success = a => ZIO.succeed(a)
      )
    loop
  }
```
