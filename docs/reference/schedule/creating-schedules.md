---
id: creating-schedules
title: "Creating Schedules"
description: "The constructors on the Schedule companion object: predefined, fixed-count, delay-based, duration-bounded, calendar, input-driven and collecting schedules, and the primitives they are built from."
keywords:
  - "Schedule.recurs"
  - "Schedule.spaced"
  - "Schedule.exponential"
  - "Schedule.fixed"
  - "Cron Schedule"
  - "Schedule.recurWhile"
---

The companion object provides a large set of pre-built schedules. Every factory returns a `WithState[S, Env, In, Out]`, making the concrete state type `S` visible to the type system.

## Predefined Schedules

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

## Fixed-Count Recurrence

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

## Delay-Based Recurrence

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

As the introduction explains, a `Schedule[-Env, -In, +Out]` produces an `Out` value on every step — that third type parameter. For `spaced`, `fixed`, and `windowed`, `Out` is just a `Long` counter (how many times the schedule has fired so far), which isn't very interesting on its own. But `linear`, `exponential`, and `fibonacci` set `Out` to the actual `Duration` they wait before the next step. In other words, the delay isn't hidden inside the schedule — it *is* the schedule's output, exactly like any other `Out` value. That means any combinator that works on a schedule's output also works here, for free — including `tapOutput` (covered later, in [Tapping Inputs and Outputs](./inspecting-and-controlling.md#tapping-inputs-and-outputs)), which runs an effect on every `Out` value without changing what the schedule does. Here it's used to log each backoff delay right before it's used:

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

## Duration-Bounded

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

Here `Schedule.spaced(1.second)` decides the *rhythm* (once per second) and `Schedule.upTo(30.seconds)` decides the *deadline* (stop after 30 seconds have passed); `&&` keeps both running together and stops as soon as either one would stop — see [Intersection (AND)](./combining-schedules.md#intersection-and) for how `&&` combines two schedules.

## Calendar and Cron-Like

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
- **`dayOfMonth(d)`** — fires at midnight on day `d` (1–31) of every month. When the schedule steps during or after day `d` within the current month, it advances to the next month that actually has day `d`, skipping months that don't (e.g. day `31` skips February). Two steps can still use the current day `d`: the first one, and one that happens exactly at midnight. But when it steps on a day *earlier* in the month than `d`, it jumps straight to day `d` in the *current* month instead — see the caution below.

Each one outputs how many times it has fired so far, as a `Long` starting at `0` — the same shape as `Schedule.forever`, just triggered on a calendar position instead of a fixed cadence.

Each step continues with the whole target window — the whole second, minute, hour or day — and the next run happens at its start. If the first step happens inside the target window, its start is already past, so the first recurrence runs at once: `ZIO.unit.repeat(Schedule.hourOfDay(9))` started at 09:15 runs at 09:15, again at once, and then at 09:00 the next day. A later step inside the window goes on to the next one, unless it happens exactly at the start of a window that has not been used yet. Positions are read in the offset of `Clock.currentDateTime`, which for the live clock is the JVM's default time zone; with the clock in `Asia/Tehran` (UTC+03:30), `Schedule.hourOfDay(9)` fires at 05:30 UTC.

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

## Conditional (Input-Driven)

These factories produce schedules whose recurrence is controlled by inspecting each input value.

### Predicate and Equality Variants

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

### Partial-Function Variant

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

## Collecting Inputs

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

These companion constructors collect *inputs* — for collecting the *outputs* of an existing schedule, see `Schedule#collectAll` in [Collecting Outputs](./transforming-schedules.md#collecting-outputs).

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

## Primitives and Building Blocks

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

`Schedule.delayed(schedule)` is a different kind of primitive — a *companion constructor* that takes a schedule whose **output** is already a `Duration` and adds that output to the delay before the next step. For a schedule with no delay of its own, such as one built from `Schedule.unfold`, the output becomes the delay. It's how you'd wire up a fully custom backoff curve that `Schedule.spaced`/`Schedule.linear`/`Schedule.exponential`/`Schedule.fibonacci` don't cover — the example below reproduces `Schedule.exponential`'s curve by hand from `Schedule.unfold`, to show the shape; in practice you'd use `Schedule.delayed` for a sequence those built-ins can't produce, such as a custom multiplier or a tiered set of delays keyed to how many attempts have been made. This is distinct from the instance method `Schedule#delayed(f: Duration => Duration)`, which transforms an *existing* delay — see [Scaling the Delay](./timing-and-delays.md#scaling-the-delay).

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
