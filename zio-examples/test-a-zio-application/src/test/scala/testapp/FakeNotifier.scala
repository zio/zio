package testapp

import zio._

/**
 * A test double: records every call in a `Ref` and decides what each call does.
 */
final class FakeNotifier(calls: Ref[Vector[OrderId]], behave: Int => IO[NotifyError, Unit]) {

  /**
   * The `Notifier` that the code under test sees. `behave` gets the number of
   * this call, counting from 1.
   */
  val notifier: Notifier = new Notifier {
    def orderPlaced(order: Order): IO[NotifyError, Unit] =
      calls.updateAndGet(_ :+ order.id).flatMap(all => behave(all.size))
  }

  def recorded: UIO[Vector[OrderId]] = calls.get
}

object FakeNotifier {

  /** Every call succeeds at once. */
  val succeeding: Int => IO[NotifyError, Unit] = _ => ZIO.unit

  /**
   * The layer provides the double both as a `Notifier`, for the code under
   * test, and as itself, for the test.
   */
  def layer(behave: Int => IO[NotifyError, Unit]): ULayer[Notifier with FakeNotifier] =
    ZLayer.fromZIOEnvironment {
      Ref.make(Vector.empty[OrderId]).map { calls =>
        val fake = new FakeNotifier(calls, behave)
        ZEnvironment[Notifier, FakeNotifier](fake.notifier, fake)
      }
    }

  /** The order ids the notifier was called with, oldest first. */
  val calls: URIO[FakeNotifier, Vector[OrderId]] =
    ZIO.serviceWithZIO[FakeNotifier](_.recorded)
}
