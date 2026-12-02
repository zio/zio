package serviceslayers

import zio._

final case class User(email: String, name: String)

final case class SignupConfig(maxNameLength: Int, sender: String)

object SignupConfig {
  implicit val config: Config[SignupConfig] =
    (Config.int("max-name-length").withDefault(20) zip
      Config.string("sender").withDefault("welcome@example.com"))
      .nested("signup")
      .map { case (maxNameLength, sender) => SignupConfig(maxNameLength, sender) }
}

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

final case class ConsoleNotifier(config: SignupConfig) extends Notifier {
  def welcome(user: User): Task[Unit] =
    Console.printLine(s"[email from ${config.sender}] Welcome, ${user.name}!")
}

object ConsoleNotifier {
  val layer: ZLayer[Any, Config.Error, Notifier] = ZLayer.derive[ConsoleNotifier]
}

final case class SignupServiceLive(repo: UserRepo, notifier: Notifier, config: SignupConfig) extends SignupService {
  def signUp(email: String, name: String): Task[User] =
    if (name.length > config.maxNameLength)
      ZIO.fail(new IllegalArgumentException(s"Name '$name' is longer than ${config.maxNameLength} characters"))
    else {
      val user = User(email, name)
      repo.save(user) *> notifier.welcome(user).as(user)
    }
}

object SignupServiceLive {
  val layer: ZLayer[UserRepo & Notifier, Config.Error, SignupService] =
    ZLayer.derive[SignupServiceLive]
}

object CompleteExample extends ZIOAppDefault {
  val program: ZIO[SignupService & UserRepo, Throwable, Unit] =
    for {
      _     <- ZIO.serviceWithZIO[SignupService](_.signUp("ada@example.com", "Ada"))
      _     <- ZIO.serviceWithZIO[SignupService](_.signUp("grace@example.com", "Grace"))
      _ <- ZIO
             .serviceWithZIO[SignupService](_.signUp("long@example.com", "A Name That Is Far Too Long"))
             .tapError(e => Console.printLine(s"Signup failed: ${e.getMessage}"))
             .ignore
      count <- ZIO.serviceWithZIO[UserRepo](_.count)
      _     <- Console.printLine(s"Registered users: $count")
    } yield ()

  def run =
    program.provide(
      SignupServiceLive.layer,
      UserRepoChoice.layer,
      ConsoleNotifier.layer
    )
}
