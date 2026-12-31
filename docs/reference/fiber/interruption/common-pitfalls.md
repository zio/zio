---
id: common-pitfalls
title: "Common Pitfalls"
sidebar_label: "Common Pitfalls"
description: "Interruption behaviours in ZIO that surprise people: timeouts inside uninterruptible regions, results discarded by an interruption, onInterrupt firing for collateral interruption, instantaneous transitive interruption, and the shape of a ZIO.asyncInterrupt canceler."
keywords:
  - "Interruption Pitfalls"
  - "timeout"
  - "raceFirst"
  - "uninterruptibleMask"
  - "Queue"
  - "onInterrupt"
  - "foreachPar"
  - "asyncInterrupt"
---

The first four sections describe behaviours that follow from rules that are individually reasonable and surprise people only where two features meet. The last section describes how the shape of a `ZIO.asyncInterrupt` canceler changes what happens to a fiber after it is interrupted.

## Timeouts and Races Do Not Work Inside Uninterruptible Regions

`ZIO#timeout`, `ZIO#race` and `ZIO#raceFirst` all work the same way: run two workflows, take the first result (for `ZIO#race`, the first success), interrupt the other one, and do not complete until the interrupted one has finished executing. None of them changes the interruptibility of the workflows they run — racing a workflow is not a request to make it cancellable. `ZIO#raceAll` differs on both points: it runs every input interruptibly, and it returns without waiting for the losers to finish.

So when the race itself sits inside an uninterruptible region, the losing side inherits that region, the interrupt cannot be delivered to it, and the operator waits forever for a workflow that will never stop:

```scala mdoc:compile-only
import zio._

// Never completes: the sleep wins after one second and tries to interrupt
// `ZIO.never`, but `ZIO.never` inherited the enclosing uninterruptible region,
// so the interrupt is only recorded and `ZIO#timeout` waits for a workflow that
// never finishes.
val neverTimesOut: UIO[Option[Nothing]] =
  ZIO.uninterruptible(ZIO.never.timeout(1.second))
```

`ZIO#disconnect` does not rescue this. It changes fiber supervision — who has to wait for whose finalizers — not the interruptibility of the region the raced effects run in, so the losing side still never receives the signal.

The fix is to make the raced workflow interruptible on purpose, while keeping whatever else the region was protecting uninterruptible:

```scala mdoc:compile-only
import zio._

// Completes after one second: `restore` makes the raced workflow interruptible
// again, so the loser can actually be torn down.
val timesOutProperly: UIO[Option[Nothing]] =
  ZIO.uninterruptibleMask(restore => restore(ZIO.never).timeout(1.second))
```

`ZIO#interruptible` on the raced workflow achieves the same thing when we know the workflow should always be cancellable, regardless of where it is composed. Unlike `restore`, it also makes the workflow interruptible inside any caller's uninterruptible region.

## An Interruption Can Discard a Result That Was Already Produced

An interruption does not only stop an effect that is still running. It can also arrive just after the effect has done its work, but before the next effect has used the result. The result is then discarded, although the effect has already changed something. For example, `Queue#take` has removed an item from the queue, and nobody processes that item.

When the result matters, use it inside `ZIO.uninterruptibleMask`, and `restore` only the part that waits:

```scala mdoc:compile-only
import zio._

def processNext(queue: Queue[String], process: String => UIO[Unit]): UIO[Unit] =
  ZIO.uninterruptibleMask(restore => restore(queue.take).flatMap(process))
```

The fiber can still be interrupted while it waits for an item, but every item that it takes is processed. `process` is uninterruptible, so keep it short.

Two similar versions can still lose an item:

- `ZIO.uninterruptibleMask(restore => restore(queue.take)).flatMap(process)` uses the item outside the mask. A pending interruption takes effect where the mask ends, before `process` starts.
- `restore(queue.take).timeout(1.second)` inside the mask loses the item when the time runs out just as `take` completes, because `ZIO#timeout` then returns `None`. Apply the timeout to the whole masked effect instead, as in `processNext(queue, process).timeout(1.second)`. Its result can then be `None` although an item was processed.

`Queue#takeN` and `Queue#takeBetween` remove items while they wait for more. When they are interrupted during that wait, the items that they have already removed are lost, with or without the mask.

