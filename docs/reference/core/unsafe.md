---
id: unsafe
title: "Unsafe"
description: "Learn what the Unsafe marker means in ZIO, how to call unsafe operators, when they are the right tool, and how to use them without surprises."
keywords:
  - "Side Effects"
  - "Legacy Code Integration"
  - "Running Effects"
  - "Unsafe Operators"
  - "Best Practices"
  - "Unsafe"
---

import Tabs from '@theme/Tabs';
import TabItem from '@theme/TabItem';

`Unsafe` is a **marker**: a value with no methods of its own, which an operator asks for when calling it does something that ordinary ZIO operators never do. Such an operator performs a side effect immediately, may throw, or may break type safety if we misuse it. We call these the _unsafe operators_. The marker and the two methods that provide it look like this:

```scala
sealed trait Unsafe extends Serializable

object Unsafe extends Unsafe {
  def unsafe[A](f: Unsafe => A): A
  def unsafely[A](f: Unsafe ?=> A): A // Scala 3 only
}
```

Most applications never need it. [`ZIOAppDefault`](zioapp.md) runs the program, and operators such as `Ref.make` and `Promise.make` create data structures inside effects. Unsafe operators are for the places where ZIO meets code that is not ZIO, and for low-level library code.

## What the Marker Means

An ordinary ZIO operator returns a description of work, and nothing happens until the runtime runs it. An unsafe operator does its work during the call, like any plain Scala method. `Ref.make(0)` describes the creation of a `Ref`, while `Ref.unsafe.make(0)` creates one on the spot.

"Unsafe" does not mean that the operator is broken or must never be used. It means that the usual guarantees of ZIO operators do not hold by themselves, so we have to take care of them. The marker does two jobs: it makes such a call impossible to write by accident, and it makes every such call easy to find in a code review.

:::note
`Unsafe.unsafe` only hands over the marker. It does not catch exceptions, add thread safety, or undo anything.
:::

## Calling an Unsafe Operator

An unsafe operator takes an implicit `Unsafe` parameter. `Unsafe.unsafe` provides it to a block of code; Scala 3 also has the shorter `Unsafe.unsafely`:

<Tabs groupId="scala-version" defaultValue="scala2">
  <TabItem value="scala2" label="Scala 2">

```scala mdoc:compile-only
import zio._

val answer: Int =
  Unsafe.unsafe { implicit unsafe =>
    Runtime.default.unsafe.run(ZIO.succeed(42)).getOrThrowFiberFailure()
  }
```

  </TabItem>
  <TabItem value="scala3" label="Scala 3">

```scala
import zio._

val answer: Int =
  Unsafe.unsafely {
    Runtime.default.unsafe.run(ZIO.succeed(42)).getOrThrowFiberFailure()
  }
```

  </TabItem>
</Tabs>

Inside an effect, use a constructor that passes the marker to the code it wraps:

| Constructor                   | Behaves like            | Use it when the code               |
| ----------------------------- | ----------------------- | ---------------------------------- |
| `ZIO.succeedUnsafe`           | `ZIO.succeed`           | Does not throw                     |
| `ZIO.attemptUnsafe`           | `ZIO.attempt`           | May throw                          |
| `ZIO.suspendSucceedUnsafe`    | `ZIO.suspendSucceed`    | Returns another effect             |
| `ZIO.succeedBlockingUnsafe`   | `ZIO.succeedBlocking`   | Blocks a thread and does not throw |
| `ZIO.attemptBlockingIOUnsafe` | `ZIO.attemptBlockingIO` | Blocks and may throw `IOException` |
| `ZIO.asyncInterruptUnsafe`    | `ZIO.asyncInterrupt`    | Registers a callback               |

## Where Unsafe Operators Live

By convention, unsafe operators sit under a member called `unsafe`, next to the safe ones. Reach for the safe column first:

| Unsafe operator                                                           | What it does immediately                                                       | Safe alternative                               |
| ------------------------------------------------------------------------- | ------------------------------------------------------------------------------ | ---------------------------------------------- |
| `Runtime#unsafe.run`, `Runtime#unsafe.fork`, `Runtime#unsafe.runToFuture` | Runs an effect                                                                 | [`ZIOAppDefault`](zioapp.md), or `ZIO#flatMap` |
| `Runtime.unsafe.fromLayer`                                                | Builds a layer and keeps its resources open                                    | `ZIO#provide`                                  |
| `Ref.unsafe.make`                                                         | Creates a [`Ref`](../concurrency/primitives/ref.md)                            | `Ref.make`                                     |
| `Promise.unsafe.make`                                                     | Creates a [`Promise`](../concurrency/primitives/promise.md)                    | `Promise.make`                                 |
| `Queue.unsafe.bounded` and its siblings                                   | Creates a [`Queue`](../concurrency/primitives/queue.md)                        | `Queue.bounded` and its siblings               |
| `Semaphore.unsafe.make`                                                   | Creates a [`Semaphore`](../concurrency/primitives/semaphore.md)                | `Semaphore.make`                               |
| `FiberRef.unsafe.make`                                                    | Creates a [`FiberRef`](../fiber/fiber-local-state/fiberref.md) without a scope | `FiberRef.make`                                |
| `Clock#unsafe`, `Console#unsafe`, `Random#unsafe`, `System#unsafe`        | Calls a [built-in service](../services/index.md)                               | `Clock.instant`, `Console.printLine` and so on |

