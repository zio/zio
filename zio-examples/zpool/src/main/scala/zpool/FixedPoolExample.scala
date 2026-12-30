package zpool

import zio._

/**
 * Makes a pool of 3 connections, uses one, and closes the pool. All 3
 * connections open when the pool is made and close when its scope closes.
 */
object FixedPoolExample extends ZIOAppDefault {

  val run =
    for {
      timeline <- Timeline.make
      ids      <- Ref.make(0)
      _ <- ZIO.scoped {
             for {
               pool <- ZPool.make(Connection.open(ids, timeline), 3)
               _    <- timeline.log("pool ready")
               _ <- ZIO.scoped {
                      pool.get.flatMap(connection => timeline.log(s"query on connection ${connection.id}"))
                    }
               _ <- timeline.log("closing the pool")
             } yield ()
           }
      _ <- timeline.log("pool closed")
    } yield ()
}
