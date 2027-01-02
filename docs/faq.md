---
id: "faq"
slug: "faq"
title: "Frequently Answered Questions (FAQ)"
sidebar_label: "FAQ"
description: "Answers to common ZIO questions: encoding contextual values like UserId and CorrelationId, the Z prefix convention, and troubleshooting threads, timeouts, parallelism, hangs and effects that never run."
keywords:
  - "Contextual Value Encoding"
  - "ZIO Environment Pattern"
  - "FiberRef Pattern"
  - "Parameter Design Strategies"
  - "Type Signature Design"
  - "Z Prefix Convention"
  - "Troubleshooting"
  - "Timeout Not Working"
  - "Program Hangs"
---

In this page we are going to answer general questions related to the ZIO project.

## Where should we encode contextual values like `UserId`, `CorrelationId` in my ZIO application?

1. Should we put `CorrelationId` and `UserId` as well into a `FiberLocal`?
2. Should our effects be something like `val someEffect: ZIO[CorrelationId & UserId, ErrorType, A]`?
3. Should we keep writing our effects with explicit params as `def someEffect(c: CorrelationId, u: UserId, params...): ZIO[Any, ErrorType, A]`?
4. Should we put these context parameters as implicits, like `def someEffect(params..)(implicit c: CorrelationId, u: UserId): ZIO[Any, ErrorType, A]`?

Before answering these question, make sure you have read the [ZIO Environment Use-cases](reference/contextual/zio-environment-use-cases.md) section.

Now, let's go into this in a little more detail. We have some workflow, `someEffect` that conceptually requires both a `CorrelationId` and a `UserId` to be run. Let's consider any of these solutions in turn.

### Solution 1: Explicit Parameters

The simplest way to model this dependency is just as function parameters:

```scala
def someEffect(userId: UserId, correlationId: CorrelationId, ...): ZIO[Any, ErrorType, A] =
  ???
```

This is a fine starting point. Functions that take arguments are about as simple as you can get. However, there are two main issues with this.

First, it can just become a lot of boilerplate. The signature above looks potentially okay on its own, but if it is being called by some other function which in turn is being called by some other function it can become a lot of boilerplate very fast which is why people turn to all of these alternatives. I don't think there is a hard and fast rule for when it gets to be "too much" boilerplate but if you are unsure I think a good practice can be to use explicit parameters until you "feel the pain" and then you can refactor to one of the alternatives discussed below.

The second problem with this approach is that someEffect is a method and not a first class value, which can limit our ability to work with it in some cases. But typically the boilerplate is the overwhelming problem that leads people to move away from this approach.

### Solution 2: Implicit Parameters

The second alternative you highlight is to make these parameters implicit.

```scala
def someEffect(...)(implicit userId: UserId, correlationId: CorrelationId): ZIO[Any, ErrorType, A] =
  ???
```

This addresses the boilerplate problem with explicit parameters by allowing us to pass them implicitly. We would basically never recommend this solution.

To reason about implicit values in a principled way we want them to be "coherent" which means there is only one implicit value corresponding to any type within our entire program. For example, there is only one Associative instance for String if we are using functional abstractions, or there is only one `JsonEncoder` instance for Person.

If this requirement is not satisfied we get into anti-patterns like an `implicit ExecutionContext`, where changing our imports or moving a block of code can change which thread pool we run on.

By definition, contextual values like this never satisfy this coherence requirement because there are lots of different `CorrelationId` and `UserId` values in our program. We need to pass them around explicitly or implicitly precisely because there are different ones.

So while there are some cases where there might be different alternatives we want to consider this one I think we can rule out.

### Solution 3 and 4: Environment and FiberRefs

The final two alternatives are modeling these contextual values as part of the ZIO Environment or as [`FiberRef`](reference/fiber/fiber-local-state/fiberref.md) values.

If we model both of these requirements as part of the environment our method signature would look like this:

```scala
def someEffect(...): ZIO[UserId & CorrelationId, ErrorType, A] =
  ???
```

If we model them as `FiberRef` values we would define `FiberRef` values that described both the `UserId` and the `CorrelationId`:

```scala
val currentUserId: FiberRef[UserId] = ???
val currentCorrelationId: FiberRef[CorrelationId] = ???

def someEffect(...): ZIO[Any, ErrorType, A] =
  ???
```

Both of these approaches are similar in that they allow us to avoid the boilerplate associated with passing around the `UserId` and the `CorrelationId`, they allow us to treat `someEffect` as a value, and they allow us to locally modify the current value of the `UserId` and `CorrelationId`.

The main difference between these two approaches is that with the ZIO Environment we reflect the fact that `someEffect` needs a `CorrelationId` and a `UserId` in the type signature, whereas when we use a `FiberRef` this requirement is not reflected in the type signature.

Including these requirements in our type signature can be both an advantage and a disadvantage. The advantage is that we make explicit that `someEffect` requires this contextual information, and we cannot even run `someEffect` without providing it. The disadvantage is that we have to include these requirements in the type signatures of all of our workflows, which can "bubble up" through many method signatures and arguably exposes an implementation detail.

