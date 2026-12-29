package zpool

import zio._

/**
 * A fake connection to a database. Each connection has its own id, so the
 * output shows which connection a request used. No database is needed.
 */
final case class Connection(id: Int)

object Connection {

  /**
   * Opens a connection with the next id from `ids`. The connection is closed
   * when the scope that opened it closes.
   */
  def open(ids: Ref[Int], timeline: Timeline): ZIO[Scope, Nothing, Connection] =
    ZIO.acquireRelease(
      ids.updateAndGet(_ + 1).tap(id => timeline.log(s"open connection $id")).map(Connection(_))
    )(connection => timeline.log(s"close connection ${connection.id}"))
}
