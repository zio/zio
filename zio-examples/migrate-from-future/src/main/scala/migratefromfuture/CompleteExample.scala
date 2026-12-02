package migratefromfuture

import zio._

import scala.concurrent.{ExecutionContext, Future}

/**
 * Guide: Migrate from Scala Future to ZIO
 * Section: Putting It Together
 *
 * A migrated order-summary program. Two legacy pieces stay as they are and are
 * wrapped once each: a Future-returning repository (ZIO.fromFutureInterrupt)
 * and a callback-based price client (ZIO.async). Everything else is ZIO, and
 * the entry point is a ZIOAppDefault, so there is no Await.result left.
 *
 * sbt "migrate-from-future/runMain migratefromfuture.CompleteExample"
 */
object CompleteExample extends ZIOAppDefault {

  final case class Order(id: Int, sku: String, quantity: Int)

  // Legacy: Future-returning repository (unchanged).
  class OrderRepo(implicit ec: ExecutionContext) {
    def find(id: Int): Future[Order] =
      Future {
        Thread.sleep(50)
        if (id > 0 && id < 100) Order(id, s"sku-$id", id) else throw new NoSuchElementException(s"no order $id")
      }
  }

  // Legacy: callback-based price client (unchanged).
  object PriceClient {
    def fetchPrice(sku: String, onSuccess: Double => Unit, onFailure: Throwable => Unit): Unit = {
      val thread = new Thread(() => {
        Thread.sleep(50)
        onSuccess(10.0)
      })
      thread.setDaemon(true)
      thread.start()
    }
  }

  // The two wrappers: the only code that knows about Future and callbacks.
  def findOrder(id: Int): Task[Order] =
    ZIO.fromFutureInterrupt(implicit ec => new OrderRepo().find(id))

  def price(sku: String): Task[Double] =
    ZIO.async { callback =>
      PriceClient.fetchPrice(sku, value => callback(ZIO.succeed(value)), error => callback(ZIO.fail(error)))
    }

  // Migrated business logic: plain ZIO.
  def orderTotal(id: Int): Task[Double] =
    for {
      order <- findOrder(id)
      unit  <- price(order.sku)
    } yield unit * order.quantity

  def run: Task[Unit] =
    for {
      totals  <- ZIO.foreachPar(List(1, 2, 3))(orderTotal)
      _       <- Console.printLine(s"totals: $totals")
      missing <- orderTotal(500).catchSome { case e: NoSuchElementException =>
                   ZIO.succeed(s"skipped: ${e.getMessage}")
                 }
      _       <- Console.printLine(missing)
      slow    <- orderTotal(4).timeout(10.millis)
      _       <- Console.printLine(s"with a 10 ms timeout: $slow")
    } yield ()
}
