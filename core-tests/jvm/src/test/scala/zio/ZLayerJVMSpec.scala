package zio

import zio.test._

import java.util.concurrent.{CountDownLatch, Executors, TimeUnit}

object ZLayerJVMSpec extends ZIOBaseSpec {

  def spec =
    suite("ZLayerJVMSpec")(
      test("a fiber that waits for a shared value doesn't block its thread") {
        val acquire = ZIO.succeed(Executors.newFixedThreadPool(2))
        ZIO.acquireRelease(acquire)(pool => ZIO.succeed(pool.shutdownNow())).flatMap { pool =>
          val executor = Executor.fromJavaExecutor(pool)
          val latch    = new CountDownLatch(1)
          // Its value is whether the latch is opened in time. One thread computes it, and a second fiber waits for it.
          val shared = ZLayer.succeed(latch.await(5, TimeUnit.SECONDS))
          val left   = shared >>> ZLayer(ZIO.serviceWith[Boolean](opened => s"left $opened"))
          val right  = shared >>> ZLayer(ZIO.serviceWith[Boolean](opened => if (opened) 1 else 0))
          for {
            fiber <- ZIO.environment[String with Int].provideLayer(left ++ right).onExecutor(executor).fork
            _     <- Live.live(ZIO.sleep(200.millis))
            _     <- ZIO.succeed(latch.countDown()).onExecutor(executor)
            env   <- fiber.join
          } yield assertTrue(env.get[String] == "left true", env.get[Int] == 1)
        }
      }
    )
}
