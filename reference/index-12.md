# Schedule

> A composable, time-aware state machine for repeating and retrying ZIO effects with full control over timing, delays, and recurrence logic.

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

## Where to Read What

This page introduces `Schedule` and how to use it. The other pages of the Schedule section cover the rest of its API:

| Topic                                                                                                     | Page                                                                      |
| --------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------- |
| Constructors: counts, delays, durations, calendar and cron-like schedules, input conditions, primitives   | [Creating Schedules](./creating-schedules.md)                             |
| Combining two schedules: intersection, union, sequencing, piping and input routing                        | [Combining Schedules](./combining-schedules.md)                           |
| Mapping inputs and outputs, guards, and collecting, folding or counting outputs                           | [Transforming Schedules](./transforming-schedules.md)                     |
| Adding and scaling delays, jitter, and bounding or resetting on elapsed time                              | [Timing and Delays](./timing-and-delays.md)                               |
| Simulating with `Schedule#run`, looping, tapping, observing decisions, the environment and manual driving | [Inspecting and Controlling Schedules](./inspecting-and-controlling.md)   |
| `WithState`, `Decision`, `Interval`, `Intervals` and `Driver`                                             | [Nested Types](./nested-types.md)                                         |
| How `ZIO#repeat`, `ZIO#retry` and `ZIO#schedule` run a schedule, other APIs that take one, and testing    | [Repeating, Retrying and Scheduling Effects](./repeating-and-retrying.md) |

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

This is precisely the [`Decision`](./nested-types.md#decision), [`Interval`](./nested-types.md#interval), and [`Intervals`](./nested-types.md#intervals) machinery documented in [Nested Types](./nested-types.md) — not designed for its own sake, but because "intersect two schedules' timing" and "union two schedules' timing" are real operations `&&` and `||` need to perform, and neither is expressible over a bare `Duration`.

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

Everything documented in [Core Operations](#core-operations) is a function that builds a *new* `step` out of one or two existing ones — `Schedule#map` runs `self.step` and transforms the `Out` in the result; `&&` runs both sides' `step` against the same `now` and combines their decisions by intersecting their `Intervals`; `Schedule.recurs(n)` is `Schedule.forever` — a `step` that counts up from 0 in its `State` — with `whileOutput(_ < n)` on top. There's no separate execution engine hidden elsewhere — `ZIO#repeat`, `ZIO#retry`, `ZIO#schedule`, and manual [driving](./inspecting-and-controlling.md#manual-driving) are all callers that do the same thing: run the effect (`ZIO#schedule` calls `step` first), call `step`, and either sleep until the returned `Intervals` and call it again, or stop on `Decision.Done`. Once `step` is understood, so is the entire type.

Every caller runs this one loop: `ZIO#repeat` and `ZIO#retry` enter it by running the effect, `ZIO#schedule` by asking the schedule.

## Usage

A typical use is retrying a failing effect with exponential backoff capped to a fixed number of attempts, combined with repeat for periodic polling:

```scala
import zio._

// Retry with exponential backoff, at most 5 additional attempts, with random jitter
val policy: Schedule[Any, Any, Long] =
  Schedule.recurs(5) <* Schedule.exponential(100.millis).jittered
// policy: Schedule[Any, Any, Long] = zio.Schedule$$anon$13@4b224850

// Retry an HTTP call up to 5 times, waiting about 100ms, 200ms, 400ms … between attempts (each delay jittered by ±20%)
val result: ZIO[Any, Nothing, String] =
  ZIO.fail(new RuntimeException("service unavailable"))
    .retry(policy)
    .orElse(ZIO.succeed("fallback"))
// result: ZIO[Any, Nothing, String] = FoldZIO(
//   trace = "repl.MdocSession.MdocApp0.result(index.md:21)",
//   first = FlatMap(
//     trace = "repl.MdocSession.MdocApp0.result(index.md:20)",
//     first = Sync(
//       trace = "",
//       eval = zio.ZIO$$$Lambda$19223/0x0000781212f306b0@41a5d980
//     ),
//     successK = zio.ZIO$$$Lambda$20057/0x00007812130f62c0@14be8b7b
//   ),
//   successK = zio.ZIO$$$Lambda$19237/0x0000781212f32928@3e1cb6c7,
//   failureK = zio.ZIO$$Lambda$20893/0x0000781211ec5eb0@7191b10d
// )

// The same schedule type drives repeat for polling or heartbeat loops:
val heartbeat: ZIO[Any, Nothing, Long] =
  ZIO.logInfo("ping").repeat(Schedule.spaced(5.seconds))
// heartbeat: ZIO[Any, Nothing, Long] = Mapped(
//   trace = "repl.MdocSession.MdocApp0.heartbeat(index.md:25)",
//   first = FlatMap(
//     trace = "repl.MdocSession.MdocApp0.heartbeat(index.md:25)",
//     first = Sync(
//       trace = "",
//       eval = zio.ZIO$$$Lambda$19223/0x0000781212f306b0@41a5d980
//     ),
//     successK = zio.ZIO$$$Lambda$20057/0x00007812130f62c0@68e38619
//   ),
//   successK = zio.ZIO$$Lambda$21289/0x0000781211e36d68@58263fc5
// )
```

## Installation

`Schedule` is part of the core `zio` module; no additional dependency is needed:

```scala
// ZIO core (JVM, Scala.js, Scala Native)
libraryDependencies += "dev.zio" %% "zio" % "2.1.27"
```

## Core Operations

Instance methods on `Schedule` transform, filter, combine, and observe schedules. All are `final`; the combinators return a `WithState[..., ...]` with the concrete state type visible, while `driver` and `run` return effects.

They are grouped on these pages:

- [Combining Schedules](./combining-schedules.md)
- [Transforming Schedules](./transforming-schedules.md)
- [Timing and Delays](./timing-and-delays.md)
- [Inspecting and Controlling Schedules](./inspecting-and-controlling.md)

## See Also

- [Schedule Step by Step — Retry and Repeat Policies in ZIO](../../guides/tutorials/retry-and-repeat-policies-with-schedule.md), a tutorial that builds schedules one combinator at a time
- [Retrying](../error-management/recovering/retrying.md), the `retry*` operators and which failures they retry
- [Scheduling](../stream/zstream/scheduling.md) a stream
- [TestClock](../test/services/clock.md)
