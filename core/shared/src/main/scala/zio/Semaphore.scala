/*
 * Copyright 2018-2024 John A. De Goes and the ZIO Contributors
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

package zio

import zio.stacktracer.TracingImplicits.disableAutoTrace
import zio.stm.TSemaphore

import java.util.concurrent.atomic.{AtomicLong, AtomicReference}
import scala.annotation.tailrec

/**
 * An asynchronous semaphore, which is a generalization of a mutex. Semaphores
 * have a certain number of permits, which can be held and released concurrently
 * by different parties. Attempts to acquire more permits than available result
 * in the acquiring fiber being suspended until the specified number of permits
 * become available. Attempts to acquire more permits than the semaphore was
 * made with die, because they could never succeed.
 *
 * {{{
 * def fetch(id: Int): UIO[String] = ZIO.succeed(s"page-\$id")
 *
 * val pages: UIO[List[String]] =
 *   for {
 *     semaphore <- Semaphore.make(permits = 2)
 *     results <- ZIO.foreachPar((1 to 5).toList) { id =>
 *                  semaphore.withPermit(fetch(id)) // at most 2 at a time
 *                }
 *   } yield results
 * // succeeds with List(page-1, page-2, page-3, page-4, page-5)
 * }}}
 *
 * If you need functionality that `Semaphore` doesn't provide, use a
 * [[zio.stm.TSemaphore]] and define it in a [[zio.stm.ZSTM]] transaction.
 *
 * @see
 *   [[https://zio.dev/reference/concurrency/semaphore/ Semaphore]]
 */
sealed trait Semaphore extends Serializable {

  /**
   * Returns the number of available permits.
   */
  def available(implicit trace: Trace): UIO[Long]

  /**
   * Returns the number of fibers currently waiting for permits.
   */
  def awaiting(implicit trace: Trace): UIO[Long] = ZIO.succeed(0L)

  /**
   * Executes the effect, acquiring a permit if available and releasing it after
   * execution. Returns `None` if no permits were available. It does not wait
   * for a permit.
   */
  final def tryWithPermit[R, E, A](zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, Option[A]] =
    tryWithPermits(1L)(zio)

  /**
   * Executes the effect, acquiring `n` permits if available and releasing them
   * after execution. Returns `None`, without waiting, if fewer than `n` permits
   * were available. With `n` equal to 0 it runs the effect. Dies with an
   * `IllegalArgumentException` when `n` is negative.
   */
  def tryWithPermits[R, E, A](n: Long)(zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, Option[A]] =
    ZIO.none

  /**
   * Executes the specified workflow, acquiring a permit immediately before the
   * workflow begins execution and releasing it immediately after the workflow
   * completes execution, whether by success, failure, or interruption. When no
   * permit is available, it waits for one, and the wait can be interrupted.
   * Dies with an `IllegalArgumentException` when the semaphore was made without
   * any permit.
   */
  def withPermit[R, E, A](zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A]

  /**
   * Returns a scoped workflow that describes acquiring a permit as the
   * `acquire` action and releasing it as the `release` action. Dies with an
   * `IllegalArgumentException` when the semaphore was made without any permit.
   *
   * If the scope is closed while the workflow waits, the wait ends, even in an
   * uninterruptible region: the workflow fails with an interruption, and holds
   * no permit.
   */
  def withPermitScoped(implicit trace: Trace): ZIO[Scope, Nothing, Unit]

  /**
   * Executes the specified workflow, acquiring the specified number of permits
   * immediately before the workflow begins execution and releasing them
   * immediately after the workflow completes execution, whether by success,
   * failure, or interruption. With `n` equal to 0 it runs the workflow without
   * waiting. Dies with an `IllegalArgumentException` when `n` is negative, or
   * more than the number of permits the semaphore was made with.
   */
  def withPermits[R, E, A](n: Long)(zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A]

  /**
   * Returns a scoped workflow that describes acquiring the specified number of
   * permits and releasing them when the scope is closed. Dies with an
   * `IllegalArgumentException` when `n` is negative, or more than the number of
   * permits the semaphore was made with.
   *
   * If the scope is closed while the workflow waits, the wait ends, even in an
   * uninterruptible region: the workflow fails with an interruption, and holds
   * no permit.
   */
  def withPermitsScoped(n: Long)(implicit trace: Trace): ZIO[Scope, Nothing, Unit]

}

/**
 * Constructors for [[Semaphore]].
 */
object Semaphore {

  /**
   * Creates a new `Semaphore` with the specified number of permits. The number
   * is not checked: with a negative number, `available` returns it and
   * `withPermit` dies.
   */
  def make(permits: => Long)(implicit trace: Trace): UIO[Semaphore] =
    ZIO.succeed(unsafe.make(permits)(Unsafe.unsafe))

