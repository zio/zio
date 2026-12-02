---
id: supervisor
title: "Supervisor"
description: "Supervisor[A] observes the fibers that start and end under it and produces a value of type A, such as the fibers that are still running."
keywords:
  - "ZIO Supervisor"
  - "Fiber Supervision"
  - "Supervisor.track"
  - "Supervisor.fibersIn"
  - "Runtime.addSupervisor"
  - "Fiber Monitoring"
---

A `Supervisor[A]` is allowed to supervise the launching and termination of fibers, producing some visible value of type `A` from the supervision.

## Creation

ZIO has two supervisors that keep a set of fibers: `Supervisor.track` and `Supervisor.fibersIn`.

### track
`Supervisor.track(weak)` creates a supervisor whose value is a `Chunk` of the fibers that are still running among those started under it: a fiber is added to its set when it starts and removed when it ends. With `weak = true`, the set does not keep a fiber from being garbage-collected on the JVM and Scala Native; on Scala.js the set is an ordinary one.


```scala mdoc:invisible
import zio.Supervisor
```

`Supervisor.track` returns the supervisor inside an effect, so we create it with `flatMap` or in a `for` comprehension:

```scala mdoc:silent
val supervisor = Supervisor.track(true)
```

We can report the status of the fibers of our program periodically with the help of the supervisor, as the [example](#example) below shows.

### fibersIn
`Supervisor.fibersIn(ref)` creates a supervisor that keeps its set in the `AtomicReference` we pass: it adds each fiber that starts under it to the `SortedSet` in `ref` and removes the fiber when it ends. Its value is the current content of `ref`. Fibers that are already in `ref` stay in it, because the supervisor removes only the fibers whose end it sees.

In the following example we are creating a new supervisor from an initial set of fibers:

```scala mdoc:invisible
import java.util.concurrent.atomic.AtomicReference
import zio.{ Fiber, ZIO }
import scala.collection.immutable.SortedSet
def fibers: Seq[Fiber.Runtime[Any, Any]] = ???
```

```scala mdoc
def fiberListSupervisor = for { 
  ref <- ZIO.succeed(new AtomicReference(SortedSet.from(fibers)))
  s <- Supervisor.fibersIn(ref)
} yield (s)
```

## Supervising

Whenever we need to supervise a ZIO effect, we can call `ZIO#supervised` with a supervisor. It returns the same effect, run with the supervisor added: the supervisor is told when each fiber forked inside the region starts and ends, and so on for the fibers that those fibers fork. The fiber that calls `ZIO#supervised` does not start inside the region, so `Supervisor.track` and `Supervisor.fibersIn` never list it:

```scala mdoc:invisible
import zio._
def fib(n: Int): ZIO[Any, Nothing, Int] = ???
```

```scala mdoc:silent
val supervised = supervisor.flatMap(s => fib(20).supervised(s))
```

`Supervisor#value` then returns what the supervisor has collected: here, the fibers forked by `fib(20)` and by its descendants that are still running.

## Example

In the following example we are going to periodically monitor the number of fibers throughout our application life cycle. The `fiber` itself is forked outside the supervised region, so the count covers only the fibers that `fib` forks:

```scala mdoc:compile-only
import zio._
import zio.Fiber.Status

object SupervisorExample extends ZIOAppDefault {

  def run = for {
    supervisor <- Supervisor.track(true)
    fiber <- fib(20).supervised(supervisor).fork
    policy = Schedule
      .spaced(500.milliseconds)
      .whileInputZIO[Any, Unit](_ => fiber.status.map(_ != Status.Done))
    logger <- monitorFibers(supervisor)
      .repeat(policy).fork
    _ <- logger.join
    result <- fiber.join
    _ <- Console.printLine(s"fibonacci result: $result")
  } yield ()

  def monitorFibers(supervisor: Supervisor[Chunk[Fiber.Runtime[Any, Any]]]) = for {
    length <- supervisor.value.map(_.length)
    _ <- Console.printLine(s"number of fibers: $length")
  } yield ()

  def fib(n: Int): ZIO[Any, Nothing, Int] =
    if (n <= 1) {
      ZIO.succeed(1)
    } else {
      for {
        _ <- ZIO.sleep(500.milliseconds)
        fiber1 <- fib(n - 2).fork
        fiber2 <- fib(n - 1).fork
        v2 <- fiber2.join
        v1 <- fiber1.join
      } yield v1 + v2
    }

}
```

## Combining Supervisors

A supervisor can be transformed and combined with other supervisors, and two constructors build supervisors that ignore every event:

| Operation                   | Result                                                                                                |
| --------------------------- | ----------------------------------------------------------------------------------------------------- |
| `Supervisor#map(f)`         | A supervisor that receives the same events, whose value is `f` applied to the original value          |
| `Supervisor#++(that)`       | A supervisor that passes every event to both supervisors, whose value is the pair of their two values |
| `Supervisor.none`           | A supervisor that ignores every event, whose value is `()`                                            |
| `Supervisor.fromZIO(value)` | A supervisor that ignores every event, whose value is the result of the effect `value`                |

To count the running fibers instead of listing them, and to read the time of each reading with the same call, we map a `Supervisor.track` supervisor to the size of its set and combine it with `Supervisor.fromZIO`:

```scala mdoc:compile-only
import zio._

val runningFibers: UIO[Unit] =
  for {
    tracker <- Supervisor.track(true)
    combined = tracker.map(_.size) ++ Supervisor.fromZIO(Clock.instant)
    _       <- ZIO.foreachDiscard(1 to 3)(_ => ZIO.sleep(1.second).fork).supervised(combined)
    _       <- combined.value.flatMap { case (running, at) =>
                 Console.printLine(s"$running fibers running at $at").orDie
               }
  } yield ()
```

## Writing a Supervisor

To collect something other than the running fibers, we extend `Supervisor[A]`. We implement `value`, which returns the supervisor's result as a `UIO[A]`, and the two callbacks `onStart` and `onEnd`; the other callbacks do nothing unless we override them. The runtime calls these methods synchronously, on the thread that runs or forks the fiber, so they should return quickly:

| Method      | Must be implemented | When the runtime calls it                                                                                                      |
| ----------- | ------------------- | ------------------------------------------------------------------------------------------------------------------------------ |
| `onStart`   | Yes                 | When a fiber is created, before it starts running; `parent` is the forking fiber, or `None` for a fiber started by a `Runtime` |
| `onEnd`     | Yes                 | When a fiber ends, with its `Exit`, before the fibers waiting for it are resumed                                               |
| `onResume`  | No                  | When a fiber starts or resumes running on a thread                                                                             |
| `onSuspend` | No                  | When a fiber stops running on its thread: it suspends, yields or ends                                                          |
| `onEffect`  | No                  | Before each operation a fiber runs, only while `RuntimeFlag.OpSupervision` is enabled                                          |

`RuntimeFlag.OpSupervision` is not among the default runtime flags. The `Runtime.enableOpSupervision` layer enables it, for supervisors that observe each operation, such as profilers; with it enabled, the runtime calls `onEffect` before every operation of every supervised fiber.

The following supervisor counts the fibers that start under it. The callbacks take an implicit `Unsafe`, because they run as side effects inside the runtime:

```scala mdoc:silent
import zio._
import java.util.concurrent.atomic.AtomicLong

final class StartedFibers extends Supervisor[Long] {
  private val started = new AtomicLong(0L)

  def value(implicit trace: Trace): UIO[Long] =
    ZIO.succeed(started.get)

  def onStart[R, E, A](
    environment: ZEnvironment[R],
    effect: ZIO[R, E, A],
    parent: Option[Fiber.Runtime[Any, Any]],
    fiber: Fiber.Runtime[E, A]
  )(implicit unsafe: Unsafe): Unit = {
    started.incrementAndGet()
    ()
  }

  def onEnd[R, E, A](exit: Exit[E, A], fiber: Fiber.Runtime[E, A])(implicit unsafe: Unsafe): Unit = ()
}
```

We pass an instance to `ZIO#supervised` like any other supervisor. The runtime calls `onStart` while it forks each fiber, so after ten forks the value is 10:

```scala mdoc:silent
val countForks: UIO[Long] =
  for {
    counter <- ZIO.succeed(new StartedFibers)
    _       <- ZIO.foreachDiscard(1 to 10)(_ => ZIO.unit.fork).supervised(counter)
    started <- counter.value
  } yield started
```

## Supervising the Whole Application

`ZIO#supervised` covers one region of the program. To supervise the whole application, we add the supervisor with the `Runtime.addSupervisor` layer in `bootstrap`. The app starts the fiber that runs `run` after it builds `bootstrap`, so the supervisor sees that fiber and every fiber it forks:

```scala mdoc:compile-only
import zio._

object SupervisedApp extends ZIOAppDefault {
  private val startedFibers = new StartedFibers

  override val bootstrap: ZLayer[ZIOAppArgs, Any, Any] =
    Runtime.addSupervisor(startedFibers)

  def run =
    for {
      _       <- ZIO.foreachDiscard(1 to 3)(_ => ZIO.unit.fork)
      started <- startedFibers.value
      _       <- Console.printLine(s"fibers started so far: $started")
    } yield ()
}
```

`Runtime.addSupervisor` does not add a supervisor that is already present. See [Runtime](../core/runtime.md) for the other layers that configure the runtime.
