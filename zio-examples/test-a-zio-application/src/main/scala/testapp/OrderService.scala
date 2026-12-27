package testapp

import zio._

final case class OrderService(repo: OrderRepo, notifier: Notifier, prices: PriceList) {

  def place(id: OrderId, items: List[Item]): IO[OrderError, Receipt] =
    for {
      _        <- ZIO.fail(OrderError.EmptyOrder).when(items.isEmpty)
      _        <- ZIO.foreachDiscard(items)(validate)
      total    <- ZIO.foreach(items)(lineTotal).map(_.sum)
      order     = Order(id, items, total)
      _        <- repo.save(order)
      notified <- notify(order)
    } yield Receipt(order, notified)

  private def validate(item: Item): IO[OrderError, Unit] =
    ZIO.fail(OrderError.InvalidQuantity(item.sku)).when(item.quantity <= 0).unit

  private def lineTotal(item: Item): IO[OrderError, Int] =
    ZIO
      .fromOption(prices.priceOf(item.sku))
      .mapBoth(_ => OrderError.UnknownProduct(item.sku), _ * item.quantity)

  /**
   * Tries for at most 2 seconds per attempt and at most 3 attempts, one second
   * apart. A saved order is never lost because the customer could not be told.
   */
  private def notify(order: Order): UIO[Boolean] =
    notifier
      .orderPlaced(order)
      .timeoutFail(NotifyError("timed out"))(2.seconds)
      .retry(Schedule.spaced(1.second) && Schedule.recurs(2))
      .as(true)
      .orElse(ZIO.succeed(false))
}

object OrderService {
  val layer: URLayer[OrderRepo with Notifier with PriceList, OrderService] =
    ZLayer.fromFunction(OrderService.apply _)
}
