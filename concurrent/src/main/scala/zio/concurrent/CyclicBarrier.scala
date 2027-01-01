package zio.concurrent

import zio._
import zio.stacktracer.TracingImplicits.disableAutoTrace

/**
 * A synchronization aid that allows a set of fibers to all wait for each other
 * to reach a common barrier point.
 *
 * CyclicBarriers are useful in programs involving a fixed sized party of fibers
 * that must occasionally wait for each other. The barrier is called cyclic
 * because it can be re-used after the waiting fibers are released.
 *
 * A CyclicBarrier supports an optional action command that is run once per
 * barrier point, after the last fiber in the party arrives, but before any
 * fibers are released. This barrier action is useful for updating shared-state
 * before any of the parties continue. A fiber that calls `await` while the
 * action is still running joins the next cycle.
 *
 * When a waiting party is interrupted, the barrier breaks: the other waiting
 * parties fail with `()`, and later calls to `await` fail with `()` until
 * `reset` is called.
 *
 * Once the last party has arrived, only the action decides how the cycle ends:
 * `reset` or the interruption of a waiting party no longer affects the other
 * parties of that cycle. When the action dies or is interrupted, the waiting
 * parties of the cycle fail with `()`, and the barrier breaks. The barrier does
 * not break if, while the action was running, `reset` was called or all parties
 * of the next cycle arrived.
 *
 * {{{
 * import zio._
 *
 * val tickets: UIO[List[Int]] =
 *   for {
 *     barrier <- CyclicBarrier.make(3)
 *     arrived <- ZIO
 *                  .foreachPar(List("a", "b", "c"))(_ => barrier.await)
 *                  .orElseSucceed(Nil)
 *   } yield arrived.sorted // List(0, 1, 2)
 * }}}
 *
 * @see
 *   [[https://zio.dev/reference/sync/cyclicbarrier/ CyclicBarrier]]
 */
final class CyclicBarrier private (
  /** The number of parties required to trip this barrier. */
  val parties: Int,
  _action: UIO[Any]
) {
  import CyclicBarrier.{newPromise, trace}

  @volatile private var _broken: Boolean           = false
  @volatile private var _lock: Promise[Unit, Unit] = newPromise()
  @volatile private var _waiting: Int              = 0

  private val semaphore = Semaphore.unsafe.make(1)(Unsafe)

  /**
   * Breaks the barrier, unless the cycle that `lock` belongs to is no longer
   * the current one: then its last party has arrived, or the barrier was reset.
   */
  private def break(lock: Promise[Unit, Unit]): UIO[Unit] =
    semaphore.withPermit(ZIO.succeed {
      if (_lock eq lock) {
        _broken = true
        lock.unsafe.done(Exit.failUnit)(Unsafe)
      }
    })

  /**
   * Unsafely resets the barrier to its initial state. Breaks any waiting party.
   *
   * '''NOTE''': This method must only be called when holding a permit!
   */
  private def resetUnsafe(): Unit = {
    if (_waiting != 0) {
      _lock.unsafe.done(Exit.failUnit)(Unsafe)
      _waiting = 0
    }
    _lock = newPromise()
    _broken = false
  }

  /**
   * Waits until all parties have invoked await on this barrier. Fails if the
   * barrier is broken.
   *
   * Returns the number of parties that had still to arrive when this one did:
   * `parties - 1` for the first party of a cycle and `0` for the last. Fails
   * with `()` when the barrier is already broken, and when it breaks while
   * waiting (because of `reset`, the interruption of another waiting party, or
   * a barrier action that dies or is interrupted). The party that runs the
   * action fails with the cause of the action.
   */
  val await: IO[Unit, Int] =
    ZIO.uninterruptibleMask { restore =>
      semaphore.withPermit {
        ZIO.succeed {
          if (_broken) Exit.failUnit
          else {
            val nParties = parties
            val waiting  = _waiting + 1
            val lock     = _lock
            val f =
              if (waiting == nParties) {
                // Start the next cycle before the action runs, so that a fiber
                // that arrives from now on does not wait for the lock of this one.
                val nextLock = newPromise()
                _waiting = 0
                _lock = nextLock
                restore(_action).onError { _ =>
                  break(nextLock) *> ZIO.succeed(lock.unsafe.done(Exit.failUnit)(Unsafe))
                } *> ZIO.succeed(lock.unsafe.done(Exit.unit)(Unsafe))
              } else {
                _waiting = waiting
                restore(lock.await).onInterrupt(break(lock))
              }
            val remaining = nParties - waiting
            f.as(remaining)
          }
        }
      }.flatten
    }

  /**
   * Queries if this barrier is in a broken state. It becomes `true` when a
   * waiting party is interrupted before the last party arrives, or when the
   * barrier action does not succeed (unless `reset` was called or all parties
   * of the next cycle arrived in the meantime), and `false` again after
   * `reset`.
   */
  def isBroken: UIO[Boolean] =
    ZIO.succeed(_broken)

  /**
   * The number of parties currently waiting for the last party of their cycle
   * to arrive. It does not count the parties of a cycle whose barrier action is
   * running. After a waiting party is interrupted, it still counts the parties
   * that were waiting when the barrier broke, until `reset`.
   */
  def waiting: UIO[Int] =
    ZIO.succeed(_waiting)

  /**
   * Resets the barrier to its initial state. Breaks any waiting party.
   *
   * The waiting parties fail with `()`. Afterwards the barrier is not broken
   * and no party is waiting. A cycle whose barrier action is running is not
   * affected: its parties are released when the action succeeds.
   */
  def reset: UIO[Unit] =
    semaphore.withPermit(ZIO.succeed(resetUnsafe()))

}

/** Constructors for [[CyclicBarrier]]. */
object CyclicBarrier {
  private implicit def trace: Trace = Trace.empty

  /**
   * Creates a barrier for `parties` fibers, with no barrier action. `parties`
   * is not checked: with `0`, `await` does not complete until the barrier is
   * reset or broken, and then fails with `()`.
   */
  def make(parties: Int): UIO[CyclicBarrier] =
    make(parties, Exit.unit)

  /**
   * Creates a barrier for `parties` fibers that runs `action` each time the
   * last party arrives, on that party's fiber, before the waiting parties are
   * released. When `action` dies, that last party dies with the same defect,
   * and the other parties of the cycle fail with `()`.
   */
  def make(parties: Int, action: UIO[Any]): UIO[CyclicBarrier] =
    ZIO.succeed(new CyclicBarrier(parties, action))

  private def newPromise(): Promise[Unit, Unit] =
    Promise.unsafe.make(FiberId.None)(Unsafe)
}
