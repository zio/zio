package jobprocessor

import zio._

/**
 * Tutorial: Build a Concurrent Job Processor with Fibers, Queue and Ref
 * Section: 4. Producers and a Ref That Counts Results
 *
 * sbt "runMain jobprocessor.Step4CountWithRef"
 */
object Step4CountWithRef extends ZIOAppDefault {

  final case class Job(id: Int)

  final case class Stats(succeeded: Int, failed: Int)

  // Every fourth job fails
  def process(job: Job): IO[String, Unit] =
    ZIO.sleep(100.millis) *> ZIO.fail(s"job ${job.id} failed").when(job.id % 4 == 0).unit

  def worker(queue: Queue[Job], stats: Ref[Stats]): UIO[Nothing] =
    queue.take.flatMap { job =>
      process(job).foldZIO(
        _ => stats.update(s => s.copy(failed = s.failed + 1)),
        _ => stats.update(s => s.copy(succeeded = s.succeeded + 1))
      )
    }.forever

  def run: UIO[Unit] =
    for {
      queue   <- Queue.bounded[Job](5)
      stats   <- Ref.make(Stats(succeeded = 0, failed = 0))
      workers <- ZIO.foreach(1 to 3)(_ => worker(queue, stats).fork)
      batches  = List((1 to 6).map(Job(_)), (7 to 12).map(Job(_)))
      _       <- ZIO.foreachParDiscard(batches)(batch => ZIO.foreachDiscard(batch)(queue.offer))
      _       <- ZIO.sleep(1.second)
      result  <- stats.get
      _       <- ZIO.debug(s"result: $result")
      _       <- Fiber.interruptAll(workers)
    } yield ()
}
