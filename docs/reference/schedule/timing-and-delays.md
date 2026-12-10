---
id: timing-and-delays
title: "Timing and Delays"
description: "Changing when a ZIO schedule recurs: adding and scaling delays, jitter, using the delay as output, and bounding or resetting on elapsed time."
keywords:
  - "Schedule#addDelay"
  - "Schedule#jittered"
  - "Schedule#upTo"
  - "Schedule#resetAfter"
  - "Backoff"
---

This page covers the [`Schedule`](./index.md) methods that change how long a schedule waits between recurrences.

These methods control how long the schedule sleeps between steps.

## Adding Delays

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

## Scaling the Delay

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
This is the *instance method* `schedule.delayed(f: Duration => Duration)`. The companion constructor `Schedule.delayed(schedule)` is a different method: it wraps a schedule that already outputs `Duration` values and adds those durations as delays. See [Primitives and Building Blocks](./creating-schedules.md#primitives-and-building-blocks).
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

## Low-Level Delay Modification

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

## Jitter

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

## Extracting Delays as Output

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

## Bounding Elapsed Time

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

## Auto-Resetting on Elapsed Time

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
