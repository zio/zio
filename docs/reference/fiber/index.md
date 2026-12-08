---
id: "index"
title: "Introduction to ZIO Fibers"
description: "Virtual threads enabling lightweight concurrent execution on the JVM with typed error and success values."
keywords:
  - "Fibers"
  - "Virtual Threads"
  - "Concurrency"
  - "Lightweight"
  - "Structured Concurrency"
  - "Asynchronous"
  - "Lightweight Fibers"
  - "Fiber Interruption"
  - "Fiber Supervision"
  - "Non-blocking Execution"
  - "Parallel Operators"
---

import ThemedImage from '@theme/ThemedImage';

A Fiber can be thought of as a virtual thread. A Fiber is the analog of a Java thread (`java.lang.Thread`), but it performs much better. Fibers are implemented in such a fashion that a single JVM thread will execute many fibers. We can think of fibers as unbounded JVM threads.

> **Warning** if you are not an experienced ZIO programmer:
>
> You should avoid using fibers manually. ZIO gives you [many concurrent primitives](../../overview/basic-concurrency.md) like `raceWith`, `zipPar`, `foreachPar`, and so forth, which utilize fibers under the hood without any manual effort required.
>
> Fibers, just like threads, are low-level constructs. It's not generally recommended to deal with them in your code directly. It is very easy to make lots of mistakes or to introduce performance problems by manually using them.

## Where to Read What

This page covers what a fiber is, how to fork and join fibers, how long a child fiber lives, and how fibers use threads. Other parts of the documentation cover the rest of the fiber story:

