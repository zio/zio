---
id: treentrantlock
title: "TReentrantLock"
description: "A reentrant read/write lock built on STM that lets many fibers read shared state while only one fiber at a time modifies it."
keywords:
  - "Read Write Lock"
  - "Reentrant Lock"
  - "Lock Upgrade and Downgrade"
  - "Scoped Locking"
  - "TReentrantLock"
---

A `TReentrantLock` allows safe concurrent access to some mutable state efficiently, allowing multiple fibers to read the 
state (because that is safe to do) but only one fiber to modify the state (to prevent data corruption). Also, even though 
the `TReentrantLock` is implemented using `STM`; reads and writes can be committed, allowing this to be used as a building 
block for solutions that expose purely ZIO effects and internally allow locking on more than one piece of state in a 
simple and composable way (thanks to STM).

A `TReentrantLock` is a _reentrant_ read/write lock. A reentrant lock is one where a fiber can claim the lock multiple 
times without blocking on itself. It's useful in situations where it's not easy to keep track of whether you have already 
grabbed a lock. If a lock is non re-entrant you could grab the lock, then block when you go to grab it again, effectively 
causing a deadlock. 

## Semantics 

This lock allows both readers and writers to reacquire read or write locks with reentrancy guarantees. Other fibers cannot acquire a read lock until the fiber holding the write lock has released all its write locks; the writing fiber itself may still acquire read locks. Writers are not allowed unless there are no 
other locks or the fiber wanting to hold a write lock already has a read lock and there are no other fibers holding a 
read lock. 

This lock also allows upgrading from a read lock to a write lock (automatically) and downgrading 
from a write lock to a read lock (automatically provided that you upgraded from a read lock to a write lock).

A lock made with `TReentrantLock.make` lets a new reader in whenever no fiber holds the write lock, even while a writer waits, so readers that keep overlapping can starve writers forever. In a lock made with `TReentrantLock.makeWithWriterPriority`, a writer waiting in `writeLock`, `withWriteLock`, `lock` or `withLock` has priority over new readers: while it waits, a fiber that holds no read lock cannot acquire one. Readers that keep overlapping therefore cannot keep the lock from a writer forever; the flip side is that new readers wait for as long as writers keep queuing up. A fiber that already holds a read lock can still acquire more, so reentrant reads don't deadlock behind a waiting writer. That doesn't extend to forked fibers, which don't share their parent's locks: a fiber that holds a read lock and waits for a child to acquire one can deadlock with a waiting writer.

`acquireWrite` is a transaction, and a transaction that retries discards its writes, so it can't register itself as a waiting writer. Committed on its own, it doesn't hold back new readers, and readers that keep overlapping can starve it. With writer priority, use `writeLock` or `withWriteLock` when readers are busy.

## Creating a reentrant lock

```scala mdoc:silent
import zio.stm._

val reentrantLock = TReentrantLock.make
```

To give waiting writers priority over new readers:

```scala mdoc:silent
val writerPriorityLock = TReentrantLock.makeWithWriterPriority
```

## Acquiring a read lock

```scala mdoc:silent
import zio.stm._

val program =
  (for {
    lock <- TReentrantLock.make
    _    <- lock.acquireRead
    rst  <- lock.readLocked  // lock is read-locked once transaction completes
    wst  <- lock.writeLocked // lock is not write-locked
  } yield rst && !wst).commit
```

## Acquiring a write lock

```scala mdoc:silent
import zio._
import zio.stm._

val writeLockProgram: UIO[Boolean] =
  (for {
    lock <- TReentrantLock.make
    _    <- lock.acquireWrite
    wst  <- lock.writeLocked // lock is write-locked once transaction completes
    rst  <- lock.readLocked  // lock is not read-locked
  } yield !rst && wst).commit
```

## Multiple fibers can hold read locks

```scala mdoc:silent
import zio._
import zio.stm._

val multipleReadLocksProgram: UIO[(Int, Int)] = for {
  lock          <- TReentrantLock.make.commit
  fiber0        <- lock.acquireRead.commit.fork // fiber0 acquires a read-lock
  currentState1 <- fiber0.join                  // fiber0 holds 1 read lock
  fiber1        <- lock.acquireRead.commit.fork // fiber1 acquires a read-lock
  currentState2 <- fiber1.join                  // fiber1 holds 1 read lock; the lock has 2 in total (see readLocks)
} yield (currentState1, currentState2)
```

## Upgrading and downgrading locks

