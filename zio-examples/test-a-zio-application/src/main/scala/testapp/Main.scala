package testapp

import zio._

object Main extends ZIOAppDefault {
  val run =
    ZIO
      .serviceWithZIO[OrderService](_.place(OrderId(1), List(Item("apple", 4), Item("bread", 1))))
      .flatMap(receipt => Console.printLine(s"placed: $receipt"))
      .provide(OrderService.layer, InMemoryOrderRepo.layer, ConsoleNotifier.layer, PriceList.layer)
}
