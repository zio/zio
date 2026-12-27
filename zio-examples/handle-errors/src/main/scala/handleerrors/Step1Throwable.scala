package handleerrors.step1

import handleerrors._
import zio._

final case class OrderService(users: UserRepo, inventory: Inventory, payments: PaymentGateway) {
  def placeOrder(userId: String, item: String, quantity: Int): Task[Receipt] =
    for {
      user      <- users.find(userId).someOrFail(new NoSuchElementException(s"no user with id $userId"))
      _         <- inventory.reserve(item, quantity).mapError(e => new IllegalStateException(s"only ${e.available} left"))
      paymentId <- payments.charge(user.id, Shop.prices(item) * quantity)
    } yield Receipt(user.id, item, quantity, paymentId)
}

object Step1Throwable extends ZIOAppDefault {
  val orders = List(
    ("ada", "book", 2),   // succeeds
    ("bob", "book", 1),   // no such user
    ("ada", "lamp", 3),   // only 2 lamps in stock
    ("grace", "book", 9), // over the card limit
    ("broken", "book", 1) // the user database is unreachable
  )

  // The edge of the application: it turns the result of the service into a response.
  def handle(service: OrderService)(userId: String, item: String, quantity: Int): UIO[Response] =
    service
      .placeOrder(userId, item, quantity)
      .map(receipt => Response(200, s"paid ${receipt.paymentId}"))
      .catchAll(e => ZIO.succeed(Response(500, e.getMessage)))

  def run =
    for {
      payments <- FakePaymentGateway.make(busyCalls = 0)
      service   = OrderService(FakeUserRepo, FakeInventory, payments)
      _ <- ZIO.foreachDiscard(orders) { case (userId, item, quantity) =>
             handle(service)(userId, item, quantity).flatMap(r => Console.printLine(s"$userId: $r"))
           }
    } yield ()
}
