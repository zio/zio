---
id: schedule
title: "Schedule"
description: "A composable, time-aware state machine for repeating and retrying ZIO effects with full control over timing, delays, and recurrence logic."
keywords:
  - "Retry Policy"
  - "Recurrence"
  - "Schedule Composition"
  - "Backoff Strategy"
  - "Schedule"
---

import ThemedImage from '@theme/ThemedImage';

`Schedule[-Env, -In, +Out]` is a composable, time-aware state machine that describes when and how often a ZIO effect should execute. It observes an input `In` at each step — the effect's success value when repeating, or its error value when retrying — produces an output `Out`, and may require an environment `Env` for effects embedded in the schedule itself.

| Type parameter | Variance            | Role                                                                                                                              |
|----------------|---------------------|-----------------------------------------------------------------------------------------------------------------------------------|
| `Env`          | `-` (contravariant) | ZIO environment the schedule's own effects require                                                                                |
| `In`           | `-` (contravariant) | Value the schedule observes at each step — the effect's success type when repeating, or its error type when retrying              |
| `Out`          | `+` (covariant)     | Value the schedule produces at each step — often a count, a `Duration`, or a transformed input                                    |

Every concrete `Schedule` specifies three abstract members; all mutable data lives in the abstract `State` type:

```scala
trait Schedule[-Env, -In, +Out] extends Serializable { self =>
  type State

  def initial: State

  def step(now: OffsetDateTime, in: In, state: State)(implicit
    trace: Trace
  ): ZIO[Env, Nothing, (State, Out, Decision)]
}
```

`step` receives the current wall-clock `OffsetDateTime`, the current input, and the current state, and returns a `ZIO` that resolves to a triple: the updated state, the current output, and a `Decision`. A `Decision.Continue(interval)` tells the runtime how long to sleep before the next step; `Decision.Done` stops the loop.

Four design properties make `Schedule` a full algebra:

- **State machine** — All mutable data is captured in the abstract type member `State`. Combinators pair two `State` types into a product, so composed schedules remain pure values with no hidden mutation.
- **Time-aware** — `step` receives the current `OffsetDateTime` and returns timing information via `Intervals`, giving the runtime precise control over when each recurrence should begin.
- **Effect-capable** — Because `step` returns `ZIO[Env, Nothing, ...]`, a schedule can read clocks, draw random numbers, or call any service, all without breaking the functional model.
- **Composable algebra** — Operators such as `&&`, `||`, `>>>`, and `++` build new `Schedule` values from existing ones, intersecting or unioning timing and combining outputs with full type-safety.

## Motivation

Before diving into how to *use* `Schedule`, it's worth understanding why it's *built* the way it is — why `step` takes the three arguments it does, why `Decision` carries an `Intervals` instead of a plain `Duration`, and why `State` exists as an abstract type member instead of a type parameter. None of this is required to use `Schedule` effectively, but it turns the trait shown above from something that looks arbitrary into something that couldn't really be built any other way.

### The Problem

Retrying and repeating effects sounds simple until the requirements pile up. A retry policy needs to remember how many attempts it's made so far, or how much time has elapsed — some kind of memory that survives from one attempt to the next. It needs to react to what actually happened — a `RuntimeException` might deserve a retry, a validation error might not, and a schedule that only ever counts attempts can't tell them apart. It needs to control timing precisely — not just "yes, try again" but *when*, since a real backoff strategy waits 100ms, then 200ms, then 400ms, not "immediately, forever." And critically, it needs to compose — a real system wants "retry with exponential backoff, but give up after a minute no matter what," which is two independent policies combined into one, not one policy hand-coded to do both jobs at once.

Hand-rolling this with recursion and `ZIO.sleep` calls solves it once, for one call site, with the logic buried inside a `flatMap` chain that can't be reused, tested without waiting in real time, or combined with a second policy. The problem `Schedule` solves is turning "when and how often should this run again" into a *value* — something you can build once, combine with `&&`/`||`/`***`, hand to `ZIO#repeat` or `ZIO#retry`, and test by simulating time instead of waiting for it.

### The Idea, in Plain English

A `Schedule` is a tiny decision-maker that gets asked, over and over, one question: "given what just happened, and what you remember from before, should we go again — and if so, when — or should we stop?" Answering that question honestly requires exactly three things: somewhere to keep memory between one ask and the next, awareness of what just happened so the answer can depend on it, and a way to report back both a verdict (continue or stop) and, when continuing, precisely when. Everything in the real `Schedule` trait exists to make that one question answerable.

### Building Up to the Real Model

Rather than presenting the final trait and asking you to take its shape on faith, here's the same design arrived at the way it would actually be discovered — starting from the simplest thing that could possibly work, and adding exactly one capability at a time, each one motivated by something the previous version couldn't do.

#### Step 1: Just a Count

The simplest possible "keep retrying" rule counts attempts and stops at a limit:

```scala
def shouldContinue(attempt: Long): Boolean = attempt < 5
```

This is enough to answer "have we tried too many times yet?" — nothing more. There's no way to add a delay between attempts (`Schedule.spaced`, `Schedule.exponential` are impossible), and no way to look at *what happened* on a given attempt (`Schedule.recurWhile`, `Schedule.recurUntil` are impossible) — `attempt` is the only information available, and it says nothing about success or failure.

#### Step 2: Add Timing

Real backoff strategies don't just decide *whether* to continue — they decide *when*. Swap the `Boolean` for something that can also carry a delay:

```scala
def nextStep(attempt: Long): Option[Duration] =
  if (attempt >= 5) None                          // stop
  else Some((100 * attempt).millis)                // continue, after this delay
```

`None` means stop; `Some(delay)` means continue after waiting `delay`. This is enough to express `Schedule.spaced`, `Schedule.linear`, and `Schedule.exponential` — real timing strategies, not just a raw count. It's still blind to the actual effect: two different errors on two different attempts get treated identically, because `attempt` is still the only input.

#### Step 3: Generalize the Counter into State, and Add Input

The counter in Step 2 is really just one *specific* kind of memory. A schedule might instead need to remember the last delay used, a running total of elapsed time, or nothing at all — any of these should be expressible, not just a `Long`. At the same time, the schedule needs to see what actually happened at each step — the error being retried, or the value being repeated — not just how many times it's been asked:

```scala
trait MiniSchedule[State, In] {
  def initial: State
  def step(state: State, in: In): (State, Option[Duration])
}
```

Generalizing the counter into an abstract `State` unlocks any policy that needs to remember something other than a count — the previous delay, an accumulated `Chunk` of outputs, an elapsed `Duration`. Adding `In` unlocks reacting to content — `Schedule.recurWhile`, `Schedule.recurUntil`, and the whole "conditional" family become expressible, because the step function can finally inspect what happened, not just count how many times it's been called.

#### Step 4: Report Something Back

`ZIO#repeat`'s whole point is often to hand back *something* useful when it finishes — the number of times it ran, the last value produced, an accumulated log. Step 3's model can decide when to stop, but it has nothing to report:

```scala
trait MiniSchedule[State, In, Out] {
  def initial: State
  def step(state: State, in: In): (State, Out, Option[Duration])
}
```

Adding `Out` is what makes `ZIO#repeat`'s return value meaningful, and it's what every output-facing combinator — `Schedule#map`, `Schedule#tapOutput`, `Schedule#collectAll` — actually operates on. Without it, a schedule can gate *whether* something continues, but can never itself produce a value the caller cares about.

#### Step 5: Make It Effectful, and Make Time Explicit

Some schedules need to do more than pure computation to decide their next step — `Schedule#jittered` needs randomness, `Schedule.secondOfMinute` and the other calendar schedules need to know the current wall-clock time to compute the next matching boundary, and a schedule built from `Schedule.recurWhileZIO` needs to run a real effect to evaluate its condition. Deciding the next step has to become an effect, and the current time has to become an explicit input rather than something each schedule reads for itself:

```scala
trait MiniSchedule[Env, State, In, Out] {
  def initial: State
  def step(now: OffsetDateTime, in: In, state: State): ZIO[Env, Nothing, (State, Out, Option[Duration])]
}
```

`now` is passed in rather than read via `Clock.currentDateTime` inside each schedule for a specific reason: when two schedules are combined with `&&`, both sides have to be evaluated against the *same* instant for their timing decisions to be comparable at all — if each side read the clock independently, a few nanoseconds apart, `&&`'s "intersect the two windows" logic would be comparing intervals computed against two different "nows." Threading `now` through the call, rather than letting each schedule fetch it independently, is what makes the two sides of a combined schedule comparable in the first place.

#### Step 6: Refine "a Delay" into "a Set of Valid Windows"

`Option[Duration]` says "wait exactly this long" — but combining two schedules needs more than that. `&&` has to compute the *intersection* of two schedules' acceptable next-run windows, and `||` the *union*; neither operation is well-defined on a single point-in-time delay. Two schedules due at 1s and 5s don't "intersect" to a delay at all unless you think in terms of *windows* — the earliest and latest moment each schedule considers acceptable — rather than a single instant. And a schedule can have more than one acceptable window at once (a calendar schedule can validly fire at several boundaries): a bare `Duration`, or even a single window, can't represent that either. This is exactly why the real model represents a step's continue-instruction with a whole *set* of time windows — `Interval` for one window (with real `intersect`/`union`/comparison operations), `Intervals` for a sorted, non-overlapping collection of them — bundled into a `Decision` that also has to allow for the "no more windows, we're done" case:

```scala
sealed trait Decision
object Decision {
  final case class Continue(interval: Intervals) extends Decision
  case object Done extends Decision
}
```

