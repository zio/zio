package migratefromfuture

import zio.{Runtime, Task, Unsafe, ZIO}

import scala.concurrent.duration._
import scala.concurrent.{Await, ExecutionContext, Future}

/**
 * Guide: Migrate from Scala Future to ZIO
 * Section: Calling ZIO from Code That Still Expects a Future
 *
 * Replaces: a Future-returning PriceService
 * With:     a ZIO service, exposed to Future callers through
 *           Runtime.default.unsafe.runToFuture
 *
 * sbt "migrate-from-future/runMain migratefromfuture.Step4CallingZio"
 */
object Step4CallingZio {

  // The migrated service: no Future, no ExecutionContext.
  class PriceService {
    def quote(sku: String): Task[Double] =
      ZIO.attempt(if (sku == "unknown") throw new IllegalArgumentException(s"unknown sku: $sku") else 19.99)
  }

  // The edge: the only place that turns an effect back into a Future.
  class PriceServiceFutureApi(service: PriceService) {
    def quote(sku: String): Future[Double] =
      Unsafe.unsafe { implicit unsafe =>
        Runtime.default.unsafe.runToFuture(service.quote(sku))
      }
  }

  // Code that other teams own and that still expects a Future (unchanged).
  class ReportJob(prices: PriceServiceFutureApi)(implicit ec: ExecutionContext) {
    def total(skus: List[String]): Future[Double] =
      Future.traverse(skus)(prices.quote).map(_.sum)
  }

  def main(args: Array[String]): Unit = {
    implicit val ec: ExecutionContext = ExecutionContext.global
    val service                       = new PriceService
    val job                           = new ReportJob(new PriceServiceFutureApi(service))

    println(s"total: ${Await.result(job.total(List("apple", "pear")), 5.seconds)}")
    println(s"failed: ${Await.result(job.total(List("apple", "unknown")).failed, 5.seconds).getMessage}")

    // Inside ZIO code, ZIO#toFuture starts the effect on a new fiber and gives the Future back.
    val viaToFuture: Future[Double] = Unsafe.unsafe { implicit unsafe =>
      Runtime.default.unsafe.runToFuture(service.quote("apple").toFuture)
    }.flatten
    println(s"via toFuture: ${Await.result(viaToFuture, 5.seconds)}")
  }
}
