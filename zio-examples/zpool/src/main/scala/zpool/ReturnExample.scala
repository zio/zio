package zpool

import zio._

/**
 * Shows when a borrowed connection goes back to a pool of 1: when the request
 * succeeds, fails or is interrupted, and not before its scope closes.
 */
object ReturnExample extends ZIOAppDefault {

  val run =
    for {
      timeline <- Timeline.make
      ids      <- Ref.make(0)
      _ <- ZIO.scoped {
             for {
               pool <- ZPool.make(Connection.open(ids, timeline), 1)

               // A request that fails: the connection still goes back.
               failed <- ZIO.scoped {
                           pool.get.flatMap { connection =>
                             timeline.log(s"request 1 uses connection ${connection.id}") *>
                               ZIO.fail("query failed")
                           }
                         }.either
               _ <- timeline.log(s"request 1 ended with $failed")

               // A request that is interrupted by a timeout: the connection still goes back.
               timedOut <- ZIO.scoped {
                             pool.get.flatMap { connection =>
                               timeline.log(s"request 2 uses connection ${connection.id}") *>
                                 ZIO.never
                             }
                           }.timeout(100.millis)
               _ <- timeline.log(s"request 2 ended with $timedOut")

               // A get without its own scope keeps the connection until the outer scope closes.
               connection <- pool.get
               _          <- timeline.log(s"request 3 uses connection ${connection.id} and never gives it back")
               waited <- ZIO.scoped {
                           pool.get.flatMap(connection => timeline.log(s"request 4 uses connection ${connection.id}"))
                         }.timeout(300.millis)
               _ <- timeline.log(s"request 4 ended with $waited")
             } yield ()
           }
      _ <- timeline.log("pool closed")
    } yield ()
}