  /**
   * Constructors that create a `Semaphore` outside of a ZIO effect. They need
   * an implicit `Unsafe` value.
   */
  object unsafe {

    /**
     * Creates a new `Semaphore` with the specified number of permits, outside
     * of a ZIO effect.
     */
    def make(permits: Long)(implicit unsafe: Unsafe): Semaphore =
      new Fair(permits)
  }

  /**
   * A first-in, first-out semaphore.
   *
   * It is an `AtomicLong`: the number of free permits while no fiber waits, and
   * a negative number, `Waiting` plus the permits released since and not handed
   * out yet, while some do. The waiting fibers are in a doubly linked list that
   * only the holder of this object's lock reads or changes. The number becomes
   * negative, and stops being negative, only under the lock.
   *
   *   - When no fiber waits, acquiring permits is one CAS and releasing them
   *     one atomic addition, without the lock and without allocating a waiter.
   *   - A fiber that finds too few permits takes the lock, takes the permits
   *     that are free, and joins the end of the list with the number it still
   *     misses. Only the fiber at the head of the list ever has some of its
   *     permits.
   *   - A release always adds its permits to the number. If the number was
   *     negative, it then takes the lock and hands out the permits added so far
   *     to the fibers at the head of the list, in order. Permits become free
   *     only when the list is empty: while a fiber waits, `available` returns 0
   *     and no new fiber gets ahead of the waiting ones.
   *   - An interrupted waiter takes itself out of the list in constant time and
   *     hands out the permits it had. Whether it still is in the list, read
   *     under the lock, says whether it already owns all its permits.
   */
  private final class Fair(permits: Long) extends AtomicLong(math.max(permits, 0L)) with Semaphore {
    import Fair._

    // Guarded by the lock on `this`.
    private[this] var head: Waiter = null
    private[this] var tail: Waiter = null

    // Negative when the semaphore was made with a negative number of permits: then no permit is ever free, and
    // `available` returns that number.
    private[this] val shortage: Long = math.min(permits, 0L)

    // Written under the lock, read without it by `awaiting`.
    @volatile private[this] var waiters: Long = 0L

    def available(implicit trace: Trace): UIO[Long] =
      ZIO.succeed {
        val state = get()
        if (state < 0L) 0L else state + shortage
      }

    override def awaiting(implicit trace: Trace): UIO[Long] =
      ZIO.succeed(waiters)

    // The one of `AtomicLong` is the raw number, which is negative while fibers wait.
    override def toString: String =
      s"Semaphore@${Integer.toHexString(hashCode)}"

    def withPermit[R, E, A](zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A] =
      withPermits(1L)(zio)

    def withPermitScoped(implicit trace: Trace): ZIO[Scope, Nothing, Unit] =
      withPermitsScoped(1L)

    def withPermits[R, E, A](n: Long)(zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A] =
      if (n > 0L && n <= permits)
        ZIO.uninterruptibleMask { restore =>
          if (tryAcquire(n)) runThenRelease(n, restore(zio))
          else {
            val waiter = acquireOrWait(n)
            if (waiter eq Acquired) runThenRelease(n, restore(zio))
            else {
              // One fold covers the wait and `zio`: `leave` releases the permits when the fiber already had them all.
              restore(await(waiter).flatMap(_ => zio)).foldCauseZIO(
                cause => {
                  leave(waiter)
                  Exit.failCause(cause)
                },
                releaseAfterSuccess[A](n)
              )
            }
          }
        }
      else if (n == 0L) zio
      else ZIO.die(impossiblePermits(n, permits))

    def withPermitsScoped(n: Long)(implicit trace: Trace): ZIO[Scope, Nothing, Unit] =
      if (n > 0L && n <= permits)
        ZIO.uninterruptibleMask { restore =>
          val waiter = if (tryAcquire(n)) Acquired else acquireOrWait(n)
          if (waiter eq Acquired) ZIO.addFinalizer(ZIO.succeed(release(n))).unit
          else {
            val leaveWhenScopeCloses =
              ZIO.addFinalizer {
                ZIO.fiberIdWith { closerId =>
                  leave(waiter)
                  interruptWait(waiter, closerId)
                  Exit.unit
                }
              }
            // A fiber that stops waiting leaves at once: its scope can stay open for long, and the fibers behind it
            // would wait until then.
            leaveWhenScopeCloses *> restore(await(waiter)).catchAllCause { cause =>
              leave(waiter)
              // The finalizer keeps `waiter` until the scope closes: without its callback, it doesn't keep the fiber.
              waiter.set(Exit.unit)
              Exit.failCause(cause)
            }
          }
        }
      else if (n == 0L) ZIO.unit
      else ZIO.die(impossiblePermits(n, permits))

