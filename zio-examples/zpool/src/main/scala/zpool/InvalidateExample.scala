package zpool

import zio._

/**
 * Connection 1 is broken. A request that hits the broken connection invalidates
 * it and tries again; the pool closes connection 1 and opens a replacement.
 */
object InvalidateExample extends ZIOAppDefault {

  final case class ConnectionLost(id: Int)

  /** Every query on connection 1 fails, as if the server had dropped it. */
  def query(connection: Connection, timeline: Timeline, request: Int): IO[ConnectionLost, Unit] =
    if (connection.id == 1)
      timeline.log(s"request $request: connection 1 is broken") *> ZIO.fail(ConnectionLost(1))
    else timeline.log(s"request $request: query on connection ${connection.id}")

  def handle(pool: ZPool[Nothing, Connection], timeline: Timeline, request: Int): IO[ConnectionLost, Unit] =
    ZIO.scoped {
      pool.get.flatMap { connection =>
        query(connection, timeline, request).tapError(_ => pool.invalidate(connection))
      }
    }.retry(Schedule.recurs(1))

  val run =
    for {
      timeline <- Timeline.make
      ids      <- Ref.make(0)
      _ <- ZIO.scoped {
             for {
               pool <- ZPool.make(Connection.open(ids, timeline), 2)
               _    <- ZIO.foreachDiscard(1 to 3)(request => handle(pool, timeline, request))
               _    <- timeline.log("closing the pool")
             } yield ()
           }
    } yield ()
}
