package zio

import zio.internal.MutableConcurrentQueue
import zio.test._

object QueueShutdownSpec extends ZIOBaseSpec {

  /**
   * Runs an action once, just before or just after an operation of the queue,
   * so that a test chooses what happens between two steps of `take` or `offer`.
   */
  private final class QueueWithHooks(queue: MutableConcurrentQueue[String]) extends MutableConcurrentQueue[String] {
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
  }

  private def run[A](effect: UIO[A]): A =
    Unsafe.unsafe(implicit unsafe => Runtime.default.unsafe.run(effect).getOrThrowFiberFailure())

  private def unbounded(hooks: QueueWithHooks): Queue[String] =
    Queue.createQueue[String](hooks, new Queue.Strategy.Dropping(_), FiberId.None)(Unsafe)

  private def bounded(hooks: QueueWithHooks): Queue[String] =
    Queue.createQueue[String](hooks, new Queue.Strategy.BackPressure(_), FiberId.None)(Unsafe)

  def spec = suite("QueueShutdownSpec")(
    test("take is interrupted when the queue is shut down before take starts to wait") {
      val hooks = new QueueWithHooks(MutableConcurrentQueue.unbounded[String])
      val queue = unbounded(hooks)
      hooks.afterPoll = () => run(queue.shutdown)
      for {
        fiber <- queue.take.fork
        exit  <- fiber.await
      } yield assertTrue(exit.isInterrupted)
    },
    test("take returns a value that was offered before the shutdown") {
      val hooks = new QueueWithHooks(MutableConcurrentQueue.unbounded[String])
      val queue = unbounded(hooks)
      hooks.afterPoll = () => {
        run(queue.offer("a"))
        run(queue.shutdown)
      }
      for {
        value <- queue.take
      } yield assertTrue(value == "a")
    },
    test("take is interrupted when an offer puts it back after the shutdown") {
      val hooks                         = new QueueWithHooks(MutableConcurrentQueue.unbounded[String])
      val queue                         = unbounded(hooks)
      var taker: Fiber[Nothing, String] = null
      hooks.beforeOffer = () => {
        taker = run(queue.take.forkDaemon)
        run(queue.size.repeatUntil(_ == -1))
        // `offer` has taken the waiting `take` out of the queue, and is about to look for a value for it
        hooks.beforePoll = () => {
          run(queue.poll)
          run(queue.shutdown)
        }
      }
      for {
        _    <- queue.offer("a")
        exit <- taker.await
      } yield assertTrue(exit.isInterrupted)
    },
    test("offer is interrupted when a take puts it back after the shutdown") {
      val hooks = new QueueWithHooks(MutableConcurrentQueue.bounded[String](1))
      val queue = bounded(hooks)
      for {
        _     <- queue.offer("a")
        fiber <- queue.offer("b").fork
        _     <- queue.size.repeatUntil(_ == 2)
        // `take` has taken the waiting `offer` out of the queue, and is about to add its value
        _ <- ZIO.succeed {
               hooks.beforeOffer = () => {
                 run(queue.offer("c"))
                 run(queue.shutdown)
               }
             }
        _    <- queue.take
        exit <- fiber.await
      } yield assertTrue(exit.isInterrupted)
    },
    test("offerAll is interrupted when a take puts it back after the shutdown") {
      val hooks = new QueueWithHooks(MutableConcurrentQueue.bounded[String](1))
      val queue = bounded(hooks)
      for {
        _     <- queue.offer("a")
        fiber <- queue.offerAll(List("b")).fork
        _     <- queue.size.repeatUntil(_ == 2)
        // `take` has taken the waiting `offerAll` out of the queue, and is about to add its value
        _ <- ZIO.succeed {
               hooks.beforeOffer = () => {
                 run(queue.offer("c"))
                 run(queue.shutdown)
               }
             }
        _    <- queue.take
        exit <- fiber.await
      } yield assertTrue(exit.isInterrupted)
    }
  ) @@ TestAspect.timeout(10.seconds)
}
