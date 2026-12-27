package testapp

import zio.test._

/** Generators for the domain types. */
object OrderGen {
  val orderId: Gen[Any, OrderId] = Gen.int(1, 1000000).map(OrderId(_))

  val knownSku: Gen[Any, String] = Gen.elements("apple", "bread", "cheese")

  val validItem: Gen[Any, Item] =
    for {
      sku      <- knownSku
      quantity <- Gen.int(1, 10)
    } yield Item(sku, quantity)

  val validItems: Gen[Any, List[Item]] = Gen.listOfBounded(1, 5)(validItem)

  val badQuantityItem: Gen[Any, Item] =
    for {
      sku      <- knownSku
      quantity <- Gen.int(-5, 0)
    } yield Item(sku, quantity)
}
