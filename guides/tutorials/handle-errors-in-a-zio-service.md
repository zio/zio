# Handle Errors in a Real Service

> Build a small order service step by step: a domain error type, failures and defects, recovery, a timeout, one retry, and logging the full Cause.

Welcome! In this tutorial we build a small **order service** and give it good error handling, one step at a time. The service looks up a user, reserves an item in the inventory, and charges a card. Each of these can go wrong in its own way, and by the end each problem is either answered with the right response or reported with everything we need to fix it.

You should know basic Scala and how to write a ZIO program, for example from [Handling Errors](../../overview/handling-errors.md) in the overview. ZIO has a deep reference on [error management](../../reference/error-management/index.md). This tutorial does not repeat it: it walks one path through it, and links each reference page at the step where it helps.

## Learning Objectives

By the end of this tutorial, you will understand:

- Why `Task` and `Throwable` hide the errors a caller needs to know about
- How to model the errors a caller can handle as a sealed trait
- The difference between a failure and a defect, and how to turn errors nobody can handle into defects
- How to recover where the caller can act, and how to put a timeout on a slow call and retry a busy one
- How to report an unexpected error with its full `Cause`

We learn these through:

1. A Service That Fails with `Throwable`
2. A Domain Error Type
3. Failures and Defects at the Boundary
4. Recovering Where the Caller Can Act
5. Putting a Timeout on a Slow Dependency
6. Retrying a Busy Dependency Once
7. Reporting Unexpected Errors with Their Cause
8. Putting It Together

We recommend reading from top to bottom. Each section builds on the one before.

## Background

A `ZIO[R, E, A]` has an error type `E`. It is the list of things that can go wrong that the caller is expected to handle. When `E` is `Throwable`, as in `Task`, the list says "anything", and the caller learns nothing. When `E` is a sealed trait of our own, the compiler knows every case, and the caller can answer each one.

Not every error belongs in that list. If the database is unreachable, the code that places an order cannot do anything useful about it. ZIO calls such an error a _defect_: it is not part of the type, it travels past the normal error handlers, and it is reported at the edge of the application. The skill this tutorial teaches is deciding, at each call, which errors are which.

## Setup

The code needs only ZIO core:

```scala
// ZIO core
libraryDependencies += "dev.zio" %% "zio" % "2.1.27"
```

The order service works with three dependencies. We do not write them: they stand for a database driver, a client library from another team, and a payment SDK. Each one reports errors in its own way:

```scala
import zio._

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

object Shop {
  val prices: Map[String, Int] = Map("book" -> 12, "lamp" -> 30, "piano" -> 90)
}
```

`Response` stands for an HTTP response: the code at the edge of our application turns the result of an order into a status code and a body. The example project has in-memory versions of the three dependencies, so it needs no network. They behave like this:

- The user database knows the users `ada` and `grace`, and fails with an `IOException` for the id `broken`, to stand for an outage
- The inventory has 10 books, 2 lamps and 1 piano. Checking the piano takes 3 seconds
- The payment gateway declines any charge over 100, and in Sections 6 and 8 it is busy on the first call

<details>
  <summary>The in-memory dependencies: <code>Shop.scala</code></summary>

```scala title="zio-examples/handle-errors/src/main/scala/handleerrors/Shop.scala" showLineNumbers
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
```

</details>

## 1. A Service That Fails with `Throwable`

Let's start the way many services start: every method returns a `Task`, so every error is a `Throwable`. To fit the two dependencies that do not fail with a `Throwable` into a `Task`, we turn their errors into exceptions:

```scala
final case class OrderService(users: UserRepo, inventory: Inventory, payments: PaymentGateway) {
  def placeOrder(userId: String, item: String, quantity: Int): Task[Receipt] =
    for {
      user      <- users.find(userId).someOrFail(new NoSuchElementException(s"no user with id $userId"))
      _         <- inventory.reserve(item, quantity).mapError(e => new IllegalStateException(s"only ${e.available} left"))
      paymentId <- payments.charge(user.id, Shop.prices(item) * quantity)
    } yield Receipt(user.id, item, quantity, paymentId)
}
```

The code above:

- `ZIO#someOrFail` takes the `Option[User]` from the database and fails with the given error when it is `None`
- `ZIO#mapError` changes the error of an effect, here from `InsufficientStock` to an `IllegalStateException`
- `PaymentGateway#charge` already fails with a `Throwable`, so it fits as it is

The edge of the application turns the result into a response. It has to answer every error, and all it knows about an error is that it is a `Throwable`:

