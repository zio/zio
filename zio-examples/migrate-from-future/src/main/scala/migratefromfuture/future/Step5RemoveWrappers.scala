package migratefromfuture.future

import scala.concurrent.duration._
import scala.concurrent.{blocking, Await, ExecutionContext, Future, Promise}

/**
 * Guide: Migrate from Scala Future to ZIO
 * Section: Removing the Wrappers
 *
 * The "before" side of migratefromfuture.Step5RemoveWrappers: common Future
 * idioms in one program.
 *
 * sbt "migrate-from-future/runMain migratefromfuture.future.Step5RemoveWrappers"
 */
object Step5RemoveWrappers {
  def load(id: Int)(implicit ec: ExecutionContext): Future[String] =
    Future(s"item-$id")

  def main(args: Array[String]): Unit = {
    implicit val ec: ExecutionContext = ExecutionContext.global

    val doubled = Future.successful(21).map(_ * 2)
    println(s"successful + map: ${Await.result(doubled, 5.seconds)}")

    val recovered = Future.failed[Int](new RuntimeException("boom")).recover { case _: RuntimeException => 0 }
    println(s"failed + recover: ${Await.result(recovered, 5.seconds)}")

    val traversed = Future.traverse(List(1, 2, 3))(load)
    println(s"traverse: ${Await.result(traversed, 5.seconds)}")

    val sequenced = Future.sequence(List(load(4), load(5)))
    println(s"sequence: ${Await.result(sequenced, 5.seconds)}")

    val blockingCall = Future(blocking { Thread.sleep(50); "slept" })
    println(s"blocking: ${Await.result(blockingCall, 5.seconds)}")

    val promise = Promise[String]()
    Future { promise.success("completed by another future") }
    println(s"promise: ${Await.result(promise.future, 5.seconds)}")
  }
}
