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
      },
      test("three fibers that use a shared value at the same time all get it") {
        val latch = new CountDownLatch(1)
        // One fiber computes it, and the two others wait for it.
        val shared = ZLayer.succeed(latch.await(5, TimeUnit.SECONDS))
        val first  = shared >>> ZLayer(ZIO.serviceWith[Boolean](opened => s"first $opened"))
        val second = shared >>> ZLayer(ZIO.serviceWith[Boolean](opened => if (opened) 2 else 0))
        val third  = shared >>> ZLayer(ZIO.serviceWith[Boolean](opened => if (opened) 3L else 0L))
        for {
          fiber <- ZIO.environment[String with Int with Long].provideLayer(first ++ second ++ third).fork
          _     <- Live.live(ZIO.sleep(200.millis))
          _     <- ZIO.succeed(latch.countDown())
          env   <- fiber.join
        } yield assertTrue(env.get[String] == "first true", env.get[Int] == 2, env.get[Long] == 3L)
      },
      test("a fiber that waits for a shared value gets the exception that it throws") {
        val latch = new CountDownLatch(1)
        val boom  = new RuntimeException("boom")
        val shared = ZLayer.succeed[Int] {
          latch.await(5, TimeUnit.SECONDS)
          throw boom
        }
        // One fiber computes the value, and the other one waits for it. Both recover, so none interrupts the other.
        val left = (shared >>> ZLayer(ZIO.serviceWith[Int](n => s"left $n")))
          .catchAllCause(cause => ZLayer.succeed(s"left ${cause.defects}"))
        val right = (shared >>> ZLayer(ZIO.serviceWith[Int](_ => List.empty[Throwable])))
          .catchAllCause(cause => ZLayer.succeed(cause.defects))
        for {
          fiber <- ZIO.environment[String with List[Throwable]].provideLayer(left ++ right).fork
          _     <- Live.live(ZIO.sleep(200.millis))
          _     <- ZIO.succeed(latch.countDown())
          env   <- fiber.join
        } yield assertTrue(env.get[String] == s"left ${List(boom)}", env.get[List[Throwable]] == List(boom))
      },
      test("a fiber that waits for a shared value can be interrupted") {
        val started = new CountDownLatch(1)
        val latch   = new CountDownLatch(1)
        val shared = ZLayer.succeed {
          started.countDown()
          latch.await(5, TimeUnit.SECONDS)
        }
        for {
          released <- Promise.make[Nothing, Unit]
          computes  = shared >>> ZLayer(ZIO.serviceWith[Boolean](opened => s"$opened"))
          // Acquired once the value is being computed, and released when the wait for the value ends.
          resource = ZLayer.scoped(
                       ZIO.acquireRelease(ZIO.succeed(started.await(5, TimeUnit.SECONDS)))(_ => released.succeed(()))
                     )
          waits   = resource >>> shared
          fiber  <- ZIO.environment[String with Boolean].provideLayer(computes ++ waits).fork
          _      <- Live.live(ZIO.sleep(200.millis))
          _      <- fiber.interruptFork
          result <- Live.live(released.await.timeout(2.seconds))
          _      <- ZIO.succeed(latch.countDown())
          _      <- fiber.await
        } yield assertTrue(result.isDefined)
      }
    )
}
