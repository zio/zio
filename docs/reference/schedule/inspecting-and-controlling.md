---
id: inspecting-and-controlling
title: "Inspecting and Controlling Schedules"
description: "Inspecting and controlling a ZIO schedule: simulating it with run, looping and reconsidering decisions, tapping and observing it, supplying its environment and driving it by hand."
keywords:
  - "Schedule#run"
  - "Schedule#forever"
  - "Schedule#reconsider"
  - "Schedule#tapOutput"
  - "Schedule#driver"
---

This page covers the [`Schedule`](./index.md) methods that simulate a schedule, change its execution loop, observe it, supply its environment, and step it by hand.

## Inspecting and Simulating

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

## Looping and Low-Level Control

These methods give direct access to how a schedule's execution loop behaves.

### Looping Forever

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

### Reconsidering Every Decision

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

## Observability and Lifecycle

These methods attach side effects to a schedule without altering its recurrence logic.

### Tapping Inputs and Outputs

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

### Observing Decisions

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

### Finalisation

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

## Environment

These methods supply or narrow the environment a schedule requires.

### Eliminating the Environment

`Schedule#provideEnvironment` eliminates the schedule's environment requirement by supplying a full `ZEnvironment[Env]`:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def provideEnvironment(env: ZEnvironment[Env]):
    Schedule.WithState[self.State, Any, In, Out]
}
```

### Narrowing the Environment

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

## Manual Driving

`driver` produces a `Driver` that lets you step the schedule one input at a time, with the runtime handling the actual sleep between steps:

```scala
trait Schedule[-Env, -In, +Out] { self =>
  final def driver: UIO[Schedule.Driver[self.State, Env, In, Out]]
}
```

Most users interact with a schedule through `ZIO#repeat` or `ZIO#retry`. Call `driver` only when you need direct per-step control over schedule advancement — for example, when building a custom retry loop or integrating with an external event source. See the [`Driver` nested type](./nested-types.md#driver) for the complete field-level API.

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
