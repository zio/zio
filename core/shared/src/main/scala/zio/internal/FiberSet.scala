package zio.internal

import zio.internal.FiberSet.{IsAlive, LookupKey, Overflow, WeakEntry}

import java.lang.ref.{ReferenceQueue, WeakReference}
import java.util.concurrent.{ConcurrentHashMap, ThreadLocalRandom}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference, AtomicReferenceArray}
import java.util.function.Predicate
import scala.annotation.tailrec

/**
 * A lock-free, Loom-friendly concurrent weak bag/set optimized for tracking ZIO
 * fibers.
 *
 * Elements are first placed into a fixed-size, lock-free strong-reference
 * nursery (`AtomicReferenceArray`) using identity-hashed linear probing,
 * avoiding `WeakReference` allocation on the hot path for short-lived fibers.
 * When a nursery probe window is full, a live occupant is promoted to a lazily
 * initialized `ConcurrentHashMap` of identity-keyed `WeakReference`s backed by
 * a `ReferenceQueue` for amortized O(1) reclamation of garbage-collected
 * elements.
 *
 * No `synchronized` blocks or blocking locks are used, ensuring virtual threads
 * are never pinned under contention.
 */
private[zio] final class FiberSet[A <: AnyRef](
  requestedNurserySize: Int,
  isAlive: IsAlive[A]
) {
  private[this] val nurseryCapacity: Int = FiberSet.prevPowerOfTwo(requestedNurserySize)
  private[this] val nurseryMask: Int     = nurseryCapacity - 1
  private[this] val probeLimit: Int      = math.min(nurseryCapacity, FiberSet.MaxProbe)
  private[this] val nursery: AtomicReferenceArray[AnyRef] =
    new AtomicReferenceArray[AnyRef](nurseryCapacity)

  private[this] val overflowRef: AtomicReference[Overflow[A]] =
    new AtomicReference[Overflow[A]](null)

  private[this] val gcRunning: AtomicBoolean = new AtomicBoolean(false)

  private[this] val deadPredicate: Predicate[AnyRef] = new Predicate[AnyRef] {
    override def test(key: AnyRef): Boolean =
      key match {
        case entry: WeakEntry[_] =>
          val v = entry.get().asInstanceOf[A]
          (v eq null) || !isAlive(v)
        case _ => true
      }
  }

  /**
   * Adds an element to the set without blocking or acquiring monitor locks.
   * Returns `false` if the element is `null` or already present in the probed
   * nursery window.
   */
  def add(a: A): Boolean = {
    if (a eq null) return false

    val hash  = FiberSet.spreadHash(a)
    val start = hash & nurseryMask

    // Fast path: probe a small cache-line-friendly window in the nursery.
    var i = 0
    while (i < probeLimit) {
      val idx = (start + i) & nurseryMask
      val cur = nursery.get(idx)
      if (cur eq null) {
        if (nursery.compareAndSet(idx, null, a)) return true
      } else if (cur eq a) {
        return false
      }
      i += 1
    }

    // Slow path: evict one slot in the probe window and promote its occupant if still alive.
    addWithEviction(a, start)
  }

  @tailrec
  private[this] def addWithEviction(a: A, start: Int): Boolean = {
    val offset    = if (probeLimit > 1) ThreadLocalRandom.current().nextInt(probeLimit) else 0
    val evictIdx  = (start + offset) & nurseryMask
    val displaced = nursery.get(evictIdx)

    if (displaced eq null) {
      if (nursery.compareAndSet(evictIdx, null, a)) true
      else addWithEviction(a, start)
    } else if (displaced eq a) {
      false
    } else {
      val displacedA = displaced.asInstanceOf[A]
      if (!isAlive(displacedA)) {
        // Dead fiber in nursery: overwrite directly without creating a WeakReference.
        if (nursery.compareAndSet(evictIdx, displaced, a)) true
        else addWithEviction(a, start)
      } else {
        // Promote before CAS so concurrent iterators and removes never miss displacedA.
        val ov       = getOrCreateOverflow()
        val inserted = ov.put(displacedA)
        if (nursery.compareAndSet(evictIdx, displaced, a)) {
          ov.drainSome(FiberSet.DrainBatch)
          true
        } else {
          if (inserted ne null) {
            val _ = ov.map.remove(inserted)
          }
          addWithEviction(a, start)
        }
      }
    }
  }

  /**
   * Removes an element from the set without blocking or acquiring monitor
   * locks.
   */
  def remove(a: A): Boolean = {
    if (a eq null) return false

    val hash    = FiberSet.spreadHash(a)
    val start   = hash & nurseryMask
    var removed = false

    var i = 0
    while (i < probeLimit) {
      val idx = (start + i) & nurseryMask
      val cur = nursery.get(idx)
      if (cur eq a) {
        if (nursery.compareAndSet(idx, a, null)) {
          removed = true
        }
      }
      i += 1
    }

    val ov = overflowRef.get()
    if (ov ne null) {
      ov.drainSome(FiberSet.DrainBatch)
      if (ov.remove(a)) {
        removed = true
      }
    }

    removed
  }

  /**
   * Returns `true` if the set currently contains no elements.
   */
  def isEmpty: Boolean = {
    var i = 0
    while (i < nurseryCapacity) {
      if (nursery.get(i) ne null) return false
      i += 1
    }
    val ov = overflowRef.get()
    if (ov eq null) true
    else {
      ov.drainAll()
      ov.map.isEmpty
    }
  }

  /**
   * Returns the approximate number of live elements in the set.
   */
  def size: Int = {
    var count = 0
    var i     = 0
    while (i < nurseryCapacity) {
      val v = nursery.get(i)
      if (v ne null) {
        val a = v.asInstanceOf[A]
        if (isAlive(a)) count += 1
      }
      i += 1
    }
    val ov = overflowRef.get()
    if (ov ne null) {
      ov.drainAll()
      count += ov.map.size()
    }
    count
  }

  /**
   * Moves all surviving nursery occupants into weak long-term storage and
   * drains any garbage-collected references from the `ReferenceQueue`.
   */
  def graduate(): Unit = {
    var ov = overflowRef.get()
    var i  = 0
    while (i < nurseryCapacity) {
      val v = nursery.get(i)
      if (v ne null) {
        val a = v.asInstanceOf[A]
        if (!isAlive(a)) {
          val _ = nursery.compareAndSet(i, v, null)
        } else {
          if (ov eq null) ov = getOrCreateOverflow()
          val inserted = ov.put(a)
          if (!nursery.compareAndSet(i, v, null)) {
            if (inserted ne null) {
              val _ = ov.map.remove(inserted)
            }
          }
        }
      }
      i += 1
    }
    if (ov ne null) {
      ov.drainAll()
    }
  }

  /**
   * Performs garbage collection: drains the `ReferenceQueue` and removes any
   * dead or collected entries from long-term storage.
   */
  def gc(): Unit = gc(force = true)

  def gc(force: Boolean): Unit = {
    val acquired = gcRunning.compareAndSet(false, true)
    if (force || acquired) {
      try {
        graduate()
        val ov = overflowRef.get()
        if (ov ne null) {
          ov.drainAll()
          if (force || (isAlive ne IsAlive.always)) {
            val _ = ov.map.keySet().removeIf(deadPredicate)
          }
        }
      } finally {
        if (acquired) gcRunning.set(false)
      }
    }
  }

  /**
   * Applies `f` to every live element currently in the set without allocating
   * an iterator for the nursery fast path.
   */
  def foreach(f: A => Unit): Unit = {
    var i = 0
    while (i < nurseryCapacity) {
      val v = nursery.get(i)
      if (v ne null) {
        val a = v.asInstanceOf[A]
        if (isAlive(a)) f(a)
      }
      i += 1
    }
    val ov = overflowRef.get()
    if (ov ne null) {
      ov.drainAll()
      val it = ov.map.keySet().iterator()
      while (it.hasNext) {
        it.next() match {
          case entry: WeakEntry[_] =>
            val a = entry.get().asInstanceOf[A]
            if ((a eq null) || !isAlive(a)) it.remove()
            else f(a)
          case _ =>
            it.remove()
        }
      }
    }
  }

  /**
   * Returns a weakly consistent, lock-free iterator over live elements in the
   * set. Never throws `ConcurrentModificationException`.
   */
  def iterator(): Iterator[A] = {
    val ov = overflowRef.get()
    if (ov ne null) ov.drainSome(FiberSet.DrainBatch)

    new Iterator[A] {
      private[this] var nurseryIdx: Int = 0
      private[this] var ovIter: java.util.Iterator[AnyRef] =
        if (ov ne null) ov.map.keySet().iterator() else null
      private[this] var nextElem: A = prefetch()

      private[this] def prefetch(): A = {
        while (nurseryIdx < nurseryCapacity) {
          val v = nursery.get(nurseryIdx)
          nurseryIdx += 1
          if (v ne null) {
            val a = v.asInstanceOf[A]
            if (isAlive(a)) return a
          }
        }
        if (ovIter eq null) {
          val currentOv = overflowRef.get()
          if (currentOv ne null) {
            ovIter = currentOv.map.keySet().iterator()
          }
        }
        if (ovIter ne null) {
          while (ovIter.hasNext) {
            ovIter.next() match {
              case entry: WeakEntry[_] =>
                val a = entry.get().asInstanceOf[A]
                if ((a eq null) || !isAlive(a)) ovIter.remove()
                else return a
              case _ =>
                ovIter.remove()
            }
          }
        }
        null.asInstanceOf[A]
      }

      override def hasNext: Boolean = nextElem ne null

      override def next(): A =
        if (nextElem eq null)
          throw new NoSuchElementException("No more elements in FiberSet iterator")
        else {
          val res = nextElem
          nextElem = prefetch()
          res
        }
    }
  }

  private[this] def getOrCreateOverflow(): Overflow[A] = {
    val existing = overflowRef.get()
    if (existing ne null) existing
    else {
      val created = new Overflow[A](math.max(16, nurseryCapacity))
      if (overflowRef.compareAndSet(null, created)) created
      else overflowRef.get()
    }
  }

  override def toString: String = iterator().mkString("FiberSet(", ",", ")")
}

