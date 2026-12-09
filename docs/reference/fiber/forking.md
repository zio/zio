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

To perform an effect without blocking the current process, we can use fibers, which are a lightweight concurrency mechanism.

We can `fork` any `ZIO[R, E, A]` to immediately yield an `URIO[R, Fiber[E, A]]`. The provided `Fiber` can be used to `join` the fiber, which will resume on production of the fiber's value, or to `interrupt` the fiber, which immediately terminates the fiber and safely releases all resources acquired by the fiber.

```scala mdoc:invisible
import zio._
```
```scala mdoc:invisible
sealed trait Analysis
case object Analyzed extends Analysis

val data: String = "tut"

def analyzeData[A](data: A): UIO[Analysis] = ZIO.succeed(Analyzed)
def validateData[A](data: A): UIO[Boolean] = ZIO.succeed(true)
```

```scala mdoc:silent
val analyzed =
  for {
    fiber1   <- analyzeData(data).fork  // IO[E, Analysis]
    fiber2   <- validateData(data).fork // IO[E, Boolean]
    // Do other stuff
    valid    <- fiber2.join
    _        <- if (!valid) fiber1.interrupt
                else ZIO.unit
    analyzed <- fiber1.join
  } yield analyzed
```

:::note
Fibers (including those created with `forkDaemon`) **inherit the interruptibility status of their parent**. In other words, if the parent effect is currently running uninterruptibly then the child fiber will also be uninterruptible even calling `child.interrupt` will have no effect. To ensure a forked fiber is interruptible while preserving the parent’s uninterruptibility, use `ZIO.uninterruptibleMask`.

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

When we fork fibers, depending on how we fork them we can have four different lifetime strategies for the child fibers:

1. **Fork With Automatic Supervision**— If we use the ordinary `ZIO#fork` operation, the child fiber will be automatically supervised by the parent fiber. The lifetime child fibers are tied to the lifetime of their parent fiber. This means that these fibers will be terminated either when they end naturally, or when their parent fiber is terminated.
2. **Fork in Global Scope (Daemon)**— Sometimes we want to run long-running background fibers that aren't tied to their parent fiber, and also we want to fork them in a global scope. Any fiber that is forked in global scope will become daemon fiber. This can be achieved by using the `ZIO#forkDaemon` operator. As these fibers have no parent, they are not supervised, and they will be terminated when they end naturally, or when our application is terminated.
3. **Fork in Local Scope**— Sometimes, we want to run a background fiber that isn't tied to its parent fiber, but we want to live that fiber in the local scope. We can fork fibers in the local scope by using `ZIO#forkScoped`. Such fibers can outlive their parent fiber (so they are not supervised by their parents), and they will be terminated when their life end or their local scope is closed.
4. **Fork in Specific Scope**— This is similar to the previous strategy, but we can have more fine-grained control over the lifetime of the child fiber by forking it in a specific scope. We can do this by using the `ZIO#forkIn` operator.

<ThemedImage
  alt="Lifetime bars, time going from left to right. The parent fiber's bar ends at the line marked parent ends, and a Scope's bar ends later, at the line marked Scope closes. A fork child's bar ends when the parent ends, a forkDaemon child's bar runs on until it ends or the app ends, and a forkScoped or forkIn child's bar ends when the Scope closes."
  sources={{
    light: '/img/fiber-lifetimes-light.svg',
    dark: '/img/fiber-lifetimes-dark.svg',
  }}
/>

A `fork` child ends with its parent, a `forkDaemon` child outlives it, and a `forkScoped` or `forkIn` child lives until its `Scope` closes.

:::note
Forking with **automatic supervision** is the _default strategy_. When we use the `ZIO#fork` method, the lifetime of child fibers is tied to their parent fiber. However, sometimes we don't want this behavior. Instead, we use three other alternatives.
:::

:::note Managing Fiber Lifetime Using `Scope` Data Type
The last two strategies are required to work with the `Scope` data type. A contextual data type that describes a resource's lifetime, in this case, the fiber's lifetime. To learn more about `Scope` we have a [separate section](../resource/scope.md) on it.
:::

### Fork with Automatic Supervision

