package testapp

import zio._

trait Notifier {
  def orderPlaced(order: Order): IO[NotifyError, Unit]
}

/** A notifier that "sends" a message by printing it. */
object ConsoleNotifier extends Notifier {
  def orderPlaced(order: Order): IO[NotifyError, Unit] =
    ZIO.sleep(100.millis) *> ZIO.debug(s"email: order ${order.id.value} received, total ${order.totalCents} cents")

  val layer: ULayer[Notifier] = ZLayer.succeed(ConsoleNotifier)
}
