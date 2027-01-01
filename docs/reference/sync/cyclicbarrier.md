---
id: cyclicbarrier
title: CyclicBarrier
description: "Enables multiple fibers to synchronize at a common barrier point that resets cyclically for repeated synchronization cycles."
keywords:
  - CyclicBarrier
  - "Fiber Synchronization"
  - "Synchronization Barriers"
  - "Barrier Breakage"
  - "Cyclic Reset"
---

import ThemedImage from '@theme/ThemedImage';

A synchronization aid that allows a set of fibers to all wait for each other to reach a common barrier point.

CyclicBarriers are useful in programs involving a fixed sized party of fibers that must occasionally wait for each other. The barrier is called cyclic because it can be re-used after the waiting fibers are released.

## Creation

To create a `CyclicBarrier` we must provide the number of parties, and we can also provide an optional action:

1. **number of parties**— The fibers that need to synchronize their execution are called _parties_. This number denotes how many parties must occasionally wait for each other. In other words, it specifies the number of parties required to trip the barrier.
2. **action**— An optional command that is run once per barrier point, after the last fiber in the party arrives, but before any fibers are resumed. This action is useful for updating the shared state before any of the parties continue.

```scala
object CyclicBarrier {
  def make(parties: Int)                  : UIO[CyclicBarrier] = ???
  def make(parties: Int, action: UIO[Any]): UIO[CyclicBarrier] = ???
}
```

If we create a barrier and don't call `await` on that, the barrier is not going to be released and the number of `waiting` fibers remains zero:

```scala mdoc:silent
import zio._
import zio.concurrent.CyclicBarrier

for {
  barrier  <- CyclicBarrier.make(100, ZIO.debug("This is a release action!"))
  isBroken <- barrier.isBroken  
  waiting  <- barrier.waiting
} yield assert(!isBroken && waiting == 0)
```

## Simple Example

In the following example, we started three tasks, each one has a different working time, but they won't return until the other parties finished their jobs:

```scala mdoc:compile-only
import zio._
import zio.concurrent.CyclicBarrier

object MainApp extends ZIOAppDefault {
  def task(name: String) =
    for {
      b <- ZIO.service[CyclicBarrier]
      _ <- ZIO.debug(s"task-$name: started my job right now!")
      d <- Random.nextLongBetween(1000, 10000)
      _ <- ZIO.sleep(Duration.fromMillis(d))
      _ <- ZIO.debug(s"task-$name: finished my job and waiting for other parties to finish their jobs")
      _ <- b.await 
      _ <- ZIO.debug(s"task-$name: the barrier is now released, so I'm going to exit immediately!")
    } yield ()

  def run =
    for {
      b    <- CyclicBarrier.make(3)
      tasks = task("1") <&> task("2") <&> task("3")
      _    <- tasks.provide(ZLayer.succeed(b))
    } yield ()
}
```

The following diagram shows one round of such a barrier, created with `CyclicBarrier.make(3, action)` so that it also runs an action:

<ThemedImage
  alt="One cycle of a CyclicBarrier made with 3 parties and an action, time going from left to right. Party 1 calls await and waits: waiting 1. Party 2 calls await and waits: waiting 2. Party 3 calls await: 3 of 3 have arrived, and party 3 runs the action on its own fiber. Then all three are released: party 1's await returns 2, party 2's returns 1 and party 3's returns 0, the number of parties still to come when each called await. The action runs before any party is released. The barrier is then ready for the next 3 parties; no reset is needed."
  sources={{
    light: '/img/cyclicbarrier-cycle-light.svg',
    dark: '/img/cyclicbarrier-cycle-dark.svg',
  }}
/>

Parties 1 and 2 wait in `await`; party 3 arrives last, runs `action` on its own fiber, and then all three are released. Each `await` returns the number of parties that were still to come: 2, 1 and 0.

## Cyclic Example

ّIf we change the previous example and add more than three tasks, the first three arriving tasks will be blocked and wait for synchronization. After the barrier is released, the next three tasks will be blocked on the next barrier. **This process will be executed again and again for further tasks. This is why we say that the barrier is cyclic**:

