package handleerrors

import zio._

import java.io.IOException

// The data our shop works with.
final case class User(id: String, name: String)
final case class Receipt(userId: String, item: String, quantity: Int, paymentId: String)
final case class Response(status: Int, body: String)

// A user database. It fails with an IOException when it cannot be reached.
trait UserRepo {
  def find(id: String): Task[Option[User]]
}

// An inventory client written by another team. It has its own error type.
final case class InsufficientStock(item: String, available: Int)

trait Inventory {
  def reserve(item: String, quantity: Int): IO[InsufficientStock, Unit]
}

// A payment SDK. It reports a declined card with CardDeclinedException,
// a busy gateway with GatewayBusyException, and network problems with IOException.
final class CardDeclinedException(val reason: String) extends Exception(s"card declined: $reason")
final class GatewayBusyException                      extends Exception("payment gateway is busy")

trait PaymentGateway {
  def charge(userId: String, amount: Int): Task[String]
}

// In-memory stand-ins for the three dependencies, so the examples need no network.
object FakeUserRepo extends UserRepo {
  private val users = Map("ada" -> User("ada", "Ada"), "grace" -> User("grace", "Grace"))

  def find(id: String): Task[Option[User]] =
    if (id == "broken") ZIO.fail(new IOException("user database is unreachable"))
    else ZIO.succeed(users.get(id))
}

object FakeInventory extends Inventory {
  private val stock = Map("book" -> 10, "lamp" -> 2, "piano" -> 1)

  def reserve(item: String, quantity: Int): IO[InsufficientStock, Unit] = {
    val available = stock.getOrElse(item, 0)
    // The piano is kept in a slow warehouse: checking it takes 3 seconds.
    val delay = if (item == "piano") 3.seconds else Duration.Zero
    ZIO.sleep(delay) *>
      (if (quantity <= available) ZIO.unit else ZIO.fail(InsufficientStock(item, available)))
  }
}

final class FakePaymentGateway(busyCalls: Ref[Int]) extends PaymentGateway {
  def charge(userId: String, amount: Int): Task[String] =
    busyCalls.getAndUpdate(n => (n - 1).max(0)).flatMap { busy =>
      if (busy > 0) ZIO.fail(new GatewayBusyException)
      else if (amount > 100) ZIO.fail(new CardDeclinedException("amount is over the card limit"))
      else ZIO.succeed(s"pay-$userId-$amount")
    }
}

object FakePaymentGateway {
  // The first `busyCalls` charges fail with GatewayBusyException.
  def make(busyCalls: Int): UIO[PaymentGateway] =
    Ref.make(busyCalls).map(new FakePaymentGateway(_))
}

object Shop {
  val prices: Map[String, Int] = Map("book" -> 12, "lamp" -> 30, "piano" -> 90)
}
