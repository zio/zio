---
id: combining-schedules
title: "Combining Schedules"
description: "Combining two ZIO schedules into one: intersection with &&, union with ||, sequencing with ++, piping with >>> and routing separate inputs."
keywords:
  - "Schedule Intersection"
  - "Schedule Union"
  - "Schedule Sequencing"
  - "Schedule Piping"
  - "Schedule Composition"
---

These operators merge two schedules into one, combining their timing and their outputs. We can intersect (both must agree to continue), union (either is enough to continue), sequence (run one then the other), pipe (output of one feeds the input of the other), or route separate inputs to separate schedules.

## Intersection (AND)

`&&`, `zip`, and `<*>` are equivalent operators that continue only while *both* schedules want to continue, sleeping until the start of the first window that both schedules allow (geometric intersection). For delay schedules such as `spaced` and `exponential`, whose windows never end, that is the *later* of the two delays. `zipLeft` (alias `<*`) keeps only the left output; `zipRight` (alias `*>`) keeps only the right output. `zipWith` combines outputs with a custom function. `intersectWith` is the low-level primitive underlying `&&`:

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

A step can also allow several windows at once, for example when `||` combines two calendar schedules. `&&` keeps every overlap, so a later window still counts when the first one is too early for another schedule. To run at minute 15 or 45 of the hour from 09:00 to 10:00, but at least 40 minutes from now:

```scala mdoc:compile-only
import zio._

val quarters   = Schedule.minuteOfHour(15) || Schedule.minuteOfHour(45)
val duringNine = Schedule.hourOfDay(9) && quarters

val schedule = duringNine && Schedule.spaced(40.minutes)
```

When this schedule is first stepped at 09:00, it recurs at 09:45. That is later than both 09:15 and 09:40, where the windows of its two sides start:

| Schedule                           | Windows it allows at 09:00     |
|------------------------------------|--------------------------------|
| `quarters`                         | 09:15 to 09:16, 09:45 to 09:46 |
| `Schedule.hourOfDay(9)`            | 09:00 to 10:00                 |
| `duringNine`, the overlap of both  | 09:15 to 09:16, 09:45 to 09:46 |
| `Schedule.spaced(40.minutes)`      | 09:40 onwards                  |
| `schedule`, the overlap of the two | 09:45 to 09:46                 |

## Union (OR)

`||` and `either` continue as long as *either* schedule wants to continue, sleeping until the *earlier* of the two intervals (geometric union). `eitherWith` combines outputs with a custom function. `unionWith` is the low-level primitive underlying `||`:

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

## Sequencing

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

## Piping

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

## Input Routing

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