```scala mdoc:compile-only
import zio._
import zio.concurrent.CyclicBarrier

object MainApp extends ZIOAppDefault {

  def task(name: String) =
    for {
      b <- ZIO.service[CyclicBarrier]
      _ <- ZIO.debug(s"task-$name: started my job right now!")
      d <- Random.nextLongBetween(1000, 10000)
      _ <- ZIO.sleep(Duration.fromMillis(d))
      _ <- ZIO.debug(s"task-$name: finished my job and waiting for other parties to finish their jobs")
      _ <- b.await
      _ <- ZIO.debug(s"task-$name: the barrier is now released, so I'm going to exit immediately!")
    } yield ()

  def run =
    for {
      b <- CyclicBarrier.make(
             parties = 3,
             action = ZIO.debug(
               "The barrier is released right now!" +
                 "I can do some effectful actions on release of barrier."
             )
           )
      tasks = task("1") <&>
                task("2") <&>
                task("3") <&>
                task("4") <&>
                task("5")
      _ <- tasks.provide(ZLayer.succeed(b))
    } yield ()
}
```

In this example after the barrier is released by `task 1`, `task 2`, and `task 3`, the `CyclicBarrier` will be reset to the initial state, so other tasks can come in and `await` on the barrier. So here, `task 4` and `task 5`, proceed with their job and finally wait for all parties to come into the barrier point, but in this example, as we didn't provide `task 6`, the remaining tasks will block the execution of the whole program, infinitely; because the number of waiting fibers are not equal to `parties`.

If we add another concurrent task (e.g. `task("6")`) to our list of tasks, finally the next group of jobs that are waiting for each other will trip the barrier.

<ThemedImage
  alt="Two workers share a CyclicBarrier made with 2 parties and an action, and each calls await once per step, time going from left to right. Round 1: worker 1 calls await and waits; worker 2 calls await last, runs the action on its own fiber, and both go on. They do their step 2 work. Round 2: worker 2 calls await first and waits; worker 1 calls await last, runs the action, and both go on. The same barrier serves round after round; no reset is needed between them. Whoever arrives last runs action on its own fiber, before the round is released. A worker that is not in the round blocks it: with 2 parties, every round needs both workers."
  sources={{
    light: '/img/cyclicbarrier-rounds-light.svg',
    dark: '/img/cyclicbarrier-rounds-dark.svg',
  }}
/>

The same barrier serves round after round without a `reset`: whichever worker arrives last runs `action` and releases the round.

## Internals

Each `CyclicBarrier` has the following internal _private_ properties, knowing them helps us to have a deep understanding of how `CyclicBarrier` works:

```scala mdoc:compile-only
class CyclicBarrier private (
  val parties: Int,
  _action: UIO[Any]
) {
  @volatile private var _broken: Boolean           = false
  @volatile private var _lock: Promise[Unit, Unit] = ???
  @volatile private var _waiting: Int              = 0
  @volatile private var _turn: Promise[Unit, Unit] = ???
  @volatile private var _epoch: Int                = 0
  @volatile private var _turnEpoch: Int            = 0

  private val semaphore: Semaphore = ???
}
```

Let's introduce each one:

1. `parties`— The fibers that need to synchronize their execution are called _parties_. It is an immutable property and will be assigned when we create a `CyclicBarrier` using one of the `make` constructors of the `CyclicBarrier`.
2. `_waiting`— This is a mutable property that denotes the number of fibers that wait for the last party of their cycle to arrive. It goes back to zero when the last party arrives, before the _action_ runs. To access this property, we can use the `waiting` member of a `CyclicBarrier` which returns `UIO[Int]`.
3. `_lock`— This is a mutable property that contains a `Promise[Unit, Unit]`. Each cycle has its own promise, and the last party to arrive replaces it with the promise of the next cycle:
  - When a barrier is _released_, the value of this promise internally will be succeeded with a `Unit` value.
  - When a barrier is _broken_, the value of this promise internally will be failed with a `Unit` value.
  - There is no public API for changing the value of this property.
4. `_action`— When we create a `CyclicBarrier` we can provide an effectful _action_ of type `UIO[Any]` which will be executed when the barrier is released before any of the parties continue.
5. `_broken`— This is a mutable property which denotes that whether the barrier is broken or not:
  - The default value of `_broken` is `false`.
  - When one of the `_waiting` fibers is interrupted, or when the _action_ dies or is interrupted, the barrier will be broken and the value of `_broken` will be changed to `true`.
  - We can access this value using `isBroken` method on a `CyclicBarrier`.
