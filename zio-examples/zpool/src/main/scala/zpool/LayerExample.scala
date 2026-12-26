package zpool

import zio._

/**
 * Shares one pool across the application as a layer. A `UserRepo` service
 * borrows a connection for each lookup, and the connections close when the
 * application ends.
 */
object LayerExample extends ZIOAppDefault {

  type ConnectionPool = ZPool[Nothing, Connection]

  object ConnectionPool {

    /**
     * Opens 2 connections when the layer is built; closes them when it is
     * released.
     */
    val live: ZLayer[Timeline, Nothing, ConnectionPool] =
      ZLayer.scoped {
        for {
          timeline <- ZIO.service[Timeline]
          ids      <- Ref.make(0)
          pool     <- ZPool.make(Connection.open(ids, timeline), 2)
        } yield pool
      }
  }

  trait UserRepo {
    def findName(userId: Int): UIO[String]
  }

  object UserRepo {
    val live: ZLayer[ConnectionPool with Timeline, Nothing, UserRepo] =
      ZLayer.fromFunction(UserRepoLive(_, _))
  }

  final case class UserRepoLive(pool: ConnectionPool, timeline: Timeline) extends UserRepo {
    def findName(userId: Int): UIO[String] =
      ZIO.scoped {
        pool.get.flatMap { connection =>
          timeline.log(s"find user $userId on connection ${connection.id}") *>
            ZIO.sleep(50.millis).as(s"user-$userId")
        }
      }
  }

  val program: ZIO[UserRepo with Timeline, Nothing, Unit] =
    for {
      repo     <- ZIO.service[UserRepo]
      timeline <- ZIO.service[Timeline]
      names    <- ZIO.foreachPar(1 to 4)(repo.findName)
      _        <- timeline.log(s"found ${names.mkString(", ")}")
    } yield ()

  val run =
    program.provide(Timeline.layer, ConnectionPool.live, UserRepo.live) *>
      Console.printLine("application ended")
}
