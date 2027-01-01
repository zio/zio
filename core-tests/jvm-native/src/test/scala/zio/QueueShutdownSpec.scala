package zio

import zio.internal.MutableConcurrentQueue
import zio.test._

object QueueShutdownSpec extends ZIOBaseSpec {

  private def run[A](effect: UIO[A]): A = QueueWithHooks.run(effect)

  private def unbounded(hooks: QueueWithHooks): Queue[String] =
    hooks.toQueue(new Queue.Strategy.Dropping(_))

  private def bounded(hooks: QueueWithHooks): Queue[String] =
    hooks.toQueue(new Queue.Strategy.BackPressure(_))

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
