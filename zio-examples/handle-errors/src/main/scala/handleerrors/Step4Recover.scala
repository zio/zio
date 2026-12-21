package handleerrors.step4

import handleerrors._
import zio._

sealed trait OrderError
final case class UserNotFound(userId: String)             extends OrderError
final case class OutOfStock(item: String, available: Int) extends OrderError
final case class PaymentDeclined(reason: String)          extends OrderError

object OrderError {
  def toResponse(error: OrderError): Response =
    error match {
      case UserNotFound(userId)        => Response(404, s"no user with id $userId")
      case OutOfStock(item, available) => Response(409, s"only $available $item left")
      case PaymentDeclined(reason)     => Response(402, reason)
    }
}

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

object Step4Recover extends ZIOAppDefault {
  val orders = List(
    ("ada", "book", 2),  // succeeds
    ("bob", "book", 1),  // no such user
    ("ada", "lamp", 3),  // only 2 lamps in stock
    ("grace", "book", 9) // over the card limit
  )

  // The edge of the application: it turns the result of the service into a response.
  def handle(service: OrderService)(userId: String, item: String, quantity: Int): UIO[Response] =
    service
      .placeOrder(userId, item, quantity)
      .catchSome {
        case OutOfStock(_, available) if available > 0 =>
          service.placeOrder(userId, item, available)
      }
      .map(receipt => Response(200, s"paid ${receipt.paymentId} for ${receipt.quantity} $item"))
      .catchAll(e => ZIO.succeed(OrderError.toResponse(e)))

  def run =
    for {
      payments <- FakePaymentGateway.make(busyCalls = 0)
      service   = OrderService(FakeUserRepo, FakeInventory, payments)
      _ <- ZIO.foreachDiscard(orders) { case (userId, item, quantity) =>
             handle(service)(userId, item, quantity).flatMap(r => Console.printLine(s"$userId: $r"))
           }
    } yield ()
}
