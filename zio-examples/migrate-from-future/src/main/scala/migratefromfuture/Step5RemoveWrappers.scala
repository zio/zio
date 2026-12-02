package migratefromfuture

import zio._

/**
 * Guide: Migrate from Scala Future to ZIO
 * Section: Removing the Wrappers
 *
 * Replaces: Future combinators, Promise, blocking and Await.result
 * With:     the matching ZIO operators, with no Future left in the program
 *
 * sbt "migrate-from-future/runMain migratefromfuture.Step5RemoveWrappers"
 */
object Step5RemoveWrappers extends ZIOAppDefault {
  def load(id: Int): UIO[String] =
    ZIO.succeed(s"item-$id")

  def run: Task[Unit] =
    for {
      doubled <- ZIO.succeed(21).map(_ * 2)
      _       <- Console.printLine(s"successful + map: $doubled")

      recovered <- ZIO.fail(new RuntimeException("boom")).catchSome { case _: RuntimeException => ZIO.succeed(0) }
      _         <- Console.printLine(s"failed + recover: $recovered")

      traversed <- ZIO.foreachPar(List(1, 2, 3))(load)
      _         <- Console.printLine(s"traverse: $traversed")

      sequenced <- ZIO.collectAllPar(List(load(4), load(5)))
      _         <- Console.printLine(s"sequence: $sequenced")

      blockingCall <- ZIO.attemptBlocking { Thread.sleep(50); "slept" }
      _            <- Console.printLine(s"blocking: $blockingCall")

      promise <- Promise.make[Nothing, String]
      _       <- promise.succeed("completed by another fiber").fork
      value   <- promise.await
      _       <- Console.printLine(s"promise: $value")
    } yield ()
}
