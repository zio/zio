package jobprocessor

import zio._

/**
 * Tutorial: Build a Concurrent Job Processor with Fibers, Queue and Ref
 * Section: 6. Shutting Down Cleanly
 *
 * sbt "runMain jobprocessor.Step6CleanShutdown"
 */
object Step6CleanShutdown extends ZIOAppDefault {

  final case class Job(id: Int)

  def process(job: Job): UIO[Unit] =
    ZIO.debug(s"started job ${job.id}") *>
      ZIO.sleep(200.millis) *>
      ZIO.debug(s"finished job ${job.id}")

  // Interruptible: a job that is running when the worker is interrupted is cut short
  def abruptWorker(queue: Queue[Job]): UIO[Nothing] =
    queue.take.flatMap(job => process(job).onInterrupt(ZIO.debug(s"job ${job.id} lost"))).forever

  // Waiting for a job can be interrupted; once a job is taken, it runs to the end
  def carefulWorker(queue: Queue[Job]): UIO[Nothing] =
    ZIO.uninterruptibleMask { restore =>
      restore(queue.take).flatMap(process)
    }.forever

  def scenario(name: String, worker: Queue[Job] => UIO[Nothing]): UIO[Unit] =
    for {
      _       <- ZIO.debug(s"--- $name ---")
      queue   <- Queue.bounded[Job](10)
      workers <- ZIO.foreach(1 to 2)(_ => worker(queue).fork)
      _       <- queue.offerAll((1 to 6).map(Job(_)))
      _       <- ZIO.sleep(300.millis)
      _       <- ZIO.debug("shutting down")
      _       <- Fiber.interruptAll(workers)
      waiting <- queue.size
      _       <- queue.shutdown
      _       <- ZIO.debug(s"workers stopped, $waiting jobs still waiting in the queue")
      offer   <- queue.offer(Job(99)).exit
      _       <- ZIO.debug(s"offer after shutdown was interrupted: ${offer.isInterrupted}")
    } yield ()

  def run: UIO[Unit] =
    scenario("abrupt", abruptWorker) *> scenario("careful", carefulWorker)
}
