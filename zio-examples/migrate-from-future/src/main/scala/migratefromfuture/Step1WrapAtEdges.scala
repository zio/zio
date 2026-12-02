package migratefromfuture

import zio._

import scala.concurrent.{ExecutionContext, Future}

/**
 * Guide: Migrate from Scala Future to ZIO
 * Section: Wrapping Existing Future Calls
 *
 * Replaces: Await.result(repo.find(1).map(...), 5.seconds)
 * With:     ZIO.fromFuture, leaving UserRepo untouched
 *
 * sbt "migrate-from-future/runMain migratefromfuture.Step1WrapAtEdges"
 */
object Step1WrapAtEdges extends ZIOAppDefault {
  final case class User(id: Int, name: String)

  // Legacy code: unchanged from the "before" program.
  class UserRepo(implicit ec: ExecutionContext) {
    def find(id: Int): Future[User] =
      Future {
        if (id == 1) User(1, "Ada") else throw new NoSuchElementException(s"no user with id $id")
      }
  }

  // The wrapper: the only place that knows UserRepo returns a Future.
  def findUser(id: Int): Task[User] =
    ZIO.fromFuture(implicit ec => new UserRepo().find(id))

  def run: Task[Unit] =
    for {
      user     <- findUser(1)
      _        <- Console.printLine(s"Hello, ${user.name}")
      fallback <- findUser(2).map(_.name).catchSome { case e: NoSuchElementException =>
                    ZIO.succeed(s"fallback (${e.getMessage})")
                  }
      _        <- Console.printLine(fallback)
    } yield ()
}
