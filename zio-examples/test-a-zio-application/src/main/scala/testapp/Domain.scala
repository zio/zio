package testapp

final case class OrderId(value: Int)

final case class Item(sku: String, quantity: Int)

final case class Order(id: OrderId, items: List[Item], totalCents: Int)

/**
 * What the caller gets back: the saved order and whether the customer was told
 * about it.
 */
final case class Receipt(order: Order, notified: Boolean)

sealed trait OrderError extends Product with Serializable
object OrderError {
  case object EmptyOrder                        extends OrderError
  final case class InvalidQuantity(sku: String) extends OrderError
  final case class UnknownProduct(sku: String)  extends OrderError
  final case class DuplicateOrder(id: OrderId)  extends OrderError
}

final case class NotifyError(reason: String)
