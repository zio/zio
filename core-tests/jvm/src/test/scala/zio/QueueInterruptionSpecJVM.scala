package zio

import zio.QueueInterruptionSpec.{interruptAndSettle, waitingTake}
import zio.internal.{MutableConcurrentQueue, Poller}
import zio.test._

import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicBoolean

/**
 * JVM only, because the deque of waiting fibers cannot be extended on Scala
 * Native.
 */
object QueueInterruptionSpecJVM extends ZIOBaseSpec {

  private def run[A](effect: UIO[A]): A = QueueWithHooks.run(effect)

  /**
   * Runs an action once, just before a waiting fiber is put back.
   */
  private final class TakersWithHook extends ConcurrentLinkedDeque[Poller[String]] {
    @volatile var beforeAddFirst: () => Unit = () => ()

    override def addFirst(taker: Poller[String]): Unit = {
      val hook = beforeAddFirst
      beforeAddFirst = () => ()
      hook()
      super.addFirst(taker)
    }
  }

  def spec = suite("QueueInterruptionSpecJVM")(
    test("a take interrupted just before an offer puts it back is not counted in size") {
      val hooks        = new QueueWithHooks(MutableConcurrentQueue.unbounded[String])
      val takers       = new TakersWithHook
      val shutdownHook = Promise.unsafe.make[Nothing, Unit](FiberId.None)(Unsafe)
      val shutdownFlag = new AtomicBoolean(false)
      val strategy     = new Queue.Strategy.Dropping[String](shutdownFlag)
      val queue        = Queue.unsafeCreate[String](hooks, takers, shutdownHook, shutdownFlag, strategy)

      var taker: Fiber.Runtime[Nothing, Unit] = null
      hooks.beforeOffer = () => {
        taker = run(waitingTake(queue, _ => ZIO.unit))
        // `offer` has chosen the waiting `take`, and is about to look for an item for it
        hooks.beforePoll = () => {
          run(queue.poll)
          takers.beforeAddFirst = () => run(interruptAndSettle(taker))
        }
      }
      for {
        _    <- queue.offer("a")
        exit <- taker.await
        size <- queue.size
      } yield assertTrue(exit.isInterrupted, size == 0, takers.isEmpty)
    }
  ) @@ TestAspect.timeout(10.seconds)
}
