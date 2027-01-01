package zio

import zio.internal.MutableConcurrentQueue

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs an action once, just before or just after an operation of the queue, so
 * that a test chooses what happens between two steps of `take` or `offer`.
 */
private[zio] final class QueueWithHooks(queue: MutableConcurrentQueue[String]) extends MutableConcurrentQueue[String] {
  @volatile var beforeOffer: () => Unit = () => ()
  @volatile var beforePoll: () => Unit  = () => ()
  @volatile var afterPoll: () => Unit   = () => ()

  val capacity: Int = queue.capacity

  def offer(a: String): Boolean = {
    val hook = beforeOffer
    beforeOffer = () => ()
    hook()
    queue.offer(a)
  }

  def poll(default: String): String = {
    val before = beforePoll
    beforePoll = () => ()
    before()
    val result = queue.poll(default)
    val after  = afterPoll
    afterPoll = () => ()
    after()
    result
  }

  def size(): Int           = queue.size()
  def enqueuedCount(): Long = queue.enqueuedCount()
  def dequeuedCount(): Long = queue.dequeuedCount()
  def isEmpty(): Boolean    = queue.isEmpty()
  def isFull(): Boolean     = queue.isFull()

  def toQueue(strategy: AtomicBoolean => Queue.Strategy[String]): Queue[String] =
    Queue.createQueue[String](this, strategy, FiberId.None)(Unsafe)
}

private[zio] object QueueWithHooks {

  /**
   * Runs an effect inside a hook, on the thread that calls the hook.
   */
  def run[A](effect: UIO[A]): A =
    Unsafe.unsafe(implicit unsafe => Runtime.default.unsafe.run(effect).getOrThrowFiberFailure())
}