This is precisely the [`Decision`](#decision), [`Interval`](#interval), and [`Intervals`](#intervals) machinery documented in [Nested Types](#nested-types) — not designed for its own sake, but because "intersect two schedules' timing" and "union two schedules' timing" are real operations `&&` and `||` need to perform, and neither is expressible over a bare `Duration`.

#### The Real Model

Assembling Steps 3 through 6 — state, input, output, effectfulness, explicit time, and windows-instead-of-a-single-delay — produces exactly the trait shown at the top of this page:

```scala
trait Schedule[-Env, -In, +Out] extends Serializable { self =>
  type State

  def initial: State

  def step(now: OffsetDateTime, in: In, state: State)(implicit
    trace: Trace
  ): ZIO[Env, Nothing, (State, Out, Decision)]
}
```

`State` is an abstract type member rather than a type parameter for a practical reason: when two schedules combine (`&&`, `***`, `andThen`, …), their combined state is a tuple of the originals' states — `(self.State, that.State)` for `&&` and `***`, `(self.State, that.State, Boolean)` for `andThen` — and its shape is different for every combination. Making `State` a member lets each combinator declare its own concrete state shape via `WithState` without polluting `Schedule`'s own type parameter list with a fourth, ever-changing parameter.

Everything documented in [Core Operations](#core-operations) is a function that builds a *new* `step` out of one or two existing ones — `Schedule#map` runs `self.step` and transforms the `Out` in the result; `&&` runs both sides' `step` against the same `now` and combines their decisions by intersecting their `Intervals`; `Schedule.recurs(n)` is `Schedule.forever` — a `step` that counts up from 0 in its `State` — with `whileOutput(_ < n)` on top. There's no separate execution engine hidden elsewhere — `ZIO#repeat`, `ZIO#retry`, `ZIO#schedule`, and manual [driving](#manual-driving) are all callers that do the same thing: run the effect (`ZIO#schedule` calls `step` first), call `step`, and either sleep until the returned `Intervals` and call it again, or stop on `Decision.Done`. Once `step` is understood, so is the entire type.

<ThemedImage
  alt="One loop shared by ZIO#repeat, ZIO#retry and ZIO#schedule: run the effect, then call step(now, in, state) with its value a (repeat) or its error e (retry). On Continue, sleep until the interval and run the effect again; on Done, stop. repeat and retry start by running the effect; schedule starts at step with in = (). A failure ends repeat and schedule; retry retries typed failures only. On Done, repeat and schedule succeed with the last Out; retry fails with the last error."
  sources={{
    light: '/img/schedule-loop-light.svg',
    dark: '/img/schedule-loop-dark.svg',
  }}
/>

Every caller runs this one loop: `ZIO#repeat` and `ZIO#retry` enter it by running the effect, `ZIO#schedule` by asking the schedule.

## Usage

A typical use is retrying a failing effect with exponential backoff capped to a fixed number of attempts, combined with repeat for periodic polling:

```scala mdoc:reset
import zio._

// Retry with exponential backoff, at most 5 additional attempts, with random jitter
val policy: Schedule[Any, Any, Long] =
  Schedule.recurs(5) <* Schedule.exponential(100.millis).jittered

// Retry an HTTP call up to 5 times, waiting about 100ms, 200ms, 400ms … between attempts (each delay jittered by ±20%)
val result: ZIO[Any, Nothing, String] =
  ZIO.fail(new RuntimeException("service unavailable"))
    .retry(policy)
    .orElse(ZIO.succeed("fallback"))

// The same schedule type drives repeat for polling or heartbeat loops:
val heartbeat: ZIO[Any, Nothing, Long] =
  ZIO.logInfo("ping").repeat(Schedule.spaced(5.seconds))
```

## Installation

`Schedule` is part of the core `zio` module; no additional dependency is needed:

```scala
// ZIO core (JVM, Scala.js, Scala Native)
libraryDependencies += "dev.zio" %% "zio" % "@VERSION@"
```

## Creating Values

The companion object provides a large set of pre-built schedules. Every factory returns a `WithState[S, Env, In, Out]`, making the concrete state type `S` visible to the type system.

### Predefined Schedules

Three `val` members provide always-recurring base schedules that serve as building blocks for more complex policies:

```scala
object Schedule {
  val forever: Schedule.WithState[Long, Any, Any, Long]
  val count:   Schedule.WithState[Long, Any, Any, Long]
  val elapsed: Schedule.WithState[Option[OffsetDateTime], Any, Any, Duration]
}
```

`Schedule.forever` and `Schedule.count` are equivalent — both always recur, outputting an increasing count starting at 0. `Schedule.elapsed` always recurs and outputs the `Duration` since the very first step.

We can pipe `Schedule.elapsed` after a delay schedule to observe how much wall-clock time has passed:

```scala mdoc:compile-only
import zio._

// Produce delay durations, then observe total elapsed time
val tickAndMeasure: Schedule[Any, Any, Duration] =
  Schedule.spaced(500.millis) >>> Schedule.elapsed
```

### Fixed-Count Recurrence

These factories build schedules that stop after a fixed number of repetitions:

```scala
object Schedule {
  def recurs(n: Long): Schedule.WithState[Long, Any, Any, Long]
  def recurs(n: Int):  Schedule.WithState[Long, Any, Any, Long]
  def once:            Schedule.WithState[Long, Any, Any, Unit]
  def stop:            Schedule.WithState[Long, Any, Any, Unit]
}
```

`Schedule.recurs(n)` runs `n` additional times after the first execution. It outputs 0, 1, …, `n − 1` on the steps that continue and `n` on the step that stops; `ZIO#repeat` returns that last value, so `effect.repeat(Schedule.recurs(5))` returns 5. Both the `Long` and `Int` overloads behave identically; negative values behave as 0. `Schedule.once` is `recurs(1).unit` — one additional run. `Schedule.stop` is `recurs(0).unit` — no additional runs.

```scala mdoc:compile-only
import zio._

val fiveRetries = Schedule.recurs(5)   // 5 additional runs, outputs: 0, 1, 2, 3, 4, then 5 when it stops
val singleRetry = Schedule.once        // 1 additional run
val noRetry     = Schedule.stop        // 0 additional runs
```

### Delay-Based Recurrence

These factories build always-recurring schedules whose primary purpose is to control the delay between steps:

```scala
object Schedule {
  def spaced(duration: Duration):
    Schedule.WithState[Long, Any, Any, Long]

  def fixed(interval: Duration):
    Schedule.WithState[(Option[(Long, Long)], Long), Any, Any, Long]

  def windowed(interval: Duration):
    Schedule.WithState[(Option[Long], Long), Any, Any, Long]

  def linear(base: Duration):
    Schedule.WithState[Long, Any, Any, Duration]

  def exponential(base: Duration, factor: Double = 2.0):
    Schedule.WithState[Long, Any, Any, Duration]

  def fibonacci(one: Duration):
    Schedule.WithState[(Duration, Duration), Any, Any, Duration]
}
```

Each of these controls timing in a different way:

- **`spaced(d)`** — the simplest one. After each run *finishes*, wait exactly `d`, then run again. If the effect itself is slow, the gap after it is still always `d`.
- **`fixed(d)`** — instead of timing from when the run *finishes*, this times from when it *started*, aiming for one run every `d`. If a run happens to take longer than `d`, the next one fires immediately afterward (it never fires twice at once to "catch up"). A run that ends exactly on a boundary does not run again at that boundary: the next run starts at the following one, so a run that always takes exactly `d` starts every `2×d`.
- **`windowed(d)`** — divides time into `d`-long slices starting from whenever the schedule is first stepped, and fires once per slice at that slice's boundary — the alignment is relative to the schedule's own start time, not to absolute wall-clock marks like `:00`/`:10`/`:20`. This runs once per slice, no matter when inside the previous slice it actually started. `windowed` needs a positive interval: with `Duration.Zero`, its second step dies with `java.lang.ArithmeticException`.
- **`linear(base)`** — each delay grows by one more `base` than the last: `base`, `2×base`, `3×base`, and so on. Useful when you want retries to slow down gradually.
- **`exponential(base, factor)`** — each delay is multiplied by `factor` (default `2.0`), so it grows fast: `base`, `base×2`, `base×4`, `base×8`, … This is the classic "exponential backoff" used when retrying a failing remote call, so you back off quickly instead of hammering it.
- **`fibonacci(one)`** — delays follow the Fibonacci sequence (each one is the sum of the two before it): `one, one, 2×one, 3×one, 5×one, …`. A middle ground between `Schedule.linear`'s steady growth and `Schedule.exponential`'s fast growth.

The boundaries of `fixed` and `windowed`, and the time measured by `Schedule.elapsed`, `Schedule.upTo` and `Schedule#resetAfter`, count from the schedule's first step. With `ZIO#repeat` and `ZIO#retry` that step happens after the first run of the effect, so the first run's duration is not counted: if the first run takes 10 seconds, `Schedule.spaced(1.second) && Schedule.upTo(5.seconds)` still allows five more runs after it.

As the introduction explains, a `Schedule[-Env, -In, +Out]` produces an `Out` value on every step — that third type parameter. For `spaced`, `fixed`, and `windowed`, `Out` is just a `Long` counter (how many times the schedule has fired so far), which isn't very interesting on its own. But `linear`, `exponential`, and `fibonacci` set `Out` to the actual `Duration` they wait before the next step. In other words, the delay isn't hidden inside the schedule — it *is* the schedule's output, exactly like any other `Out` value. That means any combinator that works on a schedule's output also works here, for free — including `tapOutput` (covered later, in [Tapping Inputs and Outputs](#tapping-inputs-and-outputs)), which runs an effect on every `Out` value without changing what the schedule does. Here it's used to log each backoff delay right before it's used:

```scala mdoc:compile-only
import zio._

// `tapOutput` receives each Duration the schedule produces — here, we just log it.
// `<* Schedule.recurs(5)` stops after 5 retries; `exponential` alone never stops.
val loggedBackoff: Schedule[Any, Any, Duration] =
  Schedule.exponential(100.millis).tapOutput(delay => ZIO.logInfo(s"retrying in ${delay.render}")) <*
    Schedule.recurs(5)

val result: ZIO[Any, Nothing, String] =
  ZIO.fail(new RuntimeException("service unavailable"))
    .retry(loggedBackoff)
    .orElse(ZIO.succeed("gave up after all attempts"))
```

Running `result` logs `retrying in 100 ms`, then `retrying in 200 ms`, `retrying in 400 ms`, `retrying in 800 ms` and `retrying in 1 s 600 ms` before the five retries — the exact `Duration` values `Schedule.exponential` is producing as its `Out`, read straight off the schedule with no separate tracking of your own. `tapOutput` sees every step, so it also logs `retrying in 3 s 200 ms` on the sixth step, where `Schedule.recurs(5)` stops the schedule; `retry` then fails with the last error, and `orElse` returns `"gave up after all attempts"`. `Duration#render` gives the readable form; interpolating a `Duration` directly prints the ISO-8601 form, such as `PT0.1S`.

The following block shows these schedules as candidates for retry policies with progressively longer backoffs:

```scala mdoc:compile-only
import zio._

val linear100ms    = Schedule.linear(100.millis)         // 100ms, 200ms, 300ms, ...
val doubling100ms  = Schedule.exponential(100.millis)    // 100ms, 200ms, 400ms, ...
val tripling100ms  = Schedule.exponential(100.millis, 3.0) // 100ms, 300ms, 900ms, ...
val fibonacci100ms = Schedule.fibonacci(100.millis)      // 100ms, 100ms, 200ms, 300ms, ...
val every5s        = Schedule.fixed(5.seconds)
val windowOf10s    = Schedule.windowed(10.seconds)
```

### Duration-Bounded

These factories build schedules that recur for a specific total duration:

```scala
object Schedule {
  def duration(duration: Duration):
    Schedule.WithState[Boolean, Any, Any, Duration]

  def fromDuration(duration: Duration):
    Schedule.WithState[Boolean, Any, Any, Duration]

  def fromDurations(duration: Duration, durations: Duration*):
    Schedule.WithState[(::[Duration], Boolean), Any, Any, Duration]

  def upTo(duration: Duration):
    Schedule.WithState[Option[OffsetDateTime], Any, Any, Duration]
}
```

`duration(d)` and `fromDuration(d)` are aliases: both recur exactly once after sleeping `d`, then stop. `fromDurations(d, ds*)` recurs once for each provided duration, sleeping the corresponding duration between steps. `upTo(totalDuration)` recurs continuously while total elapsed time is less than `totalDuration`, outputting the elapsed `Duration`.

```scala mdoc:compile-only
import zio._

// Recur once after 5 seconds
val onceAfter5s = Schedule.duration(5.seconds)

// Four recurrences, each delayed from the previous one by 4s, then 7s, then 12s, then 19s (firing at +4s, +11s, +23s, +42s)
val customSteps = Schedule.fromDurations(4.seconds, 7.seconds, 12.seconds, 19.seconds)

// Repeat for at most 30 seconds, outputting elapsed time
val thirtySeconds = Schedule.upTo(30.seconds)
```

`Schedule.upTo` is easy to misread as "recur every 30 seconds" — it isn't. On its own it adds **no delay at all**: it just keeps recurring as fast as possible, tracking how much total time has passed, and stops at the first step where at least `30.seconds` have passed. Used by itself with `ZIO#repeat`, `thirtySeconds` would fire thousands of times in that window, back to back. `Schedule.upTo` becomes useful once you intersect it (`&&`) with a schedule that *does* provide a delay, capping that schedule's total run time without changing how often it fires in between:

```scala mdoc:compile-only
import zio._

// Poll once a second, but give up after 30 seconds total — not "wait 30s, then poll once"
val pollFor30Seconds: Schedule[Any, Any, (Long, Duration)] =
  Schedule.spaced(1.second) && Schedule.upTo(30.seconds)

val poll: ZIO[Any, Nothing, Unit] =
  ZIO.logInfo("checking status").repeat(pollFor30Seconds).unit
```

Here `Schedule.spaced(1.second)` decides the *rhythm* (once per second) and `Schedule.upTo(30.seconds)` decides the *deadline* (stop after 30 seconds have passed); `&&` keeps both running together and stops as soon as either one would stop — see [Intersection (AND)](#intersection-and) for how `&&` combines two schedules.

### Calendar and Cron-Like

The calendar schedules trigger at specific positions within a time unit, similar to cron expressions:

```scala
object Schedule {
  def secondOfMinute(second0: Int):
    Schedule.WithState[(OffsetDateTime, Long), Any, Any, Long]

  def minuteOfHour(minute: Int):
    Schedule.WithState[(OffsetDateTime, Long), Any, Any, Long]

  def hourOfDay(hour: Int):
    Schedule.WithState[(OffsetDateTime, Long), Any, Any, Long]

  def dayOfWeek(day: Int):
    Schedule.WithState[(OffsetDateTime, Long), Any, Any, Long]

  def dayOfMonth(day: Int):
    Schedule.WithState[(OffsetDateTime, Long), Any, Any, Long]
}
```

Each one picks a fixed position inside a repeating unit of time, and fires every time the clock reaches that position:

- **`secondOfMinute(s)`** — fires at second `s` (0–59) of every minute. `secondOfMinute(30)` fires at `12:00:30`, `12:01:30`, `12:02:30`, and so on.
- **`minuteOfHour(m)`** — fires at minute `m` (0–59) of every hour. `minuteOfHour(0)` fires once at the top of every hour.
- **`hourOfDay(h)`** — fires at hour `h` (0–23) of every day. `hourOfDay(9)` fires once at 09:00 each day.
- **`dayOfWeek(d)`** — fires at midnight on ISO-8601 weekday `d` (1 = Monday, …, 7 = Sunday). `dayOfWeek(2)` fires at midnight every Tuesday.
- **`dayOfMonth(d)`** — fires at midnight on day `d` (1–31) of every month. When the schedule steps on or after day `d` within the current month, it advances to the next month that actually has day `d`, skipping months that don't (e.g. day `31` skips February). But when it steps on a day *earlier* in the month than `d`, it jumps straight to day `d` in the *current* month instead — see the caution below.

Each one outputs how many times it has fired so far, as a `Long` starting at `0` — the same shape as `Schedule.forever`, just triggered on a calendar position instead of a fixed cadence.

Each step continues with the whole target window — the whole second, minute, hour or day — and the next run happens at its start. If the first step happens inside the target window, its start is already past, so the first recurrence runs at once: `ZIO.unit.repeat(Schedule.hourOfDay(9))` started at 09:15 runs at 09:15, again at once, and then at 09:00 the next day. Positions are read in the offset of `Clock.currentDateTime`, which for the live clock is the JVM's default time zone; with the clock in `Asia/Tehran` (UTC+03:30), `Schedule.hourOfDay(9)` fires at 05:30 UTC.

```scala mdoc:compile-only
import zio._

val everyMinuteAt30 = Schedule.secondOfMinute(30)  // every minute at :30
val everyHourOnHour = Schedule.minuteOfHour(0)     // every hour at :00
val daily9am        = Schedule.hourOfDay(9)         // daily at 09:00
val everyTuesday    = Schedule.dayOfWeek(2)         // every Tuesday
val firstOfMonth    = Schedule.dayOfMonth(1)        // first day of each month
```

:::caution
Calendar schedules validate their argument **lazily**. A call such as `Schedule.dayOfWeek(9)` compiles without error, but the schedule dies with `IllegalArgumentException` the first time it runs. Valid ranges: `Schedule.secondOfMinute` 0–59, `Schedule.minuteOfHour` 0–59, `Schedule.hourOfDay` 0–23, `Schedule.dayOfWeek` 1–7 (ISO-8601), `Schedule.dayOfMonth` 1–31.

Separately, `Schedule.dayOfMonth`'s "skip a month without this day" behavior only works when the schedule is stepped on or after the target day-of-month within the current month. When a step happens on a day *earlier* in the month than the target, in a month that does not have that day, the step throws `java.time.DateTimeException` instead of skipping to the next valid month, and `ZIO#repeat` or `ZIO#retry` dies with it. For example, stepping `Schedule.dayOfMonth(31)` on February 10 dies with `Invalid date 'FEBRUARY 31'`; the same happens before the 31st in April, June, September and November.
:::

### Conditional (Input-Driven)

These factories produce schedules whose recurrence is controlled by inspecting each input value.

#### Predicate and Equality Variants

`Schedule.recurWhile`, `Schedule.recurWhileZIO`, and `Schedule.recurWhileEquals` recur as long as a condition holds; `Schedule.recurUntil`, `Schedule.recurUntilZIO`, and `Schedule.recurUntilEquals` recur until a condition holds. All pass the input through as output with no delay.

The `While` family:

```scala
object Schedule {
  def recurWhile[A](f: A => Boolean):
    Schedule.WithState[Unit, Any, A, A]

  def recurWhileZIO[Env, A](f: A => URIO[Env, Boolean]):
    Schedule.WithState[Unit, Env, A, A]

  def recurWhileEquals[A](a: => A):
    Schedule.WithState[Unit, Any, A, A]
}
```

The `Until` family:

```scala
object Schedule {
  def recurUntil[A](f: A => Boolean):
    Schedule.WithState[Unit, Any, A, A]

  def recurUntilZIO[Env, A](f: A => URIO[Env, Boolean]):
    Schedule.WithState[Unit, Env, A, A]

  def recurUntilEquals[A](a: => A):
    Schedule.WithState[Unit, Any, A, A]
}
```

The `ZIO` variants accept effectful predicates. The `Equals` variants compare with `==`. For example:

```scala mdoc:compile-only
import zio._

// Keep repeating while the result is less than 10
val whileBelowTen: Schedule[Any, Int, Int] = Schedule.recurWhile[Int](_ < 10)

// Retry until the value reaches 100
val untilHundred: Schedule[Any, Int, Int] = Schedule.recurUntil[Int](_ >= 100)

// Retry while a database flag reports "busy" (effectful check)
val whileBusy: Schedule[Any, String, String] =
  Schedule.recurWhileZIO[Any, String](s => ZIO.succeed(s == "busy"))
```

The `whileBusy` predicate above is effectful only in the technical sense — it wraps a pure comparison in `ZIO.succeed`. A more realistic `Schedule.recurWhileZIO` predicate does real I/O of its own, such as polling an external job runner whose status check is itself an HTTP call or a database query:

```scala mdoc:compile-only
import zio._

trait ExportJobs {
  // A genuine effectful check — an HTTP call or DB query against the job runner
  def statusOf(jobId: String): Task[String] // "RUNNING", "SUCCEEDED", or "FAILED"
}

def awaitCompletion(jobId: String): ZIO[ExportJobs, Throwable, Unit] =
  ZIO
    .serviceWithZIO[ExportJobs](_.statusOf(jobId))
    .repeat(
      Schedule.recurWhileZIO[Any, String] { status =>
        ZIO.logInfo(s"job $jobId still $status, checking again").as(status == "RUNNING")
      } && Schedule.spaced(5.seconds)
    )
    .unit
```

Here the predicate logs on every check before deciding whether to continue, and `statusOf` performs real I/O each time `ZIO#repeat` calls it. `&& Schedule.spaced(5.seconds)` adds the delay `Schedule.recurWhileZIO` doesn't provide on its own — the same pattern used in [Duration-Bounded](#duration-bounded) — so the loop polls the job runner every 5 seconds instead of hammering it.

#### Partial-Function Variant

`Schedule.recurUntil` has a second overload that accepts a `PartialFunction` and outputs `Option[B]`:

```scala
object Schedule {
  def recurUntil[A, B](pf: PartialFunction[A, B]):
    Schedule.WithState[Unit, Any, A, Option[B]]
}
```

The output is `None` at every step where `pf` is not defined on the current input, and `Some(b)` when `pf` first matches. The schedule stops as soon as `pf` matches — this lets the caller detect a terminal condition and extract a typed value in a single step:

```scala mdoc:compile-only
import zio._

sealed trait Event
case class Ready(value: Int) extends Event
case object Pending          extends Event

// Recur until a Ready event arrives; extract the payload
val awaitReady: Schedule[Any, Event, Option[Int]] =
  Schedule.recurUntil[Event, Int] { case Ready(v) => v }
```

A realistic use is polling a CI pipeline run for its status, stopping and extracting the deploy URL as soon as it succeeds — while any other status, `Failed` included, simply keeps the schedule going:

```scala mdoc:compile-only
import zio._

sealed trait PipelineStatus
case object Running                            extends PipelineStatus
final case class Succeeded(deployUrl: String)  extends PipelineStatus
final case class Failed(reason: String)        extends PipelineStatus

trait CiApi {
  def statusOf(runId: String): Task[PipelineStatus]
}

// Poll every 5 seconds, at most 11 times (the first poll plus 10 repeats),
// extracting the deploy URL once the run succeeds
def awaitDeployUrl(runId: String): ZIO[CiApi, Throwable, Option[String]] =
  ZIO
    .serviceWithZIO[CiApi](_.statusOf(runId))
    .repeat(
      Schedule.recurUntil[PipelineStatus, String] { case Succeeded(url) => url } <*
        Schedule.spaced(5.seconds) <*
        Schedule.recurs(10)
    )
```

`<*` behaves like `&&` — both schedules still run and still gate when recurrence stops — but keeps only the *left* schedule's output, so the result stays `Option[String]` instead of a nested tuple. `ZIO#repeat` runs the effect once before it consults the schedule, so `Schedule.recurs(10)` allows 11 polls in total. If the run never reaches `Succeeded` within those 11 polls, `awaitDeployUrl` completes with `None` rather than polling forever.

### Collecting Inputs

These companion-object schedules always recur and accumulate the stream of *input* values into a `Chunk`:

```scala
object Schedule {
  def collectAll[A]:
    Schedule.WithState[(Unit, Chunk[A]), Any, A, Chunk[A]]

  def collectWhile[A](f: A => Boolean):
    Schedule.WithState[(Unit, Chunk[A]), Any, A, Chunk[A]]

  def collectWhileZIO[Env, A](f: A => URIO[Env, Boolean]):
    Schedule.WithState[(Unit, Chunk[A]), Env, A, Chunk[A]]

  def collectUntil[A](f: A => Boolean):
    Schedule.WithState[(Unit, Chunk[A]), Any, A, Chunk[A]]

  def collectUntilZIO[Env, A](f: A => URIO[Env, Boolean]):
    Schedule.WithState[(Unit, Chunk[A]), Env, A, Chunk[A]]
}
```

These companion constructors collect *inputs* — for collecting the *outputs* of an existing schedule, see `Schedule#collectAll` in [Collecting Outputs](#collecting-outputs).

Like [`Schedule.identity`](#primitives-and-building-blocks) that they're built on, none of them add a delay of their own — pair them with `&&`/`<*` and a timing schedule (`Schedule.spaced`, `Schedule.recurs`, `Schedule.upTo`, …) the same way [Duration-Bounded](#duration-bounded) pairs `Schedule.upTo` with `Schedule.spaced`, or they'll accumulate as fast as the input arrives:

- **`collectAll[A]`** — collects every input forever; nothing ever stops it on its own. Use it to build a full history for later inspection — for example, recording every error a retry loop sees so you can report all of them in a post-mortem, not just the last one.
- **`collectWhile(f)`** — collects inputs and stops as soon as one fails `f`. Use it to gather a batch while it stays valid — for example, buffering queued orders as long as each one passes a validation check, then handing off the batch the moment an invalid order shows up.
- **`collectWhileZIO(f)`** — the same, but `f` is an effect. Use it when the check itself needs to reach out somewhere — for example, buffering incoming requests while an async rate-limiter keeps approving them.
- **`collectUntil(f)`** — collects inputs and stops as soon as one satisfies `f`. Use it to gather everything *up to* a stopping point — for example, collecting retry errors until one is a specific fatal error code, so you can escalate as soon as it appears.
- **`collectUntilZIO(f)`** — the same, but `f` is an effect. Use it when the stopping condition depends on external state — for example, buffering sensor readings until a remote config check reports the current alert threshold has been reached.

```scala mdoc:compile-only
import zio._

// Collect all success values of a repeated effect
val collectEverything: Schedule[Any, Int, Chunk[Int]] =
  Schedule.collectAll[Int]

// Collect while values stay below 10
val collectSmall: Schedule[Any, Int, Chunk[Int]] =
  Schedule.collectWhile[Int](_ < 10)

// Collect retry errors until a specific fatal code shows up, then stop
val collectUntilFatal: Schedule[Any, Int, Chunk[Int]] =
  Schedule.collectUntil[Int](_ == 500)
```

### Primitives and Building Blocks

These low-level factories provide the raw material for building custom schedules:

```scala
object Schedule {
  def identity[A]:
    Schedule.WithState[Unit, Any, A, A]

  def succeed[A](a: => A):
    Schedule.WithState[Long, Any, Any, A]

  def fromFunction[A, B](f: A => B):
    Schedule.WithState[Unit, Any, A, B]

  def unfold[A](a: => A)(f: A => A):
    Schedule.WithState[A, Any, Any, A]

  def delayed[Env, In](schedule: Schedule[Env, In, Duration]):
    Schedule.WithState[schedule.State, Env, In, Duration]
}
```

These are the raw building blocks nearly everything else in `Schedule`'s companion object is built from — you rarely need them directly, but knowing what they do explains where the higher-level factories come from and gives you an escape hatch when none of them fit:

- **`identity[A]`** — the simplest schedule there is: recurs forever with no delay, passing each input straight through as output, unchanged. It's the foundation every `Schedule.recurWhile*`, `Schedule.recurUntil*`, and `Schedule.collectAll*` factory is built on (see [Predicate and Equality Variants](#predicate-and-equality-variants) and [Collecting Inputs](#collecting-inputs)) — each of them is `Schedule.identity` with a stopping condition or an accumulator layered on top. It's also directly useful on its own, any time you want `ZIO#repeat`'s *result* to be the effect's last value rather than a repeat count. `Schedule.recurs(n)`'s `Out` is a `Long` — the number of repeats — so calling `ZIO#repeat` with `Schedule.recurs(n)` discards whatever the effect actually produced and gives you back that count instead. Pairing it with `Schedule.identity` via `<*` keeps `Schedule.recurs`'s stopping condition but swaps its `Long` output for the input passed through unchanged:

  ```scala mdoc:compile-only
  import zio._

  def readSensor: Task[Double] = Random.nextDouble // stand-in for a real sensor reading

  // Out = Long: repeat 4 times, get back the repeat count (4), the readings are thrown away
  val repeatCount: ZIO[Any, Throwable, Long] =
    readSensor.repeat(Schedule.recurs(4))

  // Out = Double: same stopping condition, but Out is the reading itself, not a count
  val lastReading: ZIO[Any, Throwable, Double] =
    readSensor.repeat(Schedule.identity[Double] <* Schedule.recurs(4))
  ```
- **`succeed(a)`** — ignores whatever input it receives and always outputs the fixed value `a`. Useful when a schedule's *timing* is all you care about, and you're going to discard or ignore its output anyway (for example, `&&`/`<*` with another schedule just for its delay behavior).
- **`fromFunction(f)`** — recurs forever, passing each input through the pure function `f` to produce the output. Useful for reshaping what a schedule reports without writing a full custom schedule — for example, turning a caught exception into just its message length so a metric or log line downstream never has to deal with the whole exception object:

  ```scala mdoc:compile-only
  import zio._

  // Reshape each retry error into just its message length before anything downstream sees it
  val errorLengthMetric: Schedule[Any, Throwable, Int] =
    Schedule.fromFunction[Throwable, Int](_.getMessage.length).tapOutput { len =>
      ZIO.logInfo(s"retrying after a $len-character error message")
    }

  val fetchUser: Task[String] =
    ZIO.fail(new RuntimeException("connection reset by peer"))

  val result: ZIO[Any, Throwable, String] =
    fetchUser.retry(errorLengthMetric && Schedule.recurs(3))
  ```

  `Schedule#tapOutput`'s callback only ever sees an `Int`, never the original `Throwable` — `Schedule.fromFunction` already did the reshaping before `Schedule#tapOutput` runs, so the logging code doesn't need to know how to unwrap an exception at all.
- **`unfold(a)(f)`** — the general-purpose "build your own sequence" primitive: starts at `a`, and on every step calls `f` on the *previous* output to produce the next one, recurring forever with no delay. `Schedule.forever` and `Schedule.count` are both just `Schedule.unfold(0L)(_ + 1L)` — a running count is the simplest possible unfold. Reach for it directly when you need a progression none of the built-in factories produce, like the doubling sequence below.

`Schedule.delayed(schedule)` is a different kind of primitive — a *companion constructor* that takes a schedule whose **output** is already a `Duration` and adds that output to the delay before the next step. For a schedule with no delay of its own, such as one built from `Schedule.unfold`, the output becomes the delay. It's how you'd wire up a fully custom backoff curve that `Schedule.spaced`/`Schedule.linear`/`Schedule.exponential`/`Schedule.fibonacci` don't cover — the example below reproduces `Schedule.exponential`'s curve by hand from `Schedule.unfold`, to show the shape; in practice you'd use `Schedule.delayed` for a sequence those built-ins can't produce, such as a custom multiplier or a tiered set of delays keyed to how many attempts have been made. This is distinct from the instance method `Schedule#delayed(f: Duration => Duration)`, which transforms an *existing* delay — see [Scaling the Delay](#scaling-the-delay).

```scala mdoc:compile-only
import zio._

// Pass each input through unchanged, recur forever with no delay
val id: Schedule[Any, String, String] = Schedule.identity[String]

// Always recur, always output the string "ok"
val constant: Schedule[Any, Any, String] = Schedule.succeed("ok")

// Map each error to its message length, always recur
val msgLen: Schedule[Any, Throwable, Int] =
  Schedule.fromFunction[Throwable, Int](_.getMessage.length)

// Output powers of 2: 1, 2, 4, 8, 16, ...
val powers: Schedule[Any, Any, Int] = Schedule.unfold(1)(_ * 2)

// Add each output Duration as a delay to the next interval
val delayedPowers: Schedule[Any, Any, Duration] =
  Schedule.delayed(Schedule.unfold(1)(_ * 2).map(n => (n * 100).millis))
```

`delayedPowers` is the densest line in that block, so it's worth walking through step by step:

1. `Schedule.unfold(1)(_ * 2)` builds the sequence 1, 2, 4, 8, 16, … — doubling the previous output every step, with no delay of its own.
2. `Schedule#map(n => (n * 100).millis)` turns each of those numbers into a `Duration`: 100ms, 200ms, 400ms, 800ms, …
3. `Schedule.delayed(...)` takes that schedule of `Duration`s and, besides reporting them as `Out`, adds each one to the delay before the *next* step. `unfold` has no delay of its own, so each output becomes the whole sleep.

Put together, `delayedPowers` behaves exactly like `Schedule.exponential(100.millis)` — which is the point: this is the by-hand version of an exponential backoff, built entirely from primitives, so you can see how `Schedule.delayed` turns "a schedule that outputs durations" into "a schedule that sleeps for those durations." Swap the doubling function in step 1 for any other progression and you get a custom backoff curve none of the built-in factories produce.

## Core Operations

Instance methods on `Schedule` transform, filter, combine, and observe schedules. All are `final`; the combinators return a `WithState[..., ...]` with the concrete state type visible, while `driver` and `run` return effects.

### Combining Schedules

These operators merge two schedules into one, combining their timing and their outputs. We can intersect (both must agree to continue), union (either is enough to continue), sequence (run one then the other), pipe (output of one feeds the input of the other), or route separate inputs to separate schedules.

#### Intersection (AND)

`&&`, `zip`, and `<*>` are equivalent operators that continue only while *both* schedules want to continue, sleeping until the *later* of the two intervals (geometric intersection). `zipLeft` (alias `<*`) keeps only the left output; `zipRight` (alias `*>`) keeps only the right output. `zipWith` combines outputs with a custom function. `intersectWith` is the low-level primitive underlying `&&`:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def &&[Env1 <: Env, In1 <: In, Out2](that: Schedule[Env1, In1, Out2])(implicit
    zippable: Zippable[Out, Out2]
  ): Schedule.WithState[(self.State, that.State), Env1, In1, zippable.Out]

  final def zip[Env1 <: Env, In1 <: In, Out2](that: Schedule[Env1, In1, Out2])(implicit
    zippable: Zippable[Out, Out2]
  ): Schedule.WithState[(self.State, that.State), Env1, In1, zippable.Out]

  final def zipLeft[Env1 <: Env, In1 <: In, Out2](that: Schedule[Env1, In1, Out2])(implicit
    trace: Trace
  ): Schedule.WithState[(self.State, that.State), Env1, In1, Out]

  final def zipRight[Env1 <: Env, In1 <: In, Out2](that: Schedule[Env1, In1, Out2])(implicit
    trace: Trace
  ): Schedule.WithState[(self.State, that.State), Env1, In1, Out2]

  final def zipWith[Env1 <: Env, In1 <: In, Out2, Out3](
    that: Schedule[Env1, In1, Out2]
  )(f: (Out, Out2) => Out3)(implicit
    trace: Trace
  ): Schedule.WithState[(self.State, that.State), Env1, In1, Out3]

  final def intersectWith[Env1 <: Env, In1 <: In, Out2](
    that: Schedule[Env1, In1, Out2]
  )(f: (Intervals, Intervals) => Intervals)(implicit
    zippable: Zippable[Out, Out2]
  ): Schedule.WithState[(self.State, that.State), Env1, In1, zippable.Out]
}
```

| Operator | Named method               | Output kept                        |
|----------|-----------------------------|-------------------------------------|
| `&&`     | `zip`                       | Both, combined via `Zippable`      |
| `<*>`    | operator alias for `zip`    | Both, combined via `Zippable`      |
| `<*`     | `zipLeft`                   | Left only                          |
| `*>`     | `zipRight`                  | Right only                         |

`&&` (and therefore `zip`) delegates to `intersectWith` with `_.intersect(_)`.

When the two windows do not overlap, `&&` steps the schedule whose window comes first again, until the windows overlap or one schedule is done; each extra step advances that schedule's state. Delay schedules such as `spaced` and `exponential` continue with windows that never end, so they always overlap; the extra steps happen with bounded windows, such as those of the calendar schedules. For example, `Schedule.hourOfDay(9) && Schedule.minuteOfHour(30)` first stepped at 08:10 steps `minuteOfHour(30)` twice, from 08:30 to 09:30, and outputs `(0, 1)` with a first delay of 1 hour 20 minutes. If the windows never overlap, as with `Schedule.secondOfMinute(10) && Schedule.secondOfMinute(20)`, `&&` keeps stepping and never continues or stops.

```scala mdoc:compile-only
import zio._

// Retry up to 5 times, spaced 1 second apart — both constraints must be satisfied
val bounded: Schedule[Any, Any, (Long, Long)] =
  Schedule.recurs(5) && Schedule.spaced(1.second)

// Same intersection but output only the retry count
val countOnly: Schedule[Any, Any, Long] =
  Schedule.recurs(5).zipLeft(Schedule.spaced(1.second))

// Combine two outputs with a custom function
val labeled: Schedule[Any, Any, String] =
  Schedule.recurs(5).zipWith(Schedule.spaced(1.second))((count, _) => s"attempt $count")
```

#### Union (OR)

`||` and `either` continue as long as *either* schedule wants to continue, sleeping until the *earlier* of the two intervals (geometric union). When one window lies inside the other, the merged window ends where the inner one ends; delay schedules are not affected, because their windows never end. `eitherWith` combines outputs with a custom function. `unionWith` is the low-level primitive underlying `||`:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def ||[Env1 <: Env, In1 <: In, Out2](that: Schedule[Env1, In1, Out2])(implicit
    zippable: Zippable[Out, Out2]
  ): Schedule.WithState[(self.State, that.State), Env1, In1, zippable.Out]

  final def either[Env1 <: Env, In1 <: In, Out2](
    that: Schedule[Env1, In1, Out2]
  ): Schedule.WithState[(self.State, that.State), Env1, In1, (Out, Out2)]

  final def eitherWith[Env1 <: Env, In1 <: In, Out2, Out3](
    that: Schedule[Env1, In1, Out2]
  )(f: (Out, Out2) => Out3)(implicit
    trace: Trace
  ): Schedule.WithState[(self.State, that.State), Env1, In1, Out3]

  final def unionWith[Env1 <: Env, In1 <: In, Out2](
    that: Schedule[Env1, In1, Out2]
  )(f: (Intervals, Intervals) => Intervals)(implicit
    zippable: Zippable[Out, Out2]
  ): Schedule.WithState[(self.State, that.State), Env1, In1, zippable.Out]
}
```

`either` is the named alias for `||`, explicitly typed to return `(Out, Out2)`. `||` delegates to `unionWith` with `_.union(_)`.

```scala mdoc:compile-only
import zio._

// Continue while either schedule wants to: up to 5 reps OR for up to 30 seconds
val fiveOrThirty: Schedule[Any, Any, (Long, Duration)] =
  Schedule.recurs(5) || Schedule.upTo(30.seconds)

// Custom merge of the two outputs into a single string
val merged: Schedule[Any, Any, String] =
  Schedule.recurs(5).eitherWith(Schedule.upTo(30.seconds))((count, elapsed) =>
    s"attempt $count after $elapsed"
  )
```

#### Sequencing

`andThen` (alias `++`) runs `self` to completion and then runs `that`:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def andThen[Env1 <: Env, In1 <: In, Out2 >: Out](
    that: Schedule[Env1, In1, Out2]
  ): Schedule.WithState[(self.State, that.State, Boolean), Env1, In1, Out2]

  final def andThenEither[Env1 <: Env, In1 <: In, Out2](
    that: Schedule[Env1, In1, Out2]
  ): Schedule.WithState[(self.State, that.State, Boolean), Env1, In1, Either[Out, Out2]]
}
```

`andThen` merges the outputs via a common supertype `Out2 >: Out`. `andThenEither` (alias `<||>`) preserves the left/right distinction in the output as `Either[Out, Out2]`.

```scala mdoc:compile-only
import zio._

// Retry immediately 3 times, then switch to spaced retries
val quickThenSlow: Schedule[Any, Any, Long] =
  Schedule.recurs(3) ++ Schedule.spaced(1.second)

// Same, but tag which phase produced each output
val tagged: Schedule[Any, Any, Either[Long, Long]] =
  Schedule.recurs(3).andThenEither(Schedule.spaced(1.second))
```

#### Piping

`>>>` pipes the output of `self` into the input of `that`. `<<<` is the reversed form, and `compose` is its named alias:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def >>>[Env1 <: Env, Out2](
    that: Schedule[Env1, Out, Out2]
  ): Schedule.WithState[(self.State, that.State), Env1, In, Out2]

  final def <<<[Env1 <: Env, In2](
    that: Schedule[Env1, In2, In]
  ): Schedule.WithState[(that.State, self.State), Env1, In2, Out]

  final def compose[Env1 <: Env, In2](
    that: Schedule[Env1, In2, In]
  ): Schedule.WithState[(that.State, self.State), Env1, In2, Out]
}
```

The combined decision takes the maximum (later) of both intervals. `compose` is the named alias for `<<<`: `self <<< that` and `self.compose(that)` are equivalent.

```scala mdoc:compile-only
import zio._

// Produce exponential delays, then pipe them into a schedule that outputs elapsed time
val exponentialElapsed: Schedule[Any, Any, Duration] =
  Schedule.exponential(1.second) >>> Schedule.elapsed
```

#### Input Routing

`&&` and `||` always feed *the same* input into both schedules — they're for when two rules are two different opinions about one shared fact. The operators here solve a different pair of problems, where the two schedules don't share a fact at all:

1. **Two independent things, one combined schedule.** Say you're retrying a primary API call and writing to a fallback cache at the same time, and each deserves its own retry policy — but you want to track them as a single combined schedule instead of juggling two separate `Schedule` values by hand.
2. **One input, two different kinds of situation.** Say a failure can be one of two very different things — a transient network hiccup or a fatal validation error — and each needs a completely different response: back off and retry the transient one, but stop immediately on the fatal one. There's no way to express "run schedule A *or* schedule B, depending on which kind of thing showed up" with `&&`/`||` alone, since they never choose between schedules — they always run both.

The operators below solve exactly these two problems: splitting a paired input so each half gets its own schedule (`***`, `first`, `second`), or routing an `Either` input to whichever one of two schedules matches it (`+++`, `|||`, `left`, `right`):

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def ***[Env1 <: Env, In2, Out2](
    that: Schedule[Env1, In2, Out2]
  ): Schedule.WithState[(self.State, that.State), Env1, (In, In2), (Out, Out2)]

  final def +++[Env1 <: Env, In2, Out2](
    that: Schedule[Env1, In2, Out2]
  ): Schedule.WithState[(self.State, that.State), Env1, Either[In, In2], Either[Out, Out2]]

  final def |||[Env1 <: Env, Out1 >: Out, In2](
    that: Schedule[Env1, In2, Out1]
  ): Schedule.WithState[(self.State, that.State), Env1, Either[In, In2], Out1]

  final def first[X]: Schedule.WithState[(self.State, Unit), Env, (In, X), (Out, X)]
  final def second[X]: Schedule.WithState[(Unit, self.State), Env, (X, In), (X, Out)]

  final def left[X]: Schedule.WithState[(self.State, Unit), Env, Either[In, X], Either[Out, X]]
  final def right[X]: Schedule.WithState[(Unit, self.State), Env, Either[X, In], Either[X, Out]]
}
```

**Splitting a pair — solves problem 1:**

- **`***`** — takes a tuple input `(In, In2)`, applies `self` to the first element and `that` to the second, and runs both at once. Both must want to continue for the pair to continue — if either emits `Done`, the combined schedule stops. Timing works differently from `&&` too: the next wakeup is the *earlier* of the two intervals (a union), not the *later* (an intersection, like `&&` uses). That follows from what each operator represents: `&&` is synchronizing two opinions about the *same* fact, so it waits for the slower opinion before re-checking either; `***` runs two *independent* facts side by side, so it moves at the pace of whichever one is faster instead of holding one back for the other.
- **`first`** / **`second`** — apply `self` to only one side of a pair, letting the other side pass straight through unchanged. `first` acts on the pair's first element; `second` acts on its second. Think of `first` as `self *** Schedule.identity` without the boilerplate of writing out the identity half yourself.

**Routing an `Either` — solves problem 2:**

- **`+++`** — takes `Either[In, In2]`: a `Left` input runs through `self`, a `Right` input runs through `that`. Only one schedule actually runs per step, whichever side matched, and the output stays tagged as `Either[Out, Out2]` so you know which one produced it.
- **`|||`** — the same routing as `+++`, but merges both outputs into one common type instead of keeping them tagged (it's literally defined as `(self +++ that).map(_.merge)`). Reach for `|||` when you don't need to know which schedule fired, just the resulting value.
- **`left`** / **`right`** — apply `self` to only one side of an `Either`, passing the other side straight through unchanged. `left` reacts to `Left`; `right` reacts to `Right`.

**Usage examples.** First, the shape of `***` and `+++` — combining two counters into one pair-shaped schedule, and routing two different `Either` sides to two different counters:

```scala mdoc:compile-only
import zio._

final case class PrimaryError(msg: String)
final case class FallbackError(msg: String)

// Retry a primary call up to 5 times and a fallback write up to 3 times,
// tracked together as one schedule over the pair of their inputs
val pairSchedule: Schedule[Any, (PrimaryError, FallbackError), (Long, Long)] =
  Schedule.recurs(5) *** Schedule.recurs(3)

// Route Either inputs to the appropriate schedule
val eitherSchedule: Schedule[Any, Either[Int, String], Either[Long, Long]] =
  Schedule.recurs(5) +++ Schedule.recurs(3)
```

Walking through `pairSchedule` step by step: `Schedule.recurs(5)` becomes the `self` half of `***` — it looks only at the *first* element of the pair, a `PrimaryError`, and counts up to 5. `Schedule.recurs(3)` becomes the `that` half — it looks only at the *second* element, a `FallbackError`, and counts up to 3. `***` zips the two into one schedule over `(PrimaryError, FallbackError)`, producing `(Long, Long)`: the primary call's own count and the fallback write's own count, kept side by side rather than merged into one number.

The part that's easy to miss: `***` requires *both* sides to still want to continue, so the pair stops the moment either one does. `Schedule.recurs(3)` runs out first — so `pairSchedule` actually stops after 3 total repeats, not 5. The primary call's own budget of 5 attempts is never fully used; it gets capped down to whatever the shorter-lived fallback schedule allows, because the combined schedule can only continue while both halves agree to.

Here's `***` used for what it's actually for — not retrying a single failure, but polling two independent real things until each is ready, or has been checked enough times, whichever comes first:

```scala mdoc:compile-only
import zio._

sealed trait PodStatus
case object Pending extends PodStatus
case object Ready extends PodStatus

// A real service interface: a Kubernetes-style client reporting pod status
trait KubeClient {
  def statusOf(pod: String): Task[PodStatus]
}

// Keep polling pod A while it's still Pending; give pod B at most 3 polls regardless of status
val podASchedule: Schedule[Any, PodStatus, PodStatus] = Schedule.recurWhile[PodStatus](_ == Pending)
val podBSchedule: Schedule[Any, PodStatus, Long]      = Schedule.recurs(3)

// *** ties the two independent polling schedules together: stop the moment either one would
val bothPodsSchedule: Schedule[Any, (PodStatus, PodStatus), (PodStatus, Long)] =
  podASchedule *** podBSchedule

def awaitBothPods(podA: String, podB: String): ZIO[KubeClient, Throwable, (PodStatus, Long)] =
  ZIO.serviceWithZIO[KubeClient] { client =>
    (client.statusOf(podA) zip client.statusOf(podB))
      .tap { case (a, b) => Console.printLine(s"poll: podA=$a podB=$b") }
      .repeat(bothPodsSchedule)
  }
```

`podASchedule` keeps polling while pod A is still `Pending`; `podBSchedule` caps the whole poll at 3 tries no matter what pod B reports. `***` combines them: the combined poll stops the instant *either* pod A becomes `Ready` or the 3-poll cap is hit — whichever happens first, exactly the "stop the moment either side does" rule from the bullets above, now doing real work instead of just enforcing a count.

If pod A happens to turn `Ready` on the 3rd poll, this prints:

```
poll: podA=Pending podB=Pending
poll: podA=Pending podB=Pending
poll: podA=Ready podB=Pending
```

and `awaitBothPods` returns `(Ready, 2)` — `Schedule.recurs`'s own counting is zero-based, so its 3rd continue reports `2`. Notice pod B's own budget of 3 hadn't actually run out yet; it was pod A becoming ready that ended the poll. That's `***` working as intended: wait for pod A, but never wait forever, because pod B's cap is always watching too.

Now problem 2, solved for real with `|||`: two different categories of failure, two different retry policies, and the caller never has to know which category actually fired:

```scala mdoc:compile-only
import zio._

final case class Transient(cause: String)
final case class Fatal(cause: String)

// Transient failures back off exponentially; fatal failures don't retry at all —
// ||| merges both branches down to a single Duration output either way
val routedBackoff: Schedule[Any, Either[Transient, Fatal], Duration] =
  Schedule.exponential(100.millis) ||| Schedule.stop.as(Duration.Zero)

val callService: IO[Either[Transient, Fatal], String] =
  ZIO.fail(Left(Transient("timeout")))

val result: ZIO[Any, Either[Transient, Fatal], String] =
  callService.retry(routedBackoff)
```

`callService` only has to produce `Left(transient)` or `Right(fatal)`; `routedBackoff` handles picking the right policy, and `result`'s type never has to mention which schedule ran.

### Transforming

These methods change the type or value of a schedule's inputs or outputs without affecting its recurrence logic.

#### Mapping Outputs

`Schedule#map` and `Schedule#mapZIO` transform every output value the schedule produces:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def map[Out2](f: Out => Out2):
    Schedule.WithState[self.State, Env, In, Out2]

  final def mapZIO[Env1 <: Env, Out2](f: Out => URIO[Env1, Out2]):
    Schedule.WithState[self.State, Env1, In, Out2]
}
```

`Schedule#map` applies a pure function to each output. `Schedule#mapZIO` applies an effectful function that may use services from `Env1`.

```scala mdoc:compile-only
import zio._

// Turn a count into a human-readable message
val messages: Schedule[Any, Any, String] =
  Schedule.recurs(5).map(n => s"attempt ${n + 1} of 5")

// Map each output through an effectful logger
val logged: Schedule[Any, Any, Long] =
  Schedule.recurs(5).mapZIO(n => ZIO.logInfo(s"step $n").as(n))
```

#### Constant Output

`Schedule#as` and `Schedule#unit` replace the schedule's output with a fixed value:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def as[Out2](out2: => Out2):
    Schedule.WithState[self.State, Env, In, Out2]

  final def unit:
    Schedule.WithState[self.State, Env, In, Unit]
}
```

`Schedule#as(value)` replaces every output with `value`. `Schedule#unit` is `Schedule#as(())`.

```scala mdoc:compile-only
import zio._

// Discard the count and output a constant string
val asString: Schedule[Any, Any, String] = Schedule.recurs(5).as("retried")

// Discard output entirely
val noOutput: Schedule[Any, Any, Unit] = Schedule.recurs(5).unit
```

#### Mapping Inputs

`Schedule#contramap`, `Schedule#contramapZIO`, `Schedule#dimap`, and `Schedule#dimapZIO` transform the input type before the schedule observes it:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def contramap[Env1 <: Env, In2](f: In2 => In):
    Schedule.WithState[self.State, Env, In2, Out]

  final def contramapZIO[Env1 <: Env, In2](f: In2 => URIO[Env1, In]):
    Schedule.WithState[self.State, Env1, In2, Out]

  final def dimap[In2, Out2](f: In2 => In, g: Out => Out2):
    Schedule.WithState[self.State, Env, In2, Out2]

  final def dimapZIO[Env1 <: Env, In2, Out2](
    f: In2 => URIO[Env1, In],
    g: Out => URIO[Env1, Out2]
  ): Schedule.WithState[self.State, Env1, In2, Out2]
}
```

`contramap(f)` applies `f` to convert `In2` into the expected `In` before each step. `dimap(f, g)` combines an input transformation with an output transformation. The `ZIO` variants accept effectful transformations.

```scala mdoc:compile-only
import zio._

// Adapt a schedule that expects Throwable to accept String error messages
val forThrowable: Schedule[Any, Throwable, Long] = Schedule.recurs(5)

val forString: Schedule[Any, String, Long] =
  forThrowable.contramap((msg: String) => new RuntimeException(msg))

// Transform both input and output simultaneously
val dimapped: Schedule[Any, String, String] =
  forThrowable.dimap[String, String](
    s => new RuntimeException(s),
    n => s"step $n"
  )
```

#### Passing Input Through as Output

`passthrough` discards the schedule's own output and substitutes the current input instead:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def passthrough[In1 <: In]:
    Schedule.WithState[self.State, Env, In1, In1]
}
```

The schedule still controls *when* recurrences happen; each output carries the input value rather than the schedule's computed value.

```scala mdoc:compile-only
import zio._

// Retry 5 times; output the error at each step instead of the count
val errorPassthrough: Schedule[Any, Throwable, Throwable] =
  Schedule.recurs(5).passthrough
```

### Filtering and Guards

These operators stop the schedule early based on conditions applied to the input or output at each step.

#### Input-Based Guards

`Schedule#check`, `Schedule#checkZIO`, `Schedule#whileInput`, `Schedule#whileInputZIO`, `Schedule#untilInput`, and `Schedule#untilInputZIO` stop the schedule based on the input value:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def check[In1 <: In](test: (In1, Out) => Boolean):
    Schedule.WithState[self.State, Env, In1, Out]

  final def checkZIO[Env1 <: Env, In1 <: In](test: (In1, Out) => URIO[Env1, Boolean]):
    Schedule.WithState[self.State, Env1, In1, Out]

  final def whileInput[In1 <: In](f: In1 => Boolean):
    Schedule.WithState[self.State, Env, In1, Out]

  final def whileInputZIO[Env1 <: Env, In1 <: In](f: In1 => URIO[Env1, Boolean]):
    Schedule.WithState[self.State, Env1, In1, Out]

  final def untilInput[In1 <: In](f: In1 => Boolean):
    Schedule.WithState[self.State, Env, In1, Out]

  final def untilInputZIO[Env1 <: Env, In1 <: In](
    f: In1 => URIO[Env1, Boolean]
  ): Schedule.WithState[self.State, Env1, In1, Out]
}
```

`check(test)` receives both the input and the current output and stops when `test` returns `false`. `whileInput(f)` is `check((in, _) => f(in))`. `untilInput(f)` is the inverse — it stops when `f(input)` is `true`.

```scala mdoc:compile-only
import zio._

// Retry with exponential backoff, but only while the error is an IOException
val ioRetry: Schedule[Any, Throwable, Duration] =
  Schedule.exponential(100.millis).whileInput[Throwable] {
    case _: java.io.IOException => true
    case _                      => false
  }

// Stop at the first input that is 50 or more
val untilFifty: Schedule[Any, Int, Long] =
  Schedule.forever.untilInput[Int](_ >= 50)
```

#### Output-Based Guards

`Schedule#whileOutput`, `Schedule#whileOutputZIO`, `Schedule#untilOutput`, and `Schedule#untilOutputZIO` stop based on the schedule's own output value:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def whileOutput(f: Out => Boolean):
    Schedule.WithState[self.State, Env, In, Out]

  final def whileOutputZIO[Env1 <: Env](f: Out => URIO[Env1, Boolean]):
    Schedule.WithState[self.State, Env1, In, Out]

  final def untilOutput(f: Out => Boolean):
    Schedule.WithState[self.State, Env, In, Out]

  final def untilOutputZIO[Env1 <: Env](f: Out => URIO[Env1, Boolean]):
    Schedule.WithState[self.State, Env1, In, Out]
}
```

`whileOutput(f)` stops when `f(output)` is `false`. `untilOutput(f)` stops when `f(output)` is `true`.

```scala mdoc:compile-only
import zio._

