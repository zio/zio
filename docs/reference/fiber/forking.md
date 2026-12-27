---
id: forking
title: "Forking and Fiber Lifetimes"
description: "How to fork a ZIO effect into a fiber, and how long the child fiber lives with fork, forkDaemon, forkScoped and forkIn."
keywords:
  - "fork"
  - "forkDaemon"
  - "forkScoped"
  - "forkIn"
  - "Fiber Lifetime"
  - "Structured Concurrency"
---

import ThemedImage from '@theme/ThemedImage';

Forking an effect starts it on a new fiber. This page shows how to fork an effect and how long the forked fiber lives, which depends on the operator that forked it.

## Forking an Effect

To run an effect without making the current fiber wait for it, we fork it. `ZIO#fork` turns any `ZIO[R, E, A]` into a `URIO[R, Fiber.Runtime[E, A]]`: it starts the effect on a new fiber and succeeds at once with that fiber. We can then `Fiber#join` the fiber, which resumes when the fiber produces its value, or `Fiber#interrupt` it, which stops the fiber and releases all the resources it acquired.

The following example forks two checks of some data, waits for the validation, and interrupts the analysis when the data is not valid. It assumes these definitions:

```scala mdoc:silent
import zio._

sealed trait Analysis
case object Analyzed extends Analysis

val data: String = "tut"

def analyzeData[A](data: A): UIO[Analysis] = ZIO.succeed(Analyzed)
def validateData[A](data: A): UIO[Boolean] = ZIO.succeed(true)
```

With them, the forks and joins read like this:

```scala mdoc:silent
val analyzed =
  for {
    fiber1   <- analyzeData(data).fork  // Fiber.Runtime[Nothing, Analysis]
    fiber2   <- validateData(data).fork // Fiber.Runtime[Nothing, Boolean]
    // Do other stuff
    valid    <- fiber2.join
    _        <- if (!valid) fiber1.interrupt
                else ZIO.unit
    analyzed <- fiber1.join
  } yield analyzed
```

:::note
Fibers, including those forked with `ZIO#forkDaemon`, **inherit the interruptibility status of their parent**. If the parent runs uninterruptibly, the child is uninterruptible too, and calling `Fiber#interrupt` on it does not stop it. To ensure a forked fiber is interruptible while preserving the parent’s uninterruptibility, use `ZIO.uninterruptibleMask`.

For example, this code hangs because the child inherited uninterruptibility using `fib.interrupt`:

```scala mdoc:silent
import zio._

val parent = ZIO.uninterruptible {
  for {
    _   <- ZIO.logInfo("Parent is uninterruptible")
    fib <- ZIO.never.fork
    _ <- ZIO.logInfo("Attempting to interrupt the child in 5 seconds...")
    _ <- ZIO.sleep(5.seconds)
    _ <- fib.interrupt *> ZIO.logInfo("Interrupt invoked!") // <— this will hang: child inherited uninterruptibility
  } yield ()
}
```
Using `ZIO.uninterruptibleMask` at the top level keeps the parent uninterruptible. Inside the mask, calling `restore(ZIO.never)` runs that effect as interruptible so the forked fiber becomes interruptible even though its parent is not. For example:

```scala mdoc:silent
val parentInterruptibleChild = ZIO.uninterruptibleMask { restore =>
  for {
    _   <- ZIO.logInfo("Parent is uninterruptible")
    fib <- restore(ZIO.never).fork   // <— child is now interruptible
    _ <- ZIO.logInfo("Attempting to interrupt the child in 5 seconds...")
    _ <- ZIO.sleep(5.seconds)
    _ <- fib.interrupt *> ZIO.logInfo("Interrupt invoked!")
  } yield ()
}
```
:::

## Lifetime of Child Fibers

How long a child fiber lives depends on the operator that forks it. There are four strategies:

