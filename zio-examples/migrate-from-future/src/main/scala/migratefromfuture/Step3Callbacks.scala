package migratefromfuture

import zio._

/**
 * Guide: Migrate from Scala Future to ZIO
 * Section: Turning Callback APIs into Effects
 *
 * Replaces: Promise + promise.success / promise.failure
 * With:     ZIO.async
 *
 * sbt "migrate-from-future/runMain migratefromfuture.Step3Callbacks"
 */
object Step3Callbacks extends ZIOAppDefault {

  // A third-party client that reports its result through callbacks (unchanged).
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

  def price(sku: String): Task[Double] =
    ZIO.async { callback =>
      PriceClient.fetchPrice(
        sku,
        value => callback(ZIO.succeed(value)),
        error => callback(ZIO.fail(error))
      )
    }

  def run: Task[Unit] =
    for {
      apple   <- price("apple")
      _       <- Console.printLine(s"price of apple: $apple")
      unknown <- price("unknown").catchSome { case e: IllegalArgumentException => ZIO.succeed(e.getMessage) }
      _       <- Console.printLine(s"price of unknown: $unknown")
    } yield ()
}
