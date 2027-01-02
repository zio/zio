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
import java.util.function.IntFunction
import scala.annotation.tailrec
import scala.runtime.AbstractFunction1

/**
 * An asynchronous semaphore, which is a generalization of a mutex. Semaphores
 * have a certain number of permits, which can be held and released concurrently
 * by different parties. Attempts to acquire more permits than available result
 * in the acquiring fiber being suspended until the specified number of permits
 * become available.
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
   * Returns the number of available permits. This is 0 while any fiber waits.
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
   */
  def withPermit[R, E, A](zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A]

  /**
   * Returns a scoped workflow that describes acquiring a permit as the
   * `acquire` action and releasing it as the `release` action.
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
   * waiting. Dies with an `IllegalArgumentException` when `n` is negative.
   */
  def withPermits[R, E, A](n: Long)(zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A]

  /**
   * Returns a scoped workflow that describes acquiring the specified number of
   * permits and releasing them when the scope is closed. Dies with an
   * `IllegalArgumentException` when `n` is negative.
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
   * `withPermit` waits.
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
   * The sign bit of a semaphore's state, set while fibers are queued. Adding it
   * flips it and leaves the other bits alone.
   */
  private final val Queued = Long.MinValue

  /** What a `Waiter` holds until its fiber suspends or is resumed. */
  private val Pending: AnyRef = new AnyRef

  /** What a `Waiter` holds once its fiber has gone on, or is about to. */
  private val Resumed: AnyRef = new AnyRef

  private val blockingOnNone: () => FiberId = () => FiberId.None

  /**
   * What a continuation returns to pass on the value or the cause that it was
   * given. While the run loop unwinds the stack, a continuation that returns
   * null makes it carry on to the next frame with what it already has. That
   * saves an `Exit` and a turn of the loop on each call.
   *
   * Use it only in a `FoldZIO`, whose continuations are always called while
   * unwinding. Those of a `FlatMap` are not: if its first effect is a `Sync`,
   * the run loop calls the continuation directly and would run the null as the
   * next effect. `SemaphoreSpec` has tests that fail if the run loop changes.
   */
  private final val PassOn = null

  /**
   * A fiber waiting for `n` permits. Each execution makes its own, so it may
   * hold the state of one wait.
   *
   * Its value starts as `Pending`. If the fiber suspends first, the value
   * becomes the fiber's callback, and `resume` calls it with the effect to go
   * on with. If `resume` comes first, it stores the effect, and the fiber takes
   * it instead of suspending. Either way the value ends as `Resumed`. The
   * waiter is itself the function that registers the callback, which saves a
   * closure per wait.
   *
   * `resumption` is what the fiber goes on with once it has its permits. The
   * lock of the semaphore guards the variables, except that `next` also links
   * the waiters that `grantWaiters` returns, and those belong to its caller.
   *
   * `holding` is set once the waiter owns its permits, and `cancelled` by the
   * first `abandon`.
   */
  private final class Waiter(val n: Long, val resumption: ZIO.Erased)
      extends AtomicReference[AnyRef](Pending)
      with ((ZIO.Erased => Unit) => Either[UIO[Any], ZIO.Erased]) {

    var prev: Waiter       = null
    var next: Waiter       = null
    var holding: Boolean   = false
    var cancelled: Boolean = false

    override def apply(callback: ZIO.Erased => Unit): Either[UIO[Any], ZIO.Erased] =
      if (compareAndSet(Pending, callback)) null
      else Right(getAndSet(Resumed).asInstanceOf[ZIO.Erased])

    /**
     * Makes the fiber go on with `effect`, now, or when it tries to suspend.
     * Does nothing if the fiber has already gone on.
     *
     * A scope that closes while a release resumes the waiter competes with it.
     * Closing the scope takes the permits back, so it sets `replace`: then
     * `effect` also replaces one that the fiber has not taken yet.
     */
    @tailrec
    def resume(effect: ZIO.Erased, replace: Boolean): Unit = {
      val previous = get
      if ((previous eq Pending) || previous.isInstanceOf[ZIO[_, _, _]]) {
        if (((previous eq Pending) || replace) && !compareAndSet(previous, effect)) resume(effect, replace)
      } else if (previous ne Resumed) {
        if (compareAndSet(previous, Resumed)) previous.asInstanceOf[ZIO.Erased => Unit](effect)
        else resume(effect, replace)
      }
    }
  }

  /**
   * One `withPermits` effect. It is the body of the uninterruptible region,
   * which acquires the permits, and the continuation that releases them after a
   * success. `Inner` is the body of the interruptible region and the
   * continuation after a failure. They replace the closures that
   * `ZIO.uninterruptibleMask` and `foldCauseZIO` would allocate.
   *
   * Many fibers can run one `WithPermits` at once, so it must not hold the
   * state of an execution.
   */
  private final class WithPermits[R, E, A](sem: Fair, n: Long, zio: ZIO[R, E, A], trace: Trace)
      extends AbstractFunction1[A, ZIO[R, E, A]]
      with IntFunction[ZIO[R, E, A]]
      with Serializable {

    override def apply(flags: RuntimeFlags): ZIO[R, E, A] =
      if (sem.tryAcquire(n)) run(flags)
      else {
        // Without this check, a null would reach the callback of the fiber. The
        // fiber would then never go on, and would keep its permits.
        val body =
          if (zio eq null) Exit.die(new NullPointerException("The effect given to withPermits is null")) else zio
        val waiter = sem.acquireOrQueue(n, body.asInstanceOf[ZIO.Erased])
        if (waiter eq null) run(flags)
        else
          // `abandon` returns the permits if the waiter did get them.
          ZIO.FoldZIO[R, E, E, A, A](
            trace,
            restore(flags, sem.await[R, E, A](waiter)(trace))(trace),
            this,
            cause => {
              sem.abandon(waiter, closerId = null)
              PassOn
            }
          )
      }

    private[this] def run(flags: RuntimeFlags): ZIO[R, E, A] = {
      val inner = new Inner[R, E, A](sem, n, zio)
      ZIO.FoldZIO[R, E, E, A, A](
        trace,
        if (RuntimeFlags.interruption(flags))
          ZIO.UpdateRuntimeFlagsWithin(trace, RuntimeFlags.enableInterruption, inner)
        else zio,
        this,
        inner
      )
    }

    override def apply(a: A): ZIO[R, E, A] = {
      sem.release(n)
      PassOn
    }
  }

  private final class Inner[R, E, A](sem: Fair, n: Long, zio: ZIO[R, E, A])
      extends AbstractFunction1[Cause[E], ZIO[R, E, A]]
      with IntFunction[ZIO[R, E, A]]
      with Serializable {

    override def apply(flags: RuntimeFlags): ZIO[R, E, A] = zio

    override def apply(cause: Cause[E]): ZIO[R, E, A] = {
      sem.release(n)
      PassOn
    }
  }

  /**
   * Runs `zio` interruptibly inside an uninterruptible region if `flags`, the
   * flags from outside that region, allow it.
   */
  private def restore[R, E, A](flags: RuntimeFlags, zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A] =
    if (RuntimeFlags.interruption(flags))
      ZIO.UpdateRuntimeFlagsWithin(trace, RuntimeFlags.enableInterruption, _ => zio)
    else zio

  /**
   * A first-in, first-out semaphore.
   *
   * Its state is one number: the free permits in the low 63 bits, and `Queued`
   * in the sign bit. So one atomic operation both changes the permits and shows
   * whether fibers are queued. With none queued, acquiring is one CAS and
   * releasing is one atomic addition.
   *
   * The bit changes only under the lock. A fiber sets it with a CAS on the
   * state in which it saw too few permits. A release between that read and the
   * CAS makes the CAS fail. A later release sees the bit and takes the lock,
   * and by then the fiber is queued. Either way no wakeup is lost.
   *
   * The bit makes the state negative, so `tryAcquire` fails for every request
   * while fibers are queued. A release gives permits to the fibers at the head
   * of the queue. A queued fiber holds none of its permits until it can have
   * all of them.
   */
  private final class Fair(permits: Long) extends AtomicLong(math.max(permits, 0L)) with Semaphore {

    /**
     * Negative if the semaphore was made with a negative number of permits.
     * Then no permit is ever free, and `available` returns that number.
     */
    private[this] val shortage: Long = math.min(permits, 0L)

    /**
     * Replaces the `toString` inherited from `AtomicLong`, which prints the
     * semaphore as if it were a number.
     */
    override def toString: String =
      s"Semaphore@${Integer.toHexString(java.lang.System.identityHashCode(this))}"

    /**
     * Guarded by `this`. The first and the last queued waiter, or null if none
     * is queued. The list is doubly linked, so any waiter can leave it in O(1).
     */
    private[this] var head: Waiter = null
    private[this] var tail: Waiter = null

    /**
     * The number of queued fibers. Written under the lock, read without it by
     * `awaiting`, so that a fiber that polls `awaiting` does not hold up the
     * others.
     */
    @volatile private[this] var waiting: Long = 0L

    /**
     * Adds a waiter at the back of the queue. The caller holds the lock and has
     * set the `Queued` bit.
     */
    private[this] def enqueue(waiter: Waiter): Unit = {
      val last = tail
      waiter.prev = last
      if (last eq null) head = waiter else last.next = waiter
      tail = waiter
    }

    /**
     * Removes a queued waiter from the queue. The caller holds the lock and has
     * to clear the `Queued` bit if that leaves the queue empty.
     */
    private[this] def unlink(waiter: Waiter): Unit = {
      val prev = waiter.prev
      val next = waiter.next
      if (prev eq null) head = next else prev.next = next
      if (next eq null) tail = prev else next.prev = prev
      waiter.prev = null
      waiter.next = null
    }

    override def available(implicit trace: Trace): UIO[Long] =
      ZIO.succeed {
        val state = get()
        if (state < 0L) 0L else state + shortage
      }

    override def awaiting(implicit trace: Trace): UIO[Long] =
      ZIO.succeed(waiting)

    override def withPermit[R, E, A](zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A] =
      withPermits(1L)(zio)

    override def withPermitScoped(implicit trace: Trace): ZIO[Scope, Nothing, Unit] =
      withPermitsScoped(1L)

    override def withPermits[R, E, A](n: Long)(zio: ZIO[R, E, A])(implicit trace: Trace): ZIO[R, E, A] =
      if (n > 0L)
        ZIO.UpdateRuntimeFlagsWithin(trace, RuntimeFlags.disableInterruption, new WithPermits(this, n, zio, trace))
      else if (n == 0L) zio
      else negative(n)

    override def withPermitsScoped(n: Long)(implicit trace: Trace): ZIO[Scope, Nothing, Unit] =
      if (n < 0L) negative(n)
      else if (n == 0L) ZIO.unit
      else
        ZIO.scopeWith { scope =>
          ZIO.UpdateRuntimeFlagsWithin[Any, Nothing, Unit](
            trace,
            RuntimeFlags.disableInterruption,
            flags => {
              val waiter = if (tryAcquire(n)) null else acquireOrQueue(n, Exit.unit)
              if (waiter eq null) scope.addFinalizer(ZIO.succeed(release(n)))
              else
                // The scope can close while the fiber waits, so the finalizer
                // interrupts the wait. If the scope is already closed, the
                // finalizer runs at once. The scope can also stay open long
                // after the wait, so a fiber that stops waiting cleans up
                // itself. Only the wait is interruptible, so the fiber cannot
                // be interrupted between queuing and either cleanup.
                scope.addFinalizer(ZIO.fiberIdWith { closerId => abandon(waiter, closerId); Exit.unit }) *>
                  ZIO.FoldZIO[Any, Nothing, Nothing, Unit, Unit](
                    trace,
                    // `unit` is a step after the wait, so a fiber that is
                    // interrupted as it gets its permits still cleans up.
                    restore(flags, await[Any, Nothing, Unit](waiter).unit),
                    _ => PassOn,
                    _ => {
                      abandon(waiter, closerId = null)
                      // The finalizer keeps the waiter until the scope closes,
                      // so the waiter must not keep the callback, and with it
                      // the fiber. A wakeup that is on its way finds nothing to
                      // call, which is right, since the fiber has gone on.
                      waiter.set(Resumed)
                      PassOn
                    }
                  )
            }
          )
        }

    override def tryWithPermits[R, E, A](n: Long)(zio: ZIO[R, E, A])(implicit
      trace: Trace
    ): ZIO[R, E, Option[A]] =
      if (n < 0L) negative(n)
      else if (n == 0L) zio.asSome
      else
        ZIO.UpdateRuntimeFlagsWithin(
          trace,
          RuntimeFlags.disableInterruption,
          flags =>
            if (tryAcquire(n)) {
              val inner = new Inner[R, E, A](this, n, zio)
              ZIO.FoldZIO[R, E, E, A, Option[A]](
                trace,
                if (RuntimeFlags.interruption(flags))
                  ZIO.UpdateRuntimeFlagsWithin(trace, RuntimeFlags.enableInterruption, inner)
                else zio,
                a => { release(n); Exit.succeed(Some(a)) },
                inner.asInstanceOf[Cause[E] => ZIO[R, E, Option[A]]]
              )
            } else Exit.none
        )

    private[this] def negative(n: Long)(implicit trace: Trace): UIO[Nothing] =
      ZIO.die(new IllegalArgumentException(s"Unexpected negative `$n` permits requested."))

    /**
     * Takes `n` permits if they are free and no fiber is queued, without the
     * lock.
     */
    @tailrec
    def tryAcquire(n: Long): Boolean = {
      val state = get()
      if (state >= n) {
        if (compareAndSet(state, state - n)) true else tryAcquire(n)
      } else false
    }

    /**
     * Takes `n` permits and returns true, or makes sure that the `Queued` bit
     * is set and returns false. The caller holds the lock, and queues its
     * waiter before it lets go of it if the result is false.
     */
    @tailrec
    private[this] def takeOrMark(n: Long): Boolean = {
      val state = get()
      if (state >= n) {
        if (compareAndSet(state, state - n)) true else takeOrMark(n)
      }
      // With the bit already set, a release after the read above needs the lock
      // to grant permits, so it will find the waiter the caller is about to add.
      else if (state < 0L || compareAndSet(state, state + Queued)) false
      else takeOrMark(n)
    }

    /**
     * Takes `n` permits and returns null, or queues a waiter for them, whose
     * fiber goes on with `body` once it has them.
     */
    def acquireOrQueue(n: Long, body: ZIO.Erased): Waiter = {
      val waiter = new Waiter(n, body)
      synchronized {
        if (takeOrMark(n)) null
        else {
          enqueue(waiter)
          waiting += 1
          waiter
        }
      }
    }

    /**
     * Returns `n` permits, and grants them to queued fibers if there are any.
     */
    def release(n: Long): Unit =
      if (addAndGet(n) < 0L) resumeAll(synchronized(grantWaiters()))

    /**
     * Ends a wait, or a scoped acquisition: removes the waiter if it is queued,
     * and returns its permits if it holds them. Only the first call does
     * anything.
     *
     * `closerId` is null when the owner calls this. When a scope closes, it is
     * the fiber that closed the scope, and an owner that has not gone on yet is
     * interrupted. Without that, the owner would wait forever, or go on without
     * the permits returned here.
     */
    def abandon(waiter: Waiter, closerId: FiberId): Unit = {
      var interruptOwner = closerId ne null
      val granted = synchronized {
        if (waiter.cancelled) {
          interruptOwner = false
          null
        } else {
          waiter.cancelled = true
          if (waiter.holding) {
            addAndGet(waiter.n)
            grantWaiters()
          } else {
            val first = head eq waiter
            unlink(waiter)
            waiting -= 1
            if (head eq null) {
              addAndGet(Queued)
              null
            }
            // A waiter blocks the ones behind it, but only the first one may
            // have left permits free that they can use.
            else if (first) grantWaiters()
            else null
          }
        }
      }
      if (interruptOwner) waiter.resume(Exit.interrupt(closerId), replace = true)
      resumeAll(granted)
    }

    /**
     * Suspends until the semaphore resumes the waiter. No interrupt handler is
     * needed: a wakeup that races with interruption is dropped, and the owner
     * must call `abandon` afterwards.
     */
    def await[R, E, A](waiter: Waiter)(implicit trace: Trace): ZIO[R, E, A] =
      ZIO.Async[Any, Any, Any](trace, waiter, blockingOnNone).asInstanceOf[ZIO[R, E, A]]

    /**
     * Resumes the fibers of the waiters linked by `next`. Call it without the
     * lock: resuming a fiber submits it to its executor, which can run any
     * code.
     */
    @tailrec
    private[this] def resumeAll(waiter: Waiter): Unit =
      if (waiter ne null) {
        val next = waiter.next
        waiter.next = null
        waiter.resume(waiter.resumption, replace = false)
        resumeAll(next)
      }

    /**
     * Grants permits to waiters from the head, in order, while the permits
     * suffice. Removes them from the queue and returns them, linked by `next`,
     * for `resumeAll`. The caller holds the lock.
     */
    private[this] def grantWaiters(): Waiter = {
      val free          = get() & Long.MaxValue
      var left          = free
      var first: Waiter = null
      var last: Waiter  = null
      while ((head ne null) && head.n <= left) {
        val waiter = head
        left -= waiter.n
        unlink(waiter)
        waiter.holding = true
        waiting -= 1
        if (first eq null) first = waiter else last.next = waiter
        last = waiter
      }
      // An addition, since releases add to the state without the lock. A
      // release since the read above saw the bit, so it is waiting for the lock
      // and will serve whoever is still queued. Nobody takes permits while the
      // bit is set.
      if (first ne null) addAndGet(left - free + (if (head eq null) Queued else 0L))
      first
    }
  }
}