1. **Fork with automatic supervision.** `ZIO#fork` makes the child a supervised child of its parent: the child ends when its effect ends, or when the parent ends, whichever comes first.
2. **Fork in the global scope (daemon).** `ZIO#forkDaemon` forks a long-running background fiber that is not tied to its parent. Such a daemon fiber has no parent to supervise it: it ends when its effect ends, or when the application ends.
3. **Fork in the local scope.** `ZIO#forkScoped` attaches the child to the `Scope` of the effect that forks it. The child can outlive its parent, and it ends when its effect ends or when that scope closes.
4. **Fork in a specific scope.** `ZIO#forkIn` works like `ZIO#forkScoped`, but attaches the child to a `Scope` that we pass in, which gives finer control over its lifetime.

<ThemedImage
  alt="Lifetime bars, time going from left to right. The parent fiber's bar ends at the line marked parent ends, and a Scope's bar ends later, at the line marked Scope closes. A fork child's bar ends when the parent ends, a forkDaemon child's bar runs on until it ends or the app ends, and a forkScoped or forkIn child's bar ends when the Scope closes."
  sources={{
    light: '/img/fiber-lifetimes-light.svg',
    dark: '/img/fiber-lifetimes-dark.svg',
  }}
/>

A `ZIO#fork` child ends with its parent, a `ZIO#forkDaemon` child outlives it, and a `ZIO#forkScoped` or `ZIO#forkIn` child lives until its `Scope` closes.

:::note
Forking with **automatic supervision** is the _default strategy_: with `ZIO#fork`, the lifetime of a child fiber is tied to its parent. When we need a child to outlive its parent, we use one of the three other operators.
:::

:::note Managing Fiber Lifetime Using `Scope` Data Type
The last two strategies work with the `Scope` data type, a contextual data type that describes the lifetime of a resource, here the lifetime of a fiber. The [Scope](../resource/scope.md) page covers it in depth.
:::

### Fork with Automatic Supervision

ZIO uses a **structured concurrency** model, where fiber lifetimes nest: the lifetime of a fiber depends on the lifetime of its parent fiber.

The following examples show this:

1. In the following example, there are two fibers. The first fiber runs the first and last debug effects, and forks the second fiber, which never produces anything:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    for {
      _ <- ZIO.debug(s"Application started!")
      _ <- ZIO.never.onInterrupt(_ => ZIO.debug(s"The child fiber interrupted!")).fork
      _ <- ZIO.debug(s"Application finished!")
    } yield ()
}
```

In this example, the child fiber is interrupted when the parent fiber ends, whether it succeeds, fails or is interrupted.

:::caution
The example above can print nothing about the child: when the parent ends, the child may not have started running yet, and a fiber that is interrupted before it starts never runs its `onInterrupt` callback. The following version uses a `Promise` to wait until the child has started:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    ZIO.fiberIdWith { parent =>
      for {
        _     <- ZIO.debug(s"fiber-${parent.id} Application started!")
        latch <- Promise.make[Nothing, Unit]
        _ <- ZIO.fiberIdWith { child =>
               (latch.succeed(()) *> ZIO.never).onInterrupt(_ =>
                 ZIO.debug(s"fiber-${child.id} The child fiber interrupted!")
               )
             }.fork
        _ <- latch.await
        _ <- ZIO.debug(s"fiber-${parent.id} Application finished!")
      } yield ()
    }
}
```

Besides making sure that the `onInterrupt` callback runs, this version adds fiber ids to the debug messages. Its output looks like this; the fiber ids differ on every run:

```
fiber-1106331237 Application started!
fiber-1106331237 Application finished!
fiber-2113701683 The child fiber interrupted!
```
:::

2. In the next example, the `foo` fiber forks the `bar` fiber, which runs a task that never finishes. ZIO guarantees that the `bar` fiber does not outlive the `foo` fiber:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val barJob: ZIO[Any, Nothing, Long] =
    ZIO
      .debug("Bar: still running!")
      .repeat(Schedule.fixed(1.seconds))

  val fooJob: ZIO[Any, Nothing, Unit] =
    for {
      _ <- ZIO.debug("Foo: started!")
      _ <- barJob.fork
      _ <- ZIO.sleep(3.seconds)
      _ <- ZIO.debug("Foo: finished!")
    } yield ()

  def run =
    for {
      f <- fooJob.fork
      _ <- f.join
    } yield ()
}
```

The program prints:

```
Foo: started!
Bar: still running!
Bar: still running!
Bar: still running!
Foo: finished!
```

The same holds at any depth of nesting.

### Fork in Global Scope (Daemon)

Using `ZIO#forkDaemon` we can create a daemon fiber from a `ZIO` effect. The daemon fiber is attached to the global scope instead of to its parent, so it keeps running when the parent fiber ends. It ends when its effect ends, when another fiber interrupts it, or when the application ends: a `ZIOApp` interrupts the daemon fibers that are still running when its `run` effect ends.