If your fiber already has a read lock then it is possible to upgrade the lock to a write lock provided that no other
reader (other than your fiber) holds a lock
```scala mdoc:silent
import zio._
import zio.stm._

val upgradeDowngradeProgram: UIO[(Boolean, Boolean, Boolean, Boolean)] = for {
  lock               <- TReentrantLock.make.commit
  _                  <- lock.acquireRead.commit
  _                  <- lock.acquireWrite.commit  // upgrade
  isWriteLocked      <- lock.writeLocked.commit   // now write-locked
  isReadLocked       <- lock.readLocked.commit    // and read-locked
  _                  <- lock.releaseWrite.commit  // downgrade
  isWriteLockedAfter <- lock.writeLocked.commit   // no longer write-locked
  isReadLockedAfter  <- lock.readLocked.commit    // still read-locked
} yield (isWriteLocked, isReadLocked, isWriteLockedAfter, isReadLockedAfter)
```

## Acquiring a write lock in a contentious scenario

A write lock can be acquired immediately only if one of the following conditions is satisfied:
1. There are no other holders of the lock
2. The current fiber is already holding a read lock and there are no other parties holding a read lock
3. The current fiber already holds the write lock (reentrancy)

If none of the above scenarios is true then attempting to acquire a write lock will semantically block the fiber.
Here is an example which demonstrates that a write lock can only be obtained by the fiber once all other readers (except 
the fiber attempting to acquire the write lock) have released their hold on the (read or write) lock.

```scala mdoc:silent
import zio._
import zio.Console._
import zio.stm._

val writeLockDemoProgram: UIO[Unit] = for {
  l  <- TReentrantLock.make.commit
  _  <- printLine("Beginning test").orDie
  f1 <- (l.acquireRead.commit *> ZIO.sleep(5.seconds) *> l.releaseRead.commit).fork
  f2 <- (l.acquireRead.commit *> printLine("read-lock").orDie *> l.acquireWrite.commit *> printLine("I have upgraded!").orDie).fork
  _  <- (f1 zip f2).join
} yield ()
```

Here fiber `f1` acquires a read lock and sleeps for 5 seconds before releasing it. Fiber `f2` also acquires a read
lock and immediately tries to acquire a write lock. However, `f2` will have to semantically block for approximately 5 
seconds to obtain a write lock because `f1` will release its hold on the lock and only then can `f2` acquire a hold for
the write lock. 

## Safer methods (`readLock` and `writeLock`)

Using `acquireRead`, `acquireWrite`, `releaseRead` and `releaseWrite` should be avoided for simple use cases relying on
methods like `readLock` and `writeLock` instead. `readLock` and `writeLock` automatically acquire and release the lock
thanks to the `Scope` construct. The program described below is a safer version of the program above and ensures we 
don't hold onto any resources once we are done using the reentrant lock.

```scala mdoc:silent
import zio._
import zio.Console._
import zio.stm._

val saferProgram: UIO[Unit] = for {
  lock <- TReentrantLock.make.commit
  f1   <- ZIO.scoped(lock.readLock *> ZIO.sleep(5.seconds) *> printLine("Powering down").orDie).fork
  f2   <- ZIO.scoped(lock.readLock *> lock.writeLock *> printLine("Huzzah, writes are mine").orDie).fork
  _    <- (f1 zip f2).join
} yield ()
```

## Locking Around a Workflow

`TReentrantLock#withReadLock` and `TReentrantLock#withWriteLock` take the lock, run a workflow, and release the lock when the workflow completes, whether by success, failure, or interruption, so no `Scope` is needed. `TReentrantLock#withLock` and `TReentrantLock#lock` are the same as `TReentrantLock#withWriteLock` and `TReentrantLock#writeLock`; they read better in code that needs a plain reentrant lock with no separate readers and writers.

## Inspecting a Lock

To check who holds a lock, for example in a test or a debug log, `TReentrantLock#readLocks` and `TReentrantLock#writeLocks` count the locks held by all fibers, `TReentrantLock#fiberReadLocks` and `TReentrantLock#fiberWriteLocks` count those held by the fiber that commits the transaction, and `TReentrantLock#readLocked` and `TReentrantLock#writeLocked` tell whether any fiber holds one. A fiber that takes a read lock twice holds two read locks:

```scala mdoc:silent
val lockCounts: UIO[(Int, Int, Boolean)] = for {
  lock   <- TReentrantLock.make.commit
  counts <- lock.withReadLock(
              lock.withReadLock(
                (lock.readLocks <*> lock.fiberReadLocks <*> lock.writeLocked).commit
              )
            )
} yield counts
```

Running it shows two read locks, both held by the current fiber, and no write lock:

```scala mdoc
Unsafe.unsafe { implicit unsafe =>
  Runtime.default.unsafe.run(lockCounts).getOrThrowFiberFailure()
}
```