So the question I would ask here, going back to our original answer, is whether including these requirements in your type signature is helpful for you to reason about your program. Some related questions you might ask yourself are "Would it make sense to run the workflow if a requirement were not provided?" and "Is there a sensible default value of this requirement"?

Applying these to the CorrelationId and UserId we would be tempted to not include the `CorrelationId` in the environment. It may depend what we are doing with it but it seems like the `CorrelationId` is a low level implementation detail associated with logging that we do not need cluttering up our method signatures. There seems to be a very sensible default `CorrelationId` of None indicating that there is no `CorrelationId` associated with whatever we are doing and we can still run our program without having a `CorrelationId`, our logs will just not be as helpful as they otherwise would be which we can see and correct.

On the other hand for `UserId` we could easily see coming to the opposite conclusion. If `UserId` is supposed to tell us which user we are supposed to look up in a database or whether we are supposed to be able to look up certain information at all then we may not even be able to run `someEffect` without having a `UserId`. Of course we could just fail at runtime but failing at runtime is much more severe than just logging less precisely and normally we want to use the type system to convert runtime failures to compile time failures. So this seems like it might be a great case for using the ZIO environment.

## In ZIO ecosystem, there are lots of data types which they have `Z` prefix in their names. What this prefix stands for? Does it mean, that data type is effectual?

No, it doesn't denote that the data type is effectual. Instead, the `Z` prefix is used for two purposes:

1. **Polymorphic Version of Another Data Type** — The `Z` prefix indicates a more polymorphic version of another data type, not a data type that is effectual. So for example `IO` and `ZIO` are equally effectual but `ZIO` is more polymorphic because it has the additional type parameter `R`.

2. **Term Disambiguation** — There are some cases where the `Z` prefix is used to disambiguate a term that might otherwise be too common and create risk of name conflicts (e.g. `ZPool`).

This convention is true across all ZIO ecosystem. For example, in ZIO Prelude, the `ZValidation` is a more general version of `Validation` that is polymorphic in the log type. `ZSet` is a more polymorphic version of a _Set_ that is polymorphic in the measure type. `ZPure` is more polymorphic than its type aliases in several ways as represented by its different type parameters and also serves to disambiguate it as _Pure_ which is too general.

## What is the relationship between ZIO and Effect (the TypeScript library)?

