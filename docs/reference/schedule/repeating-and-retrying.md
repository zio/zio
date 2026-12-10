---
id: repeating-and-retrying
title: "Repeating, Retrying and Scheduling Effects"
description: "How ZIO#repeat, ZIO#retry and ZIO#schedule run an effect on a schedule, the other ZIO APIs that take a Schedule, and testing schedules with TestClock."
keywords:
  - "ZIO#repeat"
  - "ZIO#retry"
  - "ZIO#schedule"
  - "Retry Policy"
  - "TestClock"
---

import ThemedImage from '@theme/ThemedImage';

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

## Repeating Effects — `ZIO#repeat`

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

## Retrying Effects — `ZIO#retry`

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

`retry` and all its variants retry typed failures only. A defect or an interruption on its own is not retried: the effect ends with that cause after the first attempt, whatever the schedule says. See [Retrying](../error-management/recovering/retrying.md) for how the retry operators handle each kind of cause.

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

## Scheduling Effects — `ZIO#schedule`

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

### `ZIO#schedule` vs. `ZIO#repeat`: does the effect always run at least once?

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

- **Streams** — `ZStream#repeat`, `ZStream#repeatEither`, `ZStream#repeatWith`, `ZStream#repeatElements` (and its `Either`/`With` variants), `ZStream#schedule` (and its `Either`/`With` variants), `ZStream#retry`, `ZStream.fromSchedule`, `ZStream.repeatWithSchedule` and `ZStream.repeatZIOWithSchedule` repeat, pace or retry a stream; `ZStream#aggregateAsyncWithin` and `ZPipeline.aggregateAsyncWithin` use a schedule to decide when to emit a batch. See [Creating ZIO Streams](../stream/zstream/creating-zio-streams.md#from-schedule), [Scheduling](../stream/zstream/scheduling.md) and [Retry a Failing Stream](../stream/zstream/error-handling.md#retry-a-failing-stream).
- **Layers** — `ZLayer#retry` rebuilds a layer whose construction failed, and `ZLayerAspect.retry` does the same as an aspect. See [ZLayer: Retrying](../contextual/zlayer.md#retrying).
- **Aspects** — `ZIOAspect.retry` applies a retry policy to an effect with `@@`.
- **Reloadable services** — `Reloadable.auto`, `Reloadable.autoFromConfig`, `ZLayer#reloadableAuto` and `ZLayer#reloadableAutoFromConfig` reload a service on a schedule. See [Reloadable Services](../service-pattern/reloadable-services.md).
- **Cached values** — `Cached.auto` refreshes a cached resource on a schedule. See [Cached](../resource/cached.md).
- **Metrics** — `PollingMetric#launch` polls a metric on a schedule in a background fiber.
- **Tests** — `TestAspect.repeat` and `TestAspect.retry` repeat or retry a test with a schedule. See [Repeat and Retry](../test/aspects/repeat-and-retry.md).

## Testing Schedules

`Schedule#run` (see [Inspecting and Simulating](./inspecting-and-controlling.md#inspecting-and-simulating)) checks a schedule's outputs without an effect. To check an effect that repeats or retries on a schedule, run it under ZIO Test's `TestClock`: the sleeps between runs wait for the test clock, so `TestClock.adjust` moves the loop forward without waiting in real time. Fork the effect first, then adjust the clock:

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

See [TestClock](../test/services/clock.md) for the rest of the test clock API.
