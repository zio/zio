/*
 * Copyright 2019-2024 John A. De Goes and the ZIO Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package zio.stm

import zio.stacktracer.TracingImplicits.disableAutoTrace
import zio.stm.TReentrantLock._
import zio.{FiberId, Scope, Trace, UIO, Unsafe, ZIO}

/**
 * A `TReentrantLock` is a reentrant read/write lock. Multiple readers may all
 * concurrently acquire read locks. Only one writer is allowed to acquire a
 * write lock at any given time. A fiber's read lock is upgraded into a write
 * lock when it acquires a write lock while no other fiber holds a read lock;
 * when two readers both try to upgrade, they wait for each other and neither
 * upgrade completes. A fiber that has a write lock may acquire other write
 * locks or read locks.
 *
 * A lock made with `make` lets a new reader in whenever no fiber holds the
 * write lock, so readers that keep overlapping can starve a writer forever. In
 * a lock made with `makeWithWriterPriority`, writers that wait in `writeLock`,
 * `withWriteLock`, `lock` or `withLock` have priority over new readers: while
 * one waits, a fiber that holds no read lock cannot acquire one. A fiber that
 * already holds a read lock can still acquire more, so reentrant readers don't
 * deadlock. A fiber forked while its parent holds a read lock does not share
 * it, though: if the parent waits for such a child to acquire a read lock while
 * a writer is waiting, neither can make progress. Committing `acquireWrite`
 * directly doesn't register the writer as waiting.
 *
 * Locks belong to the fiber that commits the acquiring transaction, so release
 * them on that same fiber. A fiber forked while its parent holds a lock does
 * not share it, and operators that run an effect on another fiber, such as
 * `timeout`, acquire the lock for that other fiber.
 *
 * The two primary methods of this structure are `readLock`, which acquires a
 * read lock in a scoped context, and `writeLock`, which acquires a write lock
 * in a scoped context.
 *
 * Although located in the STM package, there is no need for locks within STM
 * transactions. However, this lock can be useful in effectful code, to provide
 * consistent read/write access to mutable state; and being in STM allows this
 * structure to be composed into more complicated concurrent structures that are
 * consumed from effectful code.
 *
 * {{{
 * import zio._
 *
 * val program: UIO[(Int, Int)] =
 *   for {
 *     lock    <- TReentrantLock.make.commit
 *     counter <- Ref.make(0)
 *     _       <- ZIO.foreachParDiscard(1 to 10) { _ =>
 *                  lock.withWriteLock(counter.update(_ + 1))
 *                }
 *     readers <- ZIO.scoped(lock.readLock *> lock.readLock)
 *     total   <- counter.get
 *   } yield (readers, total)
 * // (2,10)
 * }}}
 *
 * @see
 *   [[https://zio.dev/reference/stm/treentrantlock/ TReentrantLock]]
 */
final class TReentrantLock private (data: TRef[LockState], writerPriority: Boolean) {

  /**
   * With writer priority, the number of fibers waiting for a write lock in
   * `writeLock` or `withWriteLock`. While it is positive, fibers that hold no
   * read lock can't acquire one. A retried transaction discards its writes, so
   * a writer registers here in a transaction of its own before it waits.
   */
  private val waitingWriters: TRef[Int] = TRef.unsafeMake(0)

  /**
   * Acquires a read lock. The transaction will suspend until no other fiber is
   * holding a write lock and, with writer priority, unless the fiber that
   * commits it already holds a read lock, until no fiber is waiting for a write
   * lock in `writeLock` or `withWriteLock`. Succeeds with the number of read
   * locks held by the fiber that commits it.
   */
  lazy val acquireRead: USTM[Int] = adjustRead(1)

  /**
   * Acquires a write lock. The transaction will suspend until no other fibers
   * are holding read or write locks. Succeeds with the number of write locks
   * held by the fiber that commits it.
   *
   * Committed on its own, this transaction doesn't hold back new readers while
   * it waits, so readers that keep overlapping can starve it; with writer
   * priority, `writeLock` and `withWriteLock` do hold them back.
   */
  lazy val acquireWrite: USTM[Int] =
    ZSTM.Effect { (journal, fiberId, _) =>
      val n        = tryAcquireWrite(journal, fiberId)
      val acquired = n > 0
      if (!acquired) throw ZSTM.RetryException
      n
    }

  /**
   * Acquires a write lock if it is free, and otherwise registers the fiber as a
   * waiting writer. Succeeds with the number of write locks the fiber holds, or
   * 0 when it registered.
   */
  private lazy val acquireWriteOrRegister: USTM[Int] =
    ZSTM.Effect { (journal, fiberId, _) =>
      val n        = tryAcquireWrite(journal, fiberId)
      val acquired = n > 0
      if (!acquired) waitingWriters.unsafeSet(journal, waitingWriters.unsafeGet(journal) + 1)
      n
    }

