package testapp

import zio._
import zio.test._

object OrderPropertySpec extends ZIOSpecDefault {

  /**
   * One fresh service stack per call, so that every generated sample starts
   * from an empty repository.
   */
  def freshService[A](use: OrderService => ZIO[OrderRepo, OrderError, A]): ZIO[PriceList, OrderError, A] =
    ZIO
      .serviceWithZIO[OrderService](use)
      .provideSome[PriceList](OrderService.layer, InMemoryOrderRepo.layer, FakeNotifier.layer(FakeNotifier.succeeding))

  def spec =
    suite("Order properties")(
      test("the total is the sum of price times quantity, and the order can be found again") {
        check(OrderGen.orderId, OrderGen.validItems) { (id, items) =>
          for {
            prices  <- ZIO.service[PriceList]
            receipt <- freshService(_.place(id, items))
            expected = items.map(item => prices.priceOf(item.sku).get * item.quantity).sum
          } yield assertTrue(receipt.order == Order(id, items, expected), receipt.notified)
        }
      },
      test("any item with a quantity below one rejects the whole order") {
        check(OrderGen.orderId, OrderGen.validItems, OrderGen.badQuantityItem) { (id, items, bad) =>
          for {
            error <- freshService(_.place(id, items :+ bad)).flip
          } yield assertTrue(error == OrderError.InvalidQuantity(bad.sku))
        }
      }
    ).provideShared(PriceList.layer)
}
