package backgroundjob

import zio._

/**
 * A price cache that a background job keeps fresh. The job starts when the
 * layer is built and stops when the layer's scope closes.
 */
trait PriceCache {
  def price(item: String): UIO[Option[Double]]
}

final case class PriceCacheLive(prices: Ref[Map[String, Double]]) extends PriceCache {
  def price(item: String): UIO[Option[Double]] = prices.get.map(_.get(item))
}

object PriceCache {

  /** Stands in for a call to a remote service. */
  private def fetchPrices(version: Int): UIO[Map[String, Double]] =
    ZIO.succeed(Map("apple" -> (1.0 + version / 10.0), "pear" -> (2.0 + version / 10.0)))

  val live: ZLayer[Any, Nothing, PriceCache] =
    ZLayer.scoped {
      for {
        version <- Ref.make(0)
        prices  <- Ref.make(Map.empty[String, Double])
        refresh = for {
                    v   <- version.updateAndGet(_ + 1)
                    map <- fetchPrices(v)
                    _   <- prices.set(map)
                    _   <- Console.printLine(s"job: refreshed prices (version $v)").orDie
                  } yield ()
        // Fill the cache once before the layer is ready, then keep it fresh.
        _ <- refresh
        _ <- refresh
               .schedule(Schedule.spaced(100.millis))
               .onInterrupt(Console.printLine("job: interrupted").orDie)
               .forkScoped
        _ <- ZIO.addFinalizer(Console.printLine("layer: scope closed").orDie)
      } yield PriceCacheLive(prices)
    }
}

object RefresherExample extends ZIOAppDefault {

  val readPrices: ZIO[PriceCache, Nothing, Unit] =
    for {
      cache <- ZIO.service[PriceCache]
      _ <- ZIO.foreachDiscard(1 to 4) { _ =>
             cache.price("apple").flatMap(p => Console.printLine(s"app: apple costs $p").orDie) *>
               ZIO.sleep(150.millis)
           }
    } yield ()

  val run =
    readPrices.provide(PriceCache.live) *> Console.printLine("app: finished")
}
