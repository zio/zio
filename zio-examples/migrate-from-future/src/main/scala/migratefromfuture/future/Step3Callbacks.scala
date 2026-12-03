package migratefromfuture.future

import scala.concurrent.duration._
import scala.concurrent.{Await, ExecutionContext, Future, Promise}

/**
 * Guide: Migrate from Scala Future to ZIO Section: Turning Callback APIs into
 * Effects
 *
 * The "before" side of migratefromfuture.Step3Callbacks: a callback API adapted
 * to a Future by hand with a Promise.
 *
 * sbt "migrate-from-future/runMain migratefromfuture.future.Step3Callbacks"
 */
object Step3Callbacks {

  // A third-party client that reports its result through callbacks.
  object PriceClient {
    def fetchPrice(sku: String, onSuccess: Double => Unit, onFailure: Throwable => Unit): Unit = {
      val thread = new Thread(() => {
        Thread.sleep(50)
        if (sku == "unknown") onFailure(new IllegalArgumentException(s"unknown sku: $sku"))
        else onSuccess(19.99)
      })
      thread.setDaemon(true)
      thread.start()
    }
  }

  def price(sku: String): Future[Double] = {
    val promise = Promise[Double]()
    PriceClient.fetchPrice(sku, promise.success, promise.failure)
    promise.future
  }

  def main(args: Array[String]): Unit = {
    implicit val ec: ExecutionContext = ExecutionContext.global

    println(s"price of apple: ${Await.result(price("apple"), 5.seconds)}")
    val failed = price("unknown").map(_.toString).recover { case e: IllegalArgumentException => e.getMessage }
    println(s"price of unknown: ${Await.result(failed, 5.seconds)}")
  }
}
