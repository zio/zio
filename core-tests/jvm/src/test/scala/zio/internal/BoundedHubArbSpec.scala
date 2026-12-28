package zio.internal

import zio._
import zio.test._

import java.util.concurrent.atomic.{AtomicLong, AtomicReference}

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
    }
  )

  // An empty hub that already received `messages` messages. Publishing that many would take minutes.
  private def hubAfter(messages: Long): BoundedHubArb[Int] = {
    val hub = new BoundedHubArb[Int](3)
    field[AtomicReference[BoundedHubArb.State]](hub, "state").set(BoundedHubArb.State(messages, 0))
    field[AtomicLong](hub, "subscribersIndex").set(messages)
    hub
  }

  // The compiler prefixes the name of a private field that an inner class uses.
  private def field[A](hub: BoundedHubArb[Int], name: String): A = {
    val field = classOf[BoundedHubArb[Int]].getDeclaredFields
      .find(field => field.getName == name || field.getName.endsWith("$$" + name))
      .get
    field.setAccessible(true)
    field.get(hub).asInstanceOf[A]
  }
}
