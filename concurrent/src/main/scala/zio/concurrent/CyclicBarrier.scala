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
 * action is still running joins the next cycle. Actions run one at a time, in
 * the order of their cycles: when all parties of a cycle have arrived while an
 * earlier action is still running, the cycle first waits for that action.
 *
 * When a waiting party is interrupted, the barrier breaks: the other waiting
 * parties fail with `()`, and later calls to `await` fail with `()` until
 * `reset` is called.
 *
 * Once the last party has arrived, `reset` or the interruption of a waiting
 * party no longer affects the other parties of that cycle. When the action
 * dies, or the last party is interrupted, the waiting parties of the cycle fail
 * with `()`, all later cycles fail too, and the barrier breaks. Cycles that
 * started after a `reset` are not affected.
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

  /**
   * Completes when the action of the last full cycle, and all actions before
   * it, have ended. It fails when that cycle failed.
   */
  @volatile private var _turn: Promise[Unit, Unit] = {
    val turn = newPromise()
    turn.unsafe.done(Exit.unit)(Unsafe)
    turn
  }

  /** Changes with each `reset`. A failure only affects cycles of its epoch. */
  @volatile private var _epoch: Int = 0

  /** The epoch of the last full cycle. */
  @volatile private var _turnEpoch: Int = 0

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
    _epoch = _epoch + 1
  }

  /**
   * Runs the action of a full cycle when it is its turn, and then completes the
   * `lock` of the cycle.
   *
   * '''NOTE''': This method must only be called when holding a permit! The
   * returned effect must run without one.
   */
  private def tripUnsafe(lock: Promise[Unit, Unit], restore: ZIO.InterruptibilityRestorer): IO[Unit, Unit] = {
    // Start the next cycle before the action runs, so that a fiber that arrives
    // from now on does not wait for the lock of this one.
    val previous = _turn
    val turn     = newPromise()
    val epoch    = _epoch
    // A failure from before a reset must not break the cycles after it.
    val previousEnds = if (_turnEpoch == epoch) previous.await else previous.await.ignore
    _waiting = 0
    _lock = newPromise()
    _turn = turn
    _turnEpoch = epoch

    def end(result: Exit[Unit, Unit], turnResult: IO[Unit, Unit]): UIO[Unit] =
      ZIO.succeed {
        lock.unsafe.done(result)(Unsafe)
        turn.unsafe.done(turnResult)(Unsafe)
      }

    // Breaks the barrier even if the next cycle is already full, so that a party
    // that sees the failure also sees a broken barrier.
    def breakEpochUnsafe(): Unit =
      if (_epoch == epoch) {
        _broken = true
        _lock.unsafe.done(Exit.failUnit)(Unsafe)
      }

    val fail =
      semaphore.withPermit(ZIO.succeed(breakEpochUnsafe())) *> end(Exit.failUnit, Exit.failUnit)

    // This cycle was interrupted before its turn. An earlier action may still be
    // running, so the turn of this cycle must not end before that action does.
    val skipTurn =
      semaphore.withPermit(ZIO.succeed {
        // No later cycle waits for this turn yet, so do not keep it.
        if (_turn eq turn) _turn = previous
        breakEpochUnsafe()
      }) *> end(Exit.failUnit, previousEnds *> Exit.failUnit)

    restore(previousEnds).onError(cause => if (cause.isInterrupted) skipTurn else fail) *>
      restore(_action).onError(_ => fail) *>
      end(Exit.unit, Exit.unit)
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
              if (waiting == nParties) tripUnsafe(lock, restore)
              else {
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
   * barrier action does not succeed (unless `reset` was called in the
   * meantime), and `false` again after `reset`.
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
   *
   * Actions run one at a time, so `action` must not wait for a later cycle of
   * the same barrier to end.
   */
  def make(parties: Int, action: UIO[Any]): UIO[CyclicBarrier] =
    ZIO.succeed(new CyclicBarrier(parties, action))

  private def newPromise(): Promise[Unit, Unit] =
    Promise.unsafe.make(FiberId.None)(Unsafe)
}
