package jobprocessor

import zio._

/**
 * Tutorial: Build a Concurrent Job Processor with Fibers, Queue and Ref
 * Section: 2. A Pool of Workers
 *
 * sbt "runMain jobprocessor.Step2ManyWorkers"
 */
object Step2ManyWorkers extends ZIOAppDefault {

  final case class Job(id: Int)

  def process(workerId: Int, job: Job): UIO[Unit] =
    ZIO.sleep(100.millis) *> ZIO.debug(s"worker $workerId processed job ${job.id}")

  def worker(workerId: Int, queue: Queue[Job]): UIO[Nothing] =
    queue.take.flatMap(job => process(workerId, job)).forever

  def run: UIO[Unit] =
    for {
      queue   <- Queue.unbounded[Job]
      workers <- ZIO.foreach(1 to 3)(id => worker(id, queue).fork)
      _       <- queue.offerAll((1 to 6).map(Job(_)))
      _       <- ZIO.sleep(500.millis)
      _       <- Fiber.interruptAll(workers)
      _       <- ZIO.debug("all workers stopped")
    } yield ()
}
