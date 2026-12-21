package jobprocessor

import zio._

/**
 * Tutorial: Build a Concurrent Job Processor with Fibers, Queue and Ref
 * Section: 5. Signalling Completion with a Promise
 *
 * sbt "runMain jobprocessor.Step5SignalWithPromise"
 */
object Step5SignalWithPromise extends ZIOAppDefault {

  final case class Job(id: Int)

  final case class Stats(succeeded: Int, failed: Int) {
    def finished: Int = succeeded + failed
  }

  // Every fourth job fails
  def process(job: Job): IO[String, Unit] =
    ZIO.sleep(100.millis) *> ZIO.fail(s"job ${job.id} failed").when(job.id % 4 == 0).unit

  def worker(
    queue: Queue[Job],
    stats: Ref[Stats],
    done: Promise[Nothing, Unit],
    total: Int
  ): UIO[Nothing] = {
    def record(update: Stats => Stats): UIO[Unit] =
      stats.updateAndGet(update).flatMap(s => done.succeed(()).when(s.finished == total).unit)

    queue.take.flatMap { job =>
      process(job).foldZIO(
        _ => record(s => s.copy(failed = s.failed + 1)),
        _ => record(s => s.copy(succeeded = s.succeeded + 1))
      )
    }.forever
  }

  def run: UIO[Unit] = {
    val total = 12
    for {
      queue   <- Queue.bounded[Job](5)
      stats   <- Ref.make(Stats(succeeded = 0, failed = 0))
      done    <- Promise.make[Nothing, Unit]
      workers <- ZIO.foreach(1 to 3)(_ => worker(queue, stats, done, total).fork)
      batches  = List((1 to 6).map(Job(_)), (7 to 12).map(Job(_)))
      _       <- ZIO.foreachParDiscard(batches)(batch => ZIO.foreachDiscard(batch)(queue.offer))
      _       <- done.await
      result  <- stats.get
      _       <- ZIO.debug(s"all $total jobs finished: $result")
      _       <- Fiber.interruptAll(workers)
    } yield ()
  }
}
