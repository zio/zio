package migratefromfuture.future

import scala.concurrent.duration._
import scala.concurrent.{Await, ExecutionContext, Future}

/**
 * Guide: Migrate from Scala Future to ZIO Section: Wrapping Existing Future
 * Calls
 *
 * The "before" side of migratefromfuture.Step1WrapAtEdges.
 *
 * sbt "migrate-from-future/runMain migratefromfuture.future.Step1WrapAtEdges"
 */
object Step1WrapAtEdges {
  final case class User(id: Int, name: String)

  class UserRepo(implicit ec: ExecutionContext) {
    def find(id: Int): Future[User] =
      Future {
        if (id == 1) User(1, "Ada") else throw new NoSuchElementException(s"no user with id $id")
      }
  }

  def main(args: Array[String]): Unit = {
    implicit val ec: ExecutionContext = ExecutionContext.global
    val repo                          = new UserRepo

    val greeting = repo.find(1).map(user => s"Hello, ${user.name}")
    println(Await.result(greeting, 5.seconds))

    val fallback = repo.find(2).map(_.name).recover { case e: NoSuchElementException => s"fallback (${e.getMessage})" }
    println(Await.result(fallback, 5.seconds))
  }
}
