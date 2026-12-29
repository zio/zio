---
id: transforming-schedules
title: "Transforming Schedules"
description: "Transforming a ZIO schedule: mapping its inputs and outputs, guarding it on inputs or outputs, and collecting, folding or counting its outputs."
keywords:
  - "Schedule#map"
  - "Schedule#contramap"
  - "Schedule#whileInput"
  - "Schedule#collectAll"
  - "Schedule#fold"
---

This page covers the [`Schedule`](./index.md) methods that change what a schedule observes and outputs, stop it on a condition, or accumulate its outputs.

## Transforming

These methods change the type or value of a schedule's inputs or outputs without affecting its recurrence logic.

### Mapping Outputs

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

### Constant Output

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

### Mapping Inputs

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

### Passing Input Through as Output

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

## Filtering and Guards

These operators stop the schedule early based on conditions applied to the input or output at each step.

### Input-Based Guards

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

### Output-Based Guards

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

## Accumulation and Folding

These instance methods accumulate the outputs of a schedule into a summary value.

### Collecting Outputs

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

### Folding Outputs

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

### Counting Repetitions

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
