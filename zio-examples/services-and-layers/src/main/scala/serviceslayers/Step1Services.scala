package serviceslayers.step1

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

final case class ConsoleNotifier() extends Notifier {
  def welcome(user: User): Task[Unit] =
    Console.printLine(s"[email] Welcome, ${user.name}!")
}

object ConsoleNotifier {
  val layer: ULayer[Notifier] = ZLayer.succeed(ConsoleNotifier())
}

final case class SignupServiceLive(repo: UserRepo, notifier: Notifier) extends SignupService {
  def signUp(email: String, name: String): Task[User] = {
    val user = User(email, name)
    repo.save(user) *> notifier.welcome(user).as(user)
  }
}

object SignupServiceLive {
  val layer: URLayer[UserRepo & Notifier, SignupService] =
    ZLayer.fromFunction(SignupServiceLive(_, _))
}

object Step1Services extends ZIOAppDefault {
  val program: ZIO[SignupService & UserRepo, Throwable, Unit] =
    for {
      _     <- ZIO.serviceWithZIO[SignupService](_.signUp("ada@example.com", "Ada"))
      _     <- ZIO.serviceWithZIO[SignupService](_.signUp("grace@example.com", "Grace"))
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