  /**
   * Acquires a write lock for a fiber registered by `acquireWriteOrRegister`,
   * and deregisters it in the same transaction.
   */
  private lazy val acquireWriteRegistered: USTM[Int] =
    ZSTM.Effect { (journal, fiberId, _) =>
      val n        = tryAcquireWrite(journal, fiberId)
      val acquired = n > 0
      if (!acquired) throw ZSTM.RetryException
      waitingWriters.unsafeSet(journal, waitingWriters.unsafeGet(journal) - 1)
      n
    }

  /**
   * Undoes `acquireWriteWaiting` for a registered writer that was interrupted.
   * The interruption can arrive after `acquireWriteRegistered` committed, so
   * the fiber may hold the write lock it waited for, and is then no longer
   * registered: the transaction releases that lock. Otherwise the fiber is
   * still registered, and the transaction deregisters it. A registered writer
   * held no write lock when it registered, so a write lock it holds now is the
   * one it waited for.
   */
  private lazy val releaseOrDeregisterWriter: USTM[Unit] =
    fiberWriteLocks.flatMap { n =>
      val holdsWriteLock = n > 0
      if (holdsWriteLock) releaseWrite.unit
      else waitingWriters.update(_ - 1)
    }

  /**
   * With writer priority: acquires a write lock, registered as a waiting writer
   * while it waits, so that new readers don't starve it. Must run in an
   * uninterruptible region: only the effects passed to `restore` are
   * interruptible. An interrupted writer releases the lock if it got it, and
   * deregisters otherwise.
   */
  private def acquireWriteWaiting(restore: ZIO.InterruptibilityRestorer)(implicit trace: Trace): UIO[Int] =
    acquireWriteOrRegister.commit.flatMap { n =>
      val acquired = n > 0
      if (acquired) ZIO.succeed(n)
      else restore(acquireWriteRegistered.commit).onInterrupt(releaseOrDeregisterWriter.commit)
    }

  /**
   * Acquires a write lock for the fiber if no other fiber holds a lock, and
   * succeeds with the number of write locks it then holds; otherwise changes
   * nothing and returns 0.
   */
  private def tryAcquireWrite(journal: ZSTM.internal.Journal, fiberId: FiberId): Int =
    data.unsafeGet(journal) match {
      case readLock: ReadLock if readLock.noOtherHolder(fiberId) =>
        data.unsafeSet(journal, WriteLock(1, readLock.readLocks(fiberId), fiberId))
        1

      case WriteLock(n, m, `fiberId`) =>
        data.unsafeSet(journal, WriteLock(n + 1, m, fiberId))
        n + 1

      case _ => 0
    }

  /**
   * Acquires a write lock in a scoped context, for applications that only need
   * a reentrant lock, without a distinction between readers and writers. The
   * same as `writeLock`.
   */
  def lock(implicit trace: Trace): ZIO[Scope, Nothing, Int] = writeLock

  /**
   * Determines if any fiber has a read or write lock.
   */
  def locked: USTM[Boolean] =
    (readLocked zipWith writeLocked)(_ || _)

  /**
   * Obtains a read lock in a scoped context, waiting while another fiber holds
   * a write lock or, with writer priority and unless this fiber already holds a
   * read lock, waits for one, and releases it when the scope is closed.
   * Succeeds with the number of read locks the fiber holds.
   */
  def readLock(implicit trace: Trace): ZIO[Scope, Nothing, Int] =
    ZIO.acquireRelease(acquireRead.commit)(_ => releaseRead.commit)

  /**
   * Retrieves the total number of acquired read locks, across all fibers.
   */
  def readLocks: USTM[Int] = data.get.map(_.readLocks)

  /**
   * Retrieves the number of read locks held by the fiber that commits the
   * transaction.
   */
  def fiberReadLocks: USTM[Int] =
    ZSTM.Effect((journal, fiberId, _) => data.unsafeGet(journal).readLocks(fiberId))

  /**
   * Retrieves the number of write locks held by the fiber that commits the
   * transaction.
   */
  def fiberWriteLocks: USTM[Int] =
    ZSTM.Effect((journal, fiberId, _) => data.unsafeGet(journal).writeLocks(fiberId))

  /**
   * Determines if any fiber has a read lock.
   */
  def readLocked: USTM[Boolean] = data.get.map(_.readLocks > 0)

  /**
   * Releases a read lock held by the fiber that commits the transaction.
   * Succeeds with the number of read locks that fiber still holds.
   */
  lazy val releaseRead: USTM[Int] = adjustRead(-1)