```scala
def handle(service: OrderService)(userId: String, item: String, quantity: Int): UIO[Response] =
  service
    .placeOrder(userId, item, quantity)
    .map(receipt => Response(200, s"paid ${receipt.paymentId}"))
    .catchAll(e => ZIO.succeed(Response(500, e.getMessage)))
```

`ZIO#catchAll` handles every failure, and the result is a `UIO[Response]`, an effect that cannot fail. `Step1Throwable` places five orders: one that works, one for an unknown user, one for more lamps than are in stock, one over the card limit, and one while the database is down. The output is:

```text
ada: Response(200,paid pay-ada-24)
bob: Response(500,no user with id bob)
ada: Response(500,only 2 left)
grace: Response(500,card declined: amount is over the card limit)
broken: Response(500,user database is unreachable)
```

Every problem becomes a `500 Internal Server Error`. An unknown user should be a `404`, and a declined card is the customer's problem, not the server's. To answer them differently, the handler would need to know which exception classes `OrderService#placeOrder` throws for which problem, and nothing in the type `Task[Receipt]` says so. If someone later changes an exception class, the handler still compiles and quietly answers `500`.

<details>
  <summary><code>Step1Throwable.scala</code></summary>

```scala title="zio-examples/handle-errors/src/main/scala/handleerrors/Step1Throwable.scala" showLineNumbers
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
```

</details>

## 2. A Domain Error Type

The fix starts with a type for the errors a caller can do something about. These are part of the business: the user does not exist, there is not enough stock, the card was declined. We model them as a sealed trait with one case class for each, an _algebraic data type_:

```scala
sealed trait OrderError
final case class UserNotFound(userId: String)             extends OrderError
final case class OutOfStock(item: String, available: Int) extends OrderError
final case class PaymentDeclined(reason: String)          extends OrderError
```

Notice what is not in the list: "the database is unreachable" and "the network to the payment gateway is down". A caller who places an order cannot fix those, so they do not belong in the type. Section 3 shows where they go instead. `OrderError` does not extend `Exception` either: the error type of a ZIO effect can be any type, and a domain error is plain data.

Because the trait is sealed, the compiler knows every case. Let's write the function that turns an `OrderError` into a response:

```scala
object OrderError {
  def toResponse(error: OrderError): Response =
    error match {
      case UserNotFound(userId)        => Response(404, s"no user with id $userId")
      case OutOfStock(item, available) => Response(409, s"only $available $item left")
      case PaymentDeclined(reason)     => Response(402, reason)
    }
}
```

Running `Step2DomainErrors` turns one value of each case into a response:

```text
UserNotFound(bob) -> Response(404,no user with id bob)
OutOfStock(lamp,2) -> Response(409,only 2 lamp left)
PaymentDeclined(amount is over the card limit) -> Response(402,amount is over the card limit)
```

Try deleting the `PaymentDeclined` line from the match. The program still compiles, but the compiler warns us about the missing case:

```text
[warn] match may not be exhaustive.
[warn] It would fail on the following input: PaymentDeclined(_)
[warn]     error match {
[warn]     ^
```

When we add a new kind of error later, this warning points at every place that does not answer it yet. With the `-Xfatal-warnings` compiler option, the warning becomes an error. [Model Domain Errors Using Algebraic Data Types](../../reference/error-management/best-practices/algebraic-data-types.md) goes deeper into this pattern.

<details>
  <summary><code>Step2DomainErrors.scala</code></summary>

```scala title="zio-examples/handle-errors/src/main/scala/handleerrors/Step2DomainErrors.scala" showLineNumbers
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
```

</details>

## 3. Failures and Defects at the Boundary

ZIO has two kinds of errors. A _failure_ is an expected error: it appears in the error type `E`, and the caller is expected to handle it. A _defect_ is an unexpected error: it does not appear in the type, normal error handlers such as `ZIO#catchAll` do not see it, and it travels up to the edge of the application. [Expected and Unexpected Errors](../../reference/error-management/expected-and-unexpected-errors.md) explains the idea, and [Failures](../../reference/error-management/types/failures.md) and [Defects](../../reference/error-management/types/defects.md) show how to create each one.

Now we change `OrderService#placeOrder` to return `IO[OrderError, Receipt]`. Each dependency needs one small step at the boundary, the place where its result enters our service. In each step we keep the errors that belong in `OrderError`, and we turn the rest into defects:

```scala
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
```

The code above:

- `ZIO#orDie` turns every failure of the database into a defect, so `OrderService#findUser` has no `Throwable` in its type. Then `ZIO#someOrFail` fails with our own `UserNotFound` when the user is missing
- `ZIO#mapError` translates the inventory's `InsufficientStock` into our `OutOfStock`. Every inventory error is one a caller can handle, so nothing becomes a defect, and callers never see the other team's types
- `ZIO#refineOrDie` keeps the errors that its partial function matches and turns the rest into defects. A declined card becomes a `PaymentDeclined` failure, while an `IOException` from the network becomes a defect
- `OrderService#placeOrder` combines three effects that fail with `UserNotFound`, `OutOfStock` and `PaymentDeclined`. Each of them is an `OrderError`, so the for-comprehension fits the declared type `IO[OrderError, Receipt]`

The full list of operators that narrow an error type is in [Error Refinement](../../reference/error-management/operations/error-refinement.md), and the operators that change it are in [Map Operations](../../reference/error-management/operations/map-operations.md). [Don't Type Unexpected Errors](../../reference/error-management/best-practices/dont-type-unexpected-errors.md) explains why errors like an unreachable database stay out of the type.

`Step3Boundary` places the same orders as Section 1, and prints the result of each with `ZIO#either`, which moves a failure into a `Left` and a success into a `Right`. The output is:

```text
ada: Right(Receipt(ada,book,2,pay-ada-24))
bob: Left(UserNotFound(bob))
ada: Left(OutOfStock(lamp,2))
grace: Left(PaymentDeclined(amount is over the card limit))
timestamp=2026-12-04T20:04:25.099619441Z level=ERROR thread=#zio-fiber-735196781 message="" cause="java.io.IOException: user database is unreachable
	at handleerrors.FakeUserRepo.find(Shop.scala:38)
	at handleerrors.step3.OrderService.findUser(Step3Boundary.scala:15)
	...
	at handleerrors.step3.OrderService.placeOrder(Step3Boundary.scala:30)
	...
"
```

The first four orders give a precise value, and the type tells the caller exactly which values can come back. The last order is different. `ZIO#either` sees only failures, so the defect from the database goes past it. It reaches the top of the program, ZIO logs it with its stack trace (shortened here), and the program stops. Section 7 catches such defects at the edge, so one broken order does not stop the others.

<details>
  <summary><code>Step3Boundary.scala</code></summary>

```scala title="zio-examples/handle-errors/src/main/scala/handleerrors/Step3Boundary.scala" showLineNumbers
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
```

</details>

## 4. Recovering Where the Caller Can Act

Now that the errors have names, a caller can choose which ones to handle. Our shop has a rule: when there are not enough items in stock, sell what is left instead. `ZIO#catchSome` handles only the errors that its partial function matches, and lets the others through. The edge then answers whatever is left with `ZIO#catchAll` and `OrderError.toResponse`:

```scala
def handle(service: OrderService)(userId: String, item: String, quantity: Int): UIO[Response] =
  service
    .placeOrder(userId, item, quantity)
    .catchSome { case OutOfStock(_, available) if available > 0 =>
      service.placeOrder(userId, item, available)
    }
    .map(receipt => Response(200, s"paid ${receipt.paymentId} for ${receipt.quantity} $item"))
    .catchAll(e => ZIO.succeed(OrderError.toResponse(e)))
```

The code above:

- `ZIO#catchSome` runs a second order for the available quantity when the first one fails with `OutOfStock`. Its type is still `IO[OrderError, Receipt]`, because the other errors, and the errors of the second order, are still possible
- `ZIO#map` turns a receipt into a `200` response
- `ZIO#catchAll` answers every remaining `OrderError`. After it, the type is `UIO[Response]`: the compiler knows every failure has been handled

`Step4Recover` places the first four orders. The output is:

```text
ada: Response(200,paid pay-ada-24 for 2 book)
bob: Response(404,no user with id bob)
ada: Response(200,paid pay-ada-60 for 2 lamp)
grace: Response(402,amount is over the card limit)
```

Each error now has its own answer, and the order for three lamps succeeds with the two that are left. Compare this with Section 1, where every answer was `500`. [Catching](../../reference/error-management/recovering/catching.md) lists the other ways to catch errors, [Fallback](../../reference/error-management/recovering/fallback.md) shows how to try another effect when one fails, and [Folding](../../reference/error-management/recovering/folding.md) shows how to handle failure and success in one step.

<details>
  <summary><code>Step4Recover.scala</code></summary>

```scala title="zio-examples/handle-errors/src/main/scala/handleerrors/Step4Recover.scala" showLineNumbers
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
```

</details>

## 5. Putting a Timeout on a Slow Dependency

Checking the piano takes 3 seconds, and a customer should not wait that long. A timeout is a limit on how long an effect may run. When the inventory is too slow, a caller can do something useful, for example ask the customer to try again later, so a timeout is a domain error. We add a case for it, and answer it in `OrderError.toResponse` with `503 Service Unavailable`:

```scala
sealed trait OrderError
final case class UserNotFound(userId: String)             extends OrderError
final case class OutOfStock(item: String, available: Int) extends OrderError
final case class PaymentDeclined(reason: String)          extends OrderError
final case class InventoryTimedOut(item: String)          extends OrderError

object OrderError {
  def toResponse(error: OrderError): Response =
    error match {
      case UserNotFound(userId)        => Response(404, s"no user with id $userId")
      case OutOfStock(item, available) => Response(409, s"only $available $item left")
      case PaymentDeclined(reason)     => Response(402, reason)
      case InventoryTimedOut(item)     => Response(503, s"could not check the stock of $item in time")
    }
}
```

Until we add the last line of the match, the compiler warns that `InventoryTimedOut` is not handled, just as in Section 2.

`ZIO#timeoutFail` takes the error to fail with and the time limit. If the effect does not finish in time, ZIO interrupts it and fails with that error:

```scala
def reserve(inventory: Inventory, item: String, quantity: Int): IO[OrderError, Unit] =
  inventory
    .reserve(item, quantity)
    .mapError(e => OutOfStock(e.item, e.available))
    .timeoutFail(InventoryTimedOut(item))(1.second)
```

The type of `reserve` widens from `IO[OutOfStock, Unit]` to `IO[OrderError, Unit]`, because it can now fail with either case. `Step5Timeout` orders two books and a piano, and prints how long each order takes:

```text
ada: Response(200,paid pay-ada-24 for 2 book) after 0 s
ada: Response(503,could not check the stock of piano in time) after 1 s
```

The piano order gives up after 1 second instead of 3. `ZIO#timeoutFail` is one of a family. `ZIO#timeout` does not fail at all: it returns `None` when time runs out and `Some` with the result otherwise, so the type changes from `A` to `Option[A]`:

```scala
def slowCheck(inventory: Inventory): IO[InsufficientStock, Option[Unit]] =
  inventory.reserve("piano", 1).timeout(1.second)
```

[Timing Out](../../reference/error-management/recovering/timing-out.md) covers the whole family, including what happens to an effect that is slow to stop.

<details>
  <summary><code>Step5Timeout.scala</code></summary>

```scala title="zio-examples/handle-errors/src/main/scala/handleerrors/Step5Timeout.scala" showLineNumbers
package handleerrors.step5

import handleerrors._
import zio._

sealed trait OrderError
final case class UserNotFound(userId: String)             extends OrderError
final case class OutOfStock(item: String, available: Int) extends OrderError
final case class PaymentDeclined(reason: String)          extends OrderError
final case class InventoryTimedOut(item: String)          extends OrderError

object OrderError {
  def toResponse(error: OrderError): Response =
    error match {
      case UserNotFound(userId)        => Response(404, s"no user with id $userId")
      case OutOfStock(item, available) => Response(409, s"only $available $item left")
      case PaymentDeclined(reason)     => Response(402, reason)
      case InventoryTimedOut(item)     => Response(503, s"could not check the stock of $item in time")
    }
}

final case class OrderService(users: UserRepo, inventory: Inventory, payments: PaymentGateway) {
  private def findUser(userId: String): IO[UserNotFound, User] =
    users
      .find(userId)
      .orDie
      .someOrFail(UserNotFound(userId))

  private def reserve(item: String, quantity: Int): IO[OrderError, Unit] =
    inventory
      .reserve(item, quantity)
      .mapError(e => OutOfStock(e.item, e.available))
      .timeoutFail(InventoryTimedOut(item))(1.second)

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

object Step5Timeout extends ZIOAppDefault {
  val orders = List(
    ("ada", "book", 2), // succeeds
    ("ada", "piano", 1) // the piano warehouse takes 3 seconds to answer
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
             handle(service)(userId, item, quantity).timed.flatMap { case (took, r) =>
               Console.printLine(s"$userId: $r after ${took.getSeconds} s")
             }
           }
    } yield ()
}
```

</details>

## 6. Retrying a Busy Dependency Once

Sometimes the payment gateway is busy and fails with `GatewayBusyException`. The same charge usually works a moment later. Retrying makes sense for this error only: retrying a declined card gives the same answer, and charging again after a network problem could charge the customer twice.

`ZIO#retry` runs an effect again when it fails, as often as a `Schedule` allows. A schedule is a policy that decides whether to try again and how long to wait. We combine three small schedules with `&&`, which goes on only while all of them go on:

```scala
val retryWhenBusy: Schedule[Any, Throwable, Any] =
  Schedule.recurWhile[Throwable](_.isInstanceOf[GatewayBusyException]) &&
    Schedule.recurs(1) &&
    Schedule.spaced(200.millis)

def charge(payments: PaymentGateway, userId: String, amount: Int): IO[PaymentDeclined, String] =
  payments
    .charge(userId, amount)
    .tapError(e => Console.printLine(s"  charge failed: ${e.getMessage}").orDie)
    .retry(retryWhenBusy)
    .refineOrDie { case e: CardDeclinedException => PaymentDeclined(e.reason) }
```

The code above:

- `Schedule.recurWhile` goes on only while the error is a `GatewayBusyException`, `Schedule.recurs(1)` allows one retry, and `Schedule.spaced(200.millis)` waits 200 milliseconds before it
- `ZIO#tapError` prints each failure and passes it on unchanged, so we can see every attempt
- `ZIO#retry` comes before `ZIO#refineOrDie`. A retry reacts only to failures. If we refined first, a busy gateway would already be a defect, and nothing would retry it

`Step6Retry` uses a gateway that is busy on the first call. The output is:

```text
  charge failed: payment gateway is busy
ada: Response(200,paid pay-ada-24 for 2 book)
  charge failed: card declined: amount is over the card limit
grace: Response(402,amount is over the card limit)
```

Ada's charge fails once, is retried, and succeeds, and the caller never sees the busy gateway. Grace's declined card is tried only once, because the schedule does not retry that error. To build other retry policies, read [Retry and Repeat Policies with Schedule](./retry-and-repeat-policies-with-schedule.md). [Retrying](../../reference/error-management/recovering/retrying.md) lists the retry operators.

<details>
  <summary><code>Step6Retry.scala</code></summary>

```scala title="zio-examples/handle-errors/src/main/scala/handleerrors/Step6Retry.scala" showLineNumbers
package handleerrors.step6

import handleerrors._
import zio._

sealed trait OrderError
final case class UserNotFound(userId: String)             extends OrderError
final case class OutOfStock(item: String, available: Int) extends OrderError
final case class PaymentDeclined(reason: String)          extends OrderError
final case class InventoryTimedOut(item: String)          extends OrderError

object OrderError {
  def toResponse(error: OrderError): Response =
    error match {
      case UserNotFound(userId)        => Response(404, s"no user with id $userId")
      case OutOfStock(item, available) => Response(409, s"only $available $item left")
      case PaymentDeclined(reason)     => Response(402, reason)
      case InventoryTimedOut(item)     => Response(503, s"could not check the stock of $item in time")
    }
}

final case class OrderService(users: UserRepo, inventory: Inventory, payments: PaymentGateway) {
  private def findUser(userId: String): IO[UserNotFound, User] =
    users
      .find(userId)
      .orDie
      .someOrFail(UserNotFound(userId))

  private def reserve(item: String, quantity: Int): IO[OrderError, Unit] =
    inventory
      .reserve(item, quantity)
      .mapError(e => OutOfStock(e.item, e.available))
      .timeoutFail(InventoryTimedOut(item))(1.second)

  private val retryWhenBusy: Schedule[Any, Throwable, Any] =
    Schedule.recurWhile[Throwable](_.isInstanceOf[GatewayBusyException]) &&
      Schedule.recurs(1) &&
      Schedule.spaced(200.millis)

  private def charge(userId: String, amount: Int): IO[PaymentDeclined, String] =
    payments
      .charge(userId, amount)
      .tapError(e => Console.printLine(s"  charge failed: ${e.getMessage}").orDie)
      .retry(retryWhenBusy)
      .refineOrDie { case e: CardDeclinedException => PaymentDeclined(e.reason) }

  def placeOrder(userId: String, item: String, quantity: Int): IO[OrderError, Receipt] =
    for {
      user      <- findUser(userId)
      _         <- reserve(item, quantity)
      paymentId <- charge(user.id, Shop.prices(item) * quantity)
    } yield Receipt(user.id, item, quantity, paymentId)
}

object Step6Retry extends ZIOAppDefault {
  val orders = List(
    ("ada", "book", 2),  // the gateway is busy on the first try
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
      payments <- FakePaymentGateway.make(busyCalls = 1)
      service   = OrderService(FakeUserRepo, FakeInventory, payments)
      _ <- ZIO.foreachDiscard(orders) { case (userId, item, quantity) =>
             handle(service)(userId, item, quantity).flatMap(r => Console.printLine(s"$userId: $r"))
           }
    } yield ()
}
```

</details>

## 7. Reporting Unexpected Errors with Their Cause

The last piece is the defect from Section 3: when the database is down, the program stops. The edge of the application should answer `500` to that one order, log what happened, and go on with the next.

ZIO records everything that went wrong in an effect as a [`Cause`](../../reference/core/cause.md): the failures, the defects with their stack traces, and interruptions. `ZIO#catchAllCause` receives that `Cause`, so it sees defects too. `ZIO.logErrorCause` logs a message together with the full `Cause` at the error level. We add both to the edge of Section 4, after `ZIO#catchAll`. To keep the snippet short, it takes any order effect and leaves out the `ZIO#catchSome` step:

```scala
def respond(userId: String, order: IO[OrderError, Receipt]): UIO[Response] =
  order
    .map(receipt => Response(200, s"paid ${receipt.paymentId} for ${receipt.quantity} ${receipt.item}"))
    .catchAll(e => ZIO.succeed(OrderError.toResponse(e)))
    .catchAllCause(cause => ZIO.logErrorCause(s"order for $userId failed", cause).as(Response(500, "internal error")))
```

After `ZIO#catchAll`, every failure is handled, so the `Cause` that reaches `ZIO#catchAllCause` holds only defects and interruptions. Domain errors are not logged: they are normal answers, and the caller already gets a precise response for each. [Don't Reflexively Log Errors](../../reference/error-management/best-practices/logging-errors.md) explains why.

`Step7Report` orders books for Ada, then for the broken user, then for Bob. The output is:

```text
ada: Response(200,paid pay-ada-24 for 2 book)
timestamp=2026-12-04T20:04:28.335068832Z level=ERROR thread=#zio-fiber-1618974662 message="order for broken failed" cause="java.io.IOException: user database is unreachable
	at handleerrors.FakeUserRepo.find(Shop.scala:38)
	at handleerrors.step7.OrderService.findUser(Step7Report.scala:26)
	...
	at handleerrors.step7.OrderService.placeOrder(Step7Report.scala:49)
	at handleerrors.step7.Step7Report.handle(Step7Report.scala:66)
	...
" location=handleerrors.step7.Step7Report.handle file=Step7Report.scala line=72
broken: Response(500,internal error)
bob: Response(404,no user with id bob)
```

The log line has our message, the exception, and a stack trace that runs through `OrderService#findUser`, `OrderService#placeOrder` and `Step7Report.handle` (shortened here), so we can find where the defect came from. The broken order gets a `500`, and Bob's order still runs.

There are a few related tools. `Cause#prettyPrint` renders a `Cause` as the same text, if we want to send it somewhere other than the log. `ZIO#tapErrorCause` runs an effect with the `Cause`, for example one that logs it, and then fails again with the same `Cause`, for code in the middle of the application that should not handle it; see [Tapping Errors](../../reference/error-management/operations/tapping-errors.md). A `Cause` can also hold several errors at once, for example from effects that run in parallel, as [Sequential and Parallel Errors](../../reference/error-management/sequential-and-parallel-errors.md) shows.

<details>
  <summary><code>Step7Report.scala</code></summary>

```scala title="zio-examples/handle-errors/src/main/scala/handleerrors/Step7Report.scala" showLineNumbers
package handleerrors.step7

import handleerrors._
import zio._

sealed trait OrderError
final case class UserNotFound(userId: String)             extends OrderError
final case class OutOfStock(item: String, available: Int) extends OrderError
final case class PaymentDeclined(reason: String)          extends OrderError
final case class InventoryTimedOut(item: String)          extends OrderError

object OrderError {
  def toResponse(error: OrderError): Response =
    error match {
      case UserNotFound(userId)        => Response(404, s"no user with id $userId")
      case OutOfStock(item, available) => Response(409, s"only $available $item left")
      case PaymentDeclined(reason)     => Response(402, reason)
      case InventoryTimedOut(item)     => Response(503, s"could not check the stock of $item in time")
    }
}

final case class OrderService(users: UserRepo, inventory: Inventory, payments: PaymentGateway) {
  private def findUser(userId: String): IO[UserNotFound, User] =
    users
      .find(userId)
      .orDie
      .someOrFail(UserNotFound(userId))

  private def reserve(item: String, quantity: Int): IO[OrderError, Unit] =
    inventory
      .reserve(item, quantity)
      .mapError(e => OutOfStock(e.item, e.available))
      .timeoutFail(InventoryTimedOut(item))(1.second)

  private val retryWhenBusy: Schedule[Any, Throwable, Any] =
    Schedule.recurWhile[Throwable](_.isInstanceOf[GatewayBusyException]) &&
      Schedule.recurs(1) &&
      Schedule.spaced(200.millis)

  private def charge(userId: String, amount: Int): IO[PaymentDeclined, String] =
    payments
      .charge(userId, amount)
      .tapError(e => Console.printLine(s"  charge failed: ${e.getMessage}").orDie)
      .retry(retryWhenBusy)
      .refineOrDie { case e: CardDeclinedException => PaymentDeclined(e.reason) }

  def placeOrder(userId: String, item: String, quantity: Int): IO[OrderError, Receipt] =
    for {
      user      <- findUser(userId)
      _         <- reserve(item, quantity)
      paymentId <- charge(user.id, Shop.prices(item) * quantity)
    } yield Receipt(user.id, item, quantity, paymentId)
}

object Step7Report extends ZIOAppDefault {
  val orders = List(
    ("ada", "book", 2),    // succeeds
    ("broken", "book", 1), // the user database is unreachable
    ("bob", "book", 1)     // no such user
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
      .catchAllCause(cause => ZIO.logErrorCause(s"order for $userId failed", cause).as(Response(500, "internal error")))

  def run =
    for {
      payments <- FakePaymentGateway.make(busyCalls = 0)
      service   = OrderService(FakeUserRepo, FakeInventory, payments)
      _ <- ZIO.foreachDiscard(orders) { case (userId, item, quantity) =>
             handle(service)(userId, item, quantity).flatMap(r => Console.printLine(s"$userId: $r"))
           }
    } yield ()
}
```

</details>

## 8. Putting It Together

The complete example combines all the steps: the `OrderError` type with its timeout case, the boundary that turns infrastructure errors into defects, the timeout on the inventory, the retry on a busy gateway, the "sell what is left" rule, and an edge that answers every failure and logs every defect. It places all six kinds of orders with a gateway that is busy on the first call:

```scala title="zio-examples/handle-errors/src/main/scala/handleerrors/CompleteExample.scala" showLineNumbers
package handleerrors.complete

import handleerrors._
import zio._

sealed trait OrderError
final case class UserNotFound(userId: String)             extends OrderError
final case class OutOfStock(item: String, available: Int) extends OrderError
final case class PaymentDeclined(reason: String)          extends OrderError
final case class InventoryTimedOut(item: String)          extends OrderError

object OrderError {
  def toResponse(error: OrderError): Response =
    error match {
      case UserNotFound(userId)        => Response(404, s"no user with id $userId")
      case OutOfStock(item, available) => Response(409, s"only $available $item left")
      case PaymentDeclined(reason)     => Response(402, reason)
      case InventoryTimedOut(item)     => Response(503, s"could not check the stock of $item in time")
    }
}

final case class OrderService(users: UserRepo, inventory: Inventory, payments: PaymentGateway) {
  private def findUser(userId: String): IO[UserNotFound, User] =
    users
      .find(userId)
      .orDie
      .someOrFail(UserNotFound(userId))

  private def reserve(item: String, quantity: Int): IO[OrderError, Unit] =
    inventory
      .reserve(item, quantity)
      .mapError(e => OutOfStock(e.item, e.available))
      .timeoutFail(InventoryTimedOut(item))(1.second)

  private val retryWhenBusy: Schedule[Any, Throwable, Any] =
    Schedule.recurWhile[Throwable](_.isInstanceOf[GatewayBusyException]) &&
      Schedule.recurs(1) &&
      Schedule.spaced(200.millis)

  private def charge(userId: String, amount: Int): IO[PaymentDeclined, String] =
    payments
      .charge(userId, amount)
      .tapError(e => Console.printLine(s"  charge failed: ${e.getMessage}").orDie)
      .retry(retryWhenBusy)
      .refineOrDie { case e: CardDeclinedException => PaymentDeclined(e.reason) }

  def placeOrder(userId: String, item: String, quantity: Int): IO[OrderError, Receipt] =
    for {
      user      <- findUser(userId)
      _         <- reserve(item, quantity)
      paymentId <- charge(user.id, Shop.prices(item) * quantity)
    } yield Receipt(user.id, item, quantity, paymentId)
}

object CompleteExample extends ZIOAppDefault {
  val orders = List(
    ("ada", "book", 2),   // the gateway is busy on the first try
    ("bob", "book", 1),   // no such user
    ("ada", "lamp", 3),   // only 2 lamps in stock: buy 2
    ("grace", "book", 9), // over the card limit
    ("ada", "piano", 1),  // the piano warehouse is too slow
    ("broken", "book", 1) // the user database is unreachable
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
      .catchAllCause(cause => ZIO.logErrorCause(s"order for $userId failed", cause).as(Response(500, "internal error")))

  def run =
    for {
      payments <- FakePaymentGateway.make(busyCalls = 1)
      service   = OrderService(FakeUserRepo, FakeInventory, payments)
      _ <- ZIO.foreachDiscard(orders) { case (userId, item, quantity) =>
             handle(service)(userId, item, quantity).flatMap(r => Console.printLine(s"$userId: $r"))
           }
    } yield ()
}
```

The output, with the stack trace shortened, is:

```text
  charge failed: payment gateway is busy
ada: Response(200,paid pay-ada-24 for 2 book)
bob: Response(404,no user with id bob)
ada: Response(200,paid pay-ada-60 for 2 lamp)
  charge failed: card declined: amount is over the card limit
grace: Response(402,amount is over the card limit)
ada: Response(503,could not check the stock of piano in time)
timestamp=2026-12-04T20:04:30.060579480Z level=ERROR thread=#zio-fiber-1728980010 message="order for broken failed" cause="java.io.IOException: user database is unreachable
	at handleerrors.FakeUserRepo.find(Shop.scala:38)
	at handleerrors.complete.OrderService.findUser(CompleteExample.scala:26)
	...
" location=handleerrors.complete.CompleteExample.handle file=CompleteExample.scala line=75
broken: Response(500,internal error)
```

## Which Operator to Use

Each operator in this tutorial answers one question about an error:

| When we want to...                                          | We use                        | Section |
| ----------------------------------------------------------- | ----------------------------- | ------- |
| Translate an error into our own type                        | `ZIO#mapError`                | 3       |
| Fail with our own error when an `Option` is empty           | `ZIO#someOrFail`              | 3       |
| Turn every error of an effect into a defect                 | `ZIO#orDie`                   | 3       |
| Keep some errors and turn the rest into defects             | `ZIO#refineOrDie`             | 3       |
| Handle some errors and let the others through               | `ZIO#catchSome`               | 4       |
| Handle every failure                                        | `ZIO#catchAll`                | 4       |
| See failures as values                                      | `ZIO#either`                  | 3       |
| Fail with our own error when an effect is too slow          | `ZIO#timeoutFail`             | 5       |
| Get `None` when an effect is too slow                       | `ZIO#timeout`                 | 5       |
| Run an effect again after some errors                       | `ZIO#retry` with a `Schedule` | 6       |
| Look at an error without handling it                        | `ZIO#tapError`                | 6       |
| Handle defects and interruptions too, with the full `Cause` | `ZIO#catchAllCause`           | 7       |
| Log an error with its full `Cause`                          | `ZIO.logErrorCause`           | 7       |

## Running the Examples

All runnable code from this tutorial is in [`zio-examples/handle-errors/src/main/scala/handleerrors/`](https://github.com/zio/zio/tree/series/2.x/zio-examples/handle-errors/src/main/scala/handleerrors). From the `zio-examples/handle-errors` folder, run any file with `sbt "runMain handleerrors.<package>.<ObjectName>"`, for example `sbt "runMain handleerrors.step4.Step4Recover"`. There is one file for each of Sections 1 to 7, named `Step1Throwable` to `Step7Report`, each in its own package `step1` to `step7`. `CompleteExample` is in the package `complete`, and `Shop.scala` holds the in-memory dependencies that every step shares.

## What You've Learned

In this tutorial, you learned:

- Why a `Task` hides the errors a caller needs, and how every error then ends up as the same answer
- How a sealed trait of domain errors lets the compiler check that every error is answered
- What a failure and a defect are, and how `ZIO#orDie`, `ZIO#mapError` and `ZIO#refineOrDie` decide which is which at the boundary
- How `ZIO#catchSome` and `ZIO#catchAll` recover where the caller can act
- How `ZIO#timeoutFail` turns a slow call into a domain error, and how `ZIO#retry` with a `Schedule` retries only the errors worth retrying
- How `ZIO#catchAllCause` and `ZIO.logErrorCause` answer and report a defect with its full `Cause`

You now have a service whose type tells its callers what can go wrong, and an edge that answers every expected error and reports every unexpected one.

## Where to Go Next

- To see every error-handling operator, read the [error management](../../reference/error-management/index.md) reference, starting with [Types of Errors](../../reference/error-management/types/index.md)
- To learn the structure of a `Cause`, read [`Cause`](../../reference/core/cause.md)
- To build other retry policies, read [Retry and Repeat Policies with Schedule](./retry-and-repeat-policies-with-schedule.md)
- To build the dependencies of a service as layers, read [Build an Application from Services and Layers](./build-an-app-with-services-and-layers.md)
- To check error handling in tests, read [Test a ZIO Application](./test-a-zio-application.md)