// Stop exponential backoff once a single delay would exceed 10 seconds
val cappedBackoff: Schedule[Any, Any, Duration] =
  Schedule.exponential(100.millis).whileOutput(_ <= 10.seconds)

// Stop once elapsed time surpasses 1 minute
val timedOut: Schedule[Any, Any, Duration] =
  Schedule.elapsed.untilOutput(_ >= 1.minute)
```

### Timing and Delays

These methods control how long the schedule sleeps between steps.

#### Adding Delays

`Schedule#addDelay` and `Schedule#addDelayZIO` add extra delay on top of whatever interval the schedule already produces:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def addDelay(f: Out => Duration):
    Schedule.WithState[self.State, Env, In, Out]

  final def addDelayZIO[Env1 <: Env](f: Out => URIO[Env1, Duration]):
    Schedule.WithState[self.State, Env1, In, Out]
}
```

`addDelay(f)` computes an extra duration from the current output and adds it to each interval. `addDelayZIO(f)` does the same with an effectful function.

```scala mdoc:compile-only
import zio._

// Add a fixed 500ms extra delay to every recurrence
val extraDelay: Schedule[Any, Any, Long] =
  Schedule.forever.addDelay(_ => 500.millis)

// Add a delay proportional to the retry count
val linearExtra: Schedule[Any, Any, Long] =
  Schedule.forever.addDelay(count => (count * 100).millis)
