package backgroundjob

import zio._

/**
 * Builds the same layer three times, once for each way of starting the job,
 * closes the layer's scope, and checks whether the job is still running.
 */
object ForkKindsExample extends ZIOAppDefault {

  /** A job that counts how many times it has run. */
  def job(ticks: Ref[Int]): UIO[Long] =
    ticks.update(_ + 1).repeat(Schedule.spaced(10.millis))

  def layerWith(
    ticks: Ref[Int],
    start: UIO[Long] => ZIO[Scope, Nothing, Any]
  ): ZLayer[Any, Nothing, Unit] =
    ZLayer.scoped(start(job(ticks)).unit)

  def check(name: String)(start: UIO[Long] => ZIO[Scope, Nothing, Any]): UIO[Unit] =
    for {
      ticks  <- Ref.make(0)
      scope  <- Scope.make
      _      <- layerWith(ticks, start).build.provideEnvironment(ZEnvironment(scope))
      _      <- ZIO.sleep(100.millis)
      _      <- scope.close(Exit.unit)
      before <- ticks.get
      _      <- ZIO.sleep(100.millis)
      after  <- ticks.get
      status  = if (after > before) "still running after the scope closed" else "stopped when the scope closed"
      _      <- Console.printLine(f"$name%-12s $status").orDie
    } yield ()

  val run =
    check("fork")(_.fork) *>
      check("forkDaemon")(_.forkDaemon) *>
      check("forkScoped")(_.forkScoped)
}
