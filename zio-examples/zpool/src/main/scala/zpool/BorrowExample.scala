package zpool

import zio._

/**
 * Sends 6 requests at once to a pool of 3 connections. Each request holds its
 * connection for 100 milliseconds, so requests 4 to 6 wait for a free one.
 */
object BorrowExample extends ZIOAppDefault {

  def handle(pool: ZPool[Nothing, Connection], timeline: Timeline, request: Int): UIO[Unit] =
    ZIO.scoped {
      pool.get.flatMap { connection =>
        timeline.log(s"request $request uses connection ${connection.id}") *>
          ZIO.sleep(100.millis)
      }
    }

  val run =
    for {
      timeline <- Timeline.make
      ids      <- Ref.make(0)
      _ <- ZIO.scoped {
             for {
               pool <- ZPool.make(Connection.open(ids, timeline), 3)
               _    <- ZIO.foreachParDiscard(1 to 6)(request => handle(pool, timeline, request))
               _    <- timeline.log("all requests done")
             } yield ()
           }
    } yield ()
}