```

#### Scaling the Delay

`Schedule#delayed` (instance method) and `Schedule#delayedZIO` transform the existing delay duration through a mapping function:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def delayed(f: Duration => Duration):
    Schedule.WithState[self.State, Env, In, Out]

  final def delayedZIO[Env1 <: Env](f: Duration => URIO[Env1, Duration]):
    Schedule.WithState[self.State, Env1, In, Out]
}
```

`Schedule#delayed(f)` replaces each interval's delay with `f(currentDelay)`, scaling or offsetting the existing delay without changing the schedule's output type.

:::note
This is the *instance method* `schedule.delayed(f: Duration => Duration)`. The companion constructor `Schedule.delayed(schedule)` is a different method: it wraps a schedule that already outputs `Duration` values and adds those durations as delays. See [Primitives and Building Blocks](#primitives-and-building-blocks).
:::

```scala mdoc:compile-only
import zio._

// Double every delay produced by the exponential schedule
val doubledBackoff: Schedule[Any, Any, Duration] =
  Schedule.exponential(100.millis).delayed(_ * 2)

// Cap any single delay at 30 seconds
val cappedDelay: Schedule[Any, Any, Duration] =
  Schedule.exponential(100.millis).delayed(d => if (d > 30.seconds) 30.seconds else d)
```

#### Low-Level Delay Modification

`Schedule#modifyDelay` and `Schedule#modifyDelayZIO` are the primitives underlying `Schedule#addDelay` and `Schedule#delayed`. They expose both the current output and the current delay together:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def modifyDelay(f: (Out, Duration) => Duration):
    Schedule.WithState[self.State, Env, In, Out]

  final def modifyDelayZIO[Env1 <: Env](f: (Out, Duration) => URIO[Env1, Duration]):
    Schedule.WithState[self.State, Env1, In, Out]
}
```

Both `Schedule#addDelayZIO` and `Schedule#delayedZIO` delegate to `Schedule#modifyDelayZIO`. Reach for these when you need both the output value and the delay at the same time to compute the new delay.