private[zio] object FiberSet {
  private final val DefaultChildrenNurserySize: Int = 16
  private final val MaxProbe: Int                   = 4
  private final val DrainBatch: Int                 = 8

  /** Specialized predicate avoiding Boolean boxing. */
  trait IsAlive[-A] {
    def apply(value: A): Boolean
  }

  object IsAlive {
    val always: IsAlive[Any] = _ => true
  }

  def apply[A <: AnyRef](
    nurserySize: Int = DefaultChildrenNurserySize,
    isAlive: IsAlive[A] = IsAlive.always
  ): FiberSet[A] =
    new FiberSet[A](nurserySize, isAlive)

  @inline
  private[internal] def spreadHash(a: AnyRef): Int = {
    val h = System.identityHashCode(a)
    h ^ (h >>> 16)
  }

  private[internal] def prevPowerOfTwo(n: Int): Int =
    if (n <= 1) 1
    else Integer.highestOneBit(n)

  private[internal] final class WeakEntry[A <: AnyRef](
    referent: A,
    val hash: Int,
    queue: ReferenceQueue[A]
  ) extends WeakReference[A](referent, queue) {
    override def hashCode(): Int = hash

    override def equals(other: Any): Boolean =
      other match {
        case that: AnyRef if this eq that => true
        case that: WeakEntry[_] =>
          val r1 = this.get()
          val r2 = that.get()
          (r1 ne null) && (r1 eq r2)
        case that: LookupKey =>
          val r1 = this.get()
          (r1 ne null) && (r1 eq that.referent)
        case _ => false
      }
  }

  private[internal] final class LookupKey(val referent: AnyRef, val hash: Int) {
    override def hashCode(): Int = hash

    override def equals(other: Any): Boolean =
      other match {
        case that: WeakEntry[_] =>
          val r = that.get()
          (r ne null) && (r eq referent)
        case that: LookupKey =>
          referent eq that.referent
        case _ => false
      }
  }

  private[internal] final class Overflow[A <: AnyRef](initialCapacity: Int) {
    val map: ConcurrentHashMap[AnyRef, java.lang.Boolean] =
      new ConcurrentHashMap[AnyRef, java.lang.Boolean](initialCapacity)
    val queue: ReferenceQueue[A] = new ReferenceQueue[A]()
    private[this] val draining   = new AtomicBoolean(false)

    def put(a: A): WeakEntry[A] = {
      val hash  = System.identityHashCode(a)
      val entry = new WeakEntry[A](a, hash, queue)
      if (map.putIfAbsent(entry, java.lang.Boolean.TRUE) eq null) entry
      else null
    }

    def remove(a: A): Boolean = {
      val key = new LookupKey(a, System.identityHashCode(a))
      map.remove(key) ne null
    }

    def drainSome(limit: Int): Unit =
      if (draining.compareAndSet(false, true)) {
        try {
          var n   = 0
          var ref = queue.poll()
          while ((ref ne null) && n < limit) {
            val _ = map.remove(ref)
            n += 1
            ref = queue.poll()
          }
        } finally {
          draining.set(false)
        }
      }

    def drainAll(): Unit = {
      var ref = queue.poll()
      while (ref ne null) {
        val _ = map.remove(ref)
        ref = queue.poll()
      }
    }
  }
}
