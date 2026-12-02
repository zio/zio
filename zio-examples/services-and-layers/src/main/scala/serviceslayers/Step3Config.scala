package serviceslayers.step3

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

object Step3Config extends ZIOAppDefault {
  val program: ZIO[SignupService & UserRepo, Throwable, Unit] =
    for {
      _     <- ZIO.serviceWithZIO[SignupService](_.signUp("ada@example.com", "Ada"))
      _ <- ZIO
             .serviceWithZIO[SignupService](_.signUp("grace@example.com", "Grace Brewster Murray Hopper"))
             .tapError(e => Console.printLine(s"Signup failed: ${e.getMessage}"))
             .ignore
      count <- ZIO.serviceWithZIO[UserRepo](_.count)
      _     <- Console.printLine(s"Registered users: $count")
    } yield ()

  def run =
    program.provide(
      SignupServiceLive.layer,
      InMemoryUserRepo.layer,
      ConsoleNotifier.layer
    )
}
