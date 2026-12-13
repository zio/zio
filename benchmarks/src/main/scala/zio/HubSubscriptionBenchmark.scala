package zio

import org.openjdk.jmh.annotations.{Scope => JScope, _}
import zio.BenchmarkUtil._

import java.util.concurrent.TimeUnit

/**
 * Measures publishing to a hub and taking from its subscriptions, both when the
 * subscribers wait for messages in `take` and when they take messages that are
 * already in the hub.
 */
@State(JScope.Thread)
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 10, time = 1)
@Measurement(iterations = 10, time = 1)
@Fork(1)
class HubSubscriptionBenchmark {

  @Param(Array("1", "4"))
  var subscribers: Int = _

  @Param(Array("16", "1024"))
  var capacity: Int = _

  val messages = 1024

  @Benchmark
  def boundedWaitingSubscribers(): Unit =
    unsafeRun(waitingSubscribers(Hub.bounded[Int](capacity)))

  @Benchmark
  def unboundedWaitingSubscribers(): Unit =
    unsafeRun(waitingSubscribers(Hub.unbounded[Int]))

  @Benchmark
  def boundedPublishThenTakeAll(): Unit =
    unsafeRun(publishThenTakeAll(Hub.bounded[Int](capacity)))

  @Benchmark
  def unboundedPublishThenTakeAll(): Unit =
    unsafeRun(publishThenTakeAll(Hub.unbounded[Int]))

  /**
   * Each subscriber takes the messages one by one as they are published, so
   * most `take`s wait for the next message.
   */
  private def waitingSubscribers(makeHub: UIO[Hub[Int]]): UIO[Unit] =
    ZIO.scoped {
      for {
        hub   <- makeHub
        latch <- Promise.make[Nothing, Unit]
        ready <- Ref.make(0)
        fibers <- ZIO.foreach(1 to subscribers) { _ =>
                    ZIO.scoped {
                      hub.subscribe.flatMap { subscription =>
                        ready.updateAndGet(_ + 1).flatMap(n => latch.succeed(()).when(n == subscribers)) *>
                          subscription.take.repeatN(messages - 1)
                      }
                    }.fork
                  }
        _ <- latch.await
        _ <- ZIO.foreachDiscard(1 to messages)(hub.publish(_))
        _ <- ZIO.foreachDiscard(fibers)(_.join)
      } yield ()
    }

  /**
   * The messages are published in batches that fit in the hub, and the
   * subscribers take them once they are all published, so no `take` waits.
   */
  private def publishThenTakeAll(makeHub: UIO[Hub[Int]]): UIO[Unit] =
    ZIO.scoped {
      for {
        hub           <- makeHub
        subscriptions <- ZIO.foreach(1 to subscribers)(_ => hub.subscribe)
        batch          = math.min(capacity, messages)
        _ <- ZIO.foreachDiscard(0 until messages / batch) { _ =>
               ZIO.foreachDiscard(1 to batch)(hub.publish(_)) *> ZIO.foreachDiscard(subscriptions)(_.takeAll)
             }
      } yield ()
    }
}
