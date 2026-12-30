package testapp

import zio._
import zio.test._

object OrderServiceSpec extends ZIOSpecDefault {

  val apples = List(Item("apple", 4))

  def spec =
    suite("OrderService")(
      suite("one order at a time")(
        suite("placing an order")(
          test("saves the order and tells the customer") {
            for {
              receipt <- ZIO.serviceWithZIO[OrderService](_.place(OrderId(1), List(Item("apple", 4), Item("bread", 1))))
              saved   <- ZIO.serviceWithZIO[OrderRepo](_.find(OrderId(1)))
              calls   <- FakeNotifier.calls
            } yield assertTrue(
              receipt.order.totalCents == 450,
              receipt.notified,
              saved.contains(receipt.order),
              calls == Vector(OrderId(1))
            )
          },
          test("starts every test with an empty repository") {
            for {
              saved <- ZIO.serviceWithZIO[OrderRepo](_.find(OrderId(1)))
            } yield assertTrue(saved.isEmpty)
          }
        ),
        suite("rejecting an order")(
          test("an empty order fails with EmptyOrder") {
            for {
              exit <- ZIO.serviceWithZIO[OrderService](_.place(OrderId(2), Nil)).exit
            } yield assertTrue(exit == Exit.fail(OrderError.EmptyOrder))
          },
          test("a zero quantity fails with InvalidQuantity") {
            for {
              error <- ZIO.serviceWithZIO[OrderService](_.place(OrderId(3), List(Item("apple", 0)))).flip
            } yield assertTrue(error == OrderError.InvalidQuantity("apple"))
          },
          test("an unknown product fails with UnknownProduct") {
            for {
              error <- ZIO.serviceWithZIO[OrderService](_.place(OrderId(4), List(Item("truffle", 1)))).flip
            } yield assertTrue(error == OrderError.UnknownProduct("truffle"))
          },
          test("a rejected order is neither saved nor announced") {
            for {
              _     <- ZIO.serviceWithZIO[OrderService](_.place(OrderId(5), List(Item("truffle", 1)))).ignore
              saved <- ZIO.serviceWithZIO[OrderRepo](_.find(OrderId(5)))
              calls <- FakeNotifier.calls
            } yield assertTrue(saved.isEmpty, calls.isEmpty)
          },
          test("placing the same order twice fails with DuplicateOrder") {
            for {
              service <- ZIO.service[OrderService]
              _       <- service.place(OrderId(6), apples)
              error   <- service.place(OrderId(6), apples).flip
              calls   <- FakeNotifier.calls
            } yield assertTrue(error == OrderError.DuplicateOrder(OrderId(6)), calls.size == 1)
          }
        )
      ).provideSome[PriceList](
        OrderService.layer,
        InMemoryOrderRepo.layer,
        FakeNotifier.layer(FakeNotifier.succeeding)
      ),
      test("two orders with the same id placed at once: exactly one wins") {
        for {
          service <- ZIO.service[OrderService]
          exits   <- ZIO.collectAllPar(List.fill(2)(service.place(OrderId(7), apples).exit))
          calls   <- FakeNotifier.calls
        } yield assertTrue(exits.count(_.isSuccess) == 1, calls.size == 1)
      }.provideSome[PriceList](
        OrderService.layer,
        InMemoryOrderRepo.layer,
        FakeNotifier.layer(FakeNotifier.succeeding)
      ) @@ TestAspect.nonFlaky(50)
    ).provideShared(PriceList.layer)
}