```scala mdoc:compile-only
import zio._

// Multiply each delay by the step count (uses both output and delay)
val scaledByCount: Schedule[Any, Any, Long] =
  Schedule.forever.modifyDelay((count, delay) => delay * (count + 1))
```

#### Jitter

`Schedule#jittered` randomly perturbs the delay at each step, reducing thundering-herd problems when many effects retry simultaneously:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def jittered:
    Schedule.WithState[self.State, Env, In, Out]

  final def jittered(min: Double, max: Double):
    Schedule.WithState[self.State, Env, In, Out]
}
```

The no-arg form randomises each delay in the range `[0.8 × delay, 1.2 × delay]`. The two-argument form randomises in `[min × delay, max × delay]`.

:::caution
The no-arg `Schedule#jittered` form keeps the *average* delay unchanged (factor ≈ 1.0), which spreads execution times slightly but does not reduce the overall retry load. Under high retry pressure — for example, when many clients retry simultaneously after a service restart — use `Schedule#jittered(0.0, 1.0)` instead. That range reduces the amortized delay to 50% of the original, actively preventing a load spike.
:::

:::note
`Schedule#jittered` uses ZIO's built-in `Random` service, so it adds nothing to the schedule's `Env`.
:::

```scala mdoc:compile-only
import zio._

// Exponential backoff with mild jitter (average delay unchanged)
val mildJitter: Schedule[Any, Any, Duration] =
  Schedule.exponential(100.millis).jittered

// Full jitter: each delay in [0, currentDelay], amortized to 50% of original
val fullJitter: Schedule[Any, Any, Duration] =
  Schedule.exponential(100.millis).jittered(0.0, 1.0)
```

