---
id: tsemaphore
title: "TSemaphore"
description: "A transactional semaphore that controls access to a shared resource by acquiring and releasing permits inside STM transactions."
keywords:
  - "Resource Access Control"
  - "Transactional Semaphore"
  - "Acquire and Release Permits"
  - "Variable Permit Count"
  - "TSemaphore"
---

`TSemaphore` is a semaphore with transactional semantics that can be used to control access to a common resource. It 
holds a certain number of permits, and permits may be acquired or released.

## Create a TSemaphore
Creating a `TSemaphore` with 10 permits:
```scala mdoc:silent
import zio._
import zio.stm._

val tSemaphoreCreate: STM[Nothing, TSemaphore] = TSemaphore.make(10L)
```

## Acquire a permit
Acquiring a permit reduces the number of remaining permits that the `TSemaphore` contains. Acquiring a permit is done 
when a user wants to access a common shared resource:
```scala mdoc:silent
import zio._
import zio.stm._

val tSemaphoreAcq: STM[Nothing, TSemaphore] = for {
  tSem <- TSemaphore.make(2L)
  _    <- tSem.acquire
} yield tSem

tSemaphoreAcq.commit
```
Note that if you try to acquire a permit when there are no more remaining permits in the semaphore then execution will be blocked semantically until a permit is ready to be acquired. Note that semantic blocking does not block threads and the STM transaction will only be retried when a permit is released.

## Release a permit
Once you have finished accessing the shared resource, you must release your permit so other parties can access the 
shared resource:
```scala mdoc:silent
import zio._
import zio.stm._

val tSemaphoreRelease: STM[Nothing, TSemaphore] = for {
  tSem <- TSemaphore.make(1L)
  _    <- tSem.acquire
  _    <- tSem.release
} yield tSem

tSemaphoreRelease.commit
```

## Retrieve available permits
You can query for the remaining amount of permits in the TSemaphore by using `available`:
```scala mdoc:silent
import zio._
import zio.stm._

val tSemaphoreAvailable: STM[Nothing, Long] = for {
  tSem <- TSemaphore.make(2L)
  _    <- tSem.acquire
  cap  <- tSem.available
} yield cap

tSemaphoreAvailable.commit
```
The above code creates a TSemaphore with two permits and acquires one permit without releasing it. Here, `available`
will report that there is a single permit left.

## Execute an arbitrary effect with automatic acquire and release
You can run any effect while holding a permit, acquired immediately before the effect begins and released immediately after it completes, with `withPermit`. Rather than doing the acquire and release by hand in one STM transaction:
```scala mdoc:silent
import zio._
import zio.stm._

def yourSTMAction: STM[Nothing, Unit] = STM.unit

val tSemaphoreWithoutPermit: STM[Nothing, Unit] = 
  for {
    sem <- TSemaphore.make(1L)
    _   <- sem.acquire
    a   <- yourSTMAction
    _   <- sem.release
  } yield a

tSemaphoreWithoutPermit.commit
```
You can simply use `withPermit` instead:
```scala mdoc:silent
import zio._
import zio.stm._

val tSemaphoreWithPermit: IO[Nothing, Unit] =
  for {
    sem <- TSemaphore.make(1L).commit
    a   <- sem.withPermit(yourSTMAction.commit)
  } yield a
```

It is considered best practice to use `withPermit` over using an `acquire` and a `release` directly unless dealing with more complicated use cases that involve multiple STM actions where `acquire` is not at the start and `release` is not at the end of the STM transaction.

## Acquire and release multiple permits
It is possible to acquire and release multiple permits at a time using `acquireN` and `releaseN`:
```scala mdoc:silent
import zio._
import zio.stm._

val tSemaphoreAcquireNReleaseN: STM[Nothing, Boolean] = for {
  sem <- TSemaphore.make(3L)
  _   <- sem.acquireN(3L)
  cap <- sem.available 
  _   <- sem.releaseN(3L)
} yield cap == 0

tSemaphoreAcquireNReleaseN.commit
```

## Acquire a Variable Number of Permits

A fiber that can work with any number of permits within a range, such as a batch worker that handles more items when more capacity is free, does not need to wait for a fixed count. `TSemaphore#acquireBetween(min, max)` takes as many permits as are available, at least `min` and at most `max`, and succeeds with the number it took; when fewer than `min` are available, the transaction retries, so the fiber waits. `TSemaphore#acquireUpTo(max)` never waits: it takes at most `max` permits and succeeds with 0 when none is available. `TSemaphore#tryAcquire` and `TSemaphore#tryAcquireN` do not wait either; they take all the permits asked for or none, and return whether they took them.

To commit these transactions and print their results, we use a small helper:

```scala mdoc:silent
def runSTM[E, A](stm: STM[E, A]): A =
  Unsafe.unsafe { implicit unsafe =>
    Runtime.default.unsafe.run(stm.commit).getOrThrowFiberFailure()
  }
```

With five permits, `acquireBetween(2L, 4L)` takes four, `acquireUpTo(3L)` takes the last one, and `TSemaphore#tryAcquire` finds none left:

```scala mdoc
runSTM(for {
  sem  <- TSemaphore.make(5L)
  some <- sem.acquireBetween(2L, 4L)
  rest <- sem.acquireUpTo(3L)
  more <- sem.tryAcquire
  left <- sem.available
} yield (some, rest, more, left))
```

A fiber must release exactly the number of permits it acquired, so `TSemaphore#withPermitsBetween` and `TSemaphore#withPermitsUpTo` pass that number to the workflow and release the permits when the workflow completes, whether by success, failure, or interruption:

```scala mdoc:silent
def processBatch(sem: TSemaphore): UIO[Unit] =
  sem.withPermitsBetween(1L, 8L) { granted =>
    ZIO.debug(s"processing $granted items")
  }
```

Each of these methods has a scoped twin, `TSemaphore#withPermitScoped`, `TSemaphore#withPermitsScoped`, `TSemaphore#withPermitsBetweenScoped` and `TSemaphore#withPermitsUpToScoped`, which acquires the permits in a `Scope` and releases them when the scope closes. Use them when the permits must stay held across several workflows.