6. `_turn`— This is a mutable property that contains a `Promise[Unit, Unit]` which completes when the last full cycle and all cycles before it have ended. The last party of the next cycle waits for it before it runs the _action_, so that actions run one at a time.
7. `_epoch` and `_turnEpoch`— `_epoch` changes with each `reset`, and `_turnEpoch` is the epoch of the last full cycle. A failed cycle only affects the cycles of its own epoch.
8. `semaphore`— A `Semaphore` with a single permit. Every change to these mutable properties happens while holding its permit, so the state changes one `await` or `reset` at a time.

## Operations

Let's take a look at the operations defined on a `CyclicBarrier`, then we'll drill down to the important ones:

| Method                   | Definition                                                                                  |
|--------------------------|---------------------------------------------------------------------------------------------|
| `parties: Int`           | The number of parties required to trip this barrier.                                        |
| `waiting: UIO[Int]`      | The number of parties currently waiting for the last party of their cycle to arrive.        |
| `await: IO[Unit, Int]`   | Waits until all parties have invoked await on this barrier. Fails if the barrier is broken. |
| `reset: UIO[Unit]`       | Resets the barrier to its initial state. Any waiting party fails with `()`.                 |
| `isBroken: UIO[Boolean]` | Queries if this barrier is in a broken state.                                               |

### reset

When we reset a barrier, the barrier will be reset to its _initial state_ in a single step that no other `await` or `reset` call can interleave with:
- Any waiting party fails with `()`. The waiting fibers are not interrupted, and the barrier is not marked as broken.
- The barrier will be ready to synchronize the next groups of parties. So further `await` calls will be accepted for synchronization. This is why we say that the barrier is cyclic.
- Number of _waiting_ fibers will be reset to zero, so there is no fiber in a _waiting_ state.
- If the barrier is broken, it will set its _broken status_ to `false`.

In the following example, two of three parties wait at the barrier when we call `reset`. Both fail with `()`, none of them is interrupted, and the barrier is not broken afterwards:

```scala mdoc:compile-only
import zio._
import zio.concurrent.CyclicBarrier

object MainApp extends ZIOAppDefault {
  def task(name: String, b: CyclicBarrier) =
    (for {
      _ <- ZIO.debug(s"task-$name: started my job right now!")
      _ <- b.await
      _ <- ZIO.debug(
             s"task-$name: the barrier is now released, " +
               s"so I'm going to exit immediately!"
           )
    } yield ()).onInterrupt(ZIO.debug(s"task-$name: interrupted!")).either

  def run =
    for {
      b  <- CyclicBarrier.make(3)
      f1 <- task("1", b).fork
      f2 <- task("2", b).fork
      _  <- b.waiting.repeatUntil(_ == 2)
      _  <- b.waiting.debug("waiting fibers before reset")
      _  <- b.reset
      _  <- b.waiting.debug("waiting fibers after reset")
      _  <- b.isBroken.debug("barrier is broken after reset")
      _  <- f1.join.debug("task-1 result")
      _  <- f2.join.debug("task-2 result")
    } yield ()
}
// Output:
// task-1: started my job right now!
// task-2: started my job right now!
// waiting fibers before reset: 2
// waiting fibers after reset: 0
// barrier is broken after reset: false
// task-1 result: Left(())
// task-2 result: Left(())
```

The `Left(())` results show that `reset` made `await` fail with `()` in both tasks. The `interrupted!` message never appears, because the waiting fibers are not interrupted.

### await

