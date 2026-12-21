package zpool

import zio._

/**
 * A pool of 2 to 4 connections with a time to live of 500 milliseconds. Six
 * requests at once make it open 2 more connections. Light traffic, one request
 * at a time with a 200-millisecond pause before each, keeps them open; when the
 * traffic stops, the pool closes the extra ones.
 */
object GrowShrinkExample extends ZIOAppDefault {

  def handle(pool: ZPool[Nothing, Connection], timeline: Timeline, request: Int): UIO[Unit] =
    ZIO.scoped {
      pool.get.flatMap { connection =>
        timeline.log(s"request $request uses connection ${connection.id}") *>
          ZIO.sleep(200.millis)
      }
    }

  val run =
    for {
      timeline <- Timeline.make
      ids      <- Ref.make(0)
      _ <- ZIO.scoped {
             for {
               pool <- ZPool.make(Connection.open(ids, timeline), 2 to 4, 500.millis)
               _    <- timeline.log("pool ready")
               _    <- ZIO.foreachParDiscard(1 to 6)(request => handle(pool, timeline, request))
               _    <- timeline.log("burst over, light traffic starts")
               _ <- ZIO
                      .foreachDiscard(7 to 12)(request => handle(pool, timeline, request).delay(200.millis))
               _ <- timeline.log("traffic over")
               _ <- ZIO.sleep(2.seconds)
               _ <- timeline.log("closing the pool")
             } yield ()
           }
    } yield ()
}
