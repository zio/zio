package serviceslayers.step6

import zio._

final class Database private (val name: String)

object Database {
  val layer: ULayer[Database] =
    ZLayer.scoped {
      ZIO.acquireRelease(
        Console.printLine("Opening database").orDie.as(new Database("main"))
      )(_ => Console.printLine("Closing database").orDie)
    }
}

final case class UserRepo(db: Database)
final case class AuditLog(db: Database)

object UserRepo {
  val layer: URLayer[Database, UserRepo] = ZLayer.derive[UserRepo]
}

object AuditLog {
  val layer: URLayer[Database, AuditLog] = ZLayer.derive[AuditLog]
}

object Step6SharedAndFresh extends ZIOAppDefault {
  // Both services use the same Database.layer value, so it is built once.
  val shared: ULayer[UserRepo & AuditLog] =
    (Database.layer >>> UserRepo.layer) ++ (Database.layer >>> AuditLog.layer)

  // `fresh` gives AuditLog its own Database.
  val separate: ULayer[UserRepo & AuditLog] =
    (Database.layer >>> UserRepo.layer) ++ (Database.layer.fresh >>> AuditLog.layer)

  def run =
    for {
      _ <- Console.printLine("--- shared ---")
      _ <- ZIO.scoped(shared.build)
      _ <- Console.printLine("--- fresh ---")
      _ <- ZIO.scoped(separate.build)
    } yield ()
}
