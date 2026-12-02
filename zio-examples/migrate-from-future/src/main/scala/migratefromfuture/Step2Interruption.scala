package migratefromfuture

import zio._

import scala.concurrent.{ExecutionContext, Future}

/**
 * Guide: Migrate from Scala Future to ZIO
 * Section: Interruption
 *
 * Compares ZIO.fromFuture, ZIO.fromFutureInterrupt and Fiber.fromFuture when
 * the waiting fiber is interrupted.
 *
 * sbt "migrate-from-future/runMain migratefromfuture.Step2Interruption"
 */
object Step2Interruption extends ZIOAppDefault {
  def step(n: Int)(implicit ec: ExecutionContext): Future[Int] =
    Future {
      Thread.sleep(100)
      println(s"  step $n done")
      n
    }

  def pipeline(implicit ec: ExecutionContext): Future[Int] =
    step(1).flatMap(_ => step(2)).flatMap(_ => step(3)).flatMap(_ => step(4))

  def run: Task[Unit] =
    for {
      _ <- Console.printLine("fromFuture, timeout after 150 ms")
      r <- ZIO.fromFuture(implicit ec => pipeline).timeout(150.millis)
      _ <- Console.printLine(s"  result: $r, the Future keeps running")
      _ <- ZIO.sleep(500.millis)

      _ <- Console.printLine("fromFutureInterrupt, timeout after 150 ms")
      r <- ZIO.fromFutureInterrupt(implicit ec => pipeline).timeout(150.millis)
      _ <- Console.printLine(s"  result: $r, no step starts after the interruption")
      _ <- ZIO.sleep(500.millis)

      _     <- Console.printLine("Fiber.fromFuture, interrupt after 150 ms")
      fiber  = Fiber.fromFuture(pipeline(scala.concurrent.ExecutionContext.global))
      _     <- ZIO.sleep(150.millis)
      _     <- fiber.interrupt
      _     <- Console.printLine("  interrupt returned only after the Future completed")
    } yield ()
}