#### Extracting Delays as Output

`delays` replaces the schedule's output type with the actual sleep duration before each step:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def delays: Schedule.WithState[self.State, Env, In, Duration]
}
```

This is useful for observing or logging the actual wait times produced by a complex schedule. On the step that stops, `delays` outputs `Duration.Zero`, because no wait follows it.

```scala mdoc:compile-only
import zio._

// Observe the delay durations produced by exponential backoff
val backoffDelays: Schedule[Any, Any, Duration] =
  Schedule.exponential(1.second).delays
```

#### Bounding Elapsed Time

The instance method `Schedule#upTo` wraps an existing schedule and stops it once total elapsed time exceeds a bound:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def upTo(duration: Duration):
    Schedule.WithState[(self.State, Option[OffsetDateTime]), Env, In, Out]
}
```

This is distinct from the companion constructor `Schedule.upTo(duration)`, which creates a *new* schedule that itself outputs elapsed time. The instance method applies the bound to `self`, preserving `self`'s output type.

```scala mdoc:compile-only
import zio._

// Retry with exponential backoff but stop after 1 minute total
val timedBackoff: Schedule[Any, Any, Duration] =
  Schedule.exponential(100.millis).upTo(1.minute)
```

#### Auto-Resetting on Elapsed Time

`resetAfter` and `resetWhen` restart a schedule from its initial state under specific conditions:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def resetAfter(duration: Duration):
    Schedule.WithState[(self.State, Option[OffsetDateTime]), Env, In, Out]

  final def resetWhen(f: Out => Boolean):
    Schedule.WithState[self.State, Env, In, Out]
}
```

`resetAfter(d)` resets the schedule to its initial state once cumulative elapsed time since the current cycle's first step (or the last reset) reaches `d` — this is total elapsed wall-clock time, not a gap/inactivity timer, so it will also fire under continuous, back-to-back activity if the cycle simply runs longer than `d`. `resetWhen(f)` resets whenever `f(output)` is `true`.

```scala mdoc:compile-only
import zio._

// Allow up to 5 retries; reset the counter once 10 seconds of cumulative elapsed time have passed
val resilient: Schedule[Any, Any, Long] =
  Schedule.recurs(5).resetAfter(10.seconds)

// Reset the exponential backoff whenever it would reach 5 seconds
val cappedAndReset: Schedule[Any, Any, Duration] =
  Schedule.exponential(100.millis).resetWhen(_ >= 5.seconds)
```

### Accumulation and Folding

These instance methods accumulate the outputs of a schedule into a summary value.

#### Collecting Outputs

The instance methods `Schedule#collectAll`, `Schedule#collectWhile`, `Schedule#collectWhileZIO`, `Schedule#collectUntil`, and `Schedule#collectUntilZIO` wrap `self` and collect its outputs into a `Chunk`:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def collectAll[Out1 >: Out]:
    Schedule.WithState[(self.State, Chunk[Out1]), Env, In, Chunk[Out1]]

  final def collectWhile[Out1 >: Out](f: Out => Boolean):
    Schedule.WithState[(self.State, Chunk[Out1]), Env, In, Chunk[Out1]]

  final def collectWhileZIO[Env1 <: Env, Out1 >: Out](
    f: Out => URIO[Env1, Boolean]
  ): Schedule.WithState[(self.State, Chunk[Out1]), Env1, In, Chunk[Out1]]

  final def collectUntil[Out1 >: Out](f: Out => Boolean):
    Schedule.WithState[(self.State, Chunk[Out1]), Env, In, Chunk[Out1]]

  final def collectUntilZIO[Env1 <: Env, Out1 >: Out](
    f: Out => URIO[Env1, Boolean]
  ): Schedule.WithState[(self.State, Chunk[Out1]), Env1, In, Chunk[Out1]]
}
```

Unlike the companion-object `Schedule.collectAll[A]` which collects *inputs* passed to the schedule, these instance methods collect the *outputs* of the wrapped schedule `self`. `Schedule#collectWhile(f)` stops and emits the accumulated `Chunk` when `f(output)` is `false`. `Schedule#collectUntil(f)` stops when `f(output)` is `true`.

:::note
`Schedule#collectAll` outputs the chunk including the current step's output, so its first output has one element. `Schedule#collectWhile` and `Schedule#collectUntil` output the chunk collected so far when they stop, which is empty if the first output already stops them. `Schedule#fold` (below) outputs its initial value first.
:::

```scala mdoc:compile-only
import zio._

// Collect every delay of an exponential backoff (this schedule never stops on its own)
val collectedDelays: Schedule[Any, Any, Chunk[Duration]] =
  Schedule.exponential(100.millis).delays.collectAll

// Collect exponential delays until one would exceed 5 seconds
val smallDelays: Schedule[Any, Any, Chunk[Duration]] =
  Schedule.exponential(100.millis).delays.collectUntil(_ >= 5.seconds)
```

#### Folding Outputs

`fold` and `foldZIO` accumulate the schedule's outputs into a single summary value `Z`:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def fold[Z](z: Z)(f: (Z, Out) => Z):
    Schedule.WithState[(self.State, Z), Env, In, Z]

  final def foldZIO[Env1 <: Env, Z](z: Z)(f: (Z, Out) => URIO[Env1, Z]):
    Schedule.WithState[(self.State, Z), Env1, In, Z]
}
```

At each step, `f` combines the running accumulator with the current output — but the output *emitted* at that step is the accumulator's value **before** folding in this step's own output, not after. The freshly-folded value only becomes visible as the output of the *next* step. The step that stops outputs the value folded from all earlier outputs, and its own output is never folded. In other words, every emitted `Z` lags the outputs it reflects by one step. For example, `Schedule.recurs(3)` outputs 0, 1, 2 and then 3 when it stops, so `Schedule.recurs(3).fold(100L)(_ + _)` outputs 100, 100, 101 and then 103.

```scala mdoc:compile-only
import zio._

// Sum all retry counts: 0 + 1 + 2 + 3 + 4 = 10 when it stops
val sumCounts: Schedule[Any, Any, Long] =
  Schedule.recurs(5).fold(0L)(_ + _)

// Build a bracketed log string from each output
val history: Schedule[Any, Any, String] =
  Schedule.recurs(5).fold("")((acc, n) => s"$acc[$n]")
```

#### Counting Repetitions

`repetitions` replaces the schedule's output with a running count of how many times the schedule has fired:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def repetitions:
    Schedule.WithState[(self.State, Long), Env, In, Long]
}
```

It is implemented as `fold(0L)((n, _) => n + 1L)`, so it inherits the same one-step lag described above: the count emitted at a given step is the count *before* that step's repetition is added.

```scala mdoc:compile-only
import zio._

// Count steps of an exponential backoff schedule, ignoring the delay output
val stepCount: Schedule[Any, Any, Long] =
  Schedule.exponential(100.millis).repetitions
```

### Inspecting and Simulating

`Schedule#run` simulates the schedule against a list of inputs without performing any actual sleeping:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def run(now: OffsetDateTime, input: Iterable[In]):
    URIO[Env, Chunk[Out]]
}
```

It feeds each element of `input` as a successive step, collecting the outputs. No real time passes — the schedule advances its internal state as if those inputs had arrived. This is primarily useful in tests and for inspecting the shape of a schedule's outputs.

```scala mdoc:compile-only
import zio._

val expSchedule: Schedule[Any, Any, Duration] = Schedule.exponential(1.minute)

// Inspect the first 5 delay values without sleeping
val simulate: URIO[Any, Chunk[Duration]] =
  Clock.currentDateTime.flatMap(now => expSchedule.run(now, List.fill(5)(())))
// => Chunk(PT1M, PT2M, PT4M, PT8M, PT16M)
```

### Looping and Low-Level Control

These methods give direct access to how a schedule's execution loop behaves.

#### Looping Forever

The instance method `Schedule#forever` resets `self` to its initial state every time it reaches `Done`, creating an infinite cyclic loop:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def forever: Schedule.WithState[self.State, Env, In, Out]
}
```

This is distinct from the companion `Schedule.forever` value, which is an always-recurring counting schedule. The instance method wraps any finite schedule and makes it repeat cyclically.

```scala mdoc:compile-only
import zio._

// Cycle through 5 retries indefinitely: 0,1,2,3,4,0,1,2,3,4,...
val cyclic: Schedule[Any, Any, Long] = Schedule.recurs(5).forever
```

#### Reconsidering Every Decision

`Schedule#reconsider` and `Schedule#reconsiderZIO` intercept every `step` decision and allow overriding both the decision and the output:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def reconsider[Out2](
    f: (State, Out, Decision) => Either[Out2, (Out2, Interval)]
  ): Schedule.WithState[self.State, Env, In, Out2]

  final def reconsiderZIO[Env1 <: Env, In1 <: In, Out2](
    f: (State, Out, Decision) => URIO[Env1, Either[Out2, (Out2, Interval)]]
  ): Schedule.WithState[self.State, Env1, In1, Out2]
}
```

Returning `Left(out2)` means stop; returning `Right((out2, interval))` means continue with the given interval and new output.

:::tip
`Schedule#reconsider` is a low-level building block. For most use cases, prefer `Schedule#check` or `Schedule#whileOutput` to stop on a condition, `Schedule#addDelay` or `Schedule#delayed` to adjust timing, and `Schedule#map` to transform the output. Reach for `Schedule#reconsider` only when you need simultaneous access to the schedule's raw state, its current output, and its pending decision.
:::

```scala mdoc:compile-only
import zio._

// Stop the schedule early when the output reaches 3, regardless of its own logic
val stopsAt3: Schedule[Any, Any, Long] =
  Schedule.recurs(10).reconsider { (_, out, decision) =>
    decision match {
      case Schedule.Decision.Done          => Left(out)
      case Schedule.Decision.Continue(ivs) =>
        if (out >= 3L) Left(out)
        else Right((out, Schedule.Interval.after(ivs.start)))
    }
  }
```

In plain terms: `recurs(10)` decides what it wants to do each step, and this callback gets to see that decision before it happens and change it.

- If `recurs(10)` already said `Done`, you can rename the output, but you can't bring it back to life — `Done` stays `Done` no matter what you return.
- If `recurs(10)` said `Continue`, you get a choice: let it continue as planned, or force a stop yourself. Here, it forces a stop once the count reaches 3.