The mask does not yet protect the result of an `STM` transaction, such as `TQueue#take.commit`; see [zio/zio#12113](https://github.com/zio/zio/issues/12113).

### An Interrupted `offer` May Have Added the Item

The same can happen on the producing side. When `Queue#offer` or `Hub#publish` is interrupted, it may have added the item already, even if the call is inside `restore`. The same applies to `queue.offer(item).timeout(1.second)`: `None` does not mean that the item was not added. Offering the item again can therefore add it twice.

What we can do depends on whether `offer` can wait:

- On an unbounded, dropping or sliding queue or hub, `offer` never waits. Make it uninterruptible together with the code that uses its result, as in `ZIO.uninterruptible(queue.offer(item).flatMap(use))`.
- On a bounded queue or hub, `offer` waits while there is no room, and an uninterruptible `offer` could wait for a long time. If the item has to be offered again after an interruption, give each item an identifier, so that the consumer can ignore a duplicate.

## `onInterrupt` Can Fire When Your Effect Was Not the One Interrupted

When one branch of `ZIO.foreachPar`, `ZIO.collectAllPar` or `ZIO#zipPar` dies, the healthy branches are interrupted as part of normal parallel-failure semantics. That interruption is real, so the healthy branch's `ZIO#onInterrupt` finalizer fires, and the combined `Cause` contains both the defect and the interruption.

The consequence is that `ZIO#onInterrupt` answers "was this effect's cause an interruption?", not "did somebody deliberately cancel this effect?":

```scala mdoc:compile-only
import zio._

object MainApp extends ZIOAppDefault {
  def run =
    for {
      exit <- ZIO
                .foreachPar(List(1, 2)) {
                  case 1 => ZIO.die(new RuntimeException("boom"))
                  case _ => ZIO.never.onInterrupt(ZIO.debug("healthy branch: onInterrupt fired"))
                }
                .exit
      _ <- exit.foldExit(
             cause =>
               ZIO.debug(s"isInterrupted:     ${cause.isInterrupted}") *>
                 ZIO.debug(s"isInterruptedOnly: ${cause.isInterruptedOnly}") *>
                 ZIO.debug(s"defects:           ${cause.defects.map(_.getMessage)}"),
             _ => ZIO.unit
           )
    } yield ()
}
```

The healthy branch's finalizer runs, and the overall cause reports interruption even though the workflow actually failed with a defect:

```
healthy branch: onInterrupt fired
isInterrupted:     true
isInterruptedOnly: false
defects:           List(boom)
```

Two practical rules follow. First, distinguish the cases with `Cause#isInterruptedOnly` rather than `Cause#isInterrupted` when we need "this workflow was cancelled and nothing else went wrong". Second, do not use `Cause#squash` to report the failure of a parallel operator: `Cause#squash` reduces a whole `Cause` to a single `Throwable`. It prefers a defect to an interruption, so it returns the real `RuntimeException` for the example above, but when several branches fail, it keeps only the first failure and throws away the others. Inspect the full `Cause` instead.

A finalizer installed in several branches of a parallel operator can therefore run concurrently on several fibers. Data structures that are not safe for concurrent access need their own protection inside such a finalizer.

## Interruption Propagates Instantly Down the Fiber Tree

In ZIO 2, transitive fiber interruption is instantaneous: interrupting a fiber signals every descendant immediately, without waiting for any ancestor's wind-down to finish. A grandchild can therefore be interrupted before the parent's own `ZIO#onInterrupt` handler has finished running. This is a deliberate change from ZIO 1, which unwound the tree in a more coordinated order, and it is a better default — cancellation is prompt, and nothing waits on a slow ancestor. It does mean that code migrated from ZIO 1 may carry an ordering assumption that no longer holds.

There is no operator that restores the old ordering. What we can control is the scope a child is forked into, and each forking operator gives a different guarantee:

- `ZIO#fork` signals the children as soon as the parent receives an interrupt, even while the parent is in an uninterruptible region, so the children's finalizers run at the same time as the parent's. The parent completes only after every child has ended.
- `ZIO#forkScoped` ties the child to the enclosing `Scope`, and a scope releases in reverse order of what was added to it.
- `ZIO#forkDaemon` detaches the child entirely, so it is not interrupted when the parent is.

When cleanup really must happen in a specific order, create the child scope explicitly and fork into it, rather than relying on the implicit ordering of `ZIO#fork`:

```scala mdoc:compile-only
import zio._

def orderedTeardown(first: UIO[Unit], second: UIO[Unit]): ZIO[Scope, Nothing, Unit] =
  for {
    scope       <- ZIO.scope
    firstScope  <- scope.fork
    secondScope <- scope.fork
    _           <- first.forkIn(firstScope)
    _           <- second.forkIn(secondScope)
  } yield ()
```

Closing a child scope interrupts the fiber forked into it and runs its finalizers. The outer scope closes its children in reverse order of creation, so `secondScope` is closed before `firstScope`, and the teardown order is under our control rather than the runtime's.

## Canceler Shape in `ZIO.asyncInterrupt`

Return the canceler of `ZIO.asyncInterrupt` as an effect, such as `Left(ZIO.succeed(subscription.cancel()))`, as in [Interrupting Asynchronous Effects](interruption-and-finalizers.md#interrupting-asynchronous-effects). With a pure `Exit` value such as `Left(Exit.unit)`, interruption stays disabled after the canceler runs: a surrounding `ZIO#catchAllCause` can recover from the interrupt, and the fiber can no longer be interrupted afterwards (see [zio/zio#11115](https://github.com/zio/zio/issues/11115)).

The same applies to `ZIO.fromFuture` when the fiber is interrupted while it waits for a plain `scala.concurrent.Future` that has not completed yet.