ZIO uses a **structured concurrency** model where fiber lifetimes are cleanly nested. The lifetime of a fiber depends on the lifetime of its parent fiber.

To illustrate this, let's look at some examples:

1. In the following example, we have two fibers. The first fiber is responsible for running the first and last debug tasks. It is also responsible for creating the second fiber. The second fiber is a task that forked from the first fiber and will never produce anything:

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

In this example, the child fiber will be interrupted when the parent fiber is finished (successfully or interrupted).

:::caution
The example above is just for educational purposes. In a real application, the `onInterrupt` callback is not guaranteed to be called just before the parent fiber finishes its execution. It is possible that the parent fiber will be finished just before the `onInterrupt` callback is called. So this example is the simplified version of the following example:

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

In this version, other than making sure that the `onInterrupt` callback is called, we also added fiber ids to the debug messages. Here is the output of the above example:

```
fiber-6 Application started!
fiber-6 Application finished!
fiber-7 The child fiber interrupted!
```
:::

2. Here is another example. In this case, the `foo` fiber creates the `bar` fiber. The `bar` fiber has a long-running task that never finishes. ZIO guarantees that the `bar` fiber will not outlive the `foo` fiber:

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

The output of the above program is:

```
Foo: started!
Bar: still running!
Bar: still running!
Bar: still running!
Foo: finished!
```

This pattern can be applied to any nested level of fibers. 

### Fork in Global Scope (Daemon)

Using `ZIO#forkDaemon` we can create a daemon fiber from a `ZIO` effect. The daemon fiber is attached to the global scope instead of to its parent, so it keeps running when the parent fiber ends. It ends when its effect ends, when another fiber interrupts it, or when the application ends: a `ZIOApp` interrupts the daemon fibers that are still running when its `run` effect ends.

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

If we run the above program, we will see the following output which shows that while the lifetime of the `foo` fiber ends after 3 seconds, the daemon fiber (`bar`) keeps running until the application ends:

```
Foo: started!
Bar: still running!
Bar: still running!
Bar: still running!
Foo: finished!
Bar: still running!
Bar: still running!
```

Even if we interrupt the `foo` fiber, the daemon fiber (`bar`) will not be interrupted:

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

The output:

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

Sometimes we want to attach fiber to a local scope. In such cases, we can use the `ZIO#forkScoped` operator. By using this operator, the lifetime of the forked fiber can be outlived the lifetime of its parent fiber, and it will be terminated when the local scope is closed:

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

In the above example, the `bar` fiber forked in the local scope has bigger lifetime than its parent fiber (`foo`). So, when its parent fiber (`foo`) is terminated, the `bar` fiber still running in the local scope until the local scope is closed. Let's see the output:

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

There are some cases where we need more fine-grained control, so we want to fork a fiber in a specific scope. We can use the `ZIO#forkIn` operator which takes the target scope as an argument:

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

The output:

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
Still running ...
The outer scope is about to be closed.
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
| `ZIO#daemonChildren`       | The fibers that this effect forks are not supervised by it, as if each were forked with `forkDaemon`       |
| `ZIO.transplant`           | Forks inside the given effects are supervised by the fiber that runs `ZIO.transplant`, not by their parent |
| `ZIO.withChildren`         | Passes an effect that returns all the fibers forked so far                                                 |
| `ZIO#ensuringChild`        | Runs a callback with the forked children, collected into one fiber, when this effect ends                  |
| `ZIO#forkWithErrorHandler` | Like `ZIO#fork`, and runs a handler in the forked fiber when it fails with a typed error                   |

## Background Processes and Layers

Sometimes, we want to create a layer that has a background process attached to the global scope. For example, think of a Kafka layer that has a background process that is constantly reading/writing messages from/to Kafka topics. In such situations, we can create a layer from such a background process.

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

Output:

```
Still running ...
Int layer provided
Still running ...
Still running ...
Still running ...
Still running ...
Still running ...
```

A daemon fiber like this one is not stopped when its layer is released, so it may keep using resources that the application has already released. To tie the background process to the lifetime of the layer, fork it with `ZIO#forkScoped` inside `ZLayer.scoped`, as [Run a Background Job](../../guides/how-to/run-a-background-job.md) shows.