`Exit#getOrThrow` and `Exit#getOrThrowFiberFailure` need the marker as well, because they throw when the [`Exit`](exit.md) is a failure.

## When to Use Them

Unsafe operators are the right tool in a few situations:

- Code that we do not control calls us and expects a plain value or a `Future`, such as a Java framework, a callback, or an existing application that we migrate step by step.
- A value must exist before any effect runs, such as a `FiberRef` in a global `val`.
- A library needs to create a value inside a function that cannot run effects, as in [Create Only What a Retry Can Throw Away](#create-only-what-a-retry-can-throw-away).

If none of these applies, there is almost always a safe operator that does the same job.

## Best Practices

The compiler cannot check these rules for us. The examples below share this setup:

```scala mdoc:silent
import zio._

def runUnsafely[A](effect: ZIO[Any, Any, A]): A =
  Unsafe.unsafe { implicit unsafe =>
    Runtime.default.unsafe.run(effect).getOrThrowFiberFailure()
  }
```

### Run Effects at the Edge

Build one effect out of smaller ones, and run it in one place: where the outside world calls us. The rest of the code keeps returning effects, so it stays easy to test, retry and interrupt:

```scala mdoc:compile-only
import zio._

object PriceService {
  def price(item: String): Task[Int] = ZIO.succeed(item.length * 10)
}

// Called by a framework that knows nothing about ZIO
class PriceController(runtime: Runtime[Any]) {
  def handle(item: String): Int =
    Unsafe.unsafe { implicit unsafe =>
      runtime.unsafe.run(PriceService.price(item)).getOrThrowFiberFailure()
    }
}
```

`Runtime#unsafe.run` blocks the calling thread until the effect ends. When the caller accepts a `Future`, use `Runtime#unsafe.runToFuture`, which does not block. Scala.js cannot block at all, so `Runtime#unsafe.run` throws there if the effect does not complete synchronously.

### Do Not Run an Effect Inside Another Effect

Calling `Runtime#unsafe.run` inside an effect starts a separate fiber and blocks the current one's thread while waiting for it. The new fiber is not a child of the current fiber, and it starts with the `FiberRef` values of the runtime that runs it, not with those of the current fiber. Here the inner effect loses the user that the outer one has set:

```scala mdoc:silent
val currentUser: FiberRef[String] =
  Unsafe.unsafe { implicit unsafe =>
    FiberRef.unsafe.make("nobody")
  }

val nested: UIO[String] =
  ZIO.succeedUnsafe { implicit unsafe =>
    Runtime.default.unsafe.run(currentUser.get).getOrThrowFiberFailure()
  }
```

Composing the effects with `ZIO#flatMap` keeps everything in one fiber:

```scala mdoc
runUnsafely(currentUser.locally("alice")(nested))

runUnsafely(currentUser.locally("alice")(ZIO.unit.flatMap(_ => currentUser.get)))
```

### Capture the Runtime for Callbacks

Sometimes a library calls us back and we must run an effect from that callback. Take the current runtime with `ZIO.runtime` instead of using `Runtime.default`. It carries the environment and the `FiberRef` values from the place where we captured it:

```scala mdoc:silent
def callMeBack(callback: () => String): String = callback()

val fromCallback: UIO[String] =
  ZIO.runtime[Any].flatMap { runtime =>
    ZIO.succeed {
      callMeBack { () =>
        Unsafe.unsafe { implicit unsafe =>
          runtime.unsafe.run(currentUser.get).getOrThrowFiberFailure()
        }
      }
    }
  }
```

The effect that runs in the callback now sees the right user:

```scala mdoc
runUnsafely(currentUser.locally("alice")(fromCallback))
```

If the callback delivers a single result, `ZIO.async` turns it into an effect without any unsafe operator.

### Do Not Ignore the Exit

`Runtime#unsafe.run` does not throw when the effect fails. It returns an [`Exit`](exit.md), and a failure that nobody looks at is lost. This code prints "saved" although the effect failed:

```scala mdoc
def save(): Unit =
  Unsafe.unsafe { implicit unsafe =>
    Runtime.default.unsafe.run(ZIO.fail("disk full"))
    println("saved")
  }

save()
```

Either match on the `Exit`, or call `Exit#getOrThrowFiberFailure` to turn a failure into an exception.

### Suspend Unsafe Calls Inside an Effect

An unsafe operator runs when the line that contains it is evaluated. If it stands outside the effect, it runs once, however often the effect runs. Here every run of `shared` uses the same `Ref`, while every run of `fresh` creates its own:

```scala mdoc:silent
val shared: UIO[Int] = {
  val ref = Unsafe.unsafe(implicit unsafe => Ref.unsafe.make(0))
  ref.incrementAndGet
}

val fresh: UIO[Int] =
  ZIO.suspendSucceedUnsafe { implicit unsafe =>
    val ref = Ref.unsafe.make(0)
    ref.incrementAndGet
  }
```

Running each effect twice shows the difference:

```scala mdoc
runUnsafely(shared.zip(shared))

runUnsafely(fresh.zip(fresh))
```

In application code, `Ref.make(0).flatMap(_.incrementAndGet)` does the same as `fresh` and needs no marker.

### Create Only What a Retry Can Throw Away

The function that we pass to `Ref#modify` is plain code, so it cannot run an effect such as `Promise.make`. It may also run more than once: when another fiber changes the `Ref` at the same time, `Ref#modify` discards the result and tries again. Creating an object there with an unsafe operator is fine, because the discarded object is never seen by anyone. Anything that is visible outside, such as printing or raising a counter, may happen twice.

This gate lets fibers pass once it is open, and creates a `Promise` only when the first fiber has to wait:

```scala mdoc:compile-only
import zio._

sealed trait State
case object Open                                          extends State
case class Closed(waiting: Option[Promise[Nothing, Unit]]) extends State

final class Gate(state: Ref[State]) {
  def pass: UIO[Unit] =
    ZIO.fiberIdWith { fiberId =>
      state.modify {
        case Open =>
          (ZIO.unit, Open)
        case closed @ Closed(Some(promise)) =>
          (promise.await, closed)
        case Closed(None) =>
          // Only a waiting fiber needs a promise. A retry may discard it, which is harmless.
          val promise = Unsafe.unsafe(implicit unsafe => Promise.unsafe.make[Nothing, Unit](fiberId))
          (promise.await, Closed(Some(promise)))
      }.flatten
    }

  def open: UIO[Unit] =
    state.getAndSet(Open).flatMap {
      case Closed(Some(promise)) => promise.succeed(()).unit
      case _                     => ZIO.unit
    }
}
```

Write down the reason next to such a call, as the comment above does. Without it, the next reader may "clean up" the code and lose the benefit. Use this technique only where creating the object on every call has a measured cost; otherwise create it with `Promise.make` before `Ref#modify`.

### Release What You Open

`Runtime.unsafe.fromLayer` keeps the resources of the layer open until we call `Runtime.Scoped#unsafe.shutdown`. On the JVM they are also released when the JVM exits; on Scala.js and Scala Native, only the explicit call releases them:

```scala mdoc:silent
val connection: ULayer[String] =
  ZLayer.scoped {
    ZIO.acquireRelease(ZIO.succeed { println("open"); "connection" })(_ => ZIO.succeed(println("close")))
  }
```

A `try` and `finally` make sure that the runtime is shut down, even when the effect fails:

```scala mdoc
Unsafe.unsafe { implicit unsafe =>
  val runtime = Runtime.unsafe.fromLayer(connection)
  try runtime.unsafe.run(ZIO.serviceWith[String](_.length)).getOrThrowFiberFailure()
  finally runtime.unsafe.shutdown()
}
```

### Keep the Marker Visible

Keep each `Unsafe.unsafe` block as small as the unsafe call that it surrounds. When we write a method that is itself unsafe, we should ask for the marker instead of hiding it, and follow the same naming convention as ZIO:

```scala mdoc:compile-only
import zio._

final class Counter private (ref: Ref[Int]) {
  def next: UIO[Int] = ref.incrementAndGet
}

object Counter {
  def make: UIO[Counter] =
    ZIO.succeedUnsafe(implicit unsafe => Counter.unsafe.make())

  object unsafe {
    def make()(implicit unsafe: Unsafe): Counter =
      new Counter(Ref.unsafe.make(0))
  }
}
```

The caller of `Counter.unsafe.make` now has to opt in, and the safe `Counter.make` stays the obvious choice.

## See Also

- [Runtime](runtime.md) — How ZIO runs effects, and how to configure a runtime for a mixed application.
- [Running Effects](../../overview/running-effects.md) — The usual ways to run a ZIO program.
- [Migration Guide](../../guides/migrate/migration-guide.md#unsafe-marker) — How the `unsafeRun` methods of ZIO 1.x map to ZIO 2.x.
