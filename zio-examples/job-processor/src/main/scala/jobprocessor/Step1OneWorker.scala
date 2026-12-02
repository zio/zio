package jobprocessor

import zio._

/**
 * Tutorial: Build a Concurrent Job Processor with Fibers, Queue and Ref
 * Section: 1. One Worker Fiber and a Queue
 *
 * sbt "runMain jobprocessor.Step1OneWorker"
 */
object Step1OneWorker extends ZIOAppDefault {

  final case class Job(id: Int)

  def process(job: Job): UIO[Unit] =
    ZIO.sleep(100.millis) *> ZIO.debug(s"processed job ${job.id}")

  def run: UIO[Unit] =
    for {
      queue  <- Queue.unbounded[Job]
      worker <- queue.take.flatMap(process).forever.fork
      _      <- queue.offerAll(List(Job(1), Job(2), Job(3)))
      _      <- ZIO.sleep(500.millis)
      _      <- worker.interrupt
      _      <- ZIO.debug("worker stopped")
    } yield ()
}
