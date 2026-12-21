package handleerrors.step2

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

object Step2DomainErrors extends ZIOAppDefault {
  val errors: List[OrderError] =
    List(UserNotFound("bob"), OutOfStock("lamp", 2), PaymentDeclined("amount is over the card limit"))

  def run =
    ZIO.foreachDiscard(errors)(e => Console.printLine(s"$e -> ${OrderError.toResponse(e)}"))
}