When we call `await` on a `CyclicBarrier`, it will return a value of type `IO[Unit, Int]`. Its bookkeeping steps are uninterruptible, but waiting for the other parties and running the _action_ are interruptible:
- If the barrier is broken, it will fail with the type of `Unit`.
- Then, it will wait until all parties have invoked `await` on this barrier:
  - If the number of _waiting_ fibers reaches the number of _parties_:
    - First, the next cycle starts, so a fiber that calls `await` from now on waits for the parties of the next cycle.
    - Then, the optional _action_ effect will be performed. Actions run one at a time, in the order of their cycles, so it first waits for the actions of earlier cycles to end. While it waits or runs, `reset` or the interruption of a waiting fiber does not affect the other parties of this cycle.
    - Accordingly, all parties that are in _waiting_ state due to the call to `await` method will resume and continue processing.
  - If the number of _waiting_ fibers is not reached the number of _parties_, it will suspend the fiber (and that fiber will become one of the _waiting_ fibers) until all parties have invoked `await` on this barrier. During this process, if any waiting fibers are interrupted, [the barrier will be broken](#barrier-breakage-model).

### Barrier Breakage Model

The `CyclicBarrier` uses an _all-or-none breakage model_ for failed synchronization attempts: if a waiting fiber is interrupted, the barrier breaks, all other fibers waiting at that barrier point fail with `()`, and every later `await` fails with `()` until we call `reset`. A `timeout` that runs out interrupts the waiting fiber, so it breaks the barrier too.

After the last party has arrived, the interruption of a waiting fiber does not break the barrier. If the _action_ dies, or the last party is interrupted, the waiting fibers of that cycle fail with `()`, all later cycles fail too, and the barrier breaks. Cycles that started after a `reset` are not affected.

A manual `reset` is different: it makes the waiting parties fail with `()`, but it does not mark the barrier as broken. It also clears any earlier broken state.

<ThemedImage
  alt="Two states of a CyclicBarrier. Not broken: isBroken is false and await waits for the others. When a waiting party is interrupted, the barrier becomes broken and the other waiting parties fail with (). Broken: isBroken is true and await fails with () at once. reset takes the barrier from broken back to not broken. reset while parties wait makes them fail with (), and the barrier stays not broken. reset does not interrupt the waiting parties. barrier.await.timeout(d) interrupts its party when time runs out, so it breaks the barrier too. While broken, waiting still counts the parties that were waiting when it broke."
  sources={{
    light: '/img/cyclicbarrier-break-reset-light.svg',
    dark: '/img/cyclicbarrier-break-reset-dark.svg',
  }}
/>

An interrupted waiting party breaks the barrier, and `reset` makes it not broken again; a `reset` while parties wait makes them fail with `()` without breaking the barrier.

An example:

```scala mdoc:compile-only
import zio._
import zio.concurrent.CyclicBarrier
import zio.test.TestClock

for {
  barrier   <- CyclicBarrier.make(100)
  f1        <- barrier.await.timeout(1.second).fork
  f2        <- barrier.await.fork
  _         <- f1.status.repeatWhile(!_.isInstanceOf[Fiber.Status.Suspended])
  _         <- f2.status.repeatWhile(!_.isInstanceOf[Fiber.Status.Suspended])
  isBroken1 <- barrier.isBroken
  _         <- TestClock.adjust(1.second)
  isBroken2 <- barrier.isBroken
  res1      <- f1.await
  res2      <- f2.await
} yield assert(!isBroken1 && isBroken2)
```

<ThemedImage
  alt="A CyclicBarrier made with 3 parties, time going from left to right. Party 1 calls await.timeout(d) and waits: waiting 1, not broken. Party 2 calls await and waits: waiting 2. Party 1's timeout runs out, so its await is interrupted and returns None; the barrier becomes broken and party 2 fails with (). Later party 3 calls await and fails with () at once, because the barrier is still broken. Then reset makes the barrier not broken again. A timeout interrupts the waiting party, and an interrupted waiting party breaks the barrier. While broken, every await fails with () at once, until someone calls reset. reset also makes any waiting party fail with (), but leaves the barrier not broken."
  sources={{
    light: '/img/cyclicbarrier-break-timeline-light.svg',
    dark: '/img/cyclicbarrier-break-timeline-dark.svg',
  }}
/>

A timeout breaks the barrier: the timed-out party gets `None`, the other waiting party fails with `()`, a later `await` fails at once, and `reset` makes the barrier usable again.

## See Also

- [Migrate from Cats Effect to ZIO](../../guides/migrate/from-cats-effect.md) — shows how `cats.effect.std.CyclicBarrier` maps to `zio.concurrent.CyclicBarrier`, part of the `zio-concurrent` module.
