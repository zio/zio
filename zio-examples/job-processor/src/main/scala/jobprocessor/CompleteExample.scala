package jobprocessor

import zio._

/**
 * Tutorial: Build a Concurrent Job Processor with Fibers, Queue and Ref
 * Section: Putting It Together
 *
 * sbt "runMain jobprocessor.CompleteExample"
 */
object CompleteExample extends ZIOAppDefault {

  final case class Job(id: Int)

  final case class Stats(succeeded: Int, failed: Int) {
    def finished: Int = succeeded + failed
  }

  // Every fourth job fails
  def process(job: Job): IO[String, Unit] =
    ZIO.sleep(100.millis) *> ZIO.fail(s"job ${job.id} failed").when(job.id % 4 == 0).unit

  final class JobProcessor private (
    queue: Queue[Job],
    stats: Ref[Stats],
    done: Promise[Nothing, Unit]
  ) {
    def submit(job: Job): UIO[Unit] = queue.offer(job).unit
    def awaitDone: UIO[Unit]        = done.await
    def snapshot: UIO[Stats]        = stats.get
  }

  object JobProcessor {

    def make(workerCount: Int, capacity: Int, total: Int): ZIO[Scope, Nothing, JobProcessor] =
      for {
        queue <- Queue.bounded[Job](capacity)
        stats <- Ref.make(Stats(succeeded = 0, failed = 0))
        done  <- Promise.make[Nothing, Unit]
        // Finalizers run in reverse order: "shutting down" first, then the workers stop,
        // then the queue shuts down and the final counts are printed.
        // One supervising fiber runs all the workers, so interrupting it stops them together.
        _ <- ZIO.addFinalizer(queue.shutdown *> stats.get.flatMap(s => ZIO.debug(s"final counts: $s")))
        _ <- ZIO
               .foreachParDiscard(1 to workerCount)(_ => worker(queue, stats, done, total))
               .withParallelism(workerCount)
               .forkScoped
        _ <- ZIO.addFinalizer(ZIO.debug("shutting down"))
      } yield new JobProcessor(queue, stats, done)

    private def worker(
      queue: Queue[Job],
      stats: Ref[Stats],
      done: Promise[Nothing, Unit],
      total: Int
    ): UIO[Nothing] = {
      def record(update: Stats => Stats): UIO[Unit] =
        stats.updateAndGet(update).flatMap(s => done.succeed(()).when(s.finished == total).unit)

      ZIO.uninterruptibleMask { restore =>
        restore(queue.take).flatMap { job =>
          process(job).foldZIO(
            _ => record(s => s.copy(failed = s.failed + 1)),
            _ => record(s => s.copy(succeeded = s.succeeded + 1))
          )
        }
      }.forever
    }
  }

  def produce(processor: JobProcessor, jobs: Seq[Job]): UIO[Unit] = {
    val batches = jobs.grouped(6).toList
    ZIO.foreachParDiscard(batches)(batch => ZIO.foreachDiscard(batch)(processor.submit))
  }

  // Run 1: all 12 jobs finish, then the scope closes
  val runToCompletion: UIO[Unit] =
    ZIO.scoped {
      for {
        processor <- JobProcessor.make(workerCount = 3, capacity = 5, total = 12)
        _         <- produce(processor, (1 to 12).map(Job(_)))
        _         <- processor.awaitDone
        _         <- ZIO.debug("all jobs finished")
      } yield ()
    }

  // Run 2: the program is interrupted after 350 ms, long before 40 jobs can finish
  val interrupted: UIO[Unit] =
    ZIO
      .scoped {
        for {
          processor <- JobProcessor.make(workerCount = 3, capacity = 5, total = 40)
          _         <- produce(processor, (1 to 40).map(Job(_)))
          _         <- processor.awaitDone
        } yield ()
      }
      .timeout(350.millis)
      .flatMap(result => ZIO.debug(s"finished before the timeout: ${result.isDefined}"))

  def run: UIO[Unit] =
    ZIO.debug("--- run to completion ---") *> runToCompletion *>
      ZIO.debug("--- interrupted run ---") *> interrupted
}