    override def tryWithPermits[R, E, A](n: Long)(zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, Option[A]] =
      if (n > 0L)
        ZIO.uninterruptibleMask { restore =>
          if (tryAcquire(n)) runThenRelease(n, restore(zio.asSome))
          else Exit.none
        }
      else if (n == 0L) zio.asSome
      else ZIO.die(negativePermits(n))

    /**
     * Runs `zio`, then releases `n` permits whether it succeeds, fails or is
     * interrupted. It must run where interruption is disabled.
     */
    private def runThenRelease[R, E, A](n: Long, zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A] =
      zio.foldCauseZIO(releaseAfterFailure[E](n), releaseAfterSuccess[A](n))

    private def releaseAfterFailure[E](n: Long): Cause[E] => Exit[E, Nothing] =
      if (n == 1L) releaseOneAfterFailure.asInstanceOf[Cause[E] => Exit[E, Nothing]]
      else { cause =>
        release(n)
        Exit.failCause(cause)
      }

    private def releaseAfterSuccess[A](n: Long): A => Exit[Nothing, A] =
      if (n == 1L) releaseOneAfterSuccess.asInstanceOf[A => Exit[Nothing, A]]
      else { a =>
        release(n)
        Exit.succeed(a)
      }

    // `withPermit` releases one permit: these do it without allocating a closure on each call.
    private[this] val releaseOneAfterFailure: Cause[Any] => Exit[Any, Nothing] = { cause =>
      release(1L)
      Exit.failCause(cause)
    }
    private[this] val releaseOneAfterSuccess: Any => Exit[Nothing, Any] = { a =>
      release(1L)
      Exit.succeed(a)
    }

    /**
     * Takes `n` permits if they are free and no fiber waits, without the lock.
     */
    @tailrec
    private def tryAcquire(n: Long): Boolean = {
      val state = get()
      if (state < n) false
      else if (compareAndSet(state, state - n)) true
      else tryAcquire(n)
    }

    /**
     * Takes `n` permits, returning `Acquired`, or the free ones and a place at
     * the end of the list, returning the new waiter.
     */
    private def acquireOrWait(n: Long): Waiter =
      synchronized {
        var waiter: Waiter = null
        while (waiter eq null) {
          val state = get()
          if (state < 0L) waiter = append(n, n)
          // No fiber waits: releases and other acquisitions change the number without the lock, hence the CAS.
          else if (state >= n) { if (compareAndSet(state, state - n)) waiter = Acquired }
          else if (compareAndSet(state, Waiting)) waiter = append(n, n - state)
        }
        waiter
      }

    private def append(requested: Long, missing: Long): Waiter = {
      val waiter = new Waiter(requested, missing)
      if (tail eq null) head = waiter
      else {
        tail.next = waiter
        waiter.prev = tail
      }
      tail = waiter
      waiters += 1
      waiter
    }

    private def unlink(waiter: Waiter): Unit = {
      val prev = waiter.prev
      val next = waiter.next
      if (prev eq null) head = next else prev.next = next
      if (next eq null) tail = prev else next.prev = prev
      waiter.prev = null
      waiter.next = null
      waiter.queued = false
      waiters -= 1
    }

    private def release(n: Long): Unit =
      if (getAndAdd(n) < 0L) wake(synchronized(handOutReleased()))

    /**
     * Hands out the permits released while fibers wait. Returns what `handOut`
     * returns. It must run under the lock.
     */
    private def handOutReleased(): Waiter = {
      val state = get()
      // The number is no longer negative when another fiber emptied the list first: the permits are free then.
      if (state < 0L) {
        val released = state - Waiting
        getAndAdd(-released)
        handOut(released)
      } else null
    }

    /**
     * Gives `n` permits to the waiters at the head of the list, and makes the
     * rest free if the list is then empty. Returns the waiters that now have
     * all their permits, linked by `next`, for `wake` to resume once the lock
     * is released. It must run under the lock, while the number is negative.
     */
    private def handOut(n: Long): Waiter = {
      var left              = n
      var woken: Waiter     = null
      var lastWoken: Waiter = null
      while (left > 0L && (head ne null)) {
        val waiter = head
        if (waiter.missing <= left) {
          left -= waiter.missing
          waiter.missing = 0L
          unlink(waiter)
          if (woken eq null) woken = waiter else lastWoken.next = waiter
          lastWoken = waiter
        } else {
          waiter.missing -= left
          left = 0L
        }
      }
      // An addition, not a `set`: releases add to the number without the lock.
      if (head eq null) getAndAdd(left - Waiting)
      woken
    }