In the following program, the `foo` fiber forks `bar` as a daemon fiber and ends after 3 seconds, while the application runs for 5 seconds:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val barJob: ZIO[Any, Nothing, Long] =
    ZIO
      .debug("Bar: still running!")
      .repeat(Schedule.fixed(1.seconds))

  val fooJob: ZIO[Any, Nothing, Unit] =
    for {
      _ <- ZIO.debug("Foo: started!")
      _ <- barJob.forkDaemon
      _ <- ZIO.sleep(3.seconds)
      _ <- ZIO.debug("Foo: finished!")
    } yield ()

  def run =
    for {
      f <- fooJob.fork
      _ <- ZIO.sleep(5.seconds)
    } yield ()
}
```

The output shows that the `foo` fiber ends after 3 seconds, while the daemon fiber (`bar`) keeps running until the application ends:

```
Foo: started!
Bar: still running!
Bar: still running!
Bar: still running!
Foo: finished!
Bar: still running!
Bar: still running!
Bar: still running!
```

Interrupting the `foo` fiber does not interrupt the daemon fiber (`bar`) either:

```scala mdoc:compile-only
import zio._

object MainApp2 extends ZIOAppDefault {
  val barJob: ZIO[Any, Nothing, Long] =
    ZIO
      .debug("Bar: still running!")
      .repeat(Schedule.fixed(1.seconds))

  val fooJob: ZIO[Any, Nothing, Unit] =
    (for {
      _ <- ZIO.debug("Foo: started!")
      _ <- barJob.forkDaemon
      _ <- ZIO.sleep(3.seconds)
      _ <- ZIO.debug("Foo: finished!")
    } yield ()).onInterrupt(_ => ZIO.debug("Foo: interrupted!"))

  def run =
    for {
      f <- fooJob.fork
      _ <- ZIO.sleep(2.seconds)
      _ <- f.interrupt
      _ <- ZIO.sleep(3.seconds)
    } yield ()
}
```

The output is:

```
Foo: started!
Bar: still running!
Bar: still running!
Foo: interrupted!
Bar: still running!
Bar: still running!
Bar: still running!
Bar: still running!
```

### Fork in Local Scope

To attach a fiber to a local scope, we use `ZIO#forkScoped`. The forked fiber can outlive its parent fiber, and it is interrupted when the local scope closes:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val barJob: ZIO[Any, Nothing, Long] =
    ZIO
      .debug("Bar: still running!")
      .repeat(Schedule.fixed(1.seconds))

  val fooJob: ZIO[Scope, Nothing, Unit] =
    (for {
      _ <- ZIO.debug("Foo: started!")
      _ <- barJob.forkScoped
      _ <- ZIO.sleep(2.seconds)
      _ <- ZIO.debug("Foo: finished!")
    } yield ()).onInterrupt(_ => ZIO.debug("Foo: interrupted!"))

  def run =
    for {
      _ <- ZIO.scoped {
        for {
          _ <- ZIO.debug("Local scope started!")
          _ <- fooJob.fork
          _ <- ZIO.sleep(5.seconds)
          _ <- ZIO.debug("Leaving the local scope!")
        } yield ()
      }
      _ <- ZIO.debug("Do something else and sleep for 10 seconds")
      _ <- ZIO.sleep(10.seconds)
      _ <- ZIO.debug("Application exited!")
    } yield ()
}
```

In this example, the `bar` fiber, forked in the local scope, lives longer than its parent fiber (`foo`): when `foo` ends, `bar` keeps running until the local scope closes. The output is:

```
Local scope started!
Foo: started!
Bar: still running!
Bar: still running!
Foo: finished!
Bar: still running!
Bar: still running!
Bar: still running!
Leaving the local scope!
Do something else and sleep for 10 seconds
Application exited!
```

### Fork in Specific Scope

For finer control, `ZIO#forkIn` forks a fiber into a specific scope, which it takes as an argument:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    ZIO.scoped {
      for {
        scope <- ZIO.scope
        _     <-
          ZIO.scoped {
            for {
              _ <- ZIO
                     .debug("Still running ...")
                     .repeat(Schedule.fixed(1.second))
                     .forkIn(scope)
              _ <- ZIO.sleep(3.seconds)
              _ <- ZIO.debug("The innermost scope is about to be closed.")
            } yield ()
          }
        _     <- ZIO.sleep(5.seconds)
        _     <- ZIO.debug("The outer scope is about to be closed.")
      } yield ()
    }
}
```

The output is:

```
Still running ...
Still running ...
Still running ...
The innermost scope is about to be closed.
Still running ...
Still running ...
Still running ...
Still running ...
Still running ...
The outer scope is about to be closed.
Still running ...
```

## Managing Child Fibers

Beyond choosing how to fork each fiber, we can act on all the fibers that an effect forks at once, or change which fiber supervises them.

### Waiting for or Interrupting All Children

A parent's lifetime is often longer than we want for its helpers. `ZIO#interruptAllChildren` interrupts every fiber that an effect forked before the effect returns, whether it succeeds or fails, and waits for their finalizers. `ZIO#awaitAllChildren` waits for those fibers to finish instead, and `ZIO#ensuringChildren` passes them to a finalizer of our own:

