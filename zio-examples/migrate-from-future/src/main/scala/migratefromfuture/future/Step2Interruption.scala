package migratefromfuture.future

import scala.concurrent.duration._
import scala.concurrent.{Await, ExecutionContext, Future, TimeoutException}

/**
 * Guide: Migrate from Scala Future to ZIO
 * Section: Interruption
 *
 * The "before" side of migratefromfuture.Step2Interruption: a Future cannot
 * be cancelled, and Await.result timing out does not stop it.
 *
 * sbt "migrate-from-future/runMain migratefromfuture.future.Step2Interruption"
 */
object Step2Interruption {
  def step(n: Int)(implicit ec: ExecutionContext): Future[Int] =
    Future {
      Thread.sleep(100)
      println(s"  step $n done")
      n
    }

  def pipeline(implicit ec: ExecutionContext): Future[Int] =
    step(1).flatMap(_ => step(2)).flatMap(_ => step(3)).flatMap(_ => step(4))

  def main(args: Array[String]): Unit = {
    implicit val ec: ExecutionContext = ExecutionContext.global

    println("waiting 150 ms for a pipeline that needs 400 ms")
    try Await.result(pipeline, 150.millis)
    catch { case _: TimeoutException => println("timed out, but the Future keeps running") }

    Thread.sleep(500)
    println("done")
  }
}