    /**
     * Takes an interrupted waiter out of the list and hands out the permits it
     * got. If it is no longer in the list it got all of them, and releases
     * them. Does nothing the second time: a scoped waiter leaves when its wait
     * fails and when its scope closes.
     */
    private def leave(waiter: Waiter): Unit =
      wake(synchronized {
        if (waiter.hasLeft) null
        else if (waiter.queued) {
          waiter.hasLeft = true
          unlink(waiter)
          handOut(waiter.requested - waiter.missing)
        } else {
          waiter.hasLeft = true
          getAndAdd(waiter.requested)
          handOutReleased()
        }
      })

    /**
     * Resumes the fibers of the waiters linked by `next`.
     */
    private def wake(woken: Waiter): Unit = {
      var waiter = woken
      while (waiter ne null) {
        val next = waiter.next
        waiter.next = null
        grant(waiter)
        waiter = next
      }
    }

    /**
     * Resumes the fiber of a waiter that has all its permits. If the fiber
     * stopped waiting or its scope was closed in the meantime, its permits are
     * already released, so the `Exit` must stay.
     */
    @tailrec
    private def grant(waiter: Waiter): Unit = {
      val state          = waiter.get
      val isStillWaiting = !state.isInstanceOf[Exit[?, ?]]
      if (isStillWaiting) {
        if (!waiter.compareAndSet(state, Granted)) grant(waiter)
        else if (state ne null) state.asInstanceOf[UIO[Unit] => Unit](Exit.unit)
        // Otherwise the fiber has not suspended yet: `await` sees `Granted` and goes on.
      }
    }

    /**
     * Interrupts the fiber of a waiter that left the list because another fiber
     * closed its scope. Nothing else would resume it. Does nothing to a fiber
     * that already went on.
     */
    private def interruptWait(waiter: Waiter, closerId: FiberId)(implicit trace: Trace): Unit = {
      val interruption = Exit.interrupt(closerId)
      waiter.getAndSet(interruption) match {
        case null | Granted => // `await` sees the interruption, or has ended.
        case _: Exit[?, ?]  => // The fiber has already stopped waiting.
        case callback       => callback.asInstanceOf[UIO[Unit] => Unit](interruption)
      }
    }

    /**
     * Suspends the fiber until the waiter has all its permits, or its scope is
     * closed.
     */
    private def await(waiter: Waiter)(implicit trace: Trace): UIO[Unit] =
      ZIO.Async[Any, Nothing, Unit](
        trace,
        callback =>
          // `null` suspends the fiber until `grant` or `interruptWait` calls `callback`. There is no cleanup to return
          // for an interruption: the callers of `await` call `leave`.
          if (waiter.compareAndSet(null, callback)) null
          else {
            // Something happened before the fiber could suspend, so it goes on now: with its permits, or with the
            // interruption that `interruptWait` stored when the scope was closed.
            val state = waiter.get
            if (state eq Granted) RightExitUnit else Right(state.asInstanceOf[UIO[Unit]])
          },
        blockingOnNone
      )
  }

  private object Fair {

    /**
     * The number of the semaphore when fibers wait and no permit was released
     * since the last ones were handed out. Even `Long.MaxValue` more permits
     * leave it negative.
     */
    final val Waiting = Long.MinValue

    /**
     * A fiber waiting for permits. Its value is `null` until the fiber
     * suspends, then the fiber's callback, then `Granted` once it has all its
     * permits, or an `Exit` once the fiber stopped waiting or its scope is
     * closed. `missing`, `prev`, `next`, `queued` and `hasLeft` are guarded by
     * the semaphore's lock.
     */
    final class Waiter(val requested: Long, var missing: Long) extends AtomicReference[AnyRef](null) {
      var prev: Waiter    = null
      var next: Waiter    = null
      var queued: Boolean = true
      // Whether the fiber gave up waiting, or its scope closed.
      var hasLeft: Boolean = false
    }

    /**
     * What `acquireOrWait` returns when the fiber got all its permits.
     */
    val Acquired: Waiter = new Waiter(0L, 0L)

    val Granted: AnyRef = new AnyRef

    val RightExitUnit: Right[Nothing, UIO[Unit]] = Right(Exit.unit)

    val blockingOnNone: () => FiberId = () => FiberId.None

    def negativePermits(n: Long): IllegalArgumentException =
      new IllegalArgumentException(s"Unexpected negative `$n` permits requested.")

    def impossiblePermits(n: Long, permits: Long): IllegalArgumentException =
      if (n < 0L) negativePermits(n)
      else new IllegalArgumentException(s"`$n` permits requested from a semaphore made with `$permits`.")
  }
}
