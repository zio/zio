package zio

import zio.internal.MutableConcurrentQueue
import zio.test._

import java.util.concurrent.atomic.AtomicBoolean

object QueueInterruptionSpec extends ZIOBaseSpec {

  private def run[A](effect: UIO[A]): A = QueueWithHooks.run(effect)

  def spec = suite("QueueInterruptionSpec")(
    suite("a take interrupted while an offer gets an item for it loses no item")(
      test("bounded") {
        interruptedDuringOffer(MutableConcurrentQueue.bounded(1), new Queue.Strategy.BackPressure(_))
      },
      test("dropping") {
        interruptedDuringOffer(MutableConcurrentQueue.bounded(1), new Queue.Strategy.Dropping(_))
      },
      test("unbounded, and keeps the order") {
        interruptedDuringOffer(MutableConcurrentQueue.unbounded, new Queue.Strategy.Dropping(_))
      }
    ),
    test("a take interrupted while an offer finds no item for it stops waiting") {
      val hooks                               = new QueueWithHooks(MutableConcurrentQueue.unbounded[String])
      val queue                               = hooks.toQueue(new Queue.Strategy.Dropping(_))
      var taker: Fiber.Runtime[Nothing, Unit] = null
      hooks.beforeOffer = () => {
        taker = run(waitingTake(queue, _ => ZIO.unit))
        // `offer` has chosen the waiting `take`, and is about to look for an item for it
        hooks.beforePoll = () => {
          run(queue.poll)
          run(interruptAndSettle(taker))
        }
      }
      for {
        _     <- queue.offer("a")
        exit  <- taker.await
        _     <- queue.offer("b")
        items <- queue.takeAll
      } yield assertTrue(
        exit.isInterrupted,
        // `offer` interrupts the promise of the `take` as `FiberId.None`, which must not show in the result
        !exit.causeOption.exists(_.interruptors.contains(FiberId.None)),
        items == Chunk("b")
      )
    }
  ) @@ TestAspect.timeout(10.seconds)

  /**
   * Offers "a" while a fiber waits in `take`. When `offer` has removed "a" from
   * the queue for that fiber, interrupts the fiber and offers "b".
   */
  private def interruptedDuringOffer(
    underlying: MutableConcurrentQueue[String],
    strategy: AtomicBoolean => Queue.Strategy[String]
  ): UIO[TestResult] = {
    val hooks                               = new QueueWithHooks(underlying)
    val queue                               = hooks.toQueue(strategy)
    var taker: Fiber.Runtime[Nothing, Unit] = null
    var offeredB                            = false
    for {
      taken <- Ref.make(Chunk.empty[String])
      _ <- ZIO.succeed {
             hooks.beforeOffer = () => {
               taker = run(waitingTake(queue, a => taken.update(_ :+ a)))
               hooks.afterPoll = () => {
                 run(interruptAndSettle(taker))
                 offeredB = run(queue.offer("b"))
               }
             }
           }
      offeredA <- queue.offer("a")
      _        <- taker.await
      items    <- taken.get
      left     <- queue.takeAll
    } yield assertTrue(offeredA, offeredB, items ++ left == Chunk("a", "b"))
  }

  /**
   * Forks a `take`, and returns when it waits for an item.
   */
  private[zio] def waitingTake(queue: Queue[String], use: String => UIO[Unit]): UIO[Fiber.Runtime[Nothing, Unit]] =
    for {
      fiber <- ZIO.uninterruptibleMask(restore => restore(queue.take).flatMap(use)).forkDaemon
      _     <- queue.size.repeatUntil(_ == -1)
      _     <- fiber.status.repeatUntil(_.isSuspended)
    } yield fiber

  /**
   * Interrupts a fiber that waits in `take`, and returns when `take` has
   * reacted: the fiber has ended, or waits where it cannot be interrupted.
   */
  private[zio] def interruptAndSettle(fiber: Fiber.Runtime[Nothing, Unit]): UIO[Unit] =
    fiber.interruptFork *> fiber.status.repeatUntil {
      case Fiber.Status.Suspended(flags, _, _) => !RuntimeFlags.interruptible(flags)
      case Fiber.Status.Done                   => true
      case _                                   => false
    }.unit
}
