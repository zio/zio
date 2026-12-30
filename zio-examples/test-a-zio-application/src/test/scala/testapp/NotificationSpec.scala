package testapp

import zio._
import zio.test._

object NotificationSpec extends ZIOSpecDefault {

  val apples = List(Item("apple", 4))

  def place(id: Int): ZIO[OrderService, OrderError, Receipt] =
    ZIO.serviceWithZIO[OrderService](_.place(OrderId(id), apples))

  def spec =
    suite("Notification")(
      test("a notifier that fails twice is retried, one second apart") {
        for {
          fiber  <- place(1).fork
          _      <- TestClock.adjust(1.second)
          early  <- fiber.poll
          calls1 <- FakeNotifier.calls
          _      <- TestClock.adjust(1.second)
          result <- fiber.join
          calls3 <- FakeNotifier.calls
        } yield assertTrue(early.isEmpty, calls1.size == 2, result.notified, calls3.size == 3)
      }.provideSome[PriceList](
        OrderService.layer,
        InMemoryOrderRepo.layer,
        FakeNotifier.layer(attempt => ZIO.fail(NotifyError("down")).when(attempt < 3).unit)
      ),
      test("a notifier that never answers is given up on, and the order is still saved") {
        for {
          fiber   <- place(2).fork
          _       <- TestClock.adjust(8.seconds)
          receipt <- fiber.join
          saved   <- ZIO.serviceWithZIO[OrderRepo](_.find(OrderId(2)))
          calls   <- FakeNotifier.calls
        } yield assertTrue(!receipt.notified, saved.contains(receipt.order), calls.size == 3)
      }.provideSome[PriceList](
        OrderService.layer,
        InMemoryOrderRepo.layer,
        FakeNotifier.layer(_ => ZIO.never)
      ),
      test("the real console notifier works on the live clock") {
        for {
          receipt <- place(3)
        } yield assertTrue(receipt.notified)
      }.provideSome[PriceList](
        OrderService.layer,
        InMemoryOrderRepo.layer,
        ConsoleNotifier.layer
      ) @@ TestAspect.withLiveClock
    ).provideShared(PriceList.layer) @@ TestAspect.timeout(10.seconds)
}