So `stopsAt3` counts 0, 1, 2, then stops — same as just writing `Schedule.recurs(3)`. Nobody would actually write it this way; it's here only to show how `Schedule#reconsider` works.

### Observability and Lifecycle

These methods attach side effects to a schedule without altering its recurrence logic.

#### Tapping Inputs and Outputs

`Schedule#tapInput` and `Schedule#tapOutput` run a side-effecting function at each step without changing the schedule's behaviour:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def tapInput[Env1 <: Env, In1 <: In](f: In1 => URIO[Env1, Any]):
    Schedule.WithState[self.State, Env1, In1, Out]

  final def tapOutput[Env1 <: Env](f: Out => URIO[Env1, Any]):
    Schedule.WithState[self.State, Env1, In, Out]
}
```

`Schedule#tapInput` is useful for logging or recording each input the schedule sees; `Schedule#tapOutput` covers the computed output side:

```scala mdoc:compile-only
import zio._

// Log each error before retrying
val debugRetry: Schedule[Any, Throwable, Long] =
  Schedule.recurs(5).tapInput[Any, Throwable](e => ZIO.logError(s"Error: ${e.getMessage}"))

// Log each retry count as a step output
val debugSteps: Schedule[Any, Any, Long] =
  Schedule.recurs(5).tapOutput(n => ZIO.logInfo(s"Attempt $n"))
```

#### Observing Decisions

`onDecision` runs a side effect for every decision — both `Continue` and `Done`:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def onDecision[Env1 <: Env](
    f: (State, Out, Decision) => URIO[Env1, Any]
  ): Schedule.WithState[self.State, Env1, In, Out]
}
```

The function receives the current state, the output, and the full `Decision` value, making it suitable for detailed audit logging or metric emission:

```scala mdoc:compile-only
import zio._

// Log the decision at each step without altering schedule behaviour
val observed: Schedule[Any, Any, Long] =
  Schedule.recurs(5).onDecision { case (_, out, decision) =>
    ZIO.logInfo(s"step=$out decision=$decision")
  }
```

#### Finalisation

`Schedule#ensuring` runs a finalizer when the schedule reaches `Done`:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def ensuring(finalizer: UIO[Any]):
    Schedule.WithState[self.State, Env, In, Out]
}
```

:::caution
`Schedule#ensuring` fires only when the schedule's decision loop reaches `Done`. If the fiber running the repeat or retry loop is interrupted before the schedule finishes, `finalizer` does not run. For interruption-safe cleanup, use `ZIO#ensuring` at the effect level instead.
:::

```scala mdoc:compile-only
import zio._

// Log a message when the retry schedule is exhausted
val withCleanup: Schedule[Any, Any, Long] =
  Schedule.recurs(5).ensuring(ZIO.logInfo("Schedule exhausted"))
```

### Environment

These methods supply or narrow the environment a schedule requires.

#### Eliminating the Environment

`Schedule#provideEnvironment` eliminates the schedule's environment requirement by supplying a full `ZEnvironment[Env]`:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def provideEnvironment(env: ZEnvironment[Env]):
    Schedule.WithState[self.State, Any, In, Out]
}
```

#### Narrowing the Environment

`Schedule#provideSomeEnvironment` narrows the environment via a transformation function, mapping a broader `Env2` down to the required `Env`:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def provideSomeEnvironment[Env2](
    f: ZEnvironment[Env2] => ZEnvironment[Env]
  ): Schedule.WithState[self.State, Env2, In, Out]
}
```

Together, `Schedule#provideEnvironment` and `Schedule#provideSomeEnvironment` allow a schedule to be constructed against a service interface and then wired to a concrete implementation at the call site:

```scala mdoc:compile-only
import zio._

trait MyService { def label: String }

// A schedule that requires MyService to log each step
val labeledSteps: Schedule[MyService, Any, Long] =
  Schedule.recurs(5).tapOutput(n =>
    ZIO.serviceWithZIO[MyService](svc => ZIO.logInfo(s"[${svc.label}] step $n"))
  )

// Eliminate the requirement by providing a live instance
val standalone: Schedule[Any, Any, Long] =
  labeledSteps.provideEnvironment(
    ZEnvironment(new MyService { def label = "prod" })
  )
```

### Manual Driving

`driver` produces a `Driver` that lets you step the schedule one input at a time, with the runtime handling the actual sleep between steps:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def driver: UIO[Schedule.Driver[self.State, Env, In, Out]]
}
```

Most users interact with a schedule through `ZIO#repeat` or `ZIO#retry`. Call `driver` only when you need direct per-step control over schedule advancement — for example, when building a custom retry loop or integrating with an external event source. See the [`Driver` nested type](#driver) for the complete field-level API.

```scala mdoc:compile-only
import zio._

val manualDriving: ZIO[Any, Nothing, Unit] = for {
  driver <- Schedule.recurs(3).driver
  _      <- driver.next(()).ignore   // advance step 1; ignore Done signal
  _      <- driver.next(()).ignore   // advance step 2
  _      <- driver.last.orDie        // retrieve the last output produced
} yield ()
```

A realistic use is exactly the "external event source" case mentioned above: a callback-based subscription API — the shape you get from many real message-bus clients (Kafka, MQTT, a WebSocket wrapper) — hands you one message at a time instead of a single `ZIO` effect you could give to `ZIO#repeat`. `Schedule.Driver#next` lets you decide, inside each callback, whether to keep listening:

```scala mdoc:compile-only
import zio._

sealed trait Message
final case class Payload(body: String) extends Message

trait MessageBus {
  // Calls `onMessage` for one message at a time, never concurrently
  def subscribe(onMessage: Message => UIO[Unit]): UIO[Unit]
  def unsubscribe: UIO[Unit]
}

// Unsubscribe on the 100th message: `recurs(99)` continues for messages 1 to 99,
// so `driver.next` fails on message 100
def consumeUpTo100(bus: MessageBus): UIO[Unit] =
  Schedule.recurs(99).driver.flatMap { driver =>
    bus.subscribe { msg =>
      driver.next(msg).foldZIO(
        _ => bus.unsubscribe,
        _ => ZIO.unit
      )
    }
  }
```

A `Driver` must be stepped from one fiber at a time. `next` reads the current state, runs one step and then stores the new state, so two `next` calls running at the same time can both step from the same state. That is why the example relies on a bus that delivers one message at a time; with a bus that runs callbacks concurrently, put a `Semaphore` with one permit around `driver.next`.

## Nested Types

`Schedule` defines five nested types that appear throughout its API: `WithState`, `Decision`, `Interval`, `Intervals`, and `Driver`.

### `WithState` Type Alias

`WithState` makes the abstract `State` type member visible as a type-level argument:

```scala
object Schedule {
  type WithState[State0, -Env, -In0, +Out0] = Schedule[Env, In0, Out0] { type State = State0 }
}
```

Every companion-object factory and every instance combinator returns a `WithState[S, ...]` where `S` is the concrete state type for that particular schedule. For example, `Schedule.recurs(5)` returns `WithState[Long, Any, Any, Long]` — a `Long` counter is the state. When two schedules are combined, the state becomes a product: `Schedule.recurs(5) && Schedule.spaced(1.second)` returns `WithState[(Long, Long), Any, Any, (Long, Long)]`.

Retaining `WithState` in type signatures lets the compiler verify state compatibility — for example when providing a schedule to `driver` and then reading its state via `driver.state`.

### `Decision`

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

#### `Decision.Continue`

`Continue(interval: Intervals)` instructs the runtime to sleep until `interval.start` before running the next step. The companion `apply(interval: Interval)` wraps a single `Interval` in an `Intervals` automatically, making it convenient to return a single time window.

#### `Decision.Done`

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

