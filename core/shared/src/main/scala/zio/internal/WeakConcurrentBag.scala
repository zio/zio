package zio.internal

import zio.internal.WeakConcurrentBag.IsAlive
import zio.Duration

import java.util.concurrent.atomic.AtomicBoolean

/**
 * A [[WeakConcurrentBag]] stores a collection of values that will ultimately be
 * wrapped in a `WeakReference`, if they survive long enough in a 'nursery'.
 * Backed by [[FiberSet]] for lock-free, Loom-friendly operation with zero
 * `WeakReference` allocations on the nursery hot path and O(1) `ReferenceQueue`
 * reclamation.
 */
private[zio] class WeakConcurrentBag[A <: AnyRef](nurserySize: Int, isAlive: IsAlive[A]) { self =>
  private[this] val underlying: FiberSet[A] =
    new FiberSet[A](
      nurserySize,
      if (isAlive eq IsAlive.always) FiberSet.IsAlive.always
      else (a: A) => isAlive(a)
    )
  private[this] val autoGc = new AtomicBoolean(false)

  /**
   * Schedules a thread (if not already running) which will wake up on the
   * specified interval and remove dead references from long term storage by
   * running `gc(false)`.
   *
   * @note
   *   this method is only supported on the JVM. On Scala JS and Scala Native,
   *   it is a no-op.
   */
  def withAutoGc(every: Duration): WeakConcurrentBag[A] = {
    if (autoGc.compareAndSet(false, true)) {
      WeakConcurrentBagGc.start(self, every)
    }
    self
  }

  /**
   * Adds a new value to the weak concurrent bag, graduating nursery occupants
   * if necessary to make room.
   */
  final def add(a: A): Unit = {
    val _ = underlying.add(a)
  }

  /**
   * Removes a value from the weak concurrent bag if present.
   */
  final def remove(a: A): Boolean =
    underlying.remove(a)

  /**
   * Performs a garbage collection, which consists of graduating the nursery,
   * draining the `ReferenceQueue`, and removing dead or GC'd values.
   */
  final def gc(): Unit = underlying.gc(true)

  final def gc(force: Boolean): Unit = underlying.gc(force)

  /**
   * Moves all occupants of the nursery into weak long-term storage and drains
   * collected references.
   */
  final def graduate(): Unit = underlying.graduate()

  /**
   * Returns a weakly consistent iterator over the bag. This iterator will never
   * throw exceptions even in the presence of concurrent modifications.
   */
  final def iterator: Iterator[A] = underlying.iterator()

  /**
   * Returns the approximate size of the bag.
   */
  def size: Int = underlying.size

  override final def toString(): String = iterator.mkString("WeakConcurrentBag(", ",", ")")
}

private[zio] object WeakConcurrentBag {

  def apply[A <: AnyRef](capacity: Int, isAlive: IsAlive[A] = IsAlive.always): WeakConcurrentBag[A] =
    new WeakConcurrentBag(capacity, isAlive)

  /** Specialized Function1 that doesn't cause boxing of the Boolean */
  trait IsAlive[-A] {
    def apply(value: A): Boolean
  }

  object IsAlive {
    val always: IsAlive[Any] = _ => true
  }

}
