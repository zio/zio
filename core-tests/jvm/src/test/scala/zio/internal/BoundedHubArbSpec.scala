package zio.internal

import zio._
import zio.test._

import java.util.concurrent.atomic.{AtomicLong, AtomicLongArray, AtomicReference}

object BoundedHubArbSpec extends ZIOBaseSpec {

  def spec = suite("BoundedHubArbSpec")(
    test("unsubscribe returns after more than Int.MaxValue messages") {
      val hub = hubAfter(Int.MaxValue.toLong + 1L)
      val run = ZIO.attemptBlocking {
        hub.subscribe().unsubscribe()
        hub.size()
      }
      for {
        size <- Live.live(run.disconnect.timeout(10.seconds))
      } yield assertTrue(size.contains(0))
    },
    test("unsubscribe releases its unread messages after more than Int.MaxValue messages") {
      val hub = hubAfter(4294967296L)
      val run = ZIO.attemptBlocking {
        val left  = hub.subscribe()
        val right = hub.subscribe()
        hub.publish(1)
        hub.publish(2)
        left.unsubscribe()
        val first  = right.poll(-1)
        val second = right.poll(-1)
        (first, second, hub.size())
      }
      for {
        result <- Live.live(run.disconnect.timeout(10.seconds))
      } yield assertTrue(result.contains((1, 2, 0)))
    }
  )

  /**
   * An empty hub of capacity 3 whose counters are the ones it has after
   * `messages` messages. Publishing that many would take too long.
   */
  private def hubAfter(messages: Long): BoundedHubArb[Int] = {
    val hub     = new BoundedHubArb[Int](3)
    val seq     = privateField[AtomicLongArray](hub, "seq")
    val sliding = privateField[AtomicLongArray](hub, "sliding")
    privateField[AtomicReference[BoundedHubArb.State]](hub, "state").set(BoundedHubArb.State(messages, 0))
    privateField[AtomicLong](hub, "subscribersIndex").set(messages)
    // Each slot holds the index of the next message that it will receive.
    List(messages, messages + 1, messages + 2).foreach { index =>
      seq.set((index     % 3).toInt, index)
      sliding.set((index % 3).toInt, index)
    }
    hub
  }

  // The compiler adds a prefix to the name of a private field that an inner class uses.
  private def privateField[A](hub: BoundedHubArb[Int], name: String): A = {
    val field = classOf[BoundedHubArb[Int]].getDeclaredFields.find(_.getName.endsWith("$$" + name)).get
    field.setAccessible(true)
    field.get(hub).asInstanceOf[A]
  }
}