A realistic use is turning [`onDecision`](#observing-decisions)'s raw `Decision` into an actionable log line — a different message, and a different log level, for each case:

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

### `Interval`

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

`Interval.after(start)` creates an interval with no upper bound — used by schedules that always continue. `Interval.before(end)` creates an interval with no lower bound. `Interval.empty` has `start == end`. The `Interval.apply` constructor canonicalises: if `start > end`, the result is `Interval.empty`. A zero-width interval (`start == end`) is constructed as a distinct object from `Interval.empty`, but `Interval#isEmpty` still reports `true` for it (`isEmpty` is defined as `start.compareTo(end) >= 0`), so it behaves identically to `Interval.empty` in practice.

| Method                 | Description                                                                  |
|------------------------|-------------------------------------------------------------------------------|
| `size: Duration`       | Width of the interval as a nanosecond-precise `Duration`; throws `java.lang.ArithmeticException` for intervals over about 292 years, such as `Interval.after(t)` |
| `intersect(that)`      | Overlapping sub-interval; `Interval.empty` if the two intervals do not overlap |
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

### `Intervals`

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

`Intervals.start` returns the start of the earliest contained interval; `Intervals.end` returns the end of the earliest contained interval. `&&` computes a geometric intersection; `||` computes a geometric union, except that when one interval lies inside another, the merged interval ends where the inner one ends (the union of 0–10 s and 2–5 s is 0–5 s). `nonEmpty` is `true` when the set holds at least one interval, even an empty one such as `Interval.empty`. `Schedule#&&` and `Schedule#||` call `intersectWith` and `unionWith` with `Intervals#intersect` and `Intervals#union`; pass another function to those methods to merge the windows differently.

### `Driver`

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

## Integration

`Schedule` integrates with `ZIO` through three families of methods: `repeat*`, `retry*`, and `schedule*`. The type parameters of the schedule must align with those of the effect:

| ZIO method              | Schedule parameter       | Mapping                                                                            |
|-------------------------|--------------------------|------------------------------------------------------------------------------------|
| `repeat(s)`             | `Schedule[R1, A, B]`     | `In = A`: the schedule observes the effect's *success* value                       |
| `repeat(s)`             | `Schedule[R1, A, B]`     | `Out = B`: the final result of `ZIO#repeat`                                        |
| `retry(policy)`         | `Schedule[R1, E, S]`     | `In = E`: the schedule observes the effect's *error* value                         |
| `retry(policy)`         | `Schedule[R1, E, S]`     | `Out = S`: the schedule output (discarded; last error is re-raised on `Done`)      |
| `retryOrElse(policy, f)` | `Schedule[R1, E, S]`    | `S` is passed to `f` as the last schedule output                                   |
| `schedule(s)`           | `Schedule[R1, Any, B]`   | `In = Any`: the effect's own output is ignored                                     |

Both `ZIO#repeat` and `ZIO#retry` run the effect *first*, then consult the schedule. "Once" means one *additional* execution after the first.

<ThemedImage
  alt="Three lanes. repeat: run the effect, step with its value a, sleep, and again. retry: run the effect, step with its error e, sleep, and again. schedule: step with (), sleep, run the effect, and again with its output. With Schedule.recurs(0), repeat runs the effect once and schedule never runs it. scheduleFrom(a) is the schedule lane with a in place of ()."
  sources={{
    light: '/img/schedule-lanes-light.svg',
    dark: '/img/schedule-lanes-dark.svg',
  }}
/>

`ZIO#repeat` and `ZIO#retry` run the effect before the first `step`; `ZIO#schedule` asks the schedule first.

### Repeating Effects — `ZIO#repeat`

These ten methods run the effect repeatedly according to a schedule or inline condition:

```scala
trait ZIO[-R, +E, +A] { self =>
  final def repeat[R1 <: R, B](schedule: => Schedule[R1, A, B])(implicit
    trace: Trace
  ): ZIO[R1, E, B]

  final def repeatN(n: => Int): ZIO[R, E, A]

  final def repeatOrElse[R1 <: R, E2, B](
    schedule: => Schedule[R1, A, B],
    orElse: (E, Option[B]) => ZIO[R1, E2, B]
  ): ZIO[R1, E2, B]

  final def repeatOrElseEither[R1 <: R, B, E2, C](
    schedule0: => Schedule[R1, A, B],
    orElse: (E, Option[B]) => ZIO[R1, E2, C]
  ): ZIO[R1, E2, Either[C, B]]

  final def repeatUntil(p: A => Boolean): ZIO[R, E, A]
  final def repeatUntilEquals[A1 >: A](a: => A1): ZIO[R, E, A1]
  final def repeatUntilZIO[R1 <: R](f: A => URIO[R1, Boolean]): ZIO[R1, E, A]

  final def repeatWhile(p: A => Boolean): ZIO[R, E, A]
  final def repeatWhileEquals[A1 >: A](a: => A1): ZIO[R, E, A1]
  final def repeatWhileZIO[R1 <: R](f: A => URIO[R1, Boolean]): ZIO[R1, E, A]
}
```

`repeat(schedule)` repeats until the schedule stops, returning the final schedule output `B`. The first effect failure terminates the loop immediately. `repeatN(n)` repeats `n` additional times without a schedule, returning the last effect output `A`. `repeatOrElse(schedule, orElse)` calls `orElse(error, lastOutput)` on the first effect failure — `Option[B]` is `None` if the schedule has not yet produced any output. `repeatOrElseEither` returns `Either[C, B]` to distinguish the fallback path (`Left(c)`) from the success path (`Right(b)`). `repeatUntil(p)` repeats until the success value satisfies `p`. `repeatWhile(p)` repeats while `p` holds. The `ZIO` variants accept effectful predicates. `repeatN` and the inline `Until`/`While` variants run the effect again at once, with no delay between runs; for polling, use a schedule such as `Schedule.recurWhile(p) && Schedule.spaced(d)` instead.

```scala mdoc:compile-only
import zio._

val tick: ZIO[Any, Nothing, Unit] = ZIO.logInfo("tick")

// Repeat 5 additional times, returning the last count output (5L)
val fiveTicks: ZIO[Any, Nothing, Long] =
  tick.repeat(Schedule.recurs(5))

// Repeat at most 5 times with exponential backoff; output is (count, delay)
val scheduled: ZIO[Any, Nothing, (Long, Duration)] =
  tick.repeat(Schedule.recurs(5) && Schedule.exponential(100.millis))

// On the first failure, recover from the error and the last schedule output.
// The effect fails on its first run, before the schedule has produced anything,
// so `lastOut` is None and the result is -1L.
val withFallback: ZIO[Any, Nothing, Long] =
  ZIO.fail("oops").repeatOrElse(
    Schedule.recurs(3),
    (err: String, lastOut: Option[Long]) => ZIO.succeed(lastOut.getOrElse(-1L))
  )
```

### Retrying Effects — `ZIO#retry`

These ten methods retry the effect when it fails, driving a schedule with the error value:

```scala
trait ZIO[-R, +E, +A] { self =>
  final def retry[R1 <: R, S](
    policy: => Schedule[R1, E, S]
  )(implicit ev: CanFail[E], trace: Trace): ZIO[R1, E, A]

  final def retryN(n: => Int)(implicit ev: CanFail[E], trace: Trace): ZIO[R, E, A]

  final def retryOrElse[R1 <: R, A1 >: A, S, E1](
    policy: => Schedule[R1, E, S],
    orElse: (E, S) => ZIO[R1, E1, A1]
  )(implicit ev: CanFail[E], trace: Trace): ZIO[R1, E1, A1]

  final def retryOrElseEither[R1 <: R, Out, E1, B](
    schedule0: => Schedule[R1, E, Out],
    orElse: (E, Out) => ZIO[R1, E1, B]
  )(implicit ev: CanFail[E], trace: Trace): ZIO[R1, E1, Either[B, A]]

  final def retryUntil(f: E => Boolean)(implicit ev: CanFail[E], trace: Trace): ZIO[R, E, A]
  final def retryUntilEquals[E1 >: E](e: => E1)(implicit ev: CanFail[E1], trace: Trace): ZIO[R, E1, A]
  final def retryUntilZIO[R1 <: R](
    f: E => URIO[R1, Boolean]
  )(implicit ev: CanFail[E], trace: Trace): ZIO[R1, E, A]

  final def retryWhile(f: E => Boolean)(implicit ev: CanFail[E], trace: Trace): ZIO[R, E, A]
  final def retryWhileEquals[E1 >: E](e: => E1)(implicit ev: CanFail[E1], trace: Trace): ZIO[R, E1, A]
  final def retryWhileZIO[R1 <: R](
    f: E => URIO[R1, Boolean]
  )(implicit ev: CanFail[E], trace: Trace): ZIO[R1, E, A]
}
```

`retry(policy)` retries on every failure according to `policy`, re-raising the last error when `policy` stops. `retryN(n)` retries up to `n` times without a schedule. `retryOrElse(policy, orElse)` calls `orElse(lastError, lastScheduleOutput)` when the schedule is exhausted. `retryOrElseEither` returns `Either[B, A]`, distinguishing the fallback path (`Left(b)`) from eventual success (`Right(a)`). The `Until` and `While` variants stop retrying once the error satisfies (or no longer satisfies) an inline predicate — no schedule object needed. `retryN` and the `Until`/`While` variants retry at once, with no delay between attempts.

`retry` and all its variants retry typed failures only. A defect or an interruption on its own is not retried: the effect ends with that cause after the first attempt, whatever the schedule says. See [Retrying](error-management/recovering/retrying.md) for how the retry operators handle each kind of cause.

:::note
All `retry*` methods require an implicit `CanFail[E]`, which prevents calling them on effects with error type `Nothing`. An effect typed `ZIO[R, Nothing, A]` cannot fail, so retrying it would be a compile error.
:::

```scala mdoc:compile-only
import zio._

val flaky: ZIO[Any, String, Int] = ZIO.fail("transient error")

// Retry with exponential backoff and full jitter, stopping after 1 minute
val resilient: ZIO[Any, String, Int] =
  flaky.retry(
    Schedule.exponential(100.millis).jittered(0.0, 1.0).upTo(1.minute)
  )

// Retry 3 times, then run a fallback
val withFallback: ZIO[Any, Nothing, Int] =
  flaky.retryOrElse(
    Schedule.recurs(3),
    (err: String, _: Long) => ZIO.logError(s"Gave up: $err").as(-1)
  )

// Retry only while the error message indicates a transient condition
val selectiveRetry: ZIO[Any, String, Int] =
  flaky.retryWhile(_.startsWith("transient"))
```

### Scheduling Effects — `ZIO#schedule`

In plain terms: `ZIO#schedule` is like a kitchen timer that rings every 5 minutes to remind you to stir a
pot — the timer doesn't know or care what's actually in the pot, it just rings on a fixed schedule.
`ZIO#scheduleFrom` is more like checking on a delivery that might already be done: you tell it what you
*already know* the status is before making a single call, and if you already know it's "delivered,"
it doesn't bother calling at all; if not, every call after that looks at the real, current status to
decide whether to check again.

`ZIO#schedule` and `ZIO#scheduleFork` run an effect on a schedule whose input is `Any` — the effect's output reaches the schedule only as `Any`, so the schedule can only make its decisions from timing and count. `ZIO#scheduleFrom` is different: its schedule's input is `A1`, the effect's *own* success type, so after the first step it reacts to the real output exactly like `ZIO#repeat` does. The seed value it takes isn't "irrelevant output" either — it stands in for the output the effect hasn't produced yet, letting the schedule make its very first decision before running the effect even once:

```scala
trait ZIO[-R, +E, +A] { self =>
  final def schedule[R1 <: R, B](schedule: => Schedule[R1, Any, B]): ZIO[R1, E, B]

  final def scheduleFrom[R1 <: R, A1 >: A, B](a: => A1)(
    schedule0: => Schedule[R1, A1, B]
  ): ZIO[R1, E, B]

  final def scheduleFork[R1 <: R, B](
    schedule: => Schedule[R1, Any, B]
  ): ZIO[R1 with Scope, Nothing, Fiber.Runtime[E, B]]
}
```

`ZIO#schedule(s)` runs the effect according to `s`, passing the effect's output to the schedule as `Any` and returning the last schedule output `B`. Because the schedule is asked first, `ZIO#schedule` also waits for the schedule's first delay before the first run: `effect.schedule(Schedule.spaced(1.second))` first runs after one second, while `effect.repeat(Schedule.spaced(1.second))` runs at once. `ZIO#scheduleFrom(a)(s)` is similar but provides an explicit initial value `a` that the *first* schedule step receives, allowing the schedule's initial decision to depend on a prior result. `ZIO#scheduleFork(s)` runs the schedule in a new fiber attached to the current `Scope` — the fiber terminates when the scope closes.

```scala mdoc:compile-only
import zio._

val sideEffect: ZIO[Any, Nothing, Unit] = ZIO.logInfo("tick")

// Run the side effect every second, returning the last count output
val ticker: ZIO[Any, Nothing, Long] =
  sideEffect.schedule(Schedule.spaced(1.second))

// Run in a forked fiber scoped to the enclosing resource scope
val forked: ZIO[Scope, Nothing, Fiber.Runtime[Nothing, Long]] =
  sideEffect.scheduleFork(Schedule.spaced(1.second))
```

A realistic use of `ZIO#scheduleFrom`: resuming a deployment monitor from a status persisted the last time the app ran, so a deployment that already finished doesn't trigger a single unnecessary status check:

```scala mdoc:compile-only
import zio._

sealed trait DeployStatus
case object InProgress extends DeployStatus
case object Completed extends DeployStatus

def checkDeployStatus: Task[DeployStatus] = ZIO.succeed(Completed)

// Keep polling while still InProgress; if the persisted status is already Completed,
// the schedule says Done before checkDeployStatus ever runs
def resumeMonitoring(lastKnownStatus: DeployStatus): ZIO[Any, Throwable, DeployStatus] =
  checkDeployStatus.scheduleFrom(lastKnownStatus)(
    Schedule.recurWhile[DeployStatus](_ == InProgress) <* Schedule.spaced(5.seconds)
  )
```

If `lastKnownStatus` is already `Completed`, the schedule's very first decision — made from the seed alone — is `Done`, and `resumeMonitoring` returns `Completed` without ever calling `checkDeployStatus`. `ZIO#repeat` can't do this: it always has to run the effect once before the schedule gets a chance to decide anything.

#### `ZIO#schedule` vs. `ZIO#repeat`: does the effect always run at least once?

This is a real behavioral difference, not just a naming choice — `ZIO#schedule(s)` is literally defined as `ZIO#scheduleFrom(())(s)`, so it inherits `ZIO#scheduleFrom`'s "ask the schedule first" order. `ZIO#repeat` runs the effect *unconditionally* before ever consulting the schedule; `ZIO#schedule` consults the schedule *before* the effect has run even once, so the schedule can veto the first run entirely. `Schedule.recurs(0)` makes the difference concrete, since "0 additional repeats" already means the schedule is exhausted on its very first check:

```scala mdoc:compile-only
import zio._

// A Ref-based counter proves exactly how many times the effect actually ran
def countRuns(counter: Ref[Int]): UIO[Unit] = counter.update(_ + 1)

val viaRepeat: UIO[Int] =
  for {
    counter <- Ref.make(0)
    _       <- countRuns(counter).repeat(Schedule.recurs(0))
    runs    <- counter.get
  } yield runs

val viaSchedule: UIO[Int] =
  for {
    counter <- Ref.make(0)
    _       <- countRuns(counter).schedule(Schedule.recurs(0))
    runs    <- counter.get
  } yield runs
```

`viaRepeat` evaluates to `1`: `Schedule.recurs(0)` means zero repeats *in addition to* the first execution, and `ZIO#repeat` always performs that first execution before the schedule is asked anything. `viaSchedule` evaluates to `0`: `ZIO#schedule` asks `Schedule.recurs(0)` first, using the seed `()`, and a schedule with zero budget reports `Done` immediately — `countRuns` never runs at all. This is exactly why `ZIO#schedule` fits a scheduled/cron-style job that might legitimately decide, from external state alone, to skip a cycle entirely — `ZIO#repeat` structurally cannot do that.

## Schedules Elsewhere in ZIO

`ZIO#repeat`, `ZIO#retry` and `ZIO#schedule` are not the only places that take a `Schedule`. The same values drive these APIs:

- **Streams** — `ZStream#repeat`, `ZStream#repeatEither`, `ZStream#repeatWith`, `ZStream#repeatElements` (and its `Either`/`With` variants), `ZStream#schedule` (and its `Either`/`With` variants), `ZStream#retry`, `ZStream.fromSchedule`, `ZStream.repeatWithSchedule` and `ZStream.repeatZIOWithSchedule` repeat, pace or retry a stream; `ZStream#aggregateAsyncWithin` and `ZPipeline.aggregateAsyncWithin` use a schedule to decide when to emit a batch. See [Creating ZIO Streams](stream/zstream/creating-zio-streams.md#from-schedule), [Scheduling](stream/zstream/scheduling.md) and [Retry a Failing Stream](stream/zstream/error-handling.md#retry-a-failing-stream).
- **Layers** — `ZLayer#retry` rebuilds a layer whose construction failed, and `ZLayerAspect.retry` does the same as an aspect. See [ZLayer: Retrying](contextual/zlayer.md#retrying).
- **Aspects** — `ZIOAspect.retry` applies a retry policy to an effect with `@@`.
- **Reloadable services** — `Reloadable.auto`, `Reloadable.autoFromConfig`, `ZLayer#reloadableAuto` and `ZLayer#reloadableAutoFromConfig` reload a service on a schedule. See [Reloadable Services](service-pattern/reloadable-services.md).
- **Cached values** — `Cached.auto` refreshes a cached resource on a schedule. See [Cached](resource/cached.md).
- **Metrics** — `PollingMetric#launch` polls a metric on a schedule in a background fiber.
- **Tests** — `TestAspect.repeat` and `TestAspect.retry` repeat or retry a test with a schedule. See [Repeat and Retry](test/aspects/repeat-and-retry.md).

## Testing Schedules

`Schedule#run` (see [Inspecting and Simulating](#inspecting-and-simulating)) checks a schedule's outputs without an effect. To check an effect that repeats or retries on a schedule, run it under ZIO Test's `TestClock`: the sleeps between runs wait for the test clock, so `TestClock.adjust` moves the loop forward without waiting in real time. Fork the effect first, then adjust the clock:

```scala mdoc:compile-only
import zio._
import zio.test._

object PollingSpec extends ZIOSpecDefault {
  def spec = test("polls four times, one second apart") {
    for {
      polls <- Ref.make(0)
      fiber <- polls.update(_ + 1).repeat(Schedule.spaced(1.second) && Schedule.recurs(3)).fork
      _     <- TestClock.adjust(2.seconds)
      mid   <- polls.get // the first run, then one run per second: 3 runs after 2 seconds
      _     <- TestClock.adjust(1.second)
      _     <- fiber.join
      total <- polls.get
    } yield assertTrue(mid == 3, total == 4)
  }
}
```

See [TestClock](test/services/clock.md) for the rest of the test clock API.

## See Also

- [Schedule Step by Step — Retry and Repeat Policies in ZIO](../guides/tutorials/retry-and-repeat-policies-with-schedule.md), a tutorial that builds schedules one combinator at a time
- [Retrying](error-management/recovering/retrying.md), the `retry*` operators and which failures they retry
- [Scheduling](stream/zstream/scheduling.md) a stream
- [TestClock](test/services/clock.md)