  /**
   * Releases a write lock held by the fiber that commits the transaction.
   * Succeeds with the number of write locks that fiber still holds. Releasing
   * the last write lock keeps the read locks the fiber holds. When the fiber
   * holds no write lock, the transaction dies with a
   * `java.lang.RuntimeException`.
   */
  lazy val releaseWrite: USTM[Int] =
    ZSTM.Effect { (journal, fiberId, _) =>
      val res = data.unsafeGet(journal) match {
        case WriteLock(1, m, `fiberId`) => ReadLock(fiberId, m)
        case WriteLock(n, m, `fiberId`) if n > 1 =>
          WriteLock(n - 1, m, fiberId)
        case s => die(s"Defect: Fiber $fiberId releasing write lock it does not hold: $s")
      }
      data.unsafeSet(journal, res)
      res.writeLocks(fiberId)
    }

  /**
   * Runs the specified workflow with a write lock. The same as `withWriteLock`.
   */
  def withLock[R, E, A](zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A] =
    withWriteLock(zio)

  /**
   * Runs the specified workflow with a read lock, waiting while another fiber
   * holds a write lock or, with writer priority and unless this fiber already
   * holds a read lock, waits for one. The lock is released when the workflow
   * completes, whether by success, failure, or interruption.
   */
  def withReadLock[R, E, A](zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A] =
    // See `withWriteLock`.
    ZSTM.acquireReleaseWith(acquireRead)(_ => releaseRead.commit)(_ => zio)

  /**
   * Runs the specified workflow with a write lock, waiting while another fiber
   * holds a read or write lock. With writer priority, fibers that hold no read
   * lock can't acquire one while it waits. The lock is released when the
   * workflow completes, whether by success, failure, or interruption.
   */
  def withWriteLock[R, E, A](zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A] =
    if (writerPriority)
      // `acquireWriteWaiting` releases the lock if the fiber is interrupted as it gets it, and `ensuring` is in place
      // before `zio` can be interrupted.
      ZIO.uninterruptibleMask(restore => acquireWriteWaiting(restore) *> restore(zio).ensuring(releaseWrite.commit))
    else
      // `ZSTM.acquireReleaseWith` records the commit of `acquireWrite` in the step that commits it, so the lock is
      // released even when the fiber is interrupted right after that commit, before `zio` starts.
      ZSTM.acquireReleaseWith(acquireWrite)(_ => releaseWrite.commit)(_ => zio)

  /**
   * Obtains a write lock in a scoped context, waiting while another fiber holds
   * a read or write lock, and releases it when the scope is closed. With writer
   * priority, fibers that hold no read lock can't acquire one while it waits,
   * and the wait can be interrupted. Succeeds with the number of write locks
   * the fiber holds.
   */
  def writeLock(implicit trace: Trace): ZIO[Scope, Nothing, Int] =
    if (writerPriority)
      // Not `acquireRelease`: its acquisition is uninterruptible, so a waiting writer could not be interrupted, and
      // would keep new readers out until it gets the lock.
      ZIO.uninterruptibleMask(restore => acquireWriteWaiting(restore).tap(_ => ZIO.addFinalizer(releaseWrite.commit)))
    else ZIO.acquireRelease(acquireWrite.commit)(_ => releaseWrite.commit)

  /**
   * Determines if a write lock is held by some fiber.
   */
  def writeLocked: USTM[Boolean] = data.get.map(_.writeLocks > 0)

  /**
   * Computes the number of write locks held. At most one fiber holds write
   * locks, and it may hold several by reentrancy; the result is 0 when no fiber
   * holds one.
   */
  def writeLocks: USTM[Int] = data.get.map(_.writeLocks)

  private def adjustRead(delta: Int): USTM[Int] =
    ZSTM.Effect((journal, fiberId, _) =>
      data.unsafeGet(journal) match {
        case readLock: ReadLock =>
          // With writer priority, readers that hold no read lock wait behind
          // waiting writers. Both checks run only when needed: a lock without
          // writer priority skips them, and a read of `waitingWriters` adds it
          // to the transaction's read set.
          def isNewReader: Boolean     = delta > 0 && readLock.readLocks(fiberId) == 0
          def writerIsWaiting: Boolean = waitingWriters.unsafeGet(journal) > 0
          if (writerPriority && isNewReader && writerIsWaiting) throw ZSTM.RetryException
          val res = readLock.adjust(fiberId, delta)
          data.unsafeSet(journal, res)
          res.readLocks(fiberId)

        case WriteLock(w, r, `fiberId`) =>
          val newTotal = r + delta
          if (newTotal < 0)
            die(s"Defect: Fiber $fiberId releasing read locks it does not hold, newTotal: $newTotal")
          else
            data.unsafeSet(journal, WriteLock(w, newTotal, fiberId))

          newTotal

        case _ => throw ZSTM.RetryException // another fiber is holding a write lock
      }
    )
}

/**
 * Constructors for [[TReentrantLock]].
 */
