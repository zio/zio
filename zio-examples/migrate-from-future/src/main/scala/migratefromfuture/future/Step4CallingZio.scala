package migratefromfuture.future

import scala.concurrent.duration._
import scala.concurrent.{Await, ExecutionContext, Future}

/**
 * Guide: Migrate from Scala Future to ZIO
 * Section: Calling ZIO from Code That Still Expects a Future
 *
 * The "before" side of migratefromfuture.Step4CallingZio: a Future-based
 * service used by a Future-based job.
 *
 * sbt "migrate-from-future/runMain migratefromfuture.future.Step4CallingZio"
 */
object Step4CallingZio {

  class PriceService(implicit ec: ExecutionContext) {
    def quote(sku: String): Future[Double] =
      Future(if (sku == "unknown") throw new IllegalArgumentException(s"unknown sku: $sku") else 19.99)
  }

  // Code that other teams own and that still expects a Future.
  class ReportJob(prices: PriceService)(implicit ec: ExecutionContext) {
    def total(skus: List[String]): Future[Double] =
      Future.traverse(skus)(prices.quote).map(_.sum)
  }

  def main(args: Array[String]): Unit = {
    implicit val ec: ExecutionContext = ExecutionContext.global
    val job                           = new ReportJob(new PriceService)

    println(s"total: ${Await.result(job.total(List("apple", "pear")), 5.seconds)}")
    println(s"failed: ${Await.result(job.total(List("apple", "unknown")).failed, 5.seconds).getMessage}")
  }
}
