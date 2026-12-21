package parallellimit

import zio._

/**
 * Shares one limit between two call sites with a `Semaphore`.
 */
object SharedLimitExample extends ZIOAppDefault {

  /**
   * Two separate batches, each started from a different part of the program.
   */
  def loadUsers(probe: Probe, limit: Semaphore): UIO[List[String]] =
    ZIO.foreachPar((1 to 30).toList)(id => limit.withPermit(probe.fetchUser(id)))

  def loadOrders(probe: Probe, limit: Semaphore): UIO[List[String]] =
    ZIO.foreachPar((101 to 130).toList)(id => limit.withPermit(probe.fetchUser(id)))

  val run =
    for {
      // Each batch has its own limit of 4, so together they reach 8.
      separate <- Probe.make
      _ <- ZIO.foreachPar(List(1 to 30, 101 to 130)) { ids =>
             ZIO.foreachPar(ids.toList)(separate.fetchUser).withParallelism(4)
           }
      separatePeak <- separate.maxInFlight
      _            <- Console.printLine(s"Two withParallelism(4) batches: at most $separatePeak calls at once")

      // One Semaphore with 4 permits is shared by both batches.
      shared <- Probe.make
      limit  <- Semaphore.make(4)
      _      <- loadUsers(shared, limit).zipPar(loadOrders(shared, limit))
      peak   <- shared.maxInFlight
      _      <- Console.printLine(s"One shared Semaphore(4):        at most $peak calls at once")
    } yield ()
}
