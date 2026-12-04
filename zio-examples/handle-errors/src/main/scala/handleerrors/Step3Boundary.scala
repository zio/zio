package handleerrors.step3

import handleerrors._
import zio._

sealed trait OrderError
final case class UserNotFound(userId: String)             extends OrderError
final case class OutOfStock(item: String, available: Int) extends OrderError
final case class PaymentDeclined(reason: String)          extends OrderError

final case class OrderService(users: UserRepo, inventory: Inventory, payments: PaymentGateway) {
  private def findUser(userId: String): IO[UserNotFound, User] =
    users
      .find(userId)
      .orDie
      .someOrFail(UserNotFound(userId))

  private def reserve(item: String, quantity: Int): IO[OutOfStock, Unit] =
    inventory
      .reserve(item, quantity)
      .mapError(e => OutOfStock(e.item, e.available))

  private def charge(userId: String, amount: Int): IO[PaymentDeclined, String] =
    payments
      .charge(userId, amount)
      .refineOrDie { case e: CardDeclinedException => PaymentDeclined(e.reason) }

  def placeOrder(userId: String, item: String, quantity: Int): IO[OrderError, Receipt] =
    for {
      user      <- findUser(userId)
      _         <- reserve(item, quantity)
      paymentId <- charge(user.id, Shop.prices(item) * quantity)
    } yield Receipt(user.id, item, quantity, paymentId)
}

object Step3Boundary extends ZIOAppDefault {
  val orders = List(
    ("ada", "book", 2),   // succeeds
    ("bob", "book", 1),   // no such user
    ("ada", "lamp", 3),   // only 2 lamps in stock
    ("grace", "book", 9), // over the card limit
    ("broken", "book", 1) // the user database is unreachable
  )

  def run =
    for {
      payments <- FakePaymentGateway.make(busyCalls = 0)
      service   = OrderService(FakeUserRepo, FakeInventory, payments)
      _ <- ZIO.foreachDiscard(orders) { case (userId, item, quantity) =>
             service.placeOrder(userId, item, quantity).either.flatMap(r => Console.printLine(s"$userId: $r"))
           }
    } yield ()
}
