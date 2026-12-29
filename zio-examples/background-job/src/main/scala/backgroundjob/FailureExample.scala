package backgroundjob

import zio._

/**
 * Shows what a failing run does to a background job, and two ways to keep the
 * job alive.
 */
object FailureExample extends ZIOAppDefault {

  /** A refresh that fails on its third run. */
  def refresh(runs: Ref[Int]): IO[String, Unit] =
    for {
      n <- runs.updateAndGet(_ + 1)
      _ <- ZIO.fail(s"run $n failed").when(n == 3)
      _ <- Console.printLine(s"  run $n ok").orDie
    } yield ()

  val every = Schedule.spaced(20.millis)

  def demo(title: String)(job: Ref[Int] => ZIO[Any, Any, Any]): UIO[Unit] =
    for {
      _     <- Console.printLine(title).orDie
      runs  <- Ref.make(0)
      fiber <- job(runs).forkDaemon
      _     <- ZIO.sleep(200.millis)
      done  <- fiber.poll
      n     <- runs.get
      _     <- Console.printLine(s"  after 200 ms: $n runs, job ${if (done.isEmpty) "alive" else "ended"}").orDie
      _     <- fiber.interrupt
    } yield ()

  val run =
    demo("No handling:")(runs => refresh(runs).repeat(every)) *>
      demo("Log the failure and carry on:")(runs =>
        refresh(runs)
          .catchAll(e => Console.printLine(s"  refresh failed ($e), will try again").orDie)
          .repeat(every)
      ) *>
      demo("Retry the failed run:")(runs =>
        refresh(runs)
          .retry(Schedule.spaced(20.millis))
          .repeat(every)
      )
}
