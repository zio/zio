package testapp

import zio._

final case class PriceList(prices: Map[String, Int]) {
  def priceOf(sku: String): Option[Int] = prices.get(sku)
}

object PriceList {

  /**
   * Loading the price list is the slow, expensive step of starting the
   * application.
   */
  val layer: ZLayer[Any, Nothing, PriceList] =
    ZLayer.scoped {
      ZIO.acquireRelease(
        ZIO.debug("loading price list") *> ZIO.succeed(PriceList(Map("apple" -> 50, "bread" -> 250, "cheese" -> 800)))
      )(_ => ZIO.debug("closing price list"))
    }
}