[Effect](https://effect.website/) is a TypeScript library for building synchronous and asynchronous programs with typed errors, dependency injection, and structured concurrency. It is not a fork or a direct port of ZIO's codebase, but ZIO is its main source of inspiration: Effect's creator, Michael Arnaldi, had used and extended `fp-ts` in production with patterns borrowed from ZIO before starting the library that became Effect. Effect's fiber model, typeclass design, and module naming draw heavily on ZIO and [ZIO Prelude](https://github.com/zio/zio-prelude).

The two libraries target different languages and evolved independently, so there is no shared code or release process between them. In February 2023, `fp-ts` — a popular functional programming library for TypeScript — officially merged into the Effect organization, with its author joining the Effect team; Effect is now considered its spiritual successor.

In short, ZIO and Effect are sister projects: the same core ideas (typed effects, fibers, layers, structured concurrency) implemented independently in Scala and TypeScript.

## Troubleshooting

The questions below are surprises that people often hit when they start with ZIO. Each answer gives the cause and a short fix, and links to the page that explains the topic in full.

### Why Did My Effect Run on a Different Thread?

A fiber is not tied to a thread. The runtime runs it on one of the worker threads of the default executor, and when the fiber suspends or yields, it can continue on another worker. `ZIO.attemptBlocking` and `ZIO.blocking` run their code on the blocking executor, and the fiber returns to the default executor at its next yield. State that must follow a fiber belongs in a `FiberRef`, not in a `ThreadLocal`. To print the thread of each step:

```scala mdoc:compile-only
import zio._

val threadName: UIO[String] = ZIO.succeed(Thread.currentThread().getName)

val program: ZIO[Any, Throwable, Unit] =
  for {
    first  <- threadName
    _      <- ZIO.sleep(10.millis)
    second <- threadName
    inside <- ZIO.attemptBlocking(Thread.currentThread().getName)
    after  <- threadName
    _      <- Console.printLine(List(first, second, inside, after).mkString("\n"))
  } yield ()
```

A typical run prints a `ZScheduler-Worker-N` name for each of the first two steps (the numbers can differ), `zio-default-blocking-1` for the step inside `ZIO.attemptBlocking`, and `zio-default-blocking-1` again for the last step, because the fiber has not yielded yet. [Fibers and Threads](reference/fiber/fibers-and-threads.md) explains the model. When fibers wait too long for a thread, [Diagnose a Slow or Stalled ZIO Application](guides/how-to/diagnose-a-slow-application.md) shows how to find the cause.

### Why Did `ZIO#timeout` Take Much Longer Than Expected?

`ZIO#timeout` interrupts the effect when the time is up and then waits until the effect has stopped. `ZIO.attempt(Thread.sleep(3000))` cannot stop before `Thread.sleep` returns, so the timeout fires after one second but `ZIO#timeout` returns only after three. To make a blocking call stop on interruption, use `ZIO.attemptBlockingInterrupt`, which interrupts the thread that runs the call:

```scala mdoc:compile-only
import zio._

val waitsForTheSleep: Task[Option[Unit]] =
  ZIO.attempt(Thread.sleep(3000)).timeout(1.second)

val stopsAtTheTimeout: Task[Option[Unit]] =
  ZIO.attemptBlockingInterrupt(Thread.sleep(3000)).timeout(1.second)
```

The following table shows how long each variant needs to return, with a three-second sleep and a one-second timeout:

| Constructor                         | Time to return |
| ----------------------------------- | -------------- |
| `ZIO.attempt`                       | 3016 ms        |
| `ZIO.attemptBlocking`               | 3001 ms        |
| `ZIO.attemptBlockingInterrupt`      | 1007 ms        |

Some blocking code ignores `Thread#interrupt`, and `ZIO#timeout` inside an uninterruptible region never fires at all. [Blocking Operations](reference/fiber/interruption/blocking-operations.md) covers the first case and [Common Pitfalls](reference/fiber/interruption/common-pitfalls.md) the second.

### How Do I Run a Collection of Effects in Parallel?

`ZIO.foreach` runs the effects one after another. `ZIO.foreachPar` runs them in parallel, and it returns the results in the order of the input. To cap the number of fibers that run at the same time, call `ZIO#withParallelism`:

```scala mdoc:compile-only
import zio._

def job(i: Int): UIO[Int] = ZIO.sleep(1.second).as(i * 2)

val sequential: UIO[Chunk[Int]]  = ZIO.foreach(Chunk.fromIterable(1 to 8))(job)
val parallel: UIO[Chunk[Int]]    = ZIO.foreachPar(Chunk.fromIterable(1 to 8))(job)
val limitedToFour: UIO[Chunk[Int]] = ZIO.foreachPar(Chunk.fromIterable(1 to 8))(job).withParallelism(4)
```

With eight jobs that sleep for one second each, the three effects finish after about 8, 1 and 2 seconds. [Run Effects in Parallel with a Limit](guides/how-to/run-effects-in-parallel-with-a-limit.md) goes through the limit in detail.

### Why Does My Program Hang?

A hang almost always means that a fiber waits for something that never happens, such as a `Promise` that nobody completes, a `Queue` that nobody fills, or an uninterruptible region that never ends. To see where every fiber is suspended, call `Fiber.dumpAll`. In the following program, the main fiber awaits a promise that no fiber completes, and a second fiber prints the dump after one second:

```scala mdoc:compile-only
import zio._

object HangingApp extends ZIOAppDefault {
  val run =
    for {
      promise <- Promise.make[Nothing, Int]
      _       <- (ZIO.sleep(1.second) *> Fiber.dumpAll).fork
      _       <- promise.await
    } yield ()
}
```

The dump goes to the standard error. Its first entry is the main fiber, suspended at the line that calls `Promise#await`; the status line of the second entry is `Running`, because that is the fiber that prints the dump:

```text
"zio-fiber-323943962" (1s 188ms) waiting on #323943962
	Status: Suspended((Interruption, CooperativeYielding, FiberRoots), <empty>.HangingApp.run(HangingApp.scala:9))
	at <empty>.HangingApp.run(HangingApp.scala:9)

"zio-fiber-1459130656" (1s 206ms)
	Status: Running((Interruption, CooperativeYielding, FiberRoots), <empty>.HangingApp.run(HangingApp.scala:8))
	at <empty>.HangingApp.run(HangingApp.scala:8)
```

Look for the fibers whose trace points into your own code. [Observing Fibers](reference/fiber/observing.md#dumping-fibers) describes every field of the dump.

### Why Did an Effect in My Code Never Run?

A ZIO value is a description of a workflow, and it runs only when it is part of the program that the runtime executes. A statement in the middle of a block that is not combined with the rest has no effect: the block evaluates it to a description and then discards the description, so its effects never happen. In the following program, the first message never prints:

```scala mdoc:compile-only
import zio._

object DroppedEffect extends ZIOAppDefault {
  def run = {
    ZIO.debug("this line never prints")
    ZIO.debug("this line prints")
  }
}
```

To run both effects, combine them with `ZIO#*>` or write them in a `for` comprehension. To make the compiler catch the mistake, enable the `-Wnonunit-statement` option in `scalacOptions`. It works in Scala 2.13 and in Scala 3, and it reports `unused value of type zio.UIO[Unit]` for the first line of the program above:

```scala
scalacOptions += "-Wnonunit-statement"
```

Pair it with `-Xfatal-warnings` on Scala 2.13 or `-Werror` on Scala 3 to make the warning an error. [Best Practices](best-practices.md#suggested-compiler-options) lists the options by Scala version, covers discarded `TestResult` values in tests, and explains what `-Ywarn-value-discard` does and does not catch.

## See Also

- [state management](reference/state-management/index.md) — Overview of state management approaches in ZIO, covering recursion, global shared state with Ref, and fiber-local state with FiberRef and ZState.
