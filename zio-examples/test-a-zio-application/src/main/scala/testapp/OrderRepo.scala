package testapp

import zio._

trait OrderRepo {
  def save(order: Order): IO[OrderError.DuplicateOrder, Unit]
  def find(id: OrderId): UIO[Option[Order]]
}

final case class InMemoryOrderRepo(orders: Ref[Map[OrderId, Order]]) extends OrderRepo {
  def save(order: Order): IO[OrderError.DuplicateOrder, Unit] =
    orders.modify { current =>
      if (current.contains(order.id)) (ZIO.fail(OrderError.DuplicateOrder(order.id)), current)
      else (ZIO.unit, current + (order.id -> order))
    }.flatten

  def find(id: OrderId): UIO[Option[Order]] =
    orders.get.map(_.get(id))
}

object InMemoryOrderRepo {
  val layer: ULayer[OrderRepo] =
    ZLayer.fromZIO(Ref.make(Map.empty[OrderId, Order]).map(InMemoryOrderRepo(_)))
}
