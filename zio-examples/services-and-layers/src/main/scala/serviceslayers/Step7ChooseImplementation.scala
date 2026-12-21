package serviceslayers.step7

import zio._

final case class User(email: String, name: String)

trait UserRepo {
  def save(user: User): Task[Unit]
  def count: Task[Int]
}

trait Notifier {
  def welcome(user: User): Task[Unit]
}

trait SignupService {
  def signUp(email: String, name: String): Task[User]
}

final case class InMemoryUserRepo(users: Ref[Map[String, User]]) extends UserRepo {
  def save(user: User): Task[Unit] = users.update(_ + (user.email -> user))
  def count: Task[Int]             = users.get.map(_.size)
}

object InMemoryUserRepo {
  val layer: ULayer[UserRepo] =
    ZLayer {
      Ref.make(Map.empty[String, User]).map(InMemoryUserRepo(_))
    }
}

final class Database private (val users: Ref[Map[String, User]])

object Database {
  val layer: ULayer[Database] =
    ZLayer.scoped {
      ZIO.acquireRelease(
        Console.printLine("Opening database").orDie *>
          Ref.make(Map.empty[String, User]).map(new Database(_))
      )(_ => Console.printLine("Closing database").orDie)
    }
}

final case class DatabaseUserRepo(db: Database) extends UserRepo {
  def save(user: User): Task[Unit] = db.users.update(_ + (user.email -> user))
  def count: Task[Int]             = db.users.get.map(_.size)
}

object DatabaseUserRepo {
  val layer: URLayer[Database, UserRepo] = ZLayer.derive[DatabaseUserRepo]
}

object UserRepoChoice {
  private val storage: Config[String] =
    Config.string("storage").nested("signup").withDefault("memory")

  val layer: ZLayer[Any, Config.Error, UserRepo] =
    ZLayer.fromZIO(ZIO.config(storage)).flatMap { chosen =>
      chosen.get match {
        case "database" => Database.layer >>> DatabaseUserRepo.layer
        case _          => InMemoryUserRepo.layer
      }
    }
}

final case class ConsoleNotifier() extends Notifier {
  def welcome(user: User): Task[Unit] =
    Console.printLine(s"[email] Welcome, ${user.name}!")
}

object ConsoleNotifier {
  val layer: ULayer[Notifier] = ZLayer.derive[ConsoleNotifier]
}

final case class SignupServiceLive(repo: UserRepo, notifier: Notifier) extends SignupService {
  def signUp(email: String, name: String): Task[User] = {
    val user = User(email, name)
    repo.save(user) *> notifier.welcome(user).as(user)
  }
}

object SignupServiceLive {
  val layer: URLayer[UserRepo & Notifier, SignupService] = ZLayer.derive[SignupServiceLive]
}

object Step7ChooseImplementation extends ZIOAppDefault {
  val program: ZIO[SignupService, Throwable, User] =
    ZIO.serviceWithZIO[SignupService](_.signUp("ada@example.com", "Ada"))

  def run =
    program.provide(
      SignupServiceLive.layer,
      UserRepoChoice.layer,
      ConsoleNotifier.layer
    )
}