```scala mdoc:compile-only
import zio._

val helper: UIO[Nothing] =
  ZIO.never.onInterrupt(ZIO.debug("helper interrupted"))

// Succeeds with 42 only after both helpers have been interrupted.
val withHelpers: UIO[Int] =
  (helper.fork *> helper.fork *> ZIO.succeed(42)).interruptAllChildren
```

### Supervising Child Fibers

By default, a fiber supervises the fibers it forks: they are interrupted when it ends. These operators change or observe that relationship:

| Operator                   | What it does                                                                                               |
| -------------------------- | ---------------------------------------------------------------------------------------------------------- |
| `ZIO#daemonChildren`       | The fibers that this effect forks are not supervised by it, as if each were forked with `ZIO#forkDaemon`   |
| `ZIO.transplant`           | Forks inside the given effects are supervised by the fiber that runs `ZIO.transplant`, not by their parent |
| `ZIO.withChildren`         | Passes an effect that returns all the fibers forked so far                                                 |
| `ZIO#ensuringChild`        | Runs a callback with the forked children, collected into one fiber, when this effect ends                  |
| `ZIO#forkWithErrorHandler` | Like `ZIO#fork`, and runs a handler in the forked fiber when it fails with a typed error                   |

## Background Processes and Layers

A layer can start a background process that is not tied to the fiber that builds the layer, for example a Kafka layer whose background process keeps reading and writing messages. Such a layer can fork the process with `ZIO#forkDaemon`.

In the following example, even though we have provided the `layer` locally to one part of our application, the background process inside the layer keeps running after that part ends, until the application ends:

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  val layer: ZLayer[Scope, Nothing, Int] =
    ZLayer.fromZIO {
      ZIO
        .debug("Still running ...")
        .repeat(Schedule.fixed(1.second))
        .forkDaemon
        .as(42)
    }

  def run =
    for {
      _ <- ZIO.service[Int].provideLayer(layer) *> ZIO.debug("Int layer provided")
      _ <- ZIO.sleep(5.seconds)
    } yield ()
}
```

The output is:

```
Int layer provided
Still running ...
Still running ...
Still running ...
Still running ...
Still running ...
Still running ...
```

A daemon fiber like this one is not stopped when its layer is released, so it may keep using resources that the application has already released. To tie the background process to the lifetime of the layer, fork it with `ZIO#forkScoped` inside `ZLayer.scoped`, as [Run a Background Job](../../guides/how-to/run-a-background-job.md) shows.