object TReentrantLock {

  private[stm] sealed abstract class LockState {
    def readLocks: Int
    def readLocks(fiberId: FiberId): Int
    val writeLocks: Int
    def writeLocks(fiberId: FiberId): Int
  }

  /**
   * This data structure describes the state of the lock when a single fiber has
   * a write lock. The fiber has an identity, and may also have acquired a
   * certain number of read locks.
   */
  private[stm] final case class WriteLock(writeLocks: Int, readLocks: Int, fiberId: FiberId) extends LockState {
    override def readLocks(fiberId0: FiberId): Int = if (fiberId0 == fiberId) readLocks else 0

    override def writeLocks(fiberId0: FiberId): Int = if (fiberId0 == fiberId) writeLocks else 0
  }

  /**
   * This data structure describes the state of the lock when no fiber holds a
   * write lock, and zero or more fibers hold read locks. The state is tracked
   * as a map from fiber identity to number of read locks acquired by the fiber.
   * This level of detail permits upgrading a read lock to a write lock.
   */
  private[stm] final class ReadLock(readers: Map[FiberId, Int]) extends LockState {

    /**
     * Computes the total number of read locks acquired.
     */
    lazy val readLocks: Int = readers.values.sum

    /**
     * Determines if there is no other holder of read locks aside from the
     * specified fiber id. If there are no other holders of read locks aside
     * from the specified fiber id, then it is safe to upgrade the read lock
     * into a write lock.
     */
    def noOtherHolder(fiberId: FiberId): Boolean =
      readers.isEmpty || (readers.size == 1 && readers.contains(fiberId))

    /**
     * Computes the number of read locks held by the specified fiber id.
     */
    def readLocks(fiberId: FiberId): Int = readers.getOrElse(fiberId, 0)

    /**
     * Adjusts the number of read locks held by the specified fiber id. Throws a
     * `java.lang.RuntimeException` when the result would be negative.
     */
    def adjust(fiberId: FiberId, adjust: Int): ReadLock = {
      val total = readLocks(fiberId)

      val newTotal = total + adjust

      new ReadLock(
        if (newTotal < 0) die(s"Defect: Fiber $fiberId releasing read lock it does not hold: $readers")
        else if (newTotal == 0) readers - fiberId
        else readers.updated(fiberId, newTotal)
      )
    }

    override val writeLocks: Int = 0

    override def writeLocks(fiberId: FiberId): Int = 0
  }
  private[stm] object ReadLock {

    /**
     * An empty read lock state, in which no fiber holds any read locks.
     */
    val empty: ReadLock = new ReadLock(Map())

    /**
     * Creates a new read lock where the specified fiber holds the specified
     * number of read locks.
     */
    def apply(fiberId: FiberId, count: Int): ReadLock =
      if (count <= 0) empty else new ReadLock(Map(fiberId -> count))
  }

  /**
   * Makes a new reentrant read/write lock. New readers get in whenever no fiber
   * holds the write lock, even while writers wait, so readers that keep
   * overlapping can starve writers. See `makeWithWriterPriority`.
   */
  def make: USTM[TReentrantLock] =
    ZSTM.succeed(unsafe.make()(Unsafe.unsafe))

  /**
   * Makes a new reentrant read/write lock in which writers waiting in
   * `writeLock`, `withWriteLock`, `lock` or `withLock` have priority over new
   * readers, so readers that keep overlapping can't starve them.
   *
   * While a writer waits, a fiber that holds no read lock can't acquire one. A
   * fiber forked while its parent holds a read lock doesn't share it: if the
   * parent waits for such a child to acquire a read lock, for example in
   * `foreachPar`, `zipPar`, `race` or `timeout`, while a writer waits, neither
   * can make progress.
   */
  def makeWithWriterPriority: USTM[TReentrantLock] =
    ZSTM.succeed(unsafe.makeWithWriterPriority()(Unsafe.unsafe))

  /**
   * Constructors that run outside of a transaction and need an implicit
   * `Unsafe`.
   */
  object unsafe {

    /**
     * Creates a `TReentrantLock` that no fiber holds, right away, outside of a
     * transaction.
     */
    def make()(implicit unsafe: Unsafe): TReentrantLock =
      new TReentrantLock(TRef.unsafeMake[LockState](ReadLock.empty), writerPriority = false)

    /**
     * Creates a `TReentrantLock` with writer priority that no fiber holds,
     * right away, outside of a transaction. See
     * `TReentrantLock.makeWithWriterPriority`.
     */
    def makeWithWriterPriority()(implicit unsafe: Unsafe): TReentrantLock =
      new TReentrantLock(TRef.unsafeMake[LockState](ReadLock.empty), writerPriority = true)
  }

  private def die(message: String): Nothing =
    throw new RuntimeException(message)
}
