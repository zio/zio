package migratefrommonix.monix

import cats.effect.{ContextShift, ExitCode}
import monix.catnap.{ConcurrentQueue, MVar, Semaphore}
import monix.eval.{Task, TaskApp}
import monix.execution.Scheduler

/*
 * Guide: Migrate from Monix to ZIO
 * Section: Concurrent Data Structures
 *
 * sbt "migrate-from-monix/runMain migratefrommonix.monix.Step7ConcurrentDataStructures"
 */
object Step7ConcurrentDataStructures extends TaskApp {
  // ContextShift[Task] is required by monix-catnap's concurrent builders
  implicit val cs: ContextShift[Task] = Task.contextShift(Scheduler.global)

  def run(args: List[String]): Task[ExitCode] =
    for {
      // MVar — single-slot channel: put blocks when full, take blocks when empty
      mv <- MVar[Task].empty[Int]()
      _  <- mv.put(42)
      n  <- mv.take
      _  <- Task.eval(println(s"MVar value: $n"))

      // ConcurrentQueue — multi-slot
      q <- ConcurrentQueue[Task].bounded[String](10)
      _ <- q.offer("hello")
      s <- q.poll
      _ <- Task.eval(println(s"Queue value: $s"))

      // Semaphore
      sem <- Semaphore[Task](2)
      _   <- sem.acquire
      _   <- Task.eval(println("In critical section"))
      _   <- sem.release
    } yield ExitCode.Success
}