| Topic                                                           | Page                                                                                                                                                                  |
| --------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| A first tour of fibers, parallel operators, racing and timeouts | [Basic Concurrency](../../overview/basic-concurrency.md)                                                                                                              |
| How interruption works, and when a fiber is interrupted         | [Interruption Model](../interruption/index.md)                                                                                                                        |
| Interrupting a fiber, and finding out who interrupted it        | [Interrupting Fibers](../interruption/triggering-interruption.md)                                                                                                     |
| Uninterruptible regions and `ZIO.uninterruptibleMask`           | [Interruptible Regions](../interruption/interruptible-regions.md)                                                                                                     |
| Finalizers and resources under interruption                     | [Finalizers and Resource Safety](../interruption/interruption-and-finalizers.md)                                                                                      |
| Interrupting blocking code                                      | [Blocking Operations](../interruption/blocking-operations.md)                                                                                                         |
| Interruption behaviour that surprises people                    | [Common Pitfalls](../interruption/common-pitfalls.md)                                                                                                                 |
| Waiting for or interrupting all the children of an effect       | [Child Fibers Are Scoped to Their Parents](../interruption/index.md#child-fibers-are-scoped-to-their-parents)                                                         |
| Changing which fiber supervises the fibers an effect forks      | [Supervising Child Fibers](../core/zio/zio.md#supervising-child-fibers)                                                                                               |
| Forking a fiber into a `Scope`                                  | [Scope](../resource/scope.md)                                                                                                                                         |
| Values local to a fiber, copied on fork and merged on join      | [FiberRef](../state-management/fiberref.md), [ZState](../state-management/zstate.md) and [ThreadLocalBridge](../state-management/threadlocal-bridge.md)               |
| Executors, runtime flags and virtual threads                    | [Runtime](../core/runtime.md)                                                                                                                                         |
| Observing fibers as they start and end                          | [Supervisor](../observability/supervisor.md)                                                                                                                          |
| Metrics about the fibers an application runs                    | [Runtime Metrics](../observability/metrics/index.md#runtime-metrics)                                                                                                  |
| Testing effects that fork fibers and sleep                      | [TestClock](../test/services/clock.md)                                                                                                                                |
| Running a background fiber for the lifetime of an application   | [Run a Background Job](../../guides/how-to/run-a-background-job.md)                                                                                                   |
| Coming from Cats Effect, Monix or `Future`                      | [From Cats Effect](../../guides/migrate/from-cats-effect.md), [From Monix](../../guides/migrate/from-monix.md) and [From Future](../../guides/migrate/from-future.md) |

## Why Fibers?

There are some limitations with JVM threads:

1. **Threads are scarce** — Threads on the JVM map to the operating system level threads which imposes an upper bound on the number of threads that we can have inside our application.
2. **Expensive on creation** — The creation of threads is expensive in terms of time and memory complexity.
3. **Much Overhead on Context Switching** — Switching between the execution of one thread to another thread is not cheap, it takes a lot of time.
4. **Lack of Composability** — Threads are not typed. They don't have a meaningful return type. In Java, when we create a thread, we have to provide a `run` function that returns void. So threads cannot finish with any specific value. Due to this limitation, we cannot compose threads. Also, a thread has no type parameter for error. It is expected to throw any exception of type `Throwable` to signal errors.

In the following sections, we are going to discuss the key features of fibers, and how fibers overcome the drawbacks of Java threads.

### Unbounded Size

So whereas the mapping from JVM threads to operating system threads is one-to-one, **the mapping of fibers to threads is many-to-one**. Each JVM thread will end up executing anywhere from hundreds to thousands or even tens of thousands of fibers concurrently, by hopping back and forth between them as necessary. This gives us virtual threads that have the benefits of threads, but the scalability way beyond threads. In other words, fibers offer us massive concurrent **lightweight green threading** on the JVM.

As a rough rule of thumb, we can have an application with a thousand real threads. No problem, modern servers can support applications with a thousand threads. However, we cannot have an application with a hundred thousand threads, that application will die. That just won't make any progress. The JVM nor our operating system can physically support a hundred thousand threads. However, it is no problem to have a Scala application with a hundred thousand fibers. Such an application can still perform in a very high-performance fashion, and the miracle that enables that to happen is fiber.

### Lightweight

**JVM threads are expensive to create in terms of time and memory complexity.** Also it takes a lot of time to switch between one thread of execution to another. In contrast to that, fibers are virtual, and as they use **green threading**, they are considered to be **lightweight cooperative threads**. This means that fibers always _yield_ their executions to each other without the overhead of preemptive scheduling.

### Asynchronous

Fibers are asynchronous, while threads are always synchronous. That is why fibers scale better than threads.

### Typed and Composable

**Fibers have typed error and success values**. A fiber has two type parameters, `E` and `A`:

- The `E` corresponds to the error channel. It indicates the error type with which the fiber can fail.

- The `A` corresponds to the success value of the computation. That is the type with which the fiber can succeed.

The fact that fibers are typed allows us to write more type-safe programs. Also, it increases the compositional properties of our programs because we can wait on a fiber to finish and then expect to receive a value of type `A`.

### Interrupt Safe

Threads in Java can be terminated via the stop method, but this is not a safe operation. The stop operation has been [deprecated](https://docs.oracle.com/javase/1.5.0/docs/guide/misc/threadPrimitiveDeprecation.html). So this is not a safe way to force kill a thread. Instead, we should try to request an interruption of the thread, but in this case, **the thread may not respond to our request, and it may just go forever**.

**Fiber has a safe version of this functionality that works very well**. Just like we can interrupt a thread, we can [interrupt a fiber](../interruption/index.md) too, but interruption of fibers is much more reliable.

### Structured Concurrency

With fibers, we can have hundreds of thousands and even millions of fibers that are started and working together. So we can reach a very massive concurrency with fibers. Now how can we manage all these fibers? Some of them are top-level fibers and some others are forked and become children of their parents. How can we manage their scopes, how to keep track of all fibers, and prevent them to leak? What happens to the execution of a child fiber if its parent execution is interrupted? The child fibers should be scoped to their parent fibers. We need a way to manage these scopes automatically. This is where structured concurrency shines.

> _**Important**:_
>
> It's worth mentioning that in the ZIO model, all code runs on fibers. There is no such thing as code that is executed outside of fibers. When we create a main function in ZIO that returns an effect, then even if we don't explicitly fork a fiber, the effect will be executed on what is called the main fiber. It's a top-level fiber.
>
>It's just like if we have a main function in Java then that main function will execute on the main thread. There is no code in Java that does not execute on a thread. All code executes on a thread even if you didn't create a thread.

ZIO provides structured concurrency. The way ZIO's structured concurrency works is that **the child fibers are scoped to their parent fibers** which means that **when the parent effect finishes execution, then all childs' effects will be automatically interrupted**. So when we fork, and we get back a fiber, the fiber's lifetime is bound to the parent fiber that forked it. It is almost impossible to leak fibers because child fibers are guaranteed to complete before their parents.

The structured concurrency gives us a way to reason about fiber lifespans. We can statically reason about the lifetimes of children fibers just by looking at our code. We don't need to insert complicated logic to keep track of all the child fibers and manually shut them down.

The rest of this page explains each way of forking a child fiber, and how the child's lifetime follows from it, in [Lifetime of Child Fibers](#lifetime-of-child-fibers).

## FiberId

`FiberId` is the identity of a Fiber, described by a globally unique sequence number and the time when it began life:
  * `id` — unique monotonically increasing sequence number `0,1,2,...`, derived from an atomic counter
  * `startTimeMillis` — the time the fiber started, in milliseconds since the epoch, taken from `java.lang.System.currentTimeMillis`
  * `location` — the location (`Trace`) the fiber was forked from

`FiberId` has three cases:

  * `FiberId.Runtime(id, startTimeMillis, location)` — the identity of one runtime fiber
  * `FiberId.None` — the identity of no fiber, as used by fibers made from a value
  * `FiberId.Composite(left, right)` — two identities combined, as made by `<>` and `combine`

## Fiber.Status

`Fiber.Status` describes the current status of a Fiber.

Each fiber can be in one of the following status:

- Done
- Running
- Suspended

In the following example, we are going to `await` on a never-ending fiber and determine the id of that fiber, which we are blocking on:

```scala mdoc:silent
import zio._

for {
  f1 <- ZIO.never.fork
  f2 <- f1.await.fork
  blockingOn <- f2.status
    .collect(()) { case Fiber.Status.Suspended(_, _, blockingOn) =>
      blockingOn
    }
    .eventually
} yield (assert(blockingOn == f1.id))
```


## Creating and Joining Fibers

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

## Lifetime of Child Fibers

When we fork fibers, depending on how we fork them we can have four different lifetime strategies for the child fibers:

1. **Fork With Automatic Supervision**— If we use the ordinary `ZIO#fork` operation, the child fiber will be automatically supervised by the parent fiber. The lifetime child fibers are tied to the lifetime of their parent fiber. This means that these fibers will be terminated either when they end naturally, or when their parent fiber is terminated.
3. **Fork in Global Scope (Daemon)**— Sometimes we want to run long-running background fibers that aren't tied to their parent fiber, and also we want to fork them in a global scope. Any fiber that is forked in global scope will become daemon fiber. This can be achieved by using the `ZIO#forkDaemon` operator. As these fibers have no parent, they are not supervised, and they will be terminated when they end naturally, or when our application is terminated.
4. **Fork in Local Scope**— Sometimes, we want to run a background fiber that isn't tied to its parent fiber, but we want to live that fiber in the local scope. We can fork fibers in the local scope by using `ZIO#forkScoped`. Such fibers can outlive their parent fiber (so they are not supervised by their parents), and they will be terminated when their life end or their local scope is closed.
5. **Fork in Specific Scope**— This is similar to the previous strategy, but we can have more fine-grained control over the lifetime of the child fiber by forking it in a specific scope. We can do this by using the `ZIO#forkIn` operator.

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
The second and third strategies are required to work with the `Scope` data type. A contextual data type that describes a resource's lifetime, in this case, the fiber's lifetime. To learn more about `Scope` we have a [separate section](../resource/scope.md) on it.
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

Using `ZIO#forkDaemon` we can create a daemon fiber from a `ZIO` effect. Its lifetime is tied to the global scope. So if the parent fiber terminates, the daemon fiber will not be terminated. It will only will be terminated when the global scope is closed, or its life end naturaly.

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

If we run the above program, we will see the following output which shows that while the lifetime of the `foo` fiber ends after 3 seconds, the daemon fiber (`bar`) is still running until the global scope is closed:

```
Foo: started!
Bar: still running!
Bar: still running!
Bar: still running!
Foo: finished!
Bar: still running!
Bar: still running!
```

Even if we interrupt the `foo` fiber, the daemon fiber (`foo`) will not be interrupted:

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

## Background Processes and Layers

Sometimes, we want to create a layer that has a background process attached to the global scope. For example, think of a Kafka layer that has a background process that is constantly reading/writing messages from/to Kafka topics. In such situations, we can create a layer from such a background process.

In the following example, even though we have provided the `layer` locally to one part of our application, the background process inside the layer is still running in the global scope:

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
int layer provided
Still running ...
Still running ...
Still running ...
Still running ...
Still running ...
```

## Operations

### fork and join
Whenever we need to start a fiber, we have to `fork` an effect to get a new fiber. This is similar to the `start` method on Java thread or submitting a new thread to the thread pool in Java, it is the same idea. Also, joining is a way of waiting for that fiber to compute its value. We are going to wait until it's done and receive its result.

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

In the following example, we create a separate fiber to output a delayed print message and then wait for that fiber to succeed with a value:

```scala mdoc:silent
import zio._
import zio.Console._
for {
  fiber <- (ZIO.sleep(3.seconds) *>
    printLine("Hello, after 3 second") *>
    ZIO.succeed(10)).fork
  _ <- printLine(s"Hello, World!")
  res <- fiber.join
  _ <- printLine(s"Our fiber succeeded with $res")
} yield ()
```

### interrupt
Whenever we want to get rid of our fiber, we can simply call `interrupt` on that. The interrupt operation does not resume until the fiber has completed or has been interrupted and all its finalizers have been run. These precise semantics allow construction of programs that do not leak resources.

### await
To inspect whether our fiber succeeded or failed, we can call `await` on that fiber. This call will wait for that fiber to terminate, and it will give us back the fiber's value as an `Exit`. That exit value could be failure or success:

```scala mdoc:silent
import zio.Console._

for {
  b <- Random.nextBoolean
  fiber <- (if (b) ZIO.succeed(10) else ZIO.fail("The boolean was not true")).fork
  exitValue <- fiber.await
  _ <- exitValue match {
    case Exit.Success(value) => printLine(s"Fiber succeeded with $value")
    case Exit.Failure(cause) => printLine(s"Fiber failed")
  }
} yield ()
```

`await` is similar to `join`, but they react differently to errors and interruption: `await` always succeeds with `Exit` information, even if the fiber fails or is interrupted. In contrast to that, `join` on a fiber that fails will itself fail with the same error as the fiber, and `join` on a fiber that is interrupted will itself become interrupted.

### Parallelism
To execute actions in parallel, the `zipPar` method can be used:

```scala mdoc:invisible
case class Matrix()
def computeInverse(m: Matrix): UIO[Matrix] = ZIO.succeed(m)
def applyMatrices(m1: Matrix, m2: Matrix, m3: Matrix): UIO[Matrix] = ZIO.succeed(m1)
```

```scala mdoc:silent
def bigCompute(m1: Matrix, m2: Matrix, v: Matrix): UIO[Matrix] =
  for {
    t <- computeInverse(m1).zipPar(computeInverse(m2))
    (i1, i2) = t
    r <- applyMatrices(i1, i2, v)
  } yield r
```

The `zipPar` combinator has resource-safe semantics. If one computation fails, the other computation will be interrupted, to prevent wasting resources.

### Racing

Two actions can be *raced*, which means they will be executed in parallel, and the value of the first action that completes successfully will be returned.

```scala
fib(100) race fib(200)
```

The `race` combinator is resource-safe, which means that if one of the two actions returns a value, the other one will be interrupted, to prevent wasting resources.

The `race` combinator is a specialization of a much-more powerful combinator called `raceWith`, which allows executing user-defined logic when the first of two actions completes.

On the JVM, fibers will use threads, but will not consume *unlimited* threads. Instead, fibers yield cooperatively during periods of high-contention.

```scala mdoc:silent
def fib(n: Int): UIO[Int] =
  if (n <= 1) {
    ZIO.succeed(1)
  } else {
    for {
      fiber1 <- fib(n - 2).fork
      fiber2 <- fib(n - 1).fork
      v2     <- fiber2.join
      v1     <- fiber1.join
    } yield v1 + v2
  }
```

### Working With Many Fibers

When we fork a group of fibers ourselves, the companion object of `Fiber` handles them as one. `Fiber.joinAll` joins them all and fails if any of them fails, `Fiber.awaitAll` waits for all of them without failing, `Fiber.interruptAll` interrupts them all, and `Fiber.collectAll` turns them into one fiber whose result is the collection of their results. `ZIO.forkAll` forks a collection of effects and returns that combined fiber directly:

```scala mdoc:compile-only
import zio._

def download(url: String): Task[String] = ZIO.succeed(s"content of $url")

val urls = List("a.example.com", "b.example.com", "c.example.com")

val all: Task[List[String]] =
  for {
    fiber    <- ZIO.forkAll(urls.map(download))
    contents <- fiber.join
  } yield contents

val fireAndWait: UIO[Unit] =
  ZIO.foreach(urls)(url => download(url).fork).flatMap(Fiber.awaitAll(_))
```

A fiber can also be continued by another one. `Fiber#mapFiber` takes a function from the result of the fiber to a new fiber, and returns that new fiber once the first one has finished.

### Dumping Fibers

To see what all fibers of an application are doing, for example when it hangs, `Fiber.dumpAll` prints a dump of every fiber to the standard error of the console: its id, status, and the trace of where it is suspended. `Fiber.dumpAllWith` passes each `Fiber.Dump` to a function instead, so we can log the dumps. Both start from `Fiber.roots`, the fibers with no parent such as the main fiber and the fibers started with `ZIO#forkDaemon`, which the runtime records while the `FiberRoots` runtime flag is enabled (it is by default):

```scala mdoc:compile-only
import zio._

val dumpOnDemand: ZIO[Any, Nothing, Unit] =
  Fiber.dumpAllWith(dump => dump.prettyPrint.flatMap(text => ZIO.logInfo(text)))
```

### The Current Fiber

Code that is not a ZIO effect, such as a callback from a Java library, sometimes needs to know which fiber is running it. `Fiber.currentFiber()` returns that fiber, or `None`. It needs an implicit `Unsafe`, and it returns `None` unless the `CurrentFiber` runtime flag is enabled with `Runtime.enableCurrentFiber`, because storing the fiber in a `ThreadLocal` on every step has a cost.

## Error Model
The `ZIO` error model is simple, consistent, permits both typed errors and termination, and does not violate any laws in the `Functor` hierarchy.

A `ZIO[R, E, A]` value may only raise errors of type `E`. These errors are recoverable by using the `either` method.  The resulting effect cannot fail, because the failure case has been exposed as part of the `Either` success case.  

```scala mdoc:silent
val error: Task[String] = ZIO.fail(new RuntimeException("Some Error"))
val errorEither: ZIO[Any, Nothing, Either[Throwable, String]] = error.either
```

Separately from errors of type `E`, a fiber may be terminated for the following reasons:

* **The fiber self-terminated or was interrupted by another fiber**. On the JVM, the main fiber of a `ZIOApp` is interrupted when the process receives a shutdown signal such as SIGINT; see [Graceful Shutdown Timeout](../core/zioapp.md#graceful-shutdown-timeout).

* **The fiber failed to handle some error of type `E`**. This can happen only when an `ZIO.fail` is not handled. For values of type `UIO[A]`, this type of failure is impossible.

* **The fiber has a defect that leads to a non-recoverable error**. There are only two ways this can happen:

     1. A partial function is passed to a higher-order function such as `map` or `flatMap`. For example, `io.map(_ => throw e)`, or `io.flatMap(a => throw e)`. The solution to this problem is to not to pass impure functions to purely functional libraries like ZIO, because doing so leads to violations of laws and destruction of equational reasoning.
     2. Error-throwing code was embedded into some value via `ZIO.succeed`, etc. For importing partial effects into `ZIO`, the proper solution is to use a method such as `ZIO.attempt`, which safely translates exceptions into values.

When a fiber ends, its `Exit` value holds the full `Cause` of any failure: `Fiber#await` returns that `Exit`, and `Fiber#join` fails with the same `Cause`. When the failure is anything other than an interruption, the runtime also logs it, at the debug level by default; `Runtime.setUnhandledErrorLogLevel` changes the level. A [`Supervisor`](../observability/supervisor.md) added with `ZIO#supervised` or `Runtime.addSupervisor` receives the same `Exit` through `Supervisor#onEnd`, so it can observe how the fiber ended, for example to record the failure, but it cannot restart the fiber.

A fiber cannot stop an interruption that comes from outside, from another fiber. All finalizers are run during termination, even when some finalizers throw non-recoverable errors, and a defect thrown by a finalizer is added to the fiber's `Cause`.

There are no circumstances in which any errors will be "lost", which makes the `ZIO` error model more diagnostic-friendly than the `try`/`catch`/`finally` construct that is baked into both Scala and Java, which can easily lose errors.

## Fiber Interruption

In Java, a thread can be interrupted via `Thread#interrupt` from another thread, but it may refuse the interruption request and continue processing. Unlike Java, in ZIO an interrupt is never lost: it takes effect as soon as the target fiber leaves any uninterruptible region, and `Fiber#interrupt` returns once the target's finalizers have run.

When working with ZIO fibers, we should consider these notes about fiber interruptions:

### Interruptible/Uninterruptible Regions

All fibers are interruptible by default. To make an effect uninterruptible we can use `ZIO#uninterruptible` or `ZIO.uninterruptible`; `ZIO#interruptible` and `ZIO.interruptible` do the reverse and make an uninterruptible effect interruptible.

```scala mdoc:silent:nest
for {
  fiber <- Clock.currentDateTime
    .flatMap(time => printLine(time))
    .schedule(Schedule.fixed(1.seconds))
    .uninterruptible
    .fork
  _     <- fiber.interrupt // Runtime stuck here and does not go further
} yield ()
```

Note that there is no way to stop interruption. We can only delay it, by making an effect uninterruptible. An interrupt that arrives while a fiber is inside an uninterruptible region is recorded rather than discarded, and it is delivered at the moment the region ends — which also means that an uninterruptible region around an effect that never completes defers the interrupt forever, as in the example above. See [Interruptible and Uninterruptible Regions](../interruption/interruptible-regions.md) for how to bound such a region with `ZIO.uninterruptibleMask` and `restore`.

### Fiber Finalization on Interruption

When a fiber has done its work or has been interrupted, the finalizer of that fiber is guaranteed to be executed:

```scala mdoc:silent:nest
for {
  fiber <- printLine("Working on the first job")
    .schedule(Schedule.fixed(1.seconds))
    .ensuring {
      (printLine(
        "Finalizing or releasing a resource that is time-consuming"
      ) *> ZIO.sleep(7.seconds)).orDie
    }
    .fork
  _     <- fiber.interrupt.delay(4.seconds)
  _     <- printLine(
          "Starting another task when the interruption of the previous task finished"
        )
} yield ()
```

In the above example, the release action takes some time for freeing up resources. So it slows down the call to `interrupt` the fiber.

### Fast Interruption

As we saw in the previous section, the ZIO runtime gets stuck on interruption until the fiber's finalizer finishes its job. We can prevent this behavior by using `ZIO#disconnect` or `Fiber#interruptFork` which perform fiber's interruption in the background or in separate daemon fiber:

Let's try the `Fiber#interruptFork`:

```scala mdoc:silent:nest
for {
  fiber <- printLine("Working on the first job")
    .schedule(Schedule.fixed(1.seconds))
    .ensuring {
      (printLine(
        "Finalizing or releasing a resource that is time-consuming"
      ) *> ZIO.sleep(7.seconds)).orDie
    }
    .fork
  _ <- fiber.interruptFork.delay(4.seconds) // fast interruption
  _ <- printLine(
    "Starting another task while interruption of the previous fiber happening in the background"
  )
} yield ()
```

### Interrupting Blocking Operations

`ZIO.attemptBlocking` is interruptible by default, but its interruption will not translate to JVM thread interruption. Instead, we can use `ZIO.attemptBlockingInterrupt` to translate the ZIO interruption of that effect into JVM thread interruption. For details and examples on interrupting blocking operations see [Interrupting Blocking Operations](../interruption/blocking-operations.md); the [ZIO data type](../core/zio/zio.md#blocking-synchronous-side-effects) page documents the blocking constructors themselves.

### Automatic Interruption

If we never _cancel_ a running effect explicitly, ZIO performs **automatic interruption** for several reasons:

1. **Structured Concurrency** — If a parent fiber terminates, then by default, all child fibers are interrupted, and they cannot outlive their parent. We can prevent this behavior by using `ZIO#forkDaemon`, `ZIO#forkScoped` or `ZIO#forkIn` instead of `ZIO#fork`.

2. **Parallelism** — If one effect fails during the execution of many effects in parallel, the others will be canceled. Examples include `foreachPar`, `zipPar`, and all other parallel operators.

3. **Timeouts** — If a running effect with a `timeout` has not been completed in the specified amount of time, then the execution is canceled.

4. **Racing** — The loser of a `race`, if still running, is canceled.

### Joining an Interrupted Fiber

Joining an interrupted fiber fails our fiber with the same interruption cause. Unlike an interruption that comes from outside, this is an ordinary failure, so `ZIO#catchAllCause` can recover from it. If we do not recover, our fiber fails and its finalizers run. So, **ZIO's concurrency model respects brackets even when we _join_ an interrupted fiber**:

```scala mdoc:silent:nest
val myApp =
  (
    for {
      fiber <- printLine("Running a job").delay(1.seconds).forever.fork
      _     <- fiber.interrupt.delay(3.seconds)
      _     <- fiber.join // Joining an interrupted fiber
    } yield ()
  ).ensuring(
    printLine(
      "This finalizer will be executed without occurring any deadlock"
    ).orDie
  )
```

A fiber that fails because it joined an interrupted fiber will properly finalize; this is a distinction between ZIO and the other effect systems, which _deadlock_ the joining fiber.

## Thread Shifting - JVM
A fiber is not tied to one thread. The runtime runs fibers on an executor, by default a thread pool that all fibers share, and a fiber may continue on a different thread each time it resumes.

A running fiber keeps its thread until it suspends, for example in `ZIO.sleep`, `Promise#await` or an asynchronous effect that waits for a callback, or until it has run a fixed number of steps. At that point the runtime makes it yield, so that other fibers get a turn on the thread; `ZIO.yieldNow` yields at a point of our choosing. When a suspended fiber resumes, for example because the callback of an asynchronous effect was invoked, the runtime submits it to its executor again: the fiber does not continue on the thread that invoked the callback.

`ZIO#onExecutor` and `ZIO.blocking` run part of an effect on another executor. When that part ends, the fiber shifts back to the enclosing executor at its next yield, or at once when the `EagerShiftBack` runtime flag is enabled. The [Runtime](../core/runtime.md#executors) page covers executors, the [runtime flags](../core/runtime.md#runtime-flags) that control yielding, and how to [run fibers on virtual threads](../core/runtime.md#enabling-virtual-threads).

## Types of Workloads
Let's discuss the types of workloads that a fiber can handle. There are three types of them:
1. **CPU Work/Pure CPU Bound** is a workload that exploits the processing power of a CPU for pure computations of a huge chunk of work, e.g. complex numerical computations.
4. **Blocking I/O** is a workload that goes beyond pure computation by doing communication in a blocking fashion. For example, waiting for a certain amount of time to elapse or waiting for an external event to happen are blocking I/O operations.
5. **Asynchronous I/O** is a workload that goes beyond pure computation by doing communication asynchronously, e.g. registering a callback for a specific event.

### CPU Work
What we refer to as CPU Work is pure computational firepower without involving any interaction and communication with the outside world. It doesn't involve any I/O operation. It's a pure computation. By I/O, we mean anything that involves reading from and writing to an external resource such as a file or a socket or web API, or anything that would be characterized as I/O. 

Fibers are designed to be **cooperative** which means that **they will yield to each other as required to preserve some level of fairness**. If we have a fiber that is doing CPU Work which passes through one or more ZIO operations such as `flatMap` or `map`, as long as there exists a touchpoint where the ZIO runtime system can sort of keep a tab on that ongoing CPU Work then that fiber will yield to other fibers. These touchpoints allow many fibers who are doing CPU Work to end up sharing the same thread.

What if though, we have a CPU Work operation that takes a really long time to run? Let's say 30 seconds it does pure CPU Work very computationally intensive? What happens if we take that single gigantic function and put that into a `ZIO#attempt`? In that case there is no way for the ZIO Runtime to force that fiber to yield to other fibers. In this situation, the ZIO Runtime cannot preserve some level of fairness, and that single big CPU operation monopolizes the underlying thread. It is not a good practice to monopolize the underlying thread.

ZIO has a special thread pool that can be used to do these computations. That's the **blocking thread pool**. The `ZIO#blocking` operator and its variants (see [here](../core/zio/zio.md#blocking-synchronous-side-effects)) can be used to run a big CPU Work on a dedicated thread. So, it doesn't interfere with all the other work that is going on simultaneously in the ZIO Runtime system.

If a CPU Work doesn't yield quickly, then that is going to monopolize a thread. So how can we determine that our CPU Work can yield quickly or not? 
- If that overall CPU Work composes many ZIO operations, then due to the composition of ZIO operations, it has a chance to yield quickly to other fibers and doesn't monopolize a thread.
- If that CPU work doesn't compose any ZIO operations, or we lift that from a legacy library, then the ZIO Runtime doesn't have any chance of yielding quickly to other fibers. So this fiber is going to monopolize the underlying thread.

The best practice is to run those huge CPU Work on a dedicated thread pool, by lifting them with `ZIO#blocking`.

:::note

So as a rule of thumb, when we have a huge CPU Work that is not chunked with built-in ZIO operations, and thus going to monopolize the underlying thread, we should run that on a dedicated thread pool that is designed to perform CPU-driven tasks.
:::

### Blocking I/O
Inside Java, there are many methods that will put our thread to sleep. For example, if we call `read` on a socket and there is nothing to read right now because not enough bytes have been read from the other side over the TCP/IP protocol, then that will put our thread to sleep. 

Most of the I/O operations and certainly all the classic I/O operations like `InputStream` and `OutputStream` are utilizing a locking mechanism that will `park` a thread. When we `write` to `OutputStream`, this method will `park` the thread and `wait` until the data has actually been written to file. It is the same way for `read` and similar blocking operations. Anytime we use a `lock`, anything in `java.util.concurrent.locks`, all those locks use this mechanism. All these operations are called blocking because they `park` the thread that is doing the work, and the thread that's doing the work goes to sleep.

:::note
What we refer to as blocking I/O is not necessarily just an I/O operation. Remember every time we use a `lock` we are also `park`ing a thread. It goes to `sleep`, and it has to be woken up again. We refer to this entire class of operations as **blocking I/O**.
:::

There are multiple types of overhead associated with parking a thread:

1. When we `park` a thread then that thread is still consuming resources, it's still obviously consuming stack resources, the heap, and all metadata associated with the underlying thread in the JVM.

2. Since every JVM thread corresponds to an operating system level thread, there's a large amount of overhead even inside the operating system. Every thread has a pre-allocated stack size so that memory is reserved even if that thread is not doing any work. That memory is sort of reserved for the thread, and we cannot touch it. 

3. Besides, the actual process of putting a thread to sleep and then later waking it up again is computationally intensive. It slows down our computations.

This is why it has become a sort of best practice and part of the architectural pattern of reactive applications to design what is called **non-blocking application**. Non-blocking is synonymous with asynchronous. Non-blocking and asynchronous and to some degree even reactive, they're all trying to get at something which is what we want: scalable applications.

Scalable applications cannot afford to have thousands of threads just sitting around doing nothing and just consuming work and taking a long time to wake up again. We cannot do blocking I/O in scalable applications. It is considered an anti-pattern because it is not efficient. That is not a way to build scalable applications, but nonetheless, we have to support that use case.

Today, we have lots of common Java libraries that use blocking constructs, like `InputStream` and `OutputStream`, and `Reader` and `Writer`. Also, the JDBC is entirely blocking. The only way of doing database I/O in Java is blocking. So obviously, we have to do blocking I/O. We can do blocking I/O from a fiber. So is it best practice? No, it should be avoided whenever possible, but the reality is we have to do blocking I/O. 

Whenever we lift a blocking I/O operation into ZIO, the ZIO Runtime is executing a fiber that is doing blocking I/O. The underlying thread will be parked, and it has to be woken up later. It doesn't have any ability to avoid this. It can't stop an underlying thread from being parked. That's just the way these APIs are designed. So, we have to block. There's no way around that. That fiber will be monopolizing the underneath thread and therefore that thread is not available for performing all the work of the other fibers in the system. So that can be a bottleneck point in our application. 

And again, the solution to this problem is the same as the solution to the first class of problems, the CPU Work. The solution is to run this action **using the blocking thread pool** in ZIO which will ensure that this blocking code executes on its dedicated thread pool. **So it doesn't interfere or compete with the threads that are used for doing the bulk of work in your application**. So basically ZIO's philosophy is that if we _have_ to do CPU Work or blocking synchronous work that's ok we can do that. Just we need to do it in the right place. So it doesn't interfere with our primary thread pool.

ZIO has one primary built-in fixed thread pool. This sort of workhorse thread pool is designed to be used for the majority of our application requirements. It has a certain number of threads in it and that stays constant over the lifetime of our application.

Why is that the case? Well because for the majority of workloads in our applications, it does not actually help things to create more threads than the number of CPU cores. If we have eight cores, it does not accelerate any sort of processing to create more than eight threads. Because at the end of the day our hardware is only capable of running eight things at the same time. 

If we create a thousand threads on a system that can only run eight of them in parallel at a time, then what does the operating system do? As we have not enough CPU cores, the operating system starts giving a little slice of the eight cores to all these threads by switching between them over and over again.

The overhead for context switching between threads is significant. The CPU has to load in new registers, refill all its caches, it has to go through all these crazy complex processes that interfere with its main job to get stuff done. There's significant overhead associated with that. As a result, it's not going to be very efficient. We are going to waste a lot of our time and resources just switching back and forth between all these threads, that would kill our application.

So for that reason, ZIO's default thread pool is fixed with a number of threads equal to the number of CPU cores. That is the best practice. That means that no matter how much work we create if we create a hundred thousand fibers, they will still run on a fixed number of threads.

Let's say we do blocking I/O on the main ZIO thread pool, so we have got eight threads all sitting and parked on a socket read. What happens to all the other 100000 fibers in our system? They line up in a queue waiting for their chance to run. That's not ideal. That's why we should take these effects that either do blocking I/O, or they do big CPU Work that's not chunked and run them using ZIO's blocking thread pool which will give us a dedicated thread. 

That dedicated thread is not efficient, but again, sometimes we have to interact with legacy code and legacy code is full of blocking code. We just need to be able to handle that gracefully and ZIO does that using the blocking thread pool.

### Asynchronous I/O
The third category is asynchronous I/O, and we refer to it as Async Work. Async Work is code that whenever it runs into something that it needs to wait on, instead of blocking and parking the thread, it registers a callback, and returns immediately.

It allows us to register a callback and when that result is available then our callback will be invoked. Callbacks are the fundamental way in which code on the JVM waits without blocking a thread. Since Java 21, the JVM also has virtual threads, lightweight threads that the JVM schedules itself; on Java 21 and later, ZIO can run fibers on them, as described in [Enabling Virtual Threads](../core/runtime.md#enabling-virtual-threads).

Callbacks have the pro that they don't wait for CPU. Instead of waiting to read the next chunk from a socket or instead of waiting to acquire a lock, all we have to do is call it and give it a callback. It doesn't need to do anything else. It can return control to the thread pool and then later on when that data has been read from the socket or when that lock has been acquired or when that amount of time has elapsed if we're sleeping for a certain amount of time, then our callback can be invoked. 

It has the potential to be extraordinarily efficient. The drawback of callbacks is they are not so pretty and fun to work with. They don't compose well with `try` / `finally` constructs. Error handling is really terrible, we have to do error propagation on our own. So that is what gave rise to data types like `Future` which eliminates the need for callbacks. By using `Future`s we can wrap callback-based APIs and get the benefits of async but without the callbacks. Also, it supports for-comprehension, so we can structure our code as a nice linear sequence. 

Similarly, in ZIO we never see a callback with ZIO, but fundamentally everything boils down to asynchronous operations on the JVM in a callback fashion. Callback base code is obscenely efficient, but it is extraordinarily painful to deal with directly. Data types like `Future` and `ZIO` allow us to avoid even seeing a callback in our code. 

With ZIO, we do not have to think about callbacks, unless sometimes, when we need to integrate with legacy code. ZIO has an appropriate constructor to turn that ugly callback-based API into a ZIO effect. It is the `async` constructor.

Most of the ZIO operations that one would expect to be blocking do actually not block the underlying thread, but they offer blocking semantics managed by ZIO. For example, every time we see something like `ZIO.sleep` or when we take something from a queue (`queue.take`) or offer something to a queue (`queue.offer`) or if we acquire a permit from a semaphore (`semaphore.withPermit`) and so forth, we are just blocking semantically without actually blocking an underlying thread. If we use the corresponding methods in Java, like `Thread.sleep` or any of its `lock` machinery, then those methods are going to block a thread. So this is why we say that ZIO is 100% non-blocking, while Java threads are not.

All of the pieces of machinery that ZIO gives us are 100% asynchronous and non-blocking. As they don't block and monopolize the thread, all of the async work is executed on the primary thread pool in ZIO.

## See Also

- **[The Differ Data Type](../../guides/compositional-fiberref-updates-with-differ.md)** — Learn how `Differ[Value, Patch]` enables ZIO's runtime to merge concurrent fiber updates on `FiberRef` in a compositional way; understanding how `combine` is called at fiber join time deepens intuition about the fiber lifecycle.
- [Migrate from Cats Effect to ZIO](../../guides/migrate/from-cats-effect.md) — contrasts cats-effect `fiber.cancel` with ZIO `fiber.interrupt` and explains why every ZIO fiber is interruptible by default.
